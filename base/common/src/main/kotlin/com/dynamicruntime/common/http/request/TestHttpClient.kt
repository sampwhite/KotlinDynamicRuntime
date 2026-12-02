package com.dynamicruntime.common.http.request

import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.context.SPAN
import com.dynamicruntime.common.context.TestTiming
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.user.ENVA
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonStr

/**
 * Performs endpoint requests in-process, bypassing the HTTP layer entirely, by driving a test-mode
 * [RequestHandler]. Used for tests and simulations. Ported from dn's `DnTestServletClient`.
 *
 * Lives in the main source (not test), so tests in any module can use it. Carries request headers and
 * cookies across calls, extracting `Set-Cookie` responses back into the cookie jar.
 *
 * Callers pass endpoint paths as the endpoint authors define them (e.g. `/health`); the client prepends the
 * instance's API context root ([ACFG.apiContextRoot], defaulting to [ContextRoot.kda]) so the request is
 * routed like a real one. Use the `*Raw` variants to send an unrouted path (e.g., to exercise the
 * context-root gate).
 */
class TestHttpClient(val instanceConfig: KdrInstanceConfig) {
    val curHeaders: MutableMap<String, MutableList<String>> = LinkedHashMap()
    val cookies: MutableMap<String, String> = LinkedHashMap()

    /**
     * The address every request appears to come from (`RequestHandler.peerAddress`), or null -- the default -- for
     * none, so a request is never direct (issue #1255) unless a test says where it came from.
     */
    var peerAddress: String? = null

    /**
     * Whether each request keeps its log lines (issue #1173), down to debug whatever the topics are set to, so a
     * failing call can say what the code under it did: [com.dynamicruntime.common.user.TestUser] puts them into its failure messages. Read them
     * from the returned handler's `logCapture`. They never reach the response, which is as it would be otherwise.
     */
    var captureLogs: Boolean = true

    /**
     * Whether each request is timed (issue #1990), whoever the caller is: read the spans from the returned handler's
     * `timer`. They reach the response only when the request also sends `_debug=timing` and may have it.
     */
    var timing: Boolean = false

    /** The context root prepended to endpoint paths: the configured API root, or [ContextRoot.kda]. */
    val contextRoot: String = ContextRoot.apiOf(instanceConfig)

    /** Prefixes an endpoint path with the context root, e.g. `/health` -> `/kda/health`. */
    private fun routed(endpoint: String): String = "/$contextRoot$endpoint"

    fun addHeader(header: String, value: String) {
        curHeaders.getOrPut(header.lowercase()) { mutableListOf() }.add(value)
    }

    fun setHeader(header: String, value: String) {
        curHeaders[header.lowercase()] = mutableListOf(value)
    }

    /**
     * Gives every request of this client **test access** (issue #1149), as [withTestAccess] gives one block's: for a
     * client that exists to exercise the fixtures themselves. Returns this client, so it can follow construction.
     */
    fun alwaysWithTestAccess(): TestHttpClient {
        setHeader(ENVA.header, fixtureEnvAddress)
        return this
    }

    /**
     * Runs [block] with **test access** (issue #1149): its requests carry env auth, as an edge's header naming
     * [fixtureEnvAddress], which a test instance trusts by default -- so the `forTestingOnly` fixtures exist for
     * them. For a call that needs a fixture (`becomeUser`, the captured mail, the clock) from a client whose other
     * requests must go without env auth, as every request in a unit test does unless it says otherwise: the header
     * is taken off again afterwards, or put back as it was.
     */
    fun <T> withTestAccess(block: () -> T): T {
        val key = ENVA.header.lowercase()
        val prior = curHeaders[key]
        curHeaders[key] = mutableListOf(fixtureEnvAddress)
        try {
            return block()
        } finally {
            if (prior == null) curHeaders.remove(key) else curHeaders[key] = prior
        }
    }

    fun sendGetRequest(endpoint: String, args: Map<String, Any?>? = null): RequestHandler =
        sendGetRequestRaw(routed(endpoint), args)

    /** Sends a GET to a raw, unrouted path (no context root prepended) -- for exercising the context-root gate. */
    fun sendGetRequestRaw(path: String, args: Map<String, Any?>? = null): RequestHandler {
        val handler = RequestHandler(instanceConfig, "GET", path, curHeaders, cookies)
        handler.queryStr = if (args != null) HttpUtil.encodeArgs(args) else ""
        execute(handler)
        return handler
    }

    fun sendJsonGetRequest(endpoint: String, args: Map<String, Any?>? = null): Map<String, Any?> =
        sendGetRequest(endpoint, args).rptResponseData?.jsonMap() ?: emptyMap()

    /**
     * Sends a body-carrying edit request under [method] -- [HttpMethod.POST] or [HttpMethod.PUT].
     *
     * The verb is named rather than encoded as a flag: this took an `isPut: Boolean` until a third verb
     * arrived (issue #335), which is the point at which a two-valued flag stops being able to say what is
     * meant. [HttpMethod.DELETE] has [sendDeleteRequest] instead, because its input travels as query params.
     */
    fun sendEditRequest(
        endpoint: String,
        args: Map<String, Any?>?,
        data: Map<String, Any?>?,
        method: HttpMethod,
    ): RequestHandler {
        val handler = RequestHandler(instanceConfig, method.name, routed(endpoint), curHeaders, cookies)
        handler.queryStr = if (args != null) HttpUtil.encodeArgs(args) else ""
        handler.testPostData = data?.toJsonStr() ?: ""
        execute(handler)
        return handler
    }

