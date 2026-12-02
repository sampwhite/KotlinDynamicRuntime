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

    "the spans are written the largest first under each parent, to the depth asked" {
        val root = KdrTimer.Span("")
        fun KdrTimer.Span.ran(name: String, nanos: Long, count: Int = 1) = child(name).also { it.nanos = nanos; it.count = count }
        root.ran("small", 2_000, count = 2)
        root.ran("big", 5_000).also { it.ran("b1", 1_000); it.ran("b2", 3_000) }
        TestTiming.ranked(root, depth = 2) shouldBe "big 0.005 (b2 0.003, b1 0.001); small 0.002 ×2"
        TestTiming.ranked(root, depth = 1) shouldBe "big 0.005; small 0.002 ×2"
    }
})
