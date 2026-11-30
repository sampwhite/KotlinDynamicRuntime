package com.dynamicruntime.common.startup

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * What people set going on this node that a stop would cut off (issue #1921): the requests in progress, and what they
 * start that cannot be restarted -- a mail sent in the background. Counted as each starts and ends, with when the last
 * one began, so [NodeShutdown] can judge whether a stop found the node quiet. A call to a polled endpoint (a health
 * check, a tab's idle poll) is not a person's activity, and its ticket is told so once its endpoint is known.
 *
 * Work that outlives its request and can be restarted -- a batch job, which another node adopts -- or that a stop
 * may always cut off -- an assistant's turn, which can outlast any drain -- is not counted here.
 *
 * One per JVM, as a JVM has one shutdown.
 */
@Suppress("ConstPropertyName")
object FrontendActivity {
    /** One piece of activity, from [begin] until it is closed. [what] names it in a shutdown's report: its request line. */
    class Ticket internal constructor(val what: String, internal val startedNanos: Long) : AutoCloseable {
        @Volatile
        var counted: Boolean = true
            private set

        /** Not a person's activity after all: a call to a polled endpoint, known once its endpoint is found. */
        fun notActivity() {
            counted = false
        }

        /**
         * Ended in failure once the node had begun to stop: cut off by the stop, which reports it, though it is no longer
         * in progress -- a request waiting more than a second on its body or its reader is cut off as its connection's
         * idle timeout is shortened.
         */
        fun failedWhileStopping() {
            if (counted) failedWhileStopping.add(what)
        }

        override fun close() = end(this)
    }

    private val active: MutableSet<Ticket> = ConcurrentHashMap.newKeySet()

    private val failedWhileStopping = CopyOnWriteArrayList<String>()

    /** When the latest counted ticket to have ended began, in `System.nanoTime` terms; `none` until one has. */
    private val lastEndedStart = AtomicLong(none)

    private val lock = ReentrantLock()
    private val ended = lock.newCondition()

    private const val none = Long.MIN_VALUE

    /** Starts counting [what]; close the ticket when it ends, whatever way it ends. */
    fun begin(what: String): Ticket = Ticket(what, System.nanoTime()).also { active.add(it) }

    private fun end(ticket: Ticket) {
        if (!active.remove(ticket)) return
        if (ticket.counted) lastEndedStart.accumulateAndGet(ticket.startedNanos) { a, b -> if (a == none || b - a > 0) b else a }
        lock.withLock { ended.signalAll() }
    }

    /** What is in progress now that counts, oldest first. */
    fun inProgress(): List<Ticket> = active.filter { it.counted }.sortedBy { it.startedNanos }

    /** What the stop cut off: what failed once it began ([Ticket.failedWhileStopping]), then what is still in progress. */
    fun cutOff(): List<String> = failedWhileStopping.toList() + inProgress().map { it.what }

    /** Milliseconds since the latest counted activity began, in progress or ended; null when there has been none. */
    fun sinceLastStartMs(): Long? {
        val latest = (inProgress().map { it.startedNanos } + lastEndedStart.get()).filter { it != none }.maxOrNull() ?: return null
        return (System.nanoTime() - latest) / 1_000_000
    }

    /** Waits up to [timeoutMs] until nothing counted is in progress. Answers whether nothing is. */
    fun awaitNone(timeoutMs: Long): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        lock.withLock {
            while (inProgress().isNotEmpty()) {
                val leftMs = (deadline - System.nanoTime()) / 1_000_000
                if (leftMs <= 0) return false
                // A ticket's ending wakes this; the bound also catches one marked not counted meanwhile.
                ended.await(minOf(leftMs, 100), TimeUnit.MILLISECONDS)
            }
        }
        return true
    }
}
