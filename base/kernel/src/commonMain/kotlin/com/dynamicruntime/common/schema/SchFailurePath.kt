package com.dynamicruntime.common.schema

import com.dynamicruntime.common.annotation.KdrPrivate
import com.dynamicruntime.common.util.jsonEquals

// Treating a SchFailure's `path` as a *location in the data* rather than as text to print.
//
// A failure already names where it happened -- `input.contacts[1].handle` -- in the spelling childPath and
// indexPath produce. Anything wanting to put a message beside the thing that caused it has to answer two
// questions about that path: which failures belong to *this* field, and which belong to this field or to
// anything inside it.
//
// Both live here, in the kernel beside the failures themselves, because they are plain operations over kernel
// types that no surface varies -- the endpoint form asks them per field, and a server that ever wants to
// summarize an error tree would ask exactly the same things. Keeping them here also keeps them testable
// without a browser, which the form traversal that consumes them is not.

/**
 * Is [path] the same location as [prefix], or somewhere inside it?
 *
 * Nesting is decided on the separator that follows the prefix, never on the raw text, so a sibling whose name
 * merely starts the same way is not swept up: `input.nameOfThing` is *not* inside `input.name`, and
 * `contacts10[0]` is not inside `contacts1`. An empty [prefix] is the root, and everything is inside the root.
 */
fun isPathAtOrBelow(path: String, prefix: String): Boolean {
    if (prefix.isEmpty()) return true
    if (!path.startsWith(prefix)) return false
    if (path.length == prefix.length) return true
    val next = path[prefix.length]
    return next == '.' || next == '['
}

/**
 * The property key immediately below [prefix] on the way to [path], or null when [path] is not a *keyed*
 * child of [prefix] — it is [prefix] itself, lies elsewhere, or is an array element (`contacts[0]`, whose
 * next step is an index rather than a key).
 *
 * Lets an object ask which of its children a failure belongs to without walking the tree: given
 * `input.address.street` and `input`, the answer is `address`. An object that knows its own declared
 * properties can then spot a failure reported against a key it does not declare — which is the one failure
 * with no field of its own to sit beside, since nothing renders a property the schema never had.
 */
fun childKeyOf(path: String, prefix: String): String? {
    if (!isPathAtOrBelow(path, prefix) || path.length <= prefix.length) return null
    if (prefix.isNotEmpty() && path[prefix.length] != '.') return null
    val start = if (prefix.isEmpty()) 0 else prefix.length + 1
    var end = start
    while (end < path.length && path[end] != '.' && path[end] != '[') end++
    return path.substring(start, end).takeIf { it.isNotEmpty() }
}

/**
 * The failures grouped by their exact path, so a render pass can look a field up rather than rescanning the
 * whole list once per field.
 */
fun List<SchFailure>.byPath(): Map<String, List<SchFailure>> = groupBy { it.path }

/** The failures reported at [prefix] or anywhere inside it. */
fun List<SchFailure>.atOrBelow(prefix: String): List<SchFailure> =
    filter { isPathAtOrBelow(it.path, prefix) }

/**
 * The failures that survive an edit at [prefix] — everything not on the same line of the tree.
 *
 * An edit invalidates a failure when one of the two paths contains the other, in **either** direction:
 *
 * - **Descendants**, because a structural edit reshapes what is under it. Removing an element from `contacts`
 *   re-indexes the rest, so a failure held against `contacts[1].handle` no longer refers to the value it was
 *   reported for, and keeping it would point a message at whatever moved into that slot.
 * - **Ancestors**, because a container's failure was computed from contents that just changed. Supplying
 *   `input.name` is precisely what brings `input` into existence, so *"A value is required"*
 *   is provably stale the moment the child is filled in — and leaving it up tells the person the opposite of
 *   what they just did.
 *
 * Siblings are untouched: `input.name` says nothing about `input.score`.
 *
 * This clears rather than re-checks, which is why it can afford to be generous. Dropping a failure that a
 * fresh validation would have raised again only means the person is told to validate; keeping one the edit
 * already fixed means telling them something false.
 */
