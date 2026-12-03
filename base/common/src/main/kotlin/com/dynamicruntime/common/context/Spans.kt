package com.dynamicruntime.common.context

/**
 * The span names something reads back by name (issue #2002): a test that holds a span to its place, and the test timing
 * report, which takes [pause] and [passwordHash] out of a test's time to show what its own work took. A span nothing
 * reads by name stays a literal at the one place that opens it.
 */
@Suppress("ConstPropertyName")
object SPAN {
    /** A wait made on purpose -- a floor, a backoff, a reread's pause -- with what it is for as its detail. */
    const val pause = "pause"

    /** Hashing or checking a password: slow by design, so that guessing is too. */
    const val passwordHash = "password.hash"

    /** Reloading a client's stored configuration, with the client as its detail; a step of it is `reload.<step>`. */
    const val reload = "reload"

    /** A call another server answers, with its method and host as its detail, or the API an SDK called. */
    const val http = "http"

    /** Booting an instance, with its name as its detail. */
    const val boot = "boot"

    /** A request a test sends through the in-process test client, with its method and path as its detail. */
    const val request = "request"
}

/**
 * Sleeps for [ms] as the span [SPAN.pause] [reason] (issue #2002), so a timing tells a wait made on purpose from slow
 * work. Nothing when [ms] is not positive.
 */
fun KdrCxtBase.pause(ms: Long, reason: String) {
    if (ms <= 0) return
    timed(SPAN.pause, reason) { Thread.sleep(ms) }
}
