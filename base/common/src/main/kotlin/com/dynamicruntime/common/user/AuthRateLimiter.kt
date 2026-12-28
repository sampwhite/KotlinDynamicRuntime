package com.dynamicruntime.common.user

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rate-limit windows and thresholds for auth (issue #69). Values are deliberately generous -- the aim is to
 * blunt brute-force and email flooding, not to inconvenience a fumbling but legitimate user.
 */
@Suppress("ConstPropertyName")
object RL {
    /** Failed password-login attempts allowed per login id, as typed, within [pwWindowMs] (issue #1299). */
    const val pwPerUserMax = 5

    /** Failed password-login attempts allowed per source IP within [pwWindowMs] (across all usernames). */
    const val pwPerIpMax = 20

    /** The password-login failure window, in milliseconds (15 minutes). */
    const val pwWindowMs = 15L * 60 * 1000

    /** Failed verification-code attempts allowed per targeted contact within [verifyWindowMs]. */
    const val verifyMax = 6

    /** The verification-code failure window, in milliseconds (15 minutes). */
    const val verifyWindowMs = 15L * 60 * 1000

    /**
     * Verification emails allowed within [sendPerContactWindowMs], counted twice (issue #2157): per address or login id as
     * typed, past which the caller is refused, and per mailbox, past which nothing is mailed and the caller is not told.
     * An administrator's invitations and reminders to one address have the same limit, in a count of their own (issue #1504).
     */
    const val sendPerContactMax = 5

    /** The per-contact send window, in milliseconds (1 hour). */
    const val sendPerContactWindowMs = 60L * 60 * 1000

    /** Verification emails allowed per source IP within [sendPerIpWindowMs] (across all contacts). */
    const val sendPerIpMax = 20

    /** The per-IP send window, in milliseconds (15 minutes). */
    const val sendPerIpWindowMs = 15L * 60 * 1000

    /** The per-IP guest sign-in window, in milliseconds (15 minutes); its limit is [GuestAccounts.signInPerAddressMax]. */
    const val guestPerIpWindowMs = 15L * 60 * 1000

    /** The per-IP new-guest window, in milliseconds (1 hour); its limit is [GuestAccounts.newPerAddressMax]. */
    const val guestNewPerIpWindowMs = 60L * 60 * 1000

    /** The window the node's daily ceiling on new guests is counted in, in milliseconds (24 hours). */
    const val guestDayWindowMs = 24L * 60 * 60 * 1000
}

/**
 * A minimal in-memory, fixed-window rate limiter (issue #69): the first line of defense against password and
 * verification-code brute force and against verification-email flooding. It is independent of the future
 * single-use verify-code table -- the limiter throttles attempts *before* a code is validated, whereas that
 * table's consume/replay check runs only *after* a code validates.
 *
 * Per-node and non-durable by design: a restart forgets its counters, which is acceptable for a throttle and
 * avoids any storage coupling. Not distributed; a cluster-aware limiter can replace it behind this same shape.
 *
 * **Expired counters are dropped** (issue #2173). Many keys are chosen by callers who are not signed in -- a login id as
 * typed, a source address -- so a counter left once its window has passed would hold memory until a restart. Once the
 * map has more than [sweepFrom] counters, the call that grows it past its next mark removes every counter whose window
 * has passed, and the next mark is set at twice what remains: the cost of a sweep is spread over the calls that grew the
 * map, and none is made while it stays small. A counter whose window is still open is never dropped, so nobody is given
 * a fresh allowance early.
 */
class AuthRateLimiter(private val sweepFrom: Int = defaultSweepFrom) {
    /** A key's count, in a window that opened at [startMs] and passes once it is more than [windowMs] old. */
    private class Window(val startMs: Long, val windowMs: Long, var count: Int) {
        fun passed(nowMs: Long): Boolean = nowMs - startMs > windowMs
    }

    private val windows = ConcurrentHashMap<String, Window>()

    /** The size past which the next call sweeps. */
    @Volatile
    private var sweepAt = sweepFrom

    /** Held by the one call sweeping, so two calls never sweep at once. */
    private val sweeping = AtomicBoolean(false)

    /** How many counters are held, expired or not. */
    val size: Int get() = windows.size

    /**
     * Records one attempt against [key] and reports whether it is still within [limit] over [windowMs]. The
     * window is fixed: the first attempt opens it, and it resets once [windowMs] has elapsed since then.
     * Returns false once the count within the current window exceeds [limit].
     */
    fun allow(key: String, limit: Int, windowMs: Long, nowMs: Long): Boolean {
        val w = windows.compute(key) { _, cur ->
            if (cur == null || cur.passed(nowMs)) Window(nowMs, windowMs, 1)
            else cur.also { it.count++ }
        }!!
        if (windows.size > sweepAt) sweep(nowMs)
        return w.count <= limit
    }

    /** Clears the counter for [key] (e.g., after a success) so earlier failures do not linger against it. */
    fun reset(key: String) {
        windows.remove(key)
    }

    /**
     * Drops every counter whose window has passed at [nowMs], then sets the next mark at twice what remains. Each is
     * dropped only if it has passed when it is looked at, under the map's lock for its key, so a counter a concurrent
     * call has just opened again is kept.
     */
    private fun sweep(nowMs: Long) {
        if (!sweeping.compareAndSet(false, true)) return
        try {
            for (key in windows.keys) {
                windows.computeIfPresent(key) { _, w -> if (w.passed(nowMs)) null else w }
            }
            sweepAt = maxOf(sweepFrom, 2 * windows.size)
        } finally {
            sweeping.set(false)
        }
    }

    companion object {
        /** The counters held before a sweep is considered: below it, holding them costs less than looking at them. */
        const val defaultSweepFrom = 1000
    }
}
