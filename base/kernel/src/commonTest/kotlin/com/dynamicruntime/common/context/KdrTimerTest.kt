package com.dynamicruntime.common.context

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The timer a request is timed with (issue #1990): spans nested as the code that opens them is, a name opened twice under
 * one parent aggregated into one span, and merged across timers as a harness sums them. Durations are whatever the
 * machine makes them, so only the shape is held here.
 */
class KdrTimerTest {

    /** A context with a timer, as the backend's request context is when a request asked for one. */
    private class TimedCxt(override val timer: KdrTimer?) : KdrCxtBase {
        private val lite = LiteCxt()
        override fun now() = lite.now()
        override fun instanceNow() = lite.instanceNow()
    }

    @Test
    fun nestsAsOpenedAndAggregatesByNameUnderOneParent() {
        val cxt = TimedCxt(KdrTimer())
        cxt.timed("handler") {
            cxt.timed("sql", "qOne") {}
            cxt.timed("tran") { cxt.timed("sql", "qOne") {} }
            cxt.timed("sql", "qOne") {}
        }
        val handler = cxt.timer!!.root.children.getValue("handler")
        assertEquals(1, handler.count)
        assertEquals(listOf("sql qOne", "tran"), handler.children.keys.toList())
        assertEquals(2, handler.children.getValue("sql qOne").count)
        // The same name under another parent is another span.
        assertEquals(1, handler.children.getValue("tran").children.getValue("sql qOne").count)
        assertTrue(handler.selfNanos >= 0)
    }

    @Test
    fun aSpanIsClosedWhenItsBlockThrows() {
        val cxt = TimedCxt(KdrTimer())
        runCatching { cxt.timed("failing") { error("refused") } }
        cxt.timed("after") {}
        // Had "failing" stayed open, "after" would be its child.
        assertEquals(listOf("failing", "after"), cxt.timer!!.root.children.keys.toList())
        assertEquals(1, cxt.timer!!.root.children.getValue("failing").count)
    }

    @Test
    fun withoutATimerTheBlockSimplyRuns() {
        val cxt = TimedCxt(null)
        assertEquals(3, cxt.timed("anything", "detail") { 3 })
        assertNull(LiteCxt().timer)
    }

    @Test
    fun recordAddsUnderTheOpenSpan() {
        val timer = KdrTimer(priorNanos = 2_000_000)
        timer.record("before", 2_000_000)
        timer.open("outer")
        timer.record("measured", 1_500)
        timer.close()
        assertEquals(1_500, timer.root.children.getValue("outer").children.getValue("measured").nanos)
        assertEquals(2.0, KdrTimer.ms(timer.root.children.getValue("before").nanos))
        assertTrue(timer.elapsedMs() >= 2.0)
    }

    @Test
    fun mergeSumsRunsAndTimeAllTheWayDown() {
        fun one(): KdrTimer = KdrTimer().also {
            it.open("handler"); it.record("sql q", 1_000); it.close()
        }
        val sum = KdrTimer.Span("")
        repeat(3) { sum.merge(one().root) }
        val handler = sum.children.getValue("handler")
        assertEquals(3, handler.count)
        assertEquals(3, handler.children.getValue("sql q").count)
        assertEquals(3_000, handler.children.getValue("sql q").nanos)
    }

    @Test
    fun absorbAddsAnotherTimersSpansUnderTheOpenSpan() {
        val request = KdrTimer().also { it.open("handler"); it.record("sql q", 1_000); it.close() }
        val test = KdrTimer()
        test.open("request GET /x")
        test.absorb(request)
        test.close()
        test.absorb(request)
        val sent = test.root.children.getValue("request GET /x")
        assertEquals(1_000, sent.children.getValue("handler").children.getValue("sql q").nanos)
        // With nothing open, at the top.
        assertEquals(1, test.root.children.getValue("handler").count)
    }

    @Test
    fun theWireFormGivesSelfTimeAndChildrenOnlyToASpanWithChildren() {
        val timer = KdrTimer()
        timer.open("handler"); timer.record("leaf", 1_000); timer.close()
        val wire = timer.toWire()
        assertTrue(wire.containsKey(TIMING.totalMs))
        val handler = (wire[TIMING.spans] as List<*>).single() as Map<*, *>
        assertEquals("handler", handler[TIMING.name])
        assertTrue(handler.containsKey(TIMING.selfMs))
        val leaf = (handler[TIMING.spans] as List<*>).single() as Map<*, *>
        assertEquals(mapOf(TIMING.name to "leaf", TIMING.count to 1, TIMING.ms to 0.001), leaf)
        assertFalse(leaf.containsKey(TIMING.spans))
    }

    @Test
    fun theSummaryNamesEachSpanItsCountAndItsChildrenToTheDepthAsked() {
        val timer = KdrTimer()
        timer.open("handler")
        timer.record("sql q", 2_000)
        timer.record("sql q", 1_000)
        timer.close()
        timer.record("send", 4_000)
        val deep = timer.summary(depth = 2)
        assertTrue(deep.startsWith("handler "), deep)
        assertTrue(deep.endsWith(" (sql q 0.003 ×2); send 0.004"), deep)
        assertEquals(listOf("handler", "send"), timer.summary(depth = 1).split("; ").map { it.substringBefore(' ') })
        assertFalse(timer.summary(depth = 1).contains("sql q"))
    }
}
