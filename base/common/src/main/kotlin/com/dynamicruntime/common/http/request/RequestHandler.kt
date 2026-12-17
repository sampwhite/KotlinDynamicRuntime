package com.dynamicruntime.common.http.request

import com.dynamicruntime.common.context.DebugTagDef
import com.dynamicruntime.common.util.isPlainName
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.context.KdrTimer
import com.dynamicruntime.common.context.TIMING
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.RID
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.exception.KdrMsg
import com.dynamicruntime.common.gedra.DSV
import com.dynamicruntime.common.logging.RequestLogCapture
import com.dynamicruntime.common.startup.FrontendActivity
import com.dynamicruntime.common.startup.InstanceRegistry
import com.dynamicruntime.common.user.ENVA
import com.dynamicruntime.common.user.EnvAuthRules
import com.dynamicruntime.common.util.evalTemplate
import com.dynamicruntime.common.util.formatCookieDate
import com.dynamicruntime.common.util.isVariableName
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.sanitizeForDisplay
import com.dynamicruntime.common.util.splitComma
import com.dynamicruntime.common.util.toJsonStr
import org.eclipse.jetty.http.MultiPartConfig
import org.eclipse.jetty.http.MultiPartFormData
import org.eclipse.jetty.io.Content
import org.eclipse.jetty.server.Request
import org.eclipse.jetty.server.Response
import org.eclipse.jetty.util.Blocker
import org.eclipse.jetty.util.BufferUtil
import org.eclipse.jetty.util.Callback
import java.nio.ByteBuffer
import kotlin.time.Instant

/**
 * Processes a single request and produces its response, implementing [WebRequest] so the
 * dispatcher/endpoints see a transport-neutral view. Dual-mode, ported from dn's
 * `DnRequestHandler`:
 *  - **Jetty mode** — backed by a live Jetty 12 [Request]/[Response]/[Callback].
 *  - **No-HTTP mode** — backed by in-memory `rpt*` capture fields, driven by [TestHttpClient] in tests and by
 *    [InProcessCaller] in production (issue #1524). Its input arrives through the `test*` fields, named for where
 *    the mode began.
 *
 * Every method routes on whether a Jetty response is present, so the same request logic
 * serves both real HTTP and in-process calls.
 */
class RequestHandler : WebRequest {
    /**
     * The instance this request runs against, handed in at construction (issue #524). Previously the handler
     * held only the instance *name* and resolved the config from the VM-global registry on dispatch; with the
     * registry no longer holding components, the caller (the server, or a test) supplies the already-built
     * config directly.
     */
    val instanceConfig: KdrInstanceConfig

    private val jettyRequest: Request?
    private val jettyResponse: Response?
    private val jettyCallback: Callback?

    override val target: String

    /** The context root: the leading path segment (e.g. `kda` in `/kda/user/profile`). The dispatcher gates
     *  on this before decoding anything -- an unknown root is a short 404. */
    val contextRoot: String

    /** Everything after the context root, without a leading slash (e.g. `user/profile`). */
    val subTarget: String

    /**
     * Where under the context root the pages answering this request are, such as `/staff` for a member site at
     * `/cp/staff/` (issue #2144): set by the content server that hands the request to them, once it is under there, so
     * [appPath] is then the path within them. Empty for every other request.
     */
    var pagesRoot: String = ""

    /** The application path used to look up an endpoint: the request path with the context root stripped
     *  (e.g. `/user/profile`, or `/` when nothing followed the context root), and [pagesRoot] too once it is set. */
    val appPath: String get() = "/$subTarget".removePrefix(pagesRoot)

    /** The section: the first path segment after the context root (e.g. `user`), used to select the
     *  [SectionRules] access rules. Derived by the shared [sectionOf], so a request and the endpoint catalog
     *  cannot disagree about which section a path belongs to. */
    val section: String get() = sectionOf(appPath)
    val method: String

    /** Whether this is a GET or a HEAD, which is all that files and pages answer. */
    val isRead: Boolean get() = method.equals("GET", ignoreCase = true) || method.equals("HEAD", ignoreCase = true)
    val uri: String
    /** The raw query string. Set after construction by the no-HTTP callers, so setting it re-derives [logRequestUri]. */
    var queryStr: String? = null
        set(value) {
            field = value
            computeLogRequestUri()
        }
    val contentType: String

    override var userAgent: String? = null
    override var forwardedFor: String? = null

    /**
     * The address the connection came from, as Jetty reports it (an IP literal): the proxy's when there is one,
     * so it is never who the caller is. Read only to ask whether the request reached this node directly (issue
     * #1255, `DirectAccess`). Null for a test-mode request unless the test sets it, so an in-process suite is never
     * direct by accident.
     */
    var peerAddress: String? = null

    var queryParams: MutableMap<String, Any?> = LinkedHashMap()
    var postData: MutableMap<String, Any?>? = null

    /**
     * The most bytes this request's body may be (issue #1446): [BODY.defaultMaxBytes], or the large-body maximum when
     * its method and path are an endpoint that takes large bodies -- [bodyLimitIsLarge]. Set by the dispatcher before
     * the body is read.
     */
    var bodyLimit: Int = BODY.defaultMaxBytes
    var bodyLimitIsLarge: Boolean = false

    /** Validated `_debug` value (a comma-separated list of variable names), or null; assigned to [KdrCxt.debug]. */
    var debug: String? = null

    /** The requested view (`_view`, issue #972), when it names one the backend knows; assigned to [KdrCxt.view]. */
    var view: String? = null

    /**
     * The request as the caller sent it, query and all -- echoed back in the response envelope's `requestUri`. Never
     * logged: the log writes [logRequestSummary] (issue #1168).
     */
    var logRequestUri: String = ""

    /** The input fields the endpoint declares `g-sensitive` (issue #1168), once the dispatcher has resolved it. */
    var declaredSensitive: Set<String> = emptySet()

    /** Access rules for the request's section; filled in by the dispatcher. */
    var sectionRules: SectionRules? = null

    /** The focus of the request's context root (api / content / …); set by the dispatcher after the gate. */
    var focus: ContextFocus? = null

    private var sentResponse: Boolean = false

    /**
     * Whether Jetty's callback for this exchange has been completed already -- by a streamed response that failed
     * after its status went out ([sendStreamedResponse]), which ends the connection. Completing it twice is an error.
     */
    private var callbackDone: Boolean = false

    // Test-mode input body + captured response.
    var testPostData: String? = null

    /**
     * Test-mode multipart parts, standing in for a `multipart/form-data` body: field name -> value, where a
     * file part's value is a [ContentData] and a text part's is a String — exactly what [readMultipartParts]
     * produces from a real request, so a test exercises the same handler code an upload does.
     */
    var testParts: Map<String, Any?>? = null

