package com.dynamicruntime.common.util

import com.dynamicruntime.common.exception.KdrException
import kotlin.math.abs
import kotlin.time.Instant
import kotlinx.datetime.LocalDate

/** How far apart two numbers may be and still be the same value to [jsonEquals], when either has a fraction. */
const val jsonNumberTolerance = 1e-8

/**
 * Whether [a] and [b] are the same JSON value (issue #2060), whatever types they arrived as: one side is often coerced
 * (a [LocalDate], an [Instant], an `Int`) and the other read back from JSON (text, a `Long`). Compared in place, part by
 * part, with nothing written out. Two values the JSON writer writes alike are always the same, so a value compared with
 * its own stored form never reads as a change.
 *
 * - **Maps** by key, in any order. The keys in [ignoreKeys] are left out of [a] and [b] themselves, and of no map inside
 *   them: nested data may have a field of the same name that does matter.
 * - **A null in a map** is the same as no such key, at any depth, unless [nullIsAbsent] is off. Turn it off where a null
 *   says something -- in configuration it removes what an overlay or an extended type would inherit -- and a null then
 *   differs from no key wherever the writer keeps it: in a [LinkedHashMap], which any parsed map is.
 * - **Lists** in order, a null in one being an element like any other.
 * - **Numbers** by value: two whole ones exactly, as `Long`, so ids past 2^53 stay distinct; otherwise within
 *   [jsonNumberTolerance], or written alike (the writer keeps seven decimals, so a third is the `0.3333333` it was
 *   stored as). One that is not finite is null, as it is written.
 * - **A day or a moment** against text by parsing the text as the same type; text that does not parse differs. Moments
 *   are compared to the millisecond, as they are written.
 * - **Anything else** by its JSON form, so an enum is its name, and neither `2` nor `true` is the text of it.
 *
 * Not transitive, because of the tolerance, and so not something to hash or group by: match values in pairs.
 */
fun jsonEquals(a: Any?, b: Any?, ignoreKeys: Set<String> = emptySet(), nullIsAbsent: Boolean = true): Boolean =
    sameJson(a, b, ignoreKeys, nullIsAbsent, 0)

/**
 * Whether [a] and [b] hold the same JSON values ([jsonEquals], with [ignoreKeys] left out of each element), as many times
 * each, in any order. Matched in pairs, since with a tolerance the values cannot be sorted or hashed: for short lists, such
 * as a form's entries.
 */
fun jsonEqualsInAnyOrder(a: List<Any?>, b: List<Any?>, ignoreKeys: Set<String> = emptySet()): Boolean {
    if (a.size != b.size) return false
    val unmatched = b.toMutableList()
    return a.all { one ->
        val at = unmatched.indexOfFirst { jsonEquals(one, it, ignoreKeys) }
        if (at >= 0) unmatched.removeAt(at)
        at >= 0
    }
}

private fun sameJson(a: Any?, b: Any?, ignoreKeys: Set<String>, nullIsAbsent: Boolean, nestLevel: Int): Boolean {
    // The writer's own limit, for the same reasons: a cycle, or data nested past sense.
    if (nestLevel > 50) {
        throw KdrException.mkConv("JSON structure is nested too deeply (over 50 levels) to compare.")
    }
    val x = finiteOrNull(a)
    val y = finiteOrNull(b)
    return when {
        x === y -> true
        x == null || y == null -> false
        x is Map<*, *> && y is Map<*, *> -> {
            val left = writtenEntries(x, ignoreKeys, nullIsAbsent)
            val right = writtenEntries(y, ignoreKeys, nullIsAbsent)
            left.size == right.size && left.all { (key, value) ->
                key in right && sameJson(value, right[key], emptySet(), nullIsAbsent, nestLevel + 1)
            }
        }
        x is Collection<*> && y is Collection<*> -> {
            val others = y.iterator()
            x.size == y.size && x.all { sameJson(it, others.next(), emptySet(), nullIsAbsent, nestLevel + 1) }
        }
        x is String && y is String -> x == y
        x is Number && y is Number -> sameNumber(x, y)
        x is Instant || y is Instant -> sameParsed(x, y) { momentOf(it) }
        x is LocalDate || y is LocalDate -> sameParsed(x, y) { dayOf(it) }
        // In a list, since a bare value is not a document the parser reads.
        else -> listOf(x).toJsonStr(compact = true).jsonArray() == listOf(y).toJsonStr(compact = true).jsonArray()
    }
}

/** [value], or null for a number that is not finite, which JSON has no number for and the writer writes as null. */
private fun finiteOrNull(value: Any?): Any? = when (value) {
    is Double -> value.takeIf { it.isFinite() }
    is Float -> value.takeIf { it.isFinite() }
    else -> value
}

/** [map]'s entries as the writer would write them, by their keys' text, without [ignoreKeys] and the nulls that do not count. */
private fun writtenEntries(map: Map<*, *>, ignoreKeys: Set<String>, nullIsAbsent: Boolean): Map<String, Any?> {
    val out = HashMap<String, Any?>()
    for ((k, v) in map) {
        val key = k?.toString() ?: continue
        val counts = if (nullIsAbsent) finiteOrNull(v) != null else v != null || map is LinkedHashMap<*, *>
        if (counts && key !in ignoreKeys) out[key] = v
    }
    return out
}

private fun sameNumber(x: Number, y: Number): Boolean {
    val left = wholeOrNull(x)
    val right = wholeOrNull(y)
    if (left != null && right != null) return left == right
    // A whole number and one no `Long` reaches: never the same, though as doubles `Long.MAX_VALUE` and 2^63 are.
    if (left != null && !y.toDouble().inLongRange() || right != null && !x.toDouble().inLongRange()) return false
    return abs(x.toDouble() - y.toDouble()) <= jsonNumberTolerance || x.fmt() == y.fmt()
}

/** [n] as a `Long` when it is a whole number that fits one, with every digit; null otherwise. */
private fun wholeOrNull(n: Number): Long? = when (n) {
    is Long -> n
    // Before `Int`: in Kotlin/JS every number but a `Long` is one kind, so a fraction passes `is Int` and would be cut short.
    is Double, is Float -> n.toDouble().toExactLongOrNull()
    is Int, is Short, is Byte -> n.toLong()
    // A platform's own number (a `BigDecimal`), never through a double, which would lose a long id's last digits.
    else -> n.toString().toLongOrNull()
}

/** Whether [x] and [y] both read, by [read], as the one value. */
private fun <T : Any> sameParsed(x: Any, y: Any, read: (Any) -> T?): Boolean {
    val left = read(x) ?: return false
    return left == read(y)
}

private fun momentOf(value: Any): Long? = when (value) {
    is Instant -> value.toEpochMilliseconds()
    is CharSequence -> value.toString().parseDateOrNull()?.toEpochMilliseconds()
    else -> null
}

private fun dayOf(value: Any): LocalDate? = when (value) {
    is LocalDate -> value
    is CharSequence -> value.toString().parseDayOrNull()
    else -> null
}