fun List<SchFailure>.clearedAt(prefix: String): List<SchFailure> =
    filterNot { isPathAtOrBelow(it.path, prefix) || isPathAtOrBelow(prefix, it.path) }

/**
 * The failures of this list, found in [after], that changing [before] into it is responsible for (issue #2139): those
 * [before] did not have, and those in a value the change set. What is left out is a problem that was there already and is
 * as it was -- data a rule was tightened over, which a change elsewhere neither made nor touched.
 *
 * Two failures are the same one when they have the same path and code, and the data there has the same value
 * ([jsonEquals]); a missing field matches one missing before. So it makes no difference whether an old value was left out
 * of an edit or sent back unchanged, while one changed to another the rule refuses is the change's own. An element of a
 * list is matched by its position, having nothing else to be matched by: a row added above one with a problem moves it, and
 * the problem then counts as new.
 *
 * A field missing from an element says nothing of which element it is missing from, so it is the same problem only where the
 * element is still the one that was there, some value in it left as it was ([sharesValue]). An element put in the place of
 * another has to be whole.
 *
 * A failure of an object or a list itself, such as having too few fields, is in a value that any change within it sets. So it
 * is the change's own even when the change leaves it no worse.
 *
 * [failuresBefore] is asked only when there are failures to judge, so a change that is fine costs no second validation.
 */
fun List<SchFailure>.causedBy(before: Any?, after: Any?, failuresBefore: () -> List<SchFailure>): List<SchFailure> {
    if (isEmpty() || before == null) return this
    val had = failuresBefore().map { Triple(it.path, it.code, it.formRequirement) }.toSet()
    return filterNot { f ->
        val was = valuesAtPath(before, f.path)
        Triple(f.path, f.code, f.formRequirement) in had && jsonEquals(was, valuesAtPath(after, f.path)) &&
            (was.isNotEmpty() || inSameElement(before, after, f.path))
    }
}

/** Whether the list element [path] is in, the innermost, is the same one in [before] and [after]; true when it is in none. */
private fun inSameElement(before: Any?, after: Any?, path: String): Boolean {
    val element = path.substringBeforeLast(']', missingDelimiterValue = "").ifEmpty { return true } + "]"
    val was = valuesAtPath(before, element)
    return was.isEmpty() || sharesValue(was, valuesAtPath(after, element))
}

/** Whether [a] and [b] are equal, or hold an equal value at the same place. */
private fun sharesValue(a: Any?, b: Any?): Boolean = when {
    a == null || b == null -> false
    jsonEquals(a, b) -> true
    a is Map<*, *> && b is Map<*, *> -> a.any { (key, value) -> sharesValue(value, b[key]) }
    a is List<*> && b is List<*> -> a.zip(b).any { (x, y) -> sharesValue(x, y) }
    else -> false
}

/**
 * What [data] holds at a failure's [path], as [childPath] and [indexPath] spell one: nothing for a field that is missing or
 * null. More than one value only where a key holding a `.` or a `[` makes the path read two ways.
 */
@KdrPrivate
fun valuesAtPath(data: Any?, path: String): List<Any> {
    if (data == null) return emptyList()
    if (path.isEmpty()) return listOf(data)
    return when (data) {
        is Map<*, *> -> data.entries.flatMap { (key, value) ->
            if (key !is String || key.isEmpty() || !isPathAtOrBelow(path, key)) return@flatMap emptyList()
            valuesAtPath(value, path.drop(key.length).removePrefix("."))
        }
        is List<*> -> {
            val end = path.indexOf(']')
            val index = if (path.startsWith("[") && end > 0) path.substring(1, end).toIntOrNull() else null
            if (index == null) emptyList() else valuesAtPath(data.getOrNull(index), path.drop(end + 1).removePrefix("."))
        }
        else -> emptyList()
    }
}