    /** Test-mode raw body, standing in for the bytes of an `application/octet-stream` request ([readRawBody]). */
    var testRawBody: ByteArray? = null

    /**
     * Set by the in-process test client to have the request keep its log lines (issue #1173) whoever the caller is,
     * for the test's own failure message. Never set from the wire: only code in this process can set it, and that
     * code could read the lines anyway. They stay out of the response.
     */
    var testCaptureLogs: Boolean = false

    /** The request's log capture, once the dispatcher has started one ([KdrCxt.logCapture]); null when there is none. */
    var logCapture: RequestLogCapture? = null

    /**
     * Set by the in-process test client, or a harness, to have the request timed (issue #1990) whoever the caller is.
     * Never set from the wire. Read the result from [timer]; it stays out of the response unless the request also asked
     * with `_debug=timing`.
     */
    var testTiming: Boolean = false

    /** The request's timer, once the dispatcher has started one ([KdrCxt.timer]); null when there is none. */
    var timer: KdrTimer? = null

    /** Whether [timer]'s spans go out with the response, under `_meta.timing`: only when the caller asked for them. */
    var timingInResponse: Boolean = false
    private val testHeaders: Map<String, List<String>>
    private var cookies: MutableMap<String, String>?

    var rptStatusCode: Int = 0
    var rptResponseMimeType: String? = null
    val rptResponseHeaders: MutableMap<String, MutableList<String>> = LinkedHashMap()

    /** The captured body of a *text* response ([sendStringResponse]); null when the response was binary. */
    var rptResponseData: String? = null

    /** The captured body of a *binary* response ([sendBytesResponse]); null when the response was text. A
     *  response sets exactly one of this and [rptResponseData] -- there is no honest String for arbitrary
     *  bytes, so a binary body is never also offered as one. */
    var rptResponseBytes: ByteArray? = null

    /**
     * Who a call made in this process acts as (issue #1524), set by [InProcessCaller]; null for every request from the
     * wire. A field, never read from a header or a cookie, so only code in this process can set it.
     */
    var inProcessPrincipal: InProcessPrincipal? = null

    /** The context created to process this request; captured for tests. */
    var createdCxt: KdrCxt? = null

    /**
     * This request as a person's activity, which a shutdown judges (issue #1921): set by the server for a request from
     * the wire, and told it is none once its endpoint is found to be polled. Null for a call made in this process.
     */
    var activity: FrontendActivity.Ticket? = null

    /** Jetty-mode constructor. */
    constructor(instanceConfig: KdrInstanceConfig, request: Request, response: Response, callback: Callback) {
        this.instanceConfig = instanceConfig
        this.jettyRequest = request
        this.jettyResponse = response
        this.jettyCallback = callback
        this.testHeaders = emptyMap()
        this.cookies = null

        this.target = Request.getPathInContext(request)
        val (root, sub) = parsePath(target)
        this.contextRoot = root
        this.subTarget = sub
        this.method = request.method
        this.uri = request.httpURI.path
        this.queryStr = request.httpURI.query
        val ct = request.headers.get("Content-Type")
        this.contentType = if (ct.isNullOrEmpty()) "application/none" else ct
        this.forwardedFor = getRequestHeader("X-Forwarded-For").takeUnless { it.isNullOrEmpty() }
        this.peerAddress = Request.getRemoteAddr(request)
        computeLogRequestUri()
    }

    /**
     * The no-HTTP constructor: for tests ([TestHttpClient]), and for calls made in this process for a user
     * ([InProcessCaller], issue #1524). The response is captured in the `rpt*` fields rather than written.
     */
    constructor(
        instanceConfig: KdrInstanceConfig,
        method: String,
        target: String,
        headers: Map<String, List<String>>,
        cookies: MutableMap<String, String>,
    ) {
        this.instanceConfig = instanceConfig
        this.jettyRequest = null
        this.jettyResponse = null
        this.jettyCallback = null

        this.target = target
        val (root, sub) = parsePath(target)
        this.contextRoot = root
        this.subTarget = sub
        this.method = method
        this.uri = target
        this.queryStr = ""
        this.testHeaders = headers.entries.associate { it.key.lowercase() to it.value }
        this.cookies = cookies
        val ct = getRequestHeader("content-type")
        this.contentType = ct ?: "application/json"
        this.forwardedFor = getRequestHeader("X-Forwarded-For").takeUnless { it.isNullOrEmpty() }
        computeLogRequestUri()
    }

    private fun computeLogRequestUri() {
        logRequestUri = "$method:$uri" + (queryStr?.let { if (it.isNotEmpty()) "?$it" else "" } ?: "")
    }

    /** Creates the request context, finds the dispatcher, and runs the request; errors become JSON responses. */
    fun handleRequest() {
        var cxt: KdrCxt? = null
        try {
            // The query string is parsed *before* the context, so the request's client identity (issue #105)
            // is on the KdrCxt from the moment it exists -- one atomic setup, not a value patched in later. The
            // query is inexpensive and already in the URL; the request *body* stays gated behind the context-root
            // check (a probe submits no *body* for parsing).
            parseQueryParams()
            val config = instanceConfig
            cxt = InstanceRegistry.createCxt("request", config)
            cxt.forwardedFor = forwardedFor
            cxt.peerAddress = peerAddress
            cxt.appId = appId()
            cxt.traceId = traceId()
            // Whether an authenticating edge vouched for this request and for whom, and whether the session
            // is choosing to act on it (issues #348, #360). Resolved here beside the other channel facts, and
            // through EnvAuthRules rather than off the header and cookies, so there is one place that decides
            // whether the claim is believed at all -- and one place that knows the two directions are fenced
            // differently.
            val envAuth = EnvAuthRules.resolve(config, getRequestHeader(ENVA.header), getRequestCookies(), forwardedFor)
            cxt.envAuthEmail = envAuth.email
            cxt.envAuthSuppressed = envAuth.suppressed
            cxt.envAuthDebug = envAuth.debug
            createdCxt = cxt
            // Read optionally, not through the throwing get(): "this node does not serve endpoints" is a
            // protocol answer about the node (501), not an internal fault, and the accessor's generic throw
            // would report it as a 500 indistinguishable from a crash.
            val service = (cxt.instanceConfig.get(RequestService.serviceName) as? RequestService)
                ?: throw KdrException("This node cannot handle endpoint requests.", code = EXC.notSupported)
            service.handleRequest(cxt, this)
        } catch (t: Throwable) {
            handleException(cxt, t)
        }
    }

