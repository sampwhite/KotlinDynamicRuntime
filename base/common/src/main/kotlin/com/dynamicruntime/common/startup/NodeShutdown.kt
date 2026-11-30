package com.dynamicruntime.common.startup

import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.logging.LogSetup
import com.dynamicruntime.common.logging.LogStartup
import sun.misc.Signal
import sun.misc.SignalHandler

/** How a shutdown found what people had set going on the node (issue #1921). None of them changes the exit code. */
@Suppress("EnumEntryName")
enum class ShutdownOutcome {
    /** Nothing in progress, and no request for [NodeShutdown.quietMs] -- or, after a wait, nothing in progress. */
    quiet,

    /** Nothing in progress, but requests were still arriving: whatever stops sending the node requests did not. */
    notQuiet,

    /** Work was cut off. */
    interrupted,
}

/** What a shutdown judged, and the line that reports it, its last. */
class ShutdownJudgment(
    val outcome: ShutdownOutcome,
    /** What was cut off, by its request line: what failed once the stop began, then what was still in progress. */
    val cutOff: List<String>,
    /** How long before the judgment the latest activity began; null when there was none. */
    val sinceLastStartMs: Long?,
    /** The wait the shutdown was allowed ([NodeShutdown.waitSeconds]), in milliseconds; 0 for none. */
    val waitMs: Long,
) {
    fun logLine(): String = "Shutdown outcome: " + when (outcome) {
        ShutdownOutcome.quiet -> if (waitMs > 0) {
            "quiet -- nothing was in progress at the end of the wait of up to ${seconds(waitMs)}."
        } else {
            "quiet -- nothing was in progress, and " +
                (sinceLastStartMs?.let { "the last request came in ${seconds(it)} before the stop." } ?: "no request came in.")
        }
        ShutdownOutcome.notQuiet ->
            "not quiet -- nothing was in progress, but a request came in ${seconds(sinceLastStartMs ?: 0)} before the stop, " +
                "so requests were still arriving."
        ShutdownOutcome.interrupted -> "interrupted -- ${cutOff.size} cut off: ${cutOff.joinToString(", ")}."
    }

    private fun seconds(ms: Long): String = "%.1f s".format(ms / 1000.0)

    companion object {
        /**
         * Judges [inProgress], what counted as activity when the stop stopped waiting, given that the latest began
         * [sinceLastStartMs] before, and [waitMs] the wait allowed. With a wait, requests arriving just before the stop
         * are expected -- nothing drained them -- so nothing in progress at its end is quiet.
         */
        fun of(inProgress: List<String>, sinceLastStartMs: Long?, waitMs: Long, quietMs: Long = NodeShutdown.quietMs) =
            ShutdownJudgment(
                when {
                    inProgress.isNotEmpty() -> ShutdownOutcome.interrupted
                    waitMs > 0 || sinceLastStartMs == null || sinceLastStartMs >= quietMs -> ShutdownOutcome.quiet
                    else -> ShutdownOutcome.notQuiet
                },
                inProgress, sinceLastStartMs, waitMs,
            )
    }
}

/**
 * The node's one ordered shutdown (issue #1921), the JVM shutdown hook. The JVM runs its hooks all at once, so
 * nothing else stops anything on its own: H2's closing on exit is turned off (`DB_CLOSE_ON_EXIT=FALSE`), the log's
 * flush is the last step here, and every service stops in the order below.
 *
 * 1. Says that a controlled shutdown was requested, naming the signal -- or, for a process ending another way, what
 *    it is ([noteCause]).
 * 2. [ServiceInitializer.onStopServing], every service in the reverse of its initialization: no request is accepted,
 *    and no background work started.
 * 3. Judges [FrontendActivity] ([ShutdownJudgment]), after waiting up to [waitSeconds] for it to finish.
 * 4. [ServiceInitializer.onShutdown], in the same order: background work interrupted, the requests left cut off, the
 *    outbound clients closed, and the database last.
 * 5. Logs the outcome, and flushes the log.
 *
 * Draining is the router's work: whatever sends the node requests stops before the node is stopped. The judgment
 * checks that it did. No outcome changes the exit code, which after a signal is the JVM's own (143 for SIGTERM, 130
 * for SIGINT): forcing 0 would cut off the hooks still running, and hide a stop that was asked for behind one that
 * was not.
 *
 * Installed once, when the first service is bound or an asynchronous log is set up, whichever is first.
 */
