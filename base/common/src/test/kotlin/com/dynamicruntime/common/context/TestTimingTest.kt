package com.dynamicruntime.common.context

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * What a timed test's line is made of (issue #2002): the time in deliberate pauses and password hashes, which the report
 * takes out of a test's own time, and its spans, the largest first. Whether a run writes the lines at all is the
 * build's (`-Pkdr.testTiming=true`), seen in its report.
 */
class TestTimingTest : StringSpec({

    fun timer(): KdrTimer = KdrTimer().also {
        it.open("request POST /login")
        it.record("${SPAN.pause} auth.floor", 5_000_000)
        it.record(SPAN.passwordHash, 2_000_000)
        it.close()
        it.open("${SPAN.pause} clientSync.throttle")
        // A pause inside a pause is counted once, as part of the outer one.
        it.record("${SPAN.pause} inner", 1_000_000)
        it.close()
        it.record("sql q", 3_000_000)
    }

    "a pause or a hash is found wherever it is, by its name with or without a detail" {
        val t = timer()
        val throttle = t.root.children.getValue("${SPAN.pause} clientSync.throttle").nanos
        TestTiming.nanosNamed(t.root, SPAN.pause) shouldBe 5_000_000 + throttle
        TestTiming.nanosNamed(t.root, SPAN.passwordHash) shouldBe 2_000_000
        // Not a name that only starts the same way.
        TestTiming.nanosNamed(t.root, "pau") shouldBe 0
    }

    "every span is written, the largest first under each parent, its depth, count, and nanoseconds before its name" {
        val root = KdrTimer.Span("")
        fun KdrTimer.Span.ran(name: String, nanos: Long, count: Int = 1) = child(name).also { it.nanos = nanos; it.count = count }
        root.ran("small", 2_000, count = 2)
        root.ran("big", 5_000).also { big ->
            big.ran("b1", 1_000)
            big.ran("b2", 3_000).also { it.ran("deep ${TestTiming.spanEnd}name", 2_000) }
        }
        val end = TestTiming.spanEnd
        // The end mark in a name is cleaned out, so a name never ends a span.
        TestTiming.tree(root) shouldBe "0 1 5000 big${end}1 1 3000 b2${end}2 1 2000 deep  name${end}1 1 1000 b1${end}0 2 2000 small$end"
    }
})