    /** Parses the query string into [queryParams]; see [handleRequest] for why this runs before the context. */
    private fun parseQueryParams() {
        val qs = queryStr
        if (qs != null && qs.length > 2048) {
            throw KdrException.mkInput("Query string length ${qs.length} exceeds the maximum of 2048.")
        }
        queryParams = HttpUtil.parseQuery(qs).toMutableMap()
    }

    /** Decodes the request *body* (for JSON, into [postData]); the query is already parsed ([parseQueryParams]). */
    fun decodeRequestData() {
        userAgent = getRequestHeader("User-Agent")

        if (contentType.startsWith("application/json") && postData == null) {
            val body = readBoundedBody("JSON")
            if (body.isNotBlank()) {
                postData = body.jsonMap()
            }
        }

        // A file upload arrives as multipart/form-data rather than JSON: the parts become input fields, and a
        // file part's value is a ContentData. Endpoint input stays a flat set of top-level fields either way,
        // so an upload endpoint's fields validate exactly like any other's.
        if (contentType.startsWith(multipartFormData) && postData == null) {
            postData = readMultipartParts()
        }

        // Extract the off-contract `_debug` tag: at most EP.debugMaxLength chars, comma-separated variable
        // names. An explicit query/body value overrides the X-Kdr-Debug header, which is the persistent baseline
        // the app-bar box sends on every request (issue #517, slice 3).
        val debugFromRequest = (queryParams[EP.debug] ?: postData?.get(EP.debug)) as? String
        if (debugFromRequest != null) {
            // An explicit, per-request value: a bad one is the caller's own doing, so it fails loudly.
            if (debugFromRequest.length > EP.debugMaxLength) {
                throw KdrException.mkInput("_debug value exceeds the maximum of ${EP.debugMaxLength} characters.")
            }
            for (name in debugFromRequest.splitComma()) {
                if (!name.isVariableName()) {
                    throw KdrException.mkInput("_debug entry '$name' is not a valid variable name.")
                }
            }
            debug = debugFromRequest
        } else {
            // The header baseline rides on *every* request, so a stale malformed value must not brick the
            // session -- it is dropped rather than thrown, the way a bad appId/traceId is (issue #105). And its
            // presence makes the response depend on a header, so a shared cache must key on it: emit `Vary`
            // whenever the header is present (a query param needs none -- it is already part of the cache key).
            getRequestHeader(EP.debugHeader)?.let { raw ->
                addResponseHeader("Vary", EP.debugHeader)
                // isNotBlank guards the vacuous case: a blank value splits to an empty list, which `all {}`
                // would pass, leaving whitespace to become the log prefix.
                if (raw.isNotBlank() && raw.length <= EP.debugMaxLength && raw.splitComma().all(String::isVariableName)) {
                    debug = raw
                }
            }
        }

        // The off-contract `_view` (issue #972): which view of a page the caller asks for. The same param/header
        // duality as `_debug`, and the same rule for a bad value -- a per-request one fails, a header one is dropped.
        // Whether the view is *honored* is not decided here: that depends on who the caller is (see `DesignView`).
        val viewFromRequest = (queryParams[EP.view] ?: postData?.get(EP.view)) as? String
        if (viewFromRequest != null) {
            if (viewFromRequest !in knownViews) {
                throw KdrException.mkInput("_view value '$viewFromRequest' is not one of ${knownViews.joinToString()}.")
            }
            view = viewFromRequest
        } else {
            getRequestHeader(EP.viewHeader)?.let { raw ->
                addResponseHeader("Vary", EP.viewHeader)
                if (raw in knownViews) view = raw
            }
        }
    }

    /**
     * The client's app id / trace id for this request (issue #105): the header, or its off-contract `_` **query
     * param** alternate. Only the query is consulted, not the body -- these are request identity, known from
     * the URL before the context is even created, and a body would arrive too late for that. **`null` unless it
     * is a short, safe token** -- they go straight into log lines and content lookups, so an over-long or
     * control-laden value is dropped rather than trusted, and a bad id degrades correlation instead of failing
     * the request.
     */
    fun appId(): String? = clientId(RID.appIdHeader, RID.appIdParam)
    fun traceId(): String? = clientId(RID.traceIdHeader, RID.traceIdParam)

    private fun clientId(header: String, param: String): String? {
        val raw = getRequestHeader(header) ?: queryParams[param] as? String ?: return null
        return raw.takeIf { it.length in 1..64 && it.isPlainName("._:-") }
    }

    /**
     * Decodes a form-encoded body into [postData], for an endpoint that reads one
     * ([formBody][com.dynamicruntime.common.endpoint.KdrEndpoint.formBody], issue #1403); [decodeRequestData] reads JSON
     * and multipart bodies alone. Called by the dispatcher once it knows the endpoint.
     */
    fun decodeFormBody() {
        if (!contentType.startsWith(formUrlEncoded) || postData != null) return
        postData = HttpUtil.parseQuery(readBoundedBody("form")).toMutableMap()
    }

    /**
     * The request's body as text, refused (413) when it is larger than [bodyLimit] bytes (issue #1446) -- on its
     * `Content-Length` when it declares one, before reading anything, and otherwise by reading no more than one byte
     * past the limit, so an oversized body never sits in memory just to be refused. [what] names the body in the
     * refusal.
     */
    private fun readBoundedBody(what: String): String {
        val limit = bodyLimit
        getRequestHeader("Content-Length")?.trim()?.toLongOrNull()?.let { declared ->
            if (declared > limit) throw bodyTooLarge(what, declared)
        }
        val req = jettyRequest
        val bytes = if (req != null) {
            Content.Source.asInputStream(req).use { it.readNBytes(limit + 1) }
        } else {
            (testPostData ?: "").encodeToByteArray()
        }
        if (bytes.size > limit) throw bodyTooLarge(what, if (req == null) bytes.size.toLong() else null)
        return bytes.decodeToString()
    }

    /** The refusal of a body larger than [bodyLimit]: its size when known, the limit, and whether a larger one is taken here. */
    private fun bodyTooLarge(what: String, size: Long?): KdrException {
        val sized = size?.let { " of $it bytes" }.orEmpty()
        val why = if (bodyLimitIsLarge) {
            "the most this endpoint accepts"
        } else {
            "the most an endpoint accepts unless it is one that takes large bodies, and this one is not"
        }
        return KdrException("The $what body$sized is larger than $bodyLimit bytes, $why.", code = EXC.payloadTooLarge)
    }

