package com.dynamicruntime.common.http.client

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.SPAN
import com.dynamicruntime.common.context.timed
import java.net.URI

/**
 * One of the instance's outbound [client]s as handed to one caller ([OutboundHttpService]), with that caller's context
 * (issue #2002): each call is the span [SPAN.http] with its method and host, so a timed request shows the time another
 * server took as that server's. Its calls are the client's own, and answer as they do.
 */
class OutboundClient(val client: KdrHttpClient, private val cxt: KdrCxt) {
    /** A GET, returning the response; see [KdrHttpClient.get]. */
    fun get(url: String, headers: Map<String, String> = emptyMap()): KdrHttpResponse =
        timedCall("GET", url) { client.get(url, headers) }

    /** A POST carrying [body] as [contentType]; see [KdrHttpClient.post]. */
    fun post(url: String, contentType: String, body: String, headers: Map<String, String> = emptyMap()): KdrHttpResponse =
        timedCall("POST", url) { client.post(url, contentType, body, headers) }

    /** Any [method], with optional [headers] and an optional [body] sent as [contentType]; see [KdrHttpClient.send]. */
    fun send(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        contentType: String? = null,
        body: String? = null,
    ): KdrHttpResponse = timedCall(method, url) { client.send(method, url, headers, contentType, body) }

    /** The host is worked out only when the call is timed. */
    private inline fun timedCall(method: String, url: String, call: () -> KdrHttpResponse): KdrHttpResponse {
        if (cxt.timer == null) return call()
        val host = runCatching { URI(url).host }.getOrNull() ?: url
        return cxt.timed(SPAN.http, "$method $host") { call() }
    }
}