    /**
     * Sends a POST whose body is [form], form-encoded, as an OAuth 2.0 client library sends a token request (issue
     * #1403). Only an endpoint declaring [formBody][com.dynamicruntime.common.endpoint.KdrEndpoint.formBody] reads such a
     * body.
     */
    fun sendFormRequest(endpoint: String, form: Map<String, Any?>): RequestHandler {
        val headers = LinkedHashMap(curHeaders).apply { put("content-type", mutableListOf(RequestHandler.formUrlEncoded)) }
        val handler = RequestHandler(instanceConfig, HttpMethod.POST.name, routed(endpoint), headers, cookies)
        handler.testPostData = HttpUtil.encodeArgs(form)
        execute(handler)
        return handler
    }

    /**
     * Sends a DELETE. Its input travels as **query params**, like a GET's, because DELETE bodies are legal
     * but poorly handled by intermediaries -- so there is no `data` here to pass.
     */
    fun sendDeleteRequest(endpoint: String, args: Map<String, Any?>? = null): RequestHandler {
        val handler = RequestHandler(instanceConfig, HttpMethod.DELETE.name, routed(endpoint), curHeaders, cookies)
        handler.queryStr = if (args != null) HttpUtil.encodeArgs(args) else ""
        execute(handler)
        return handler
    }

    /**
     * Sends a file upload: a `multipart/form-data` request whose [parts] are the input fields — a
     * [ContentData] for the file, any other value for an ordinary field travelling with it.
     *
     * There is no wire here to encode a multipart body onto, so the parts are handed to the handler already
     * decoded, in exactly the shape a real request's parts arrive in. That means this exercises the endpoint,
     * validation and handler as a browser would, but *not* Jetty's multipart parsing — for which see the real
     * HTTP checks rather than a test client.
     */
    fun sendUploadRequest(
        endpoint: String,
        parts: Map<String, Any?>,
        method: HttpMethod = HttpMethod.POST,
    ): RequestHandler {
        val handler = RequestHandler(
            instanceConfig,
            method.name,
            routed(endpoint),
            curHeaders + mapOf("content-type" to listOf(RequestHandler.multipartFormData)),
            cookies,
        )
        handler.queryStr = ""
        handler.testParts = parts
        execute(handler)
        return handler
    }

    /**
     * Sends [body] as the request's raw bytes (issue #1836), as `application/octet-stream` unless [contentType] says
     * otherwise, with [args] in the query string: a part of a large upload, to an endpoint that takes its body raw.
     */
    fun sendRawBodyRequest(
        endpoint: String,
        args: Map<String, Any?>?,
        body: ByteArray,
        contentType: String = RequestHandler.octetStream,
        method: HttpMethod = HttpMethod.POST,
    ): RequestHandler {
        val headers = LinkedHashMap(curHeaders).apply { put("content-type", mutableListOf(contentType)) }
        val handler = RequestHandler(instanceConfig, method.name, routed(endpoint), headers, cookies)
        handler.queryStr = if (args != null) HttpUtil.encodeArgs(args) else ""
        handler.testRawBody = body
        execute(handler)
        return handler
    }

    fun sendJsonPostRequest(endpoint: String, data: Map<String, Any?>): Map<String, Any?> =
        sendEditRequest(endpoint, null, data, HttpMethod.POST).rptResponseData?.jsonMap() ?: emptyMap()

    fun sendJsonPutRequest(endpoint: String, data: Map<String, Any?>): Map<String, Any?> =
        sendEditRequest(endpoint, null, data, HttpMethod.PUT).rptResponseData?.jsonMap() ?: emptyMap()

    fun sendJsonDeleteRequest(endpoint: String, args: Map<String, Any?>? = null): Map<String, Any?> =
        sendDeleteRequest(endpoint, args).rptResponseData?.jsonMap() ?: emptyMap()

    private fun execute(handler: RequestHandler) {
        handler.peerAddress = peerAddress
        handler.testCaptureLogs = captureLogs
        handler.testTiming = timing
        val testTimer = TestTiming.current()
        if (testTimer == null) {
            handler.handleRequest()
        } else {
            // When the build times tests (issue #2002), the request is a span of the test that sent it. Its contexts answer
            // the test's timer, so its spans land inside; one timed on a timer of its own ([timing]) is folded in after.
            testTimer.open("${SPAN.request} ${handler.method} ${handler.uri.substringBefore('?')}")
            try {
                handler.handleRequest()
                handler.timer?.let { testTimer.absorb(it) }
            } finally {
                testTimer.close()
            }
        }
        extractCookies(handler)
    }

    private fun extractCookies(handler: RequestHandler) {
        val setCookies = handler.rptResponseHeaders["set-cookie"] ?: return
        for (cookieStr in setCookies) {
            val nameValue = cookieStr.substringBefore(';').split("=", limit = 2)
            if (nameValue.size == 2) {
                cookies[nameValue[0].trim()] = nameValue[1].trim()
            }
        }
    }

    @Suppress("ConstPropertyName")
    companion object {
        /** The env-authed address [withTestAccess] sends: `.invalid`, so it can never be anybody's (RFC 2606). */
        const val fixtureEnvAddress = "fixtures@unit.invalid"
    }
}