    /**
     * The request's body as raw bytes (issue #1836), for an endpoint that takes one
     * ([com.dynamicruntime.common.endpoint.KdrEndpoint.rawBodyMaxBytes]): a part of a large upload, sent as
     * [octetStream] and nothing else. That type is what keeps a page elsewhere from sending one: a browser posts a form
     * cross-site without asking first, but never under this type. Refused (413) past [max] bytes -- on its
     * `Content-Length` before anything is read, and otherwise one byte past [max].
     */
    fun readRawBody(max: Int): ByteArray {
        if (!contentType.substringBefore(';').trim().equals(octetStream, ignoreCase = true)) {
            throw KdrException.mkInput("This endpoint takes its body as raw bytes, sent as '$octetStream', not as '$contentType'.")
        }
        getRequestHeader("Content-Length")?.trim()?.toLongOrNull()?.let { declared ->
            if (declared > max) throw rawBodyTooLarge(declared, max)
        }
        val req = jettyRequest
        val bytes = if (req != null) {
            Content.Source.asInputStream(req).use { it.readNBytes(max + 1) }
        } else {
            testRawBody ?: ByteArray(0)
        }
        if (bytes.size > max) throw rawBodyTooLarge(if (req == null) bytes.size.toLong() else null, max)
        return bytes
    }

    private fun rawBodyTooLarge(size: Long?, max: Int): KdrException =
        KdrException("The body${size?.let { " of $it bytes" }.orEmpty()} is larger than the $max bytes this endpoint takes.", code = EXC.payloadTooLarge)

    /**
     * Reads a `multipart/form-data` body into input fields: a part with a filename becomes a [ContentData]
     * (the upload), any other part its text value. Jetty does the parsing -- it is transport infrastructure,
     * which the code guide admits libraries for, and a multipart parser is precisely the sort of fiddly,
     * security-sensitive wire format not worth reimplementing.
     *
     * Bounded by [maxUploadSize] / [maxUploadParts]: without a cap an upload endpoint is a way to exhaust the
     * server's memory from outside. Parts are read fully into memory, which suits the sizes this is for; a
     * streaming path would be a different interface, and should be added when something needs it rather than
     * guessed at now.
     *
     * In test mode there is no wire to parse, so [testParts] stands in -- already in the shape this produces.
     */
    private fun readMultipartParts(): MutableMap<String, Any?> {
        val req = jettyRequest ?: return LinkedHashMap(testParts ?: emptyMap())
        val config = MultiPartConfig.Builder()
            .maxParts(maxUploadParts)
            .maxSize(maxUploadSize)
            .maxPartSize(maxUploadSize)
            // Keep every part in memory. Jetty spills a part bigger than this to a file, and would then need a
            // `location` to spill to -- without one it fails the upload outright ("No files directory
            // configured"). Its default is 1 KB, so *almost every real upload* would take that path.
            //
            // Spilling would buy nothing here: the part is read straight into a ByteArray below either way, so
            // a temp file would only add a "write", a read, and a lifecycle to get wrong. The memory this costs
            // is already bounded -- maxSize caps the whole body.
            .maxMemoryPartSize(maxUploadSize)
            .build()
        val out = LinkedHashMap<String, Any?>()
        try {
            MultiPartFormData.getParts(req, req, contentType, config).use { parts ->
                for (part in parts) {
                    val name = part.name ?: continue
                    val fileName = part.fileName
                    out[name] = if (fileName == null) {
                        // No filename: an ordinary form field traveling alongside the file.
                        Content.Source.asString(part.contentSource)
                    } else {
                        val bytes = BufferUtil.toArray(Content.Source.asByteBuffer(part.contentSource))
                        // The part's own Content-Type, falling back to the catch-all rather than guessing from
                        // the extension -- a client's claim about its own bytes is all we have either way.
                        val partType = part.headers.get("Content-Type") ?: defaultUploadMimeType
                        ContentData(bytes, partType, saveAsFilename = fileName, inLine = false)
                    }
                }
            }
        } catch (e: Throwable) {
            throw KdrException.mkInput("Could not read the multipart upload: ${e.message}")
        }
        return out
    }

    /**
     * The request as the log writes it (issue #1168): method and path, then its query parameters and its body's fields
     * through [RequestArgsLog] -- secrets redacted, addresses masked, long values cut, the whole bounded. Never the raw
     * query. Distinct from [logRequestUri], the caller's own request echoed back to them.
     */
    fun logRequestSummary(): String {
        val sb = StringBuilder("$method:$uri")
        if (queryParams.isNotEmpty()) sb.append(" query=").append(RequestArgsLog.format(queryParams, declaredSensitive))
        postData?.takeIf { it.isNotEmpty() }?.let { sb.append(" body=").append(RequestArgsLog.format(it, declaredSensitive)) }
        return sb.toString()
    }

    /**
     * Logs the request's line: at debug, or at info when it was timed (issue #2002), since asking for timing is deliberate
     * and a node logging at info would otherwise drop the line and its spans with it.
     */
    fun logSuccess(cxt: KdrCxt, code: Int) {
        val line = { "$code ${logRequestSummary()}${actsAsSuffix(cxt)} (${cxt.durationMs()} ms)${timingSuffix()}" }
        if (timer != null) LogRequest.info(cxt, line) else LogRequest.debug(cxt, line)
    }

    /**
     * Who the request acted as and for, when its endpoint acts as a service principal (issue #2033): the line's acting
     * user is the principal, so the real caller is named beside it.
     */
    private fun actsAsSuffix(cxt: KdrCxt?): String = cxt?.actsAsCall?.let { " ${it.logText()}" }.orEmpty()

    /** The request's timed spans for its log line (issue #1990), or nothing when it was not timed. */
    private fun timingSuffix(): String = timer?.let { " timing: ${it.summary()}" }.orEmpty()

    /** What goes under `_meta` beside the response (issues #1173, #1990): the captured log lines and the timing asked for. */
    fun responseMeta(): Map<String, Any?> = buildMap {
        logCapture?.takeIf { it.inResponse }?.let { putAll(it.meta()) }
        timer?.takeIf { timingInResponse }?.let { put(TIMING.timing, it.toWire()) }
    }

    private fun handleException(cxt: KdrCxt?, t: Throwable) {
        val kdrE = t as? KdrException
        val code = kdrE?.code ?: EXC.internalError
        // The log always gets the real exception (its message is the raw text, or a KdrMsg's key path) plus the
        // stack; only the *wire* message is fragment-rendered.
        LogRequest.error(cxt, "Error for request ${logRequestSummary()}${actsAsSuffix(cxt)}.${timingSuffix()}", t)
        val rendered = clientMessage(cxt, t, kdrE)
        val extraData = errorExtraData(cxt, kdrE)
        try {
            if (!sentResponse) {
                // The lines that led to the error, when the caller asked for them (issue #1173). This is where
                // capture earns most, and the error itself has been logged into it just above. And the timing, likewise.
                val meta = responseMeta()
                sendJsonResponse(
                    errorEnvelope(code, rendered.text, rendered.fromFragment, logRequestUri, extraData, meta), code,
                )
            } else if (!callbackDone) {
                jettyCallback?.succeeded()
            }
        } catch (inner: Throwable) {
            if (!callbackDone) jettyCallback?.failed(inner)
        }
    }

