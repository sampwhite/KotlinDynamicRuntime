package com.dynamicruntime.common.util

import com.dynamicruntime.common.exception.KdrException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.datetime.LocalDate

/**
 * When two JSON values are the same (issue #2060). Each rule is here because getting it wrong fails silently: a change
 * read as none is a save that is dropped, and none read as a change moves an entry's stamps or reverses an approval. In
 * `commonTest`, since numbers are the part the JVM and Kotlin/JS represent differently.
 */
class JsonEqualsTest {
    private enum class Color { red }

    /** Asserts [a] and [b] the same ([same]) or not, whichever comes first: no rule may depend on the side. */
    private fun check(same: Boolean, a: Any?, b: Any?, ignoreKeys: Set<String> = emptySet(), nullIsAbsent: Boolean = true) {
        assertEquals(same, jsonEquals(a, b, ignoreKeys, nullIsAbsent), "$a and $b")
        assertEquals(same, jsonEquals(b, a, ignoreKeys, nullIsAbsent), "$b and $a")
    }

    @Test
    fun mapsCompareByKeyInAnyOrder() {
        check(true, linkedMapOf("a" to 1, "b" to "x"), linkedMapOf("b" to "x", "a" to 1))
        check(false, mapOf("a" to 1), mapOf("a" to 1, "b" to 2))
        check(false, mapOf("a" to 1), mapOf("b" to 1))
        check(true, mapOf("in" to linkedMapOf("a" to 1, "b" to 2)), mapOf("in" to linkedMapOf("b" to 2, "a" to 1)))
        check(false, mapOf("in" to mapOf("a" to 1)), mapOf("in" to mapOf("a" to 2)))
        // An empty map is a value, not a missing one.
        check(false, mapOf("in" to emptyMap<String, Any?>()), emptyMap<String, Any?>())
    }

    @Test
    fun aNullIsNoKeyUnlessTheCallerSaysItCounts() {
        val removes = linkedMapOf("a" to 1, "b" to null)
        val silent = linkedMapOf<String, Any?>("a" to 1)
        check(true, removes, silent)
        check(true, mapOf("in" to removes), mapOf("in" to silent))
        check(false, removes, linkedMapOf("a" to 1, "b" to 2))
        // Two nulls under different keys are the same number of keys, and say different things.
        check(false, linkedMapOf("a" to null), linkedMapOf("b" to null), nullIsAbsent = false)
        check(false, removes, silent, nullIsAbsent = false)
        check(false, mapOf("in" to removes), mapOf("in" to silent), nullIsAbsent = false)
        check(true, removes, linkedMapOf("b" to null, "a" to 1), nullIsAbsent = false)
    }

    @Test
    fun aNullTheWriterDropsNeverCounts() {
        // Only a `LinkedHashMap` is written with its nulls, so any other map's stored form has no such key.
        val dropped = HashMap<String, Any?>().also { it["a"] = 1; it["b"] = null }
        if (dropped !is LinkedHashMap<*, *>) check(true, dropped, linkedMapOf("a" to 1), nullIsAbsent = false)
    }

    @Test
    fun ignoredKeysAreTheTopLevelsOnly() {
        val ignore = setOf("updatedAt")
        check(true, mapOf("a" to 1, "updatedAt" to 5), mapOf("a" to 1, "updatedAt" to 6), ignore)
        check(true, mapOf("a" to 1, "updatedAt" to 5), mapOf("a" to 1), ignore)
        check(false, mapOf("in" to mapOf("updatedAt" to 5)), mapOf("in" to mapOf("updatedAt" to 6)), ignore)
        check(false, listOf(mapOf("updatedAt" to 5)), listOf(mapOf("updatedAt" to 6)), ignore)
    }

    @Test
    fun listsCompareInOrder() {
        check(true, listOf(1, "a", null), listOf(1L, "a", null))
        check(false, listOf(1, 2), listOf(2, 1))
        check(false, listOf(1), listOf(1, 1))
        // A null in a list holds a place, whatever a map's null means.
        check(false, listOf(1, null), listOf(1))
        check(true, arrayOf("a", "b"), listOf("a", "b"))
        check(false, emptyList<Any?>(), emptyMap<String, Any?>())
    }

    @Test
    fun listsInAnyOrderMatchInPairs() {
        val one = linkedMapOf("a" to 1, "b" to LocalDate(2026, 12, 9))
        val stored = linkedMapOf("b" to "2026-12-09", "a" to 1L)
        val two = mapOf("a" to 2)
        assertTrue(jsonEqualsInAnyOrder(listOf(one, two), listOf(two, stored)))
        assertTrue(jsonEqualsInAnyOrder(emptyList(), emptyList()))
        // As many times each: a value matches one other, not every one it equals.
        assertFalse(jsonEqualsInAnyOrder(listOf(one, one, two), listOf(stored, two, two)))
        assertFalse(jsonEqualsInAnyOrder(listOf(one), listOf(one, two)))
        assertFalse(jsonEqualsInAnyOrder(listOf(one, two), listOf(one)))
        assertTrue(jsonEqualsInAnyOrder(listOf(one), listOf(stored + ("a" to 5)), ignoreKeys = setOf("a")))
    }

