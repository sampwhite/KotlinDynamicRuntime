package com.dynamicruntime.common.user

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * The limiter drops counters whose window has passed (issue #2173), and only those: one still open keeps its count, so
 * nobody is given a fresh allowance early. Windows of different lengths share one map, as the sign-in limits' do.
 */
class AuthRateLimiterTest : StringSpec({

    val minuteMs = 60_000L
    val hourMs = 60 * minuteMs

    "a sweep drops the counters whose window has passed and keeps the rest, whatever their windows' lengths" {
        val limiter = AuthRateLimiter(sweepFrom = 10)
        // Two keys used up at the start: one counted over a minute, one over an hour.
        repeat(3) { limiter.allow("short", 2, minuteMs, 0) }
        repeat(3) { limiter.allow("long", 2, hourMs, 0) }
        limiter.allow("short", 2, minuteMs, 0) shouldBe false
        limiter.allow("long", 2, hourMs, 0) shouldBe false

        // Ten minutes on, made-up keys counted over a minute fill the map to its mark: nothing is dropped yet.
        val atTen = 10 * minuteMs
        repeat(8) { limiter.allow("made-up-$it", 5, minuteMs, atTen) }
        limiter.size shouldBe 10
        // The next grows it past the mark, and the expired "short" goes.
        limiter.allow("made-up-8", 5, minuteMs, atTen)
        limiter.size shouldBe 10

        // The short window has passed and is gone; the long one is still open and still refuses.
        limiter.allow("long", 2, hourMs, atTen) shouldBe false
        limiter.allow("short", 2, minuteMs, atTen) shouldBe true
    }

    "expired counters are kept while the map is within its mark, and open ones are never dropped" {
        val limiter = AuthRateLimiter(sweepFrom = 4)
        // Four expired counters, kept while the map holds no more than its mark.
        repeat(4) { limiter.allow("old-$it", 5, minuteMs, 0) }
        limiter.size shouldBe 4

        // An hour on, the fifth key passes the mark, and the four expired ones go.
        limiter.allow("open-0", 5, hourMs, hourMs)
        limiter.size shouldBe 1

        // Open counters are never dropped, however far past its mark the map grows: each still counts.
        repeat(9) { limiter.allow("open-${it + 1}", 5, hourMs, hourMs) }
        limiter.size shouldBe 10
        repeat(10) { limiter.allow("open-$it", 1, hourMs, hourMs) shouldBe false }
    }
})