    /**
     * The message sent to the client. When the exception carries a [KdrMsg] (issue #108) it is rendered from
     * the fragment template with its params; otherwise the exception's own message stands. A failure to
     * resolve or render is contained -- the key path is sent and a warning logged -- so error handling never
     * throws its own error.
     */
    private fun clientMessage(cxt: KdrCxt?, t: Throwable, kdrE: KdrException?): RenderedText {
        // Resolve through the fragment service in the request's context (null cxt/service -> the contained
        // key-path fallback in renderMsg). A future service resolves per-context; the seam lives there.
        val resolve = { f: String, n: String, k: String ->
            // Read the fragment service optionally -- not through the now-throwing get() -- because this runs
            // inside error rendering, which must not raise a second exception. A null cxt or absent service
            // falls back to the contained key-path in renderMsg.
            cxt?.let { c ->
                (c.instanceConfig.get(MarkdownFragmentService.serviceName) as? MarkdownFragmentService)
                    ?.resolveFragment(c, f, n, k)
            }
        }
        val warn = { s: String -> LogRequest.warn(cxt, s) }

        // A sensitive error, where the deployment obfuscates, shows the generic message instead of its own
        // (issue #108). "Log the original, send the obfuscated": render what the user would otherwise see and
        // log it, so the real detail (e.g., the email) stays recoverable, then send the generic.
        if (kdrE?.sensitive == true && cxt != null && obfuscateSensitiveErrors(cxt.instanceConfig)) {
            val original = kdrE.msg?.let { renderMsg(it, kdrE.msgParams, resolve, warn).text } ?: kdrE.fullMessage()
            LogRequest.info(cxt) { "Sensitive error obfuscated for the client; original message: $original" }
            return renderMsg(obfuscatedErrorMsg, emptyMap(), resolve, warn)
        }

        val msg = kdrE?.msg
            ?: return RenderedText(kdrE?.fullMessage() ?: (t.message ?: "Internal error."), fromFragment = false)
        return renderMsg(msg, kdrE.msgParams, resolve, warn)
    }

    /**
     * The exception's [KdrException.extraData], plus -- only under the `_debug=explainError` tag -- a dump of
     * how a [KdrMsg] message was built (issue #108), so a developer can see the fragment reference and params
     * behind a rendered sentence. Off by default, so the wire stays clean.
     */
    private fun errorExtraData(cxt: KdrCxt?, kdrE: KdrException?): Map<String, Any?>? {
        val base = kdrE?.extraData
        val msg = kdrE?.msg
        // Fenced like explainAccess (issue #517): this exposes a fragment's fileId/namespace/key/params, and
        // `_debug` is an off-contract key anyone can send, so it must not answer on an ordinary production
        // request -- only a test instance or a session in ENV DEBUG.
        if (msg == null || cxt?.hasDebugDiagnostic(explainError) != true) {
            return base
        }
        val merged = LinkedHashMap<String, Any?>(base ?: emptyMap())
        merged[explainError.name] = linkedMapOf(
            "fileId" to msg.fileId, "namespace" to msg.namespace, "key" to msg.key, "params" to kdrE.msgParams,
        )
        return merged
    }

    // --- response writing (Jetty or rpt* capture) ---------------------------

    /**
     * Rejects a change to a response that has already gone out. Once the body is written the exchange is
     * committed: a status, a header, a `Set-Cookie` set afterward reaches nobody. Jetty drops it silently, and
     * the in-process test client never notices at all -- it captures headers into a map, order-independently,
     * so a test can pass on a response a browser would never receive. That is not hypothetical: it is exactly
     * how the auth session cookie was lost (issue #81), found only by driving a real browser.
     *
     * So this is deliberately loud. [what] names the attempted change, since by the time it is caught the
     * stack says only "somebody touched the response too late".
     *
     * Reading [hasResponseBeenSent] first, and doing nothing when it is true, remains the correct way to hand
     * off to whoever already responded -- this guards the *change*, not the question.
     */
    private fun requireNotSent(what: String) {
        if (sentResponse) {
            // The default code (an internal error) is the honest one: this is a bug in the request's ordering,
            // not a condition a caller can do anything about.
            throw KdrException(
                "Cannot $what for $method:$uri: the response has already been sent, so anything set now " +
                    "would be dropped.",
            )
        }
    }

    fun sendJsonResponse(data: Map<String, Any?>, code: Int) =
        sendStringResponse(data.toJsonStr(), code, "application/json")

    /**
     * Sends an abbreviated 404 for a request that falls outside every known context root -- almost always a
     * hostile probe. Deliberately terse (a bare status and a short body, no protocol envelope) and reached
     * before any request decoding, so probing costs the server as little as possible.
     */
    fun sendShortNotFound() = sendStringResponse("Not Found", EXC.notFound, "text/plain")

    /**
     * Sends a friendly HTML 404 for a request under a known content context root that no [ContentServer]
     * claimed -- a legitimate browser at a wrong content address, not a probe (so a readable page, not the
     * terse [sendShortNotFound]).
     */
    fun sendFriendlyNotFound() = sendStringResponse(
        "<!doctype html><meta charset=\"utf-8\"><title>Not Found</title>" +
            "<body style=\"font:15px system-ui,sans-serif;margin:40px;color:#1c2126\">" +
            "<h1>404 &mdash; Not Found</h1><p>No content is served at this address.</p></body>",
        EXC.notFound,
        "text/html; charset=utf-8",
    )