    @Test
    fun wholeNumbersCompareExactly() {
        check(true, 2, 2L)
        check(true, 2L, 2.0)
        check(false, 2, 3)
        // One apart, and the same number once either is a double.
        check(false, 9_007_199_254_740_993L, 9_007_199_254_740_992L)
        check(false, 9_007_199_254_740_993L, 9_007_199_254_740_992.0)
        // 2^63 is one past the greatest `Long`, which `toLong` would clamp it to; the least one is a double exactly.
        check(false, Long.MAX_VALUE, 9.223372036854775807E18)
        check(true, Long.MIN_VALUE, -9.223372036854775808E18)
        check(true, 9.223372036854775807E18, 9.223372036854775807E18)
        check(false, Long.MAX_VALUE, 1e300)
    }

    @Test
    fun fractionsCompareWithinATolerance() {
        check(true, 0.1 + 0.2, 0.3)
        check(true, 2L, 2.000000001)
        check(false, 0.1234567, 0.1234568)
        check(false, 2L, 2.5)
        // Seven decimals are what the writer keeps, which is further from a third than the tolerance.
        check(true, 1.0 / 3, 0.3333333)
        check(true, 2.0 / 3, 0.6666667)
        check(true, 1234.567f, 1234.567)
    }

    @Test
    fun aNumberThatIsNotFiniteIsNull() {
        check(true, Double.NaN, null)
        check(true, mapOf("a" to Double.POSITIVE_INFINITY), emptyMap<String, Any?>())
        check(true, linkedMapOf("a" to Double.NaN), linkedMapOf("a" to null), nullIsAbsent = false)
        check(false, Double.NaN, 0)
    }

    @Test
    fun aDayOrAMomentComparesWithItsText() {
        val day = LocalDate(2026, 12, 9)
        check(true, day, "2026-12-09")
        check(false, day, "2026-12-10")
        check(false, day, "2026-12-09T00:00:00.000Z")
        check(false, day, "soon")
        check(false, day, "")

        val moment = "2026-12-09T18:30:00.000Z".parseDate()
        check(true, moment, "2026-12-09T18:30:00Z")
        check(true, moment, "2026-12-09T18:30:00.000Z")
        check(false, moment, "2026-12-09T18:30:00.001Z")
        check(false, moment, "soon")
        check(false, moment, moment.toEpochMilliseconds())
        // To the millisecond, as a moment is written.
        check(true, moment, moment + 400.microseconds)
        check(false, moment, moment + 1.milliseconds)
        // Text against text is text: nothing says either is a moment.
        check(false, "2026-12-09T18:30:00Z", "2026-12-09T18:30:00.000Z")
        check(false, day, moment)
    }

    @Test
    fun anythingElseIsItsJsonForm() {
        check(true, Color.red, "red")
        check(false, Color.red, "blue")
        check(true, true, true)
        check(false, true, "true")
        check(false, 2, "2")
        check(false, 1, true)
        check(false, "", null)
        check(true, null, null)
    }

    /** What the comparison replaced: a value is the same as what writing and reading it back gives. */
    @Test
    fun aValueIsTheSameAsItsStoredForm() {
        val value = linkedMapOf(
            "day" to LocalDate(2026, 12, 9), "at" to "2026-12-09T18:30:00.123Z".parseDate() + 456.microseconds,
            "third" to 1.0 / 3, "big" to 1e300, "id" to Long.MAX_VALUE, "kind" to Color.red, "none" to null, "nan" to Double.NaN,
            "list" to listOf(1, 2.5, null, mapOf("a" to null, "b" to LocalDate(2026, 1, 1))), "text" to "a \"quoted\" é",
        )
        val stored = value.toJsonStr().jsonMap()
        check(true, value, stored)
        check(true, value, stored, nullIsAbsent = false)
    }

    @Test
    fun nestingIsBounded() {
        fun nested(depth: Int): Any = (1..depth).fold(listOf<Any?>(1) as Any) { inner, _ -> listOf(inner) }
        assertTrue(jsonEquals(nested(40), nested(40)))
        assertFalse(jsonEquals(nested(40), nested(39)))
        assertFailsWith<KdrException> { jsonEquals(nested(60), nested(60)) }
    }
}
