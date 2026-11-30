package com.dynamicruntime.common.http.server

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.http.request.LogRequest
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.http.request.RequestService
import com.dynamicruntime.common.node.NodeUtil
import com.dynamicruntime.common.startup.FrontendActivity
import com.dynamicruntime.common.startup.NodeShutdown
import org.eclipse.jetty.http.HttpHeader
import org.eclipse.jetty.http.HttpHeaderValue
import org.eclipse.jetty.http.HttpStatus
import org.eclipse.jetty.server.Handler
import org.eclipse.jetty.server.Request
import org.eclipse.jetty.server.Response
import org.eclipse.jetty.server.Server
import org.eclipse.jetty.server.ServerConnector
import org.eclipse.jetty.util.Callback
import org.eclipse.jetty.util.thread.QueuedThreadPool
import java.util.concurrent.Executors

/**
 * The HTTP server. Ported from dn's `DnServer`, freshened to Jetty 12: we handle requests with a core
 * [Handler] (`handle(Request, Response, Callback)`) rather than through the servlet container, which is
 * the faithful successor to dn's servlet-bypassing handler and keeps us off the servlet API entirely.
 *
 * Each request builds a Jetty-mode [RequestHandler] that processes it and completes the [Callback].
 * SSL/HTTPS, virtual-host proxying, and connector tuning are deferred (TODO).
 */
@Suppress("VariableInitializerIsRedundant2")
object HttpServer {
    /** Starts the server on the node's port and blocks until it stops. */
    fun launch(cxt: KdrCxt) {
        val nodeId = NodeUtil.extractNodeId(cxt)
        val instanceConfig = cxt.instanceConfig
        val server = Server(requestThreads())
        val bindAddress = NodeUtil.bindAddressOf(instanceConfig)
        server.addConnector(connector(server, nodeId.port, bindAddress))
        // Read optionally for the same reason the dispatcher reads the service optionally: a node that serves no
        // endpoints is a protocol answer, not a reason to refuse to start a server.
        val service = cxt.instanceConfig.get(RequestService.serviceName) as? RequestService
        // Its shutdown passes stop the server (issue #1921): taking no more requests, then cutting off the rest.
        service?.httpServer = server
        // The dispatcher, and always last: it answers every request that reaches it, including the terse 404
        // for an unrecognized context root, so nothing can usefully sit behind it.
        val dispatcher = object : Handler.Abstract() {
            override fun handle(request: Request, response: Response, callback: Callback): Boolean {
                if (service?.accepting == false) {
                    // Stopping (issue #1921): a request on a connection still open is refused, and the connection closed.
                    response.headers.put(HttpHeader.CONNECTION, HttpHeaderValue.CLOSE.asString())
                    Response.writeError(request, response, callback, HttpStatus.SERVICE_UNAVAILABLE_503, "The server is stopping.")
                    return true
                }
                val handler = RequestHandler(instanceConfig, request, response, callback)
                // Counted until it is answered, so a shutdown can say what it cut off (issue #1921).
                FrontendActivity.begin("${request.method}:${request.httpURI.path}").use {
                    handler.activity = it
                    handler.handleRequest()
                    // A failure once the stop began is the stop's doing, as likely as not: it reports it as cut off.
                    if (service?.accepting == false && response.status >= HttpStatus.INTERNAL_SERVER_ERROR_500) it.failedWhileStopping()
                }
                return true
            }
        }
        // Front handlers (issue #419) are offered the request first and may decline by returning false, which
        // is how an edge takes traffic addressed to a backend without the dispatcher ever seeing it.
        val front = service?.frontHandlers.orEmpty()
        server.handler = if (front.isEmpty()) {
            dispatcher
        } else {
            LogRequest.info(cxt) { "Offering requests to ${front.size} front handler(s) before dispatch." }
            Handler.Sequence(front + dispatcher)
        }

        try {
            server.start()
            val listening = bindAddress?.let { "listening on $it" } ?: "listening on every interface"
            LogRequest.info(cxt, "Started server ${nodeId.name} at ${nodeId.label} on ${nodeId.hostname}, $listening.")
            server.join()
        } catch (e: Exception) {
            NodeShutdown.noteCause("the HTTP server could not start")
            runCatching { server.stop() }
            throw KdrException("Could not start the HTTP server.", e)
        }
    }

    /**
     * The threads a server runs its requests on: Jetty's pool for accepting and selecting, and a **virtual thread** for
     * each request's handler, which the code is written for -- synchronous, blocking where it waits (issue #1836). A
     * pool of platform threads would be used up by requests that wait on their reader, as a video streamed to a slow
     * player does for as long as it plays, and every other request would queue behind them.
     */
    fun requestThreads(): QueuedThreadPool = QueuedThreadPool().apply {
        name = "kdr-http"
        virtualThreadsExecutor = Executors.newVirtualThreadPerTaskExecutor()
    }

    /**
     * The connector [launch] listens through: on [port], and on [bindAddress] alone when it is given (issue #1245) --
     * every interface otherwise, as Jetty's own default.
     */
    fun connector(server: Server, port: Int, bindAddress: String?): ServerConnector =
        ServerConnector(server).apply {
            this.port = port
            bindAddress?.let { host = it }
        }
}