    /**
     * Sends [content] -- the content itself and everything about how to handle it. The one-response path for a
     * body; the [sendStringResponse]/[sendBytesResponse] overloads below are shorthands onto it for callers
     * who have nothing to say beyond a MIME type.
     *
     * Text and bytes are written differently, and that is not a detail: [ContentData.text] goes out as UTF-8,
     * while [ContentData.bytes] goes straight to a [ByteBuffer] -- as [sendRedirect] already does for its
     * empty body -- because routing arbitrary bytes through a String silently corrupts them (every byte that
     * is not valid UTF-8 decodes to U+FFFD and re-encodes as three different bytes). Which of the two applies
     * is [ContentData.isBinary]'s answer, settled by whoever built the content and knew.
     *
     * In test mode the body is captured in [rptResponseBytes] or [rptResponseData] -- whichever matches the
     * content; the other stays null.
     */
    fun sendContentResponse(content: ContentData, code: Int) {
        requireNotSent("send a second response")
        // Content that names its bytes by their hash carries it as its strong ETag (issue #1836), and a caller already
        // holding them, who says so, is answered with no body.
        val etag = content.hash?.takeIf { code == EXC.ok }?.let { ByteRanges.etagOf(it) }
        if (etag != null) {
            setResponseHeader(ByteRanges.etagHeader, etag)
            if (ByteRanges.resolve(null, null, getRequestHeader(ByteRanges.ifNoneMatchHeader), etag, 0) == RangeAnswer.NotModified) {
                sendNoBody(notModified)
                return
            }
        }
        setStatusCode(code)
        setResponseContentType(content.mimeType)
        setReferrerPolicy()
        // Null means the header adds nothing (plain inline content), so it is left off entirely.
        content.contentDispositionHeader()?.let { setResponseHeader(ContentData.contentDispositionKey, it) }
        sentResponse = true
        if (content.isBinary) {
            val bytes = content.bytes ?: ByteArray(0)
            rptResponseBytes = bytes
            jettyResponse?.write(true, ByteBuffer.wrap(bytes), jettyCallback)
        } else {
            val body = content.text ?: ""
            rptResponseData = body
            val resp = jettyResponse
            if (resp != null) {
                Content.Sink.write(resp, true, body, jettyCallback)
            }
        }
    }

    /** Sends a text response body, written as UTF-8. For bytes that are not text, use [sendBytesResponse]. */
    fun sendStringResponse(body: String, code: Int, mimeType: String) =
        sendContentResponse(ContentData(body, mimeType), code)

    /**
     * Sends a **binary** response body -- an image, a font, an archive: any content whose bytes are not text.
     * The counterpart of [sendStringResponse], and not a convenience over it -- see [sendContentResponse] for
     * why the two cannot share a path.
     */
    fun sendBytesResponse(body: ByteArray, code: Int, mimeType: String) =
        sendContentResponse(ContentData(body, mimeType), code)

    /** Sends [code] with no body, the headers already set staying. */
    private fun sendNoBody(code: Int) {
        setStatusCode(code)
        setReferrerPolicy()
        sentResponse = true
        rptResponseBytes = ByteArray(0)
        jettyResponse?.write(true, BufferUtil.EMPTY_BUFFER, jettyCallback)
    }

    /**
     * Sends [content] a range at a time (issue #1836): the whole of it with a 200, the one range the request asks for
     * with a 206 ([ByteRanges]), a 304 when the caller's copy is current, or a 416 for a range past its end. Every
     * answer says the content takes ranges (`Accept-Ranges`), carries its strong `ETag` when it has a hash, is cached
     * privately and revalidated (`private, no-cache`: the content is a caller's, whose access is checked on every
     * request), is never sniffed as another type, and -- unless it is media a browser plays or draws -- is sandboxed,
     * so a document of the app's own origin can run nothing.
     *
     * The bytes are read from [StreamedContent.open] and written [streamBufferSize] at a time, each write waited on
     * before the next is read, so a slow reader holds back the reading rather than filling memory. The stream is
     * opened before anything is sent, so a failure to open is an ordinary error response. Once the status is out, a
     * failure can only end the connection: a reader that went away -- a player seeking elsewhere -- is logged quietly,
     * and a failure to read the content as the error it is.
     *
     * In test mode the range is captured in [rptResponseBytes].
     */
    fun sendStreamedResponse(cxt: KdrCxt, content: StreamedContent) {
        requireNotSent("send a second response")
        val etag = content.hash?.let { ByteRanges.etagOf(it) }
        val answer = ByteRanges.resolve(
            getRequestHeader(ByteRanges.rangeHeader), getRequestHeader(ByteRanges.ifRangeHeader),
            getRequestHeader(ByteRanges.ifNoneMatchHeader), etag, content.size,
        )
        val (offset, length) = when (answer) {
            is RangeAnswer.Partial -> answer.start to answer.length
            RangeAnswer.Full -> 0L to content.size
            else -> 0L to 0L
        }
        // A call made in this process has no wire to stream to, so what it is sent is held whole: refused past a bound
        // rather than read into memory, since an in-process caller -- the configuration assistant -- may ask for any file.
        if (jettyResponse == null && length > maxCapturedStreamBytes) {
            throw KdrException(
                "$length bytes of $method:$uri cannot be sent to a call made in this process, which holds what it is " +
                    "sent; at most $maxCapturedStreamBytes can be. Ask for a range.",
                code = EXC.notSupported,
            )
        }
        // Opened first: until a byte is sent, a failure is an ordinary error.
        val stream = if (length > 0) content.open(offset, length) else null
        stream.use {
            setResponseHeader(ByteRanges.acceptRangesHeader, ByteRanges.bytesUnit)
            etag?.let { setResponseHeader(ByteRanges.etagHeader, it) }
            setResponseHeader(cacheControlHeader, privateRevalidate)
            setResponseHeader(noSniffHeader, noSniff)
            if (!content.isMedia()) setResponseHeader(contentSecurityPolicyHeader, sandboxPolicy)
            when (answer) {
                RangeAnswer.NotModified -> return sendNoBody(notModified)
                RangeAnswer.Unsatisfiable -> {
                    setResponseHeader(ByteRanges.contentRangeHeader, ByteRanges.unsatisfiedRange(content.size))
                    setResponseHeader(contentLengthHeader, "0")
                    return sendNoBody(rangeNotSatisfiable)
                }
                is RangeAnswer.Partial -> {
                    setStatusCode(partialContent)
                    setResponseHeader(ByteRanges.contentRangeHeader, ByteRanges.contentRange(answer, content.size))
                }
                RangeAnswer.Full -> setStatusCode(EXC.ok)
            }
            setResponseContentType(content.mimeType)
            setResponseHeader(contentLengthHeader, length.toString())
            content.contentDispositionHeader()?.let { setResponseHeader(ContentData.contentDispositionKey, it) }
            setReferrerPolicy()
            sentResponse = true
            writeStream(cxt, stream, length)
        }
    }

