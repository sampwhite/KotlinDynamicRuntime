package com.dynamicruntime.webapp

import kotlin.coroutines.cancellation.CancellationException

/**
 * A structured error from an API call (issue #111): the fields the backend's error envelope carries, so the
 * frontend can decide how to *present* an error rather than seeing only a bare message string. [Http] throws
 * this on a non-2xx response.
 *
 * [fromFragment] (the envelope's `errorFromFragment`) is the pivot: `true` means the message is designed,
 * user-facing copy rendered from a Markdown fragment -- safe to show, and Markdown-render, as an *expected*
 * error. `false` means a raw/internal message, to be suppressed or clearly marked as raw (see [userFacingError]).
 *
 * [extraData] is the envelope's area-specific bag, for a caller that keys off [errorCode] and needs more than the
 * message -- a publish refused over its impact carries the report there (issue #935).
 */
class ApiError(
    override val message: String,
    val fromFragment: Boolean,
    val status: Int?,
    val errorCode: String?,
    val traceId: String?,
    val extraData: Map<String, Any?> = emptyMap(),
) : Throwable(message)

/**
 * What to show the user for an error (issues #111, #519): the [text] and how to present it ([kind]).
 *
 *  - [Kind.designed] -- frontend-authored or fragment-sourced copy: Markdown-rendered, ordinary error styling.
 *  - [Kind.message]  -- a real backend message that is safe to show (a 4xx, or any error where the deployment
 *    does not obfuscate): plain text (it is *not* designed copy, so it is never Markdown-interpreted) under the
 *    same ordinary styling, so the user reads what failed without it looking like a crash.
 *  - [Kind.fault]    -- a raw internal message on a non-obfuscating (dev) deployment: plain text, set apart in a
 *    boxed/monospaced style so it reads as an unexpected, developer-facing detail rather than designed copy.
 */
class DisplayError(val text: String, val kind: Kind) {
    @Suppress("EnumEntryName")
    enum class Kind { designed, message, fault }

    companion object {
        /** An expected, frontend-authored message (a validation hint, a "could not load" note): shown normally. */
        fun expected(text: String): DisplayError = DisplayError(text, Kind.designed)
    }
}

/**
 * Turns a caught throwable into what to show the user (issues #111, #519). A **fragment**-sourced message is
 * designed copy -> shown as an expected error (the caller Markdown-renders it). Anything else is **raw**, and by
 * default its message *is shown* so the user can see what failed: the backend is the authority on what is safe,
 * and it has already replaced a `sensitive` error's message with a generic one before it reached us (see
 * `RequestHandler`).
 *
 * The one thing still withheld is an **internal (5xx) message under an obfuscating deployment** ([obfuscate]):
 * those are not yet redacted server-side (recorded in `docs/development/deferred-work.md`, "5xx wire redaction"), so a
 * raw 500 could carry a stack detail. A 4xx -- bad input, not found, not authorized -- is the caller's own fault and
 * safe to show, obfuscating or not. A throwable that is not an [ApiError] has no status: an [ApiFailure] (no usable
 * answer) reads as a server that could not be reached, and anything else is a fault in the page itself, withheld
 * under obfuscation like an internal message.
 *
 * Either way the raw detail is logged to the browser console with the trace id, so a developer can diagnose it
 * even when the user is shown only the generic stand-in. A [CancellationException] is rethrown, never shown.
 */
fun userFacingError(e: Throwable, obfuscate: Boolean = appConfig().obfuscateSensitiveErrors): DisplayError {
    // A coroutine's cancellation is not a failure to show: the page that launched the call has been left, and
    // the catch that brought it here (every display site's `catch (e: Throwable)`) must let it finish unwinding
    // rather than write an error into state that no longer belongs to anyone (issue #967).
    if (e is CancellationException) throw e
    val api = e as? ApiError
    if (api?.fromFragment == true) {
        return DisplayError.expected(api.message)
    }
    logToConsole(e, api)
    val ref = api?.traceId?.let { " (ref: $it)" } ?: ""
    // No usable answer at all -- a dropped connection, a body that is not JSON -- is an [ApiFailure], which every
    // call's one `fetch` makes (`fetchCompleted`); its raw message ("Failed to fetch") says nothing to show, so say
    // so plainly. The raw cause is on the console.
    if (e is ApiFailure) {
        return DisplayError("The server could not be reached. Please try again.", DisplayError.Kind.message)
    }
    // Anything else was thrown here, in the page, after the server answered: a fault in reading what it sent, which
    // "could not be reached" would misreport -- the server answered, and trying again gets the same answer. Its
    // message is the page's own, safe to show where the deployment does not obfuscate, set apart as a fault.
    if (api == null) {
        return if (obfuscate) {
            DisplayError("Something went wrong on this page. Please try again.", DisplayError.Kind.message)
        } else {
            DisplayError("This page could not use what the server sent: ${e.message ?: e.toString()}", DisplayError.Kind.fault)
        }
    }
    // A 4xx is the caller's own fault -- bad input, not found, not authorized -- and safe to show, obfuscating or
    // not: the backend has already replaced any `sensitive` message with a generic one (issue #519).
    val isInternal = (api.status ?: 500) >= 500
    if (!isInternal) {
        return DisplayError(api.message + ref, DisplayError.Kind.message)
    }
    // An internal (5xx) message is not yet redacted server-side (see `docs/development/deferred-work.md`). Where the
    // deployment obfuscates, withhold it behind a generic apology; otherwise (dev) show the raw detail, set apart as a
    // fault.
    return if (obfuscate) {
        DisplayError("Something went wrong. Please try again.$ref", DisplayError.Kind.message)
    } else {
        DisplayError(api.message + ref, DisplayError.Kind.fault)
    }
}

/** Logs the raw detail of an internal error to the console, so it is diagnosable even when the UI shows generic. */
private fun logToConsole(e: Throwable, api: ApiError?) {
    console.error(
        "API error: " + (api?.message ?: e.message ?: "(no message)") +
            (api?.status?.let { " [status=$it]" } ?: "") +
            (api?.errorCode?.let { " [code=$it]" } ?: "") +
            (api?.traceId?.let { " [trace=$it]" } ?: ""),
    )
}

/** The prefix every frontend error report carries, so it is greppable in a console log and assertable in a test. */
const val errorLogPrefix = "[kdr]"
