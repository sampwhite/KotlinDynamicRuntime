package com.dynamicruntime.common.context

import kotlin.time.TimeSource

/** The names a timer's wire form uses (issue #1990). Each name matches its value. */
@Suppress("ConstPropertyName")
object TIMING {
    /** Under `_meta`: the request's timer, as [KdrTimer.toWire] writes it. */
    const val timing = "timing"

    /** The milliseconds from the timer's start to the moment it was written. */
    const val totalMs = "totalMs"

    /** A span's name, or a list of spans: the children of whatever holds it. */
    const val name = "name"
    const val spans = "spans"

    /** How many times a span ran, its milliseconds in all, and those not spent in its children. */
    const val count = "count"
    const val ms = "ms"
    const val selfMs = "selfMs"
}

/**
 * Times what a request does (issue #1990): named spans, nested as the code that opens them is, and aggregated, so a name
 * opened twice under one parent is one span that ran twice. Opened with [timed]; asked for with `_debug=timing`, or by a
 * test or a harness that sets one on the context.
 *
 * **One thread.** The spans form a stack, so a span opened on another thread would close someone else's. The backend's
 * context hands its timer only to the thread that started it, so work a request hands to another thread goes untimed
 * rather than misfiled.
 */
class KdrTimer(
    /** Nanoseconds the request ran before this timer started, counted in [elapsedMs]: a timer starts once it is allowed. */
    private val priorNanos: Long = 0,
) {
    /** One name under one parent, however many times it ran there. */
    class Span(val name: String) {
        var count: Int = 0
        var nanos: Long = 0
        val children: LinkedHashMap<String, Span> = LinkedHashMap()

        /** The time not spent in a child: this span's own work, or a child nobody timed. */
        val selfNanos: Long get() = nanos - children.values.sumOf { it.nanos }

        fun child(name: String): Span = children.getOrPut(name) { Span(name) }

        /** Adds [other]'s runs and time to this one's, and so on down: what a harness sums many requests with. */
        fun merge(other: Span) {
            count += other.count
            nanos += other.nanos
            for ((name, span) in other.children) child(name).merge(span)
        }

        fun toWire(): Map<String, Any?> = linkedMapOf<String, Any?>(TIMING.name to name, TIMING.count to count, TIMING.ms to ms(nanos))
            .also { wire ->
                if (children.isNotEmpty()) {
                    wire[TIMING.selfMs] = ms(selfNanos)
                    wire[TIMING.spans] = children.values.map { it.toWire() }
                }
            }
    }

    private val started = TimeSource.Monotonic.markNow()

    /** Everything timed, as the children of a span standing for the whole timer. */
    val root: Span = Span("")

    private val open = ArrayList<Span>()
    private val openedAt = ArrayList<TimeSource.Monotonic.ValueTimeMark>()

    /** Opens [name] under the span open now. Closed by [close], which [timed] always calls. */
    fun open(name: String) {
        val parent = open.lastOrNull() ?: root
        open.add(parent.child(name))
        openedAt.add(TimeSource.Monotonic.markNow())
    }

    /** Closes the span opened last, adding the time since it opened. */
    fun close() {
        val span = open.removeLastOrNull() ?: return
        val at = openedAt.removeLast()
        span.count++
        span.nanos += at.elapsedNow().inWholeNanoseconds
    }

    /**
     * Adds a span that ran for [nanos] under the span open now, for a duration measured some other way: the time before
     * the timer started, say.
     */
    fun record(name: String, nanos: Long) {
        val span = (open.lastOrNull() ?: root).child(name)
        span.count++
        span.nanos += nanos
    }

    /**
     * Adds [other]'s spans under the span open now, as though they had run there (issue #2002): a request timed on a
     * timer of its own, folded into the timer of the test that sent it.
     */
    fun absorb(other: KdrTimer) {
        val parent = open.lastOrNull() ?: root
        for ((name, span) in other.root.children) parent.child(name).merge(span)
    }

    /** The milliseconds since the timer started, and any before it ([priorNanos]). */
    fun elapsedMs(): Double = ms(priorNanos + started.elapsedNow().inWholeNanoseconds)

    /** What was timed: the time so far, and the spans, each with its count, its time, and its children. */
    fun toWire(): Map<String, Any?> = linkedMapOf(
        TIMING.totalMs to elapsedMs(),
        TIMING.spans to root.children.values.map { it.toWire() },
    )

    /**
     * The spans on one line, for a log: each name with its milliseconds (and `×count` when it ran more than once), its
     * children in parentheses, [depth] levels down.
     */
    fun summary(depth: Int = 2): String = root.children.values.joinToString("; ") { line(it, depth) }

    private fun line(span: Span, depth: Int): String {
        val runs = if (span.count > 1) " ×${span.count}" else ""
        val own = "${span.name} ${ms(span.nanos)}$runs"
        if (depth <= 1 || span.children.isEmpty()) return own
        return "$own (${span.children.values.joinToString(", ") { line(it, depth - 1) }})"
    }

    companion object {
        /** [nanos] as milliseconds to the microsecond. */
        fun ms(nanos: Long): Double = (nanos / 1_000L) / 1_000.0
    }
}

/**
 * Runs [block] as the span [name] of [this] context's timer, or simply runs it when the context has none. [detail], when
 * given, is added to the name (`sql` and a statement's name): the two are joined only when a timer is running, so an
 * untimed call builds no string.
 */
inline fun <T> KdrCxtBase.timed(name: String, detail: String? = null, block: () -> T): T {
    val timer = timer ?: return block()
    timer.open(if (detail == null) name else "$name $detail")
    try {
        return block()
    } finally {
        timer.close()
    }
}