    /** Writes [length] bytes of [stream] as the body, ending the exchange; see [sendStreamedResponse]. */
    private fun writeStream(cxt: KdrCxt, stream: java.io.InputStream?, length: Long) {
        val resp = jettyResponse
        if (resp == null) {
            rptResponseBytes = stream?.readNBytes(length.toInt()) ?: ByteArray(0)
            return
        }
        val buffer = ByteArray(streamBufferSize)
        // One blocker for the response, taken again for each write: a write is waited on before the next is read.
        val blocker = Blocker.Shared()
        var sent = 0L
        try {
            while (stream != null && sent < length) {
                val n = try {
                    stream.read(buffer, 0, minOf(buffer.size.toLong(), length - sent).toInt())
                } catch (e: java.io.IOException) {
                    throw KdrException.mkFileIo("Could not read the content being sent for $method:$uri: ${e.message}", e, EXC.internalError)
                }
                if (n < 0) {
                    throw KdrException.mkFileIo("The content being sent for $method:$uri ended after $sent of $length bytes.", null, EXC.internalError)
                }
                try {
                    blocker.callback().use { cb ->
                        resp.write(false, ByteBuffer.wrap(buffer, 0, n), cb)
                        cb.block()
                    }
                } catch (e: java.io.IOException) {
                    // The reader went away, as a player does when it seeks elsewhere: nothing is wrong here.
                    LogRequest.debug(cxt) { "The reader of $method:$uri stopped after $sent of $length bytes (${e.message})." }
                    callbackDone = true
                    jettyCallback?.failed(e)
                    return
                }
                sent += n
            }
        } catch (e: Throwable) {
            callbackDone = true
            jettyCallback?.failed(e)
            throw e
        }
        resp.write(true, BufferUtil.EMPTY_BUFFER, jettyCallback)
    }

    /**
     * Sets [referrerPolicy] on the response (issue #1370), on every response this node sends -- a page, an asset, an
     * API answer, a redirect -- so a page's query string never leaves the site in a `Referer` header. The webapp's
     * refinements move into the query with path routing (#1125), and some of them identify a person: the forms
     * listing's user, a search's text.
     */
    private fun setReferrerPolicy() = setResponseHeader(referrerPolicyHeader, referrerPolicy)

    fun setStatusCode(code: Int) {
        requireNotSent("set the status to $code")
        jettyResponse?.status = code
        rptStatusCode = code
    }

    fun setResponseContentType(mimeType: String) {
        requireNotSent("set the content type to $mimeType")
        jettyResponse?.headers?.put("Content-Type", mimeType)
        rptResponseMimeType = mimeType
    }

    fun setResponseHeader(header: String, value: String) {
        requireNotSent("set the '$header' header")
        jettyResponse?.headers?.put(header, value)
        rptResponseHeaders[header.lowercase()] = mutableListOf(value)
    }

    override fun addResponseHeader(header: String, value: String) {
        requireNotSent("add a '$header' header")
        jettyResponse?.headers?.add(header, value)
        rptResponseHeaders.getOrPut(header.lowercase()) { mutableListOf() }.add(value)
    }

    override fun addResponseCookie(name: String, value: String, expire: Instant?, sameSite: String) {
        val parts = mutableListOf("$name=$value")
        if (expire != null) {
            parts.add("Expires=${expire.formatCookieDate()}")
        }
        parts.add("Path=/")
        // `Secure` from the node's own configuration, not read off `X-Forwarded-For` -- a request header rather
        // than a fact about how the node is served (issue #431); and `SameSite` stated rather than left to
        // browser defaults. The config is always present now (handed in at construction, issue #524).
        if (CookieRules.isSecure(instanceConfig)) {
            parts.add("Secure")
        }
        parts.add("HttpOnly")
        parts.add("SameSite=$sameSite")
        addResponseHeader("Set-Cookie", parts.joinToString("; "))
    }

    override fun sendRedirect(url: String) {
        requireNotSent("redirect to $url")
        setStatusCode(303)
        setReferrerPolicy()
        addResponseHeader("Location", url)
        sentResponse = true
        jettyResponse?.write(true, ByteBuffer.allocate(0), jettyCallback)
    }

    /** Redirects to the address asked for with a slash after its path, and its query kept, which a folder's page is served at. */
    fun sendRedirectToFolder() {
        sendRedirect("$target/" + queryStr.orEmpty().let { if (it.isEmpty()) "" else "?$it" })
    }

    // --- request reads (Jetty or test maps) ---------------------------------

    override fun getHeaderNames(): List<String> {
        val req = jettyRequest
        return if (req != null) req.headers.fieldNamesCollection.toList() else testHeaders.keys.toList()
    }

    override fun getRequestHeader(header: String): String? {
        val req = jettyRequest
        return if (req != null) req.headers.get(header) else getRequestHeaders(header).firstOrNull()
    }

    override fun getRequestHeaders(header: String): List<String> {
        val req = jettyRequest
        return if (req != null) req.headers.getValuesList(header) else testHeaders[header.lowercase()] ?: emptyList()
    }

    override fun getRequestCookies(): Map<String, String> {
        var c = cookies
        if (c == null) {
            c = LinkedHashMap()
            val req = jettyRequest
            if (req != null) {
                for (cookie in Request.getCookies(req)) {
                    val v = cookie.value
                    if (!v.isNullOrEmpty()) {
                        c[cookie.name] = v
                    }
                }
            }
            cookies = c
        }
        return c
    }

    override fun hasResponseBeenSent(): Boolean = sentResponse