@Suppress("ConstPropertyName")
object NodeShutdown {
    val waitSeconds = EnvVarDef(
        "KDR_SHUTDOWN_WAIT_SECONDS", group = ENVGRP.application, defaultDoc = "0",
        description = "How long a node being stopped waits for the requests in progress, and the mail they send in " +
            "the background, to finish (issue #1921), having stopped accepting new ones. For a node with nothing in " +
            "front of it to stop sending it requests first -- the lightweight node, behind Caddy -- where people may be " +
            "part way through a request at every deploy. Keep it well under what stops the process outright (systemd's " +
            "`TimeoutStopSec`, 90 seconds by default).",
    )

    /** How long without a request a node must have been for a stop without a wait to find it quiet. */
    const val quietMs = 5_000L

    @Volatile
    private var installed = false

    /** The signal that asked for the stop -- `SIGTERM`, `SIGINT` -- set by its handler before the JVM starts exiting. */
    @Volatile
    private var requestedBy: String? = null

    @Volatile
    private var cause: String? = null

    /** Installs the hook and the signal listeners, once. */
    fun install() {
        synchronized(this) {
            if (installed) return
            installed = true
        }
        Runtime.getRuntime().addShutdownHook(Thread(::run, "KdrShutdownThread"))
        // Ctrl-C in a terminal is a stop asked for, as a service manager's SIGTERM is.
        listenFor("TERM")
        listenFor("INT")
    }

    /**
     * Notes the signal [name] before the JVM's own handler starts the exit, so the shutdown can say it was requested.
     * The JVM's handler still runs, so the exit code is the JVM's. A signal the JVM ignores (a process started in the
     * background) or does not handle (`-Xrs`) is left as it was.
     */
    private fun listenFor(name: String) {
        runCatching {
            val signal = Signal(name)
            var previous: SignalHandler? = null
            previous = Signal.handle(signal) {
                requestedBy = "SIG$name"
                previous?.handle(it)
            }
            if (previous === SignalHandler.SIG_IGN || previous === SignalHandler.SIG_DFL) Signal.handle(signal, previous)
        }
    }

    /**
     * What is ending the process when nobody asked for it to stop, as the shutdown's first line says: "the HTTP server
     * could not start".
     */
    fun noteCause(what: String) {
        cause = what
    }

    private fun run() {
        val order = InstanceRegistry.shutdownOrder().map { (config, services) ->
            InstanceRegistry.createCxt("shutdown", config) to services
        }
        // A process that booted no instance -- a script that only logs -- has nothing to stop or report.
        if (order.isEmpty() && FrontendActivity.inProgress().isEmpty()) {
            LogSetup.flush()
            return
        }
        val cxt = order.firstOrNull()?.first
        val requested = requestedBy
        val opening = requested?.let { "Controlled shutdown requested ($it)." } ?: "Shutting down: ${cause ?: "the process is exiting"}."
        LogStartup.info(cxt, opening)
        pass(order, "stopping serving") { service, c -> service.onStopServing(c) }
        val waitMs = order.maxOfOrNull { (c, _) -> waitMsOf(c) } ?: 0
        if (waitMs > 0) FrontendActivity.awaitNone(waitMs)
        val cut = FrontendActivity.cutOff()
        val judgment = ShutdownJudgment.of(cut, FrontendActivity.sinceLastStartMs(), waitMs)
        pass(order, "shutting down") { service, c -> service.onShutdown(c) }
        if (judgment.outcome == ShutdownOutcome.quiet) {
            LogStartup.info(cxt, judgment.logLine())
        } else {
            LogStartup.warn(cxt, judgment.logLine())
        }
        LogSetup.flush()
    }

    /** The wait [cxt]'s instance allows, in milliseconds; an unreadable value is no wait. */
    private fun waitMsOf(cxt: KdrCxt): Long = (cxt.getEnvVar(waitSeconds)?.trim()?.toLongOrNull() ?: 0).coerceAtLeast(0) * 1000

    /** Runs [step] for every service in [order], logging a failure and going on: one service must not keep the rest open. */
    fun pass(order: List<Pair<KdrCxt, List<ServiceInitializer>>>, what: String, step: (ServiceInitializer, KdrCxt) -> Unit) {
        for ((cxt, services) in order) {
            for (service in services) {
                try {
                    step(service, cxt)
                } catch (e: Throwable) {
                    LogStartup.error(cxt, "${service.serviceName} failed while $what.", e)
                }
            }
        }
    }
}
