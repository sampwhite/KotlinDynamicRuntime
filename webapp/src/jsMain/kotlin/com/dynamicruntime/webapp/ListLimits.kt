package com.dynamicruntime.webapp

import com.dynamicruntime.common.schema.SchType

/**
 * What a form's list field offers as it grows (issue #1938), the pure half: how many more entries it takes, which of the
 * files picked at once fit, what it says about its count, and what its Add button says. Covered under `jsNodeTest`; the
 * lists themselves are drawn in `SchemaFormLists.kt` and a list of files in `DataFileListField.kt`.
 */

/** The most entries list [vt] takes, its `maxItems`, or null when it declares none. */
fun listMax(vt: SchType): Int? = vt.maxBound?.toInt()

/** How many more entries a list of most [max] takes when it holds [count]: never below 0, and null when unbounded. */
fun listRoom(max: Int?, count: Int): Int? = max?.let { maxOf(0, it - count) }

/** Whether a list of most [max] holding [count] takes another entry: its Add, or its upload, is offered only then. */
fun listTakesMore(max: Int?, count: Int): Boolean = listRoom(max, count) != 0

/**
 * What a list says of its count against its maximum, "3 of 4", once it has an entry and only when it declares one: the
 * field's bound line ("Up to 4 entries") says the maximum before then.
 */
fun listCountText(max: Int?, count: Int): String? = if (max == null || count == 0) null else "$count of $max"

/** Of the files chosen at once, the [taken] that fit in the room the list has, and the [leftOut] that did not. */
class FilesFit(val taken: Int, val leftOut: Int)

/** Which of [picked] files fit a list with [room] for more (null: no maximum): the first that fit, in the picker's order. */
fun filesThatFit(picked: Int, room: Int?): FilesFit {
    val taken = if (room == null) picked else minOf(picked, room)
    return FilesFit(taken, picked - taken)
}

/** What a list of files says of the [leftOut] files it had no room for, holding at most [max]: null when none were left out. */
fun leftOutText(leftOut: Int, max: Int?): String? = when {
    leftOut <= 0 || max == null -> null
    leftOut == 1 -> "1 file was not added: this list holds at most $max."
    else -> "$leftOut files were not added: this list holds at most $max."
}

/** What a list of files' picker says: "Upload…", then "Upload another…" once it holds a file, so the list visibly grows. */
fun fileListPickLabel(count: Int): String = if (count == 0) "Upload…" else "Upload another…"

/**
 * What a list's Add button says once it holds [count] entries: the layout's [entryLabel] for the next entry, "Add
 * Co-speaker 3" for `Co-speaker ${'$'}{n}`, since its author wrote it as the noun; else the verb alone, "+ Add", since a noun
 * guessed from a field's name eventually reads as nonsense. Not the form's default entry heading ("Entry 3"), which names
 * no thing.
 */
fun addButtonLabel(entryLabel: String?, count: Int): String =
    entryLabel?.takeIf { it.isNotBlank() }?.let { "Add ${entryHeading(it, count)}" } ?: "+ Add"