    @Suppress("ConstPropertyName")
    companion object {
        /**
         * The `_debug` tag that dumps how a fragment-backed error message was built (issue #108) -- the
         * [KdrMsg] file/namespace/key and its params -- into the response's `extraData`, so a developer can see
         * the source behind a rendered sentence. Off by default.
         */
        const val referrerPolicyHeader = "Referrer-Policy"

        /** What [setReferrerPolicy] sends: a cross-site request is told the origin, never the path or query. */
        const val referrerPolicy = "strict-origin-when-cross-origin"

        // A streamed response's statuses and headers (issue #1836).
        const val partialContent = 206
        const val notModified = 304
        const val rangeNotSatisfiable = 416
        const val contentLengthHeader = "Content-Length"
        const val cacheControlHeader = "Cache-Control"
        const val noSniffHeader = "X-Content-Type-Options"
        const val noSniff = "nosniff"
        const val contentSecurityPolicyHeader = "Content-Security-Policy"
        const val sandboxPolicy = "sandbox"

        /** Cached by the caller alone, and asked about again before each use: whose access is checked every time. */
        const val privateRevalidate = "private, no-cache"

        /** How many bytes a streamed response reads and writes at a time. */
        const val streamBufferSize = 64 * 1024

        /**
         * The most bytes of a streamed response a call made in this process is sent (issue #1836), which it holds
         * whole: a test's, or the configuration assistant's ([InProcessCaller]). A larger range is refused, never read.
         */
        const val maxCapturedStreamBytes = 32 * 1024 * 1024

        /** The content type of a raw body ([readRawBody]): bytes, and nothing a browser's form can send. */
        const val octetStream = "application/octet-stream"

        /** The `_debug` word that times the request (issue #1990): `_meta.timing`, and its log line. */
        val timing = DebugTagDef(
            "timing",
            "Returns how long the request's parts took -- its phases, the SQL it ran, its waits -- under _meta.timing, and " +
                "adds them to its log line.",
        )

        val explainError = DebugTagDef(
            "explainError",
            "An error built from copy also returns which fragment and params it was built from, under extraData.",
        )

        /** The `_view` values the backend knows (issue #972); any other is refused, or dropped from the header. */
        val knownViews: Set<String> = setOf(DSV.design)

        /** The env var that defaults [ACFG.obfuscateSensitiveErrors] when the config option is unset (issue #108). */
        val obfuscateErrorsEnvVar = EnvVarDef(
            "KDR_OBFUSCATE_ERRORS", group = ENVGRP.application, defaultDoc = "on when `KDR_ENV=prod`, off otherwise",
            description = "Replaces the message of an error flagged `sensitive` -- one that would reveal, say, " +
                "whether an account exists -- with a generic sentence before it reaches the client. The real " +
                "message is still logged. The `obfuscateSensitiveErrors` config option wins over this.",
        )

        /** The generic message shown for a `sensitive` error when a deployment obfuscates; copy in errors.md. */
        val obfuscatedErrorMsg = KdrMsg("errors", "general", "obfuscated")

        /**
         * Whether [config] obfuscates sensitive error messages (issue #108): the [ACFG.obfuscateSensitiveErrors]
         * config option wins (so tests set it directly), then the [obfuscateErrorsEnvVar] env var, then whether
         * the environment is [ENV.prod] -- so a prod deployment obfuscates by default and others do not.
         */
        fun obfuscateSensitiveErrors(config: KdrInstanceConfig): Boolean =
            (config.get(ACFG.obfuscateSensitiveErrors) as? Boolean)
                ?: config.getEnvBool(obfuscateErrorsEnvVar)
                ?: (config.env == ENV.prod)

        /**
         * Renders a [KdrMsg] to client text (issue #108): [resolve] the fragment template, sanitize the string
         * [params] (so a value cannot inject a Markdown link if the frontend renders the message), and
         * substitute. On success [RenderedText.fromFragment] is true -- designed, safe copy. A missing template
         * or a failed substitution is **contained**: it falls back to the key `path` with `fromFragment = false`
         * and a [warn], never throwing from inside error handling. Pure (resolver and logger passed in), so
         * both paths are unit-testable; [clientMessage] supplies the real fragment resolver.
         */
        fun renderMsg(
            msg: KdrMsg,
            params: Map<String, Any?>,
            resolve: (String, String, String) -> String?,
            warn: (String) -> Unit,
        ): RenderedText = try {
            val template = resolve(msg.fileId, msg.namespace, msg.key)
            if (template == null) {
                warn("No error fragment for ${msg.path}; sending the key path.")
                RenderedText(msg.path, fromFragment = false)
            } else {
                val safe = params.mapValues { (_, v) -> if (v is String) v.sanitizeForDisplay() else v }
                RenderedText(template.evalTemplate(safe), fromFragment = true)
            }
        } catch (inner: Throwable) {
            warn("Could not render error fragment ${msg.path}: ${inner.message}")
            RenderedText(msg.path, fromFragment = false)
        }

        /** The content type a file upload arrives under; matched as a prefix (the boundary follows). */
        const val multipartFormData = "multipart/form-data"

        /** The content type of an HTML form's body, and of an OAuth 2.0 token request; matched as a prefix. */
        const val formUrlEncoded = "application/x-www-form-urlencoded"

        /** What an upload part claims to be when it says nothing: the catch-all binary type. */
        const val defaultUploadMimeType = "application/octet-stream"

        /**
         * Largest upload accepted, in bytes (32 MB), applied to the whole body and to any one part. Parts are
         * read into memory, so without this an upload endpoint is a way to exhaust the server from outside.
         */
        const val maxUploadSize = 32L * 1024 * 1024

        /** Most parts accepted in one upload; bounds the per-part overhead the same way. */
        const val maxUploadParts = 20

        /**
         * Builds the error-response envelope (issue #103). Four fields, four distinct jobs:
         *  - [EP.status]: the HTTP-style [status] code, for transport and retry.
         *  - [EP.errorCode]: the *logical* code a frontend branches on, lifted out of the exception's
         *    [extraData] (where areas write it under [KdrException.errorCodeKey]) to the top level. Absent when
         *    there is none -- most errors have no logical code.
         *  - [EP.errorMessage] / [EP.requestUri]: the human sentence, and the request it belongs to.
         *  - [EP.errorFromFragment]: whether [message] is designed fragment copy ([fromFragment]) rather than a
         *    raw message -- the frontend shows the two differently (issue #108). Always present.
         *  - [EP.extraData]: whatever remains of the exception's bag (e.g., a parser's offset/line/lineCol),
         *    **nested** under its own key so an area's entry can never shadow a protocol field. Absent when
         *    empty.
         *  - [EP.meta]: off-contract diagnostics, as on a success -- today a request's captured log lines
         *    (issue #1173). Absent unless [meta] is given.
         *
         * The exception's own [extraData] is not mutated -- the promotion works on a copy, since the exception
         * may still be logged or inspected after this.
         */
        fun errorEnvelope(
            status: Int,
            message: String,
            fromFragment: Boolean,
            requestUri: String,
            extraData: Map<String, Any?>?,
            meta: Map<String, Any?>? = null,
        ): Map<String, Any?> {
            val remaining = extraData?.toMutableMap() ?: mutableMapOf()
            val logicalCode = remaining.remove(KdrException.errorCodeKey)
            return linkedMapOf<String, Any?>(EP.status to status).apply {
                if (logicalCode != null) put(EP.errorCode, logicalCode)
                put(EP.errorMessage, message)
                put(EP.errorFromFragment, fromFragment)
                put(EP.requestUri, requestUri)
                if (remaining.isNotEmpty()) put(EP.extraData, remaining)
                if (!meta.isNullOrEmpty()) put(EP.meta, meta)
            }
        }

        /** A rendered error message plus whether it came from a fragment (issue #108); see [renderMsg]. */
        class RenderedText(val text: String, val fromFragment: Boolean)

        /** Splits a target path into its context root (first segment) and sub-target (remainder). */
        fun parsePath(target: String): Pair<String, String> {
            if (target.length <= 1) {
                return "" to ""
            }
            val idx = target.indexOf('/', 1)
            return if (idx < 0) target.substring(1) to "" else target.substring(1, idx) to target.substring(idx + 1)
        }
    }
}
