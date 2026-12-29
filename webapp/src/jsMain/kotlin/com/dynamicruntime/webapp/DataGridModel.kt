package com.dynamicruntime.webapp

import com.dynamicruntime.common.filekind.FileKinds
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.gedra.report.ReportKind
import com.dynamicruntime.common.gedra.report.compareReportValues
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.choicesIn
import com.dynamicruntime.common.schema.coerceAndValidate
import com.dynamicruntime.common.schema.uniquenessKey
import com.dynamicruntime.common.table.CSVT
import com.dynamicruntime.common.table.Csv
import com.dynamicruntime.common.table.CsvError
import com.dynamicruntime.common.table.CsvParsed
import com.dynamicruntime.common.table.TableColumn
import com.dynamicruntime.common.table.TableSummary
import com.dynamicruntime.common.table.canonicalText
import com.dynamicruntime.common.table.cellTextOf
import com.dynamicruntime.common.table.computeRow
import com.dynamicruntime.common.table.tableHeaderProblems
import com.dynamicruntime.common.table.jsonValueOf
import com.dynamicruntime.common.table.momentCellText
import com.dynamicruntime.common.table.tableColumns
import com.dynamicruntime.common.table.typedCell
import com.dynamicruntime.common.table.writeTable
import com.dynamicruntime.common.util.byteSizeText
import com.dynamicruntime.common.util.toJsonMapOrEmpty

/**
 * The data grid's model (issue #1884), the pure half of the grid a table field is edited with (#1885): its rows as
 * text, where the cursor and the selection are, the cell being edited, and every change a key or a paste makes --
 * each an immutable [GridState] in, a new one out, so a change is one function a test can call. Covered under
 * `jsNodeTest`; the component is `DataGrid.kt`.
 *
 * **A cell's text is its stored value**: what the CSV will hold, as typed, a choice by its value and a boolean and a
 * day in their own spellings ([canonicalText]). What a cell means -- its typed value, its problem -- is derived from
 * the text and kept on the row ([GridRow.typed], [GridRow.problems]), worked out when the row changes, so an edit
 * re-checks one row, and the footer and the problem list read what is kept rather than reading every cell again.
 *
 * Theme: #DTABL.
 */

/** A cell's place: its row, by index from 0 among the rows, and its column, by index among the columns. */
data class GridCell(val row: Int, val col: Int)

/**
 * The cell being edited, [at], and the text in its editor, not yet committed. [typed] when the edit began with a key
 * typed, which replaces the cell: a day is then typed as text, where an edit opened another way picks it from a
 * calendar.
 */
data class GridEdit(val at: GridCell, val text: String, val typed: Boolean = false)

/**
 * One row of the grid: a [id] that stays with it however rows move (a React key), its [cells]' text, its [problems] by
 * column index, and its [typed] values by column name -- each cell read as its column's type, an empty cell and one
 * with a problem left out: what the footer sums up and a key is compared by.
 */
class GridRow(
    val id: Int,
    val cells: List<String>,
    val problems: Map<Int, String>,
    val typed: Map<String, Any?>,
    /** A computed cell left empty for want of inputs (issue #1952), by column index: the labels of those it needs. */
    val waiting: Map<Int, List<String>> = emptyMap(),
)

/**
 * A paste's outcome ([GridState.paste]): the grid after it, how many pasted rows did not fit -- past the most rows the
 * field holds -- which the grid says rather than dropping them unseen, and, when the text was not cells at all, the
 * [refusal] the grid shows, nothing pasted. [skippedComputed] are the labels of the computed columns (issue #1952) whose
 * pasted values were left out, which the grid says too.
 */
class GridPaste(val state: GridState, val droppedRows: Int, val refusal: String? = null, val skippedComputed: List<String> = emptyList())

/** An edit the grid refused (issue #1952): the [cell] it was tried on, and the [message] saying why, which the grid shows there. */
class GridRefusal(val cell: GridCell, val message: String)

/** The selected block: rows [top] to [bottom] and columns [left] to [right], each inclusive. */
data class GridBlock(val top: Int, val left: Int, val bottom: Int, val right: Int) {
    fun contains(cell: GridCell): Boolean = cell.row in top..bottom && cell.col in left..right
}

/** One problem of the grid, for the list under it: the [cell] it is in, when it is in one, and its [message]. */
class GridProblem(val cell: GridCell?, val message: String)

/**
 * The grid: its [rowType] and [columns], its [rows], the [active] cell (null while there are none), the [anchor] a
 * selection stretches from, the cell being edited ([editing]), whether anything changed since it was loaded ([dirty]),
 * the file it was loaded from ([baseFileId], null for a field with none), the most rows it may hold ([maxRows]), and the
 * last sort its header asked for ([sort]), which the header's arrow shows.
 */
class GridState(
    val rowType: SchType,
    val columns: List<TableColumn>,
    val rows: List<GridRow>,
    val active: GridCell?,
    val anchor: GridCell?,
    val editing: GridEdit?,
    val dirty: Boolean,
    val baseFileId: String?,
    val maxRows: Int,
    /** The id the next new row gets. */
    val nextId: Int,
    /**
     * The last sort the header asked for ([sortBy]), for its arrow; null until one is. Kept with the rows, so undo and redo
     * (issue #1954) bring back the arrow the rows had: a sort taken back takes its arrow with it, and one made again
     * shows it again. A load starts without one.
     */
    val sort: GridSort? = null,
    /**
     * The zone a date and time typed, pasted, or loaded without one is read in (issue #1958): the client's
     * (`entryZone`), as a form's date-time field reads its picker. Empty reads none, and leaves such text as it is,
     * marked.
     */
    val zone: String = "",
    /**
     * The marks numbers are written with where the person is (issue #1959): the browser's locale's, which a number pasted
     * from a spreadsheet set to it, or typed, is read by ([localeNumberText]). Null reads plain numbers only.
     */
    val numberMarks: NumberMarks? = null,
    /** The quick filter's text as typed (issue #1964), empty with none. */
    val filter: String = "",
    /**
     * The ids of the rows the quick filter shows (issue #1964), null with no filter: those that matched [filter] when it
     * was typed ([withFilter]), and every row added since. An edit never hides a row; a new filter picks again.
     */
    val filtered: Set<Int>? = null,
) {
    fun copy(
        rows: List<GridRow> = this.rows,
        active: GridCell? = this.active,
        anchor: GridCell? = this.anchor,
        editing: GridEdit? = this.editing,
        dirty: Boolean = this.dirty,
        nextId: Int = this.nextId,
        sort: GridSort? = this.sort,
        filter: String = this.filter,
        filtered: Set<Int>? = this.filtered,
    ): GridState = GridState(
        rowType, columns, rows, active, anchor, editing, dirty, baseFileId, maxRows, nextId, sort, zone, numberMarks, filter, filtered,
    )

    /** Whether row [r] is shown: every row with no filter, else those the filter picked and those added since. */
    fun isShown(r: Int): Boolean = filtered == null || rows.getOrNull(r)?.let { it.id in filtered } == true

    /** The indices of the rows shown, in order: all of them with no filter ([isShown]). */
    val shownRows: List<Int> by lazy { if (filtered == null) rows.indices.toList() else rows.indices.filter { rows[it].id in filtered } }

    /** The selected block: from [anchor] to [active], or just [active]; null while there is no cell. */
    val selection: GridBlock?
        get() {
            val a = active ?: return null
            val b = anchor ?: a
            return GridBlock(minOf(a.row, b.row), minOf(a.col, b.col), maxOf(a.row, b.row), maxOf(a.col, b.col))
        }

    /** The text of the cell at [cell], or empty when there is none. */
    fun text(cell: GridCell): String = rows.getOrNull(cell.row)?.cells?.getOrNull(cell.col).orEmpty()

    /** Whether another row may be added: fewer than [maxRows]. */
    val canAddRow: Boolean get() = rows.size < maxRows
}

/**
 * A row of [cells] for [rowType]'s [columns], read once: each cell as its column's type ([typedCell]); then its computed
 * cells worked out from the rest ([computeRow], issue #1952) -- their text put in the row's cells, whatever they held,
 * their problems among the row's, and what each waits on kept ([GridRow.waiting]); then -- when every cell reads -- the
 * row checked whole against [rowType] by the validator, as a save checks it. A failure the validator does not place in
 * a column is put on the first. The typed values leave out each column with a problem.
 */
fun gridRow(id: Int, cells: List<String>, rowType: SchType, columns: List<TableColumn>): GridRow {
    val problems = LinkedHashMap<Int, String>()
    val typed = LinkedHashMap<String, Any?>()
    columns.forEachIndexed { at, column ->
        if (column.isComputed) return@forEachIndexed
        val read = typedCell(cells.getOrNull(at).orEmpty(), column, column.choicesInRow(columns, cells))
        if (read.problem != null) problems[at] = read.problem!! else if (read.value != null) typed[column.name] = read.value
    }
    // The computed cells, from what reads: an input with a problem is one not there yet.
    val shown = MutableList(columns.size) { cells.getOrNull(it).orEmpty() }
    val waiting = LinkedHashMap<Int, List<String>>()
    val worked = computeRow(columns, typed)
    columns.forEachIndexed { at, column ->
        if (!column.isComputed) return@forEachIndexed
        shown[at] = worked.texts[column.name].orEmpty()
        worked.values[column.name]?.let { typed[column.name] = it }
        worked.problems[column.name]?.let { problems[at] = it }
        worked.waiting[column.name]?.let { waiting[at] = it }
    }
    if (problems.isEmpty()) {
        for (failure in coerceAndValidate(rowType, typed).failures) {
            val name = failure.path.substringBefore('.').substringBefore('[')
            val at = columns.indexOfFirst { it.name == name }.takeIf { it >= 0 } ?: 0
            if (at !in problems) problems[at] = failure.userMessage ?: failure.message
        }
        problems.keys.forEach { typed.remove(columns[it].name) }
    }
    return GridRow(id, shown, problems, typed, waiting)
}

/**
 * The grid of a table field whose row type is [rowType], loaded from [parsed] -- its file's CSV, read with its header --
 * or empty when the field has no file yet ([parsed] null). The header names the columns in any order, and a column it
 * does not name is empty in every row; a name that is no column is dropped, which a save would refuse. [baseFileId] is
 * the file it came from.
 */
fun loadGrid(
    rowType: SchType,
    maxRows: Int,
    parsed: CsvParsed?,
    baseFileId: String?,
    zone: String = "",
    numberMarks: NumberMarks? = null,
): GridState {
    val columns = tableColumns(rowType)
    val at = parsed?.header?.map { name -> columns.indexOfFirst { it.name == name } }.orEmpty()
    val rows = parsed?.rows.orEmpty().mapIndexed { id, cells ->
        val ordered = MutableList(columns.size) { "" }
        cells.forEachIndexed { i, cell -> at.getOrNull(i)?.takeIf { it >= 0 }?.let { ordered[it] = cell } }
        gridRow(id, ordered, rowType, columns)
    }
    val first = if (rows.isEmpty() || columns.isEmpty()) null else GridCell(0, 0)
    return GridState(
        rowType, columns, rows, first, first, null, false, baseFileId, maxRows, rows.size, zone = zone, numberMarks = numberMarks,
    )
}

/**
 * A grid over [items], a list of objects edited as a grid (issue #1953), whose rows are the form's own data: each item a
 * row, each of its fields the text of its column's cell ([cellTextOf]). Nothing is unsaved: the form holds the list.
 */
fun loadGridFromList(rowType: SchType, maxRows: Int, items: List<Any?>, zone: String = "", numberMarks: NumberMarks? = null): GridState {
    val columns = tableColumns(rowType)
    val rows = items.mapIndexed { id, item ->
        val fields = item.toJsonMapOrEmpty()
        // A label is read among the item's own choices (issue #2169).
        gridRow(id, columns.map { cellTextOf(fields[it.name], it, it.type.choicesIn(fields)) }, rowType, columns)
    }
    val first = if (rows.isEmpty() || columns.isEmpty()) null else GridCell(0, 0)
    return GridState(rowType, columns, rows, first, first, null, false, null, maxRows, rows.size, zone = zone, numberMarks = numberMarks)
}

/**
 * The grid's rows as the list a form stores (issue #1953), an object each: every cell that reads as its column's type
 * as that value ([typedCell], [jsonValueOf]) -- even one the validator refuses, a number below its minimum, say -- and
 * one that does not as its text, so the form's validator names it there too; an
 * empty cell is left out, as an unfilled field is. A computed column's cell is not stored.
 */
fun GridState.listValue(): List<Map<String, Any?>> = rows.map { row ->
    buildMap {
        columns.forEachIndexed { at, column ->
            if (column.isComputed) return@forEachIndexed
            val text = row.cells[at]
            if (text.isBlank()) return@forEachIndexed
            val read = typedCell(text, column, column.choicesInRow(columns, row.cells))
            put(column.name, if (read.problem == null && read.value != null) jsonValueOf(read.value) else text.trim())
        }
    }
}

private fun GridState.clamp(cell: GridCell): GridCell? {
    if (rows.isEmpty() || columns.isEmpty()) return null
    return GridCell(cell.row.coerceIn(0, rows.size - 1), cell.col.coerceIn(0, columns.size - 1))
}

/**
 * The row [delta] shown rows from [row] (issue #1964): up or down past the rows a quick filter hides, held to the first
 * and last shown. With no filter, simply [row] plus [delta], which the caller holds to the grid.
 */
fun GridState.stepRow(row: Int, delta: Int): Int {
    if (filtered == null) return row + delta
    val shown = shownRows
    if (shown.isEmpty()) return row
    // From a row the filter hides -- none is the cursor's, but a problem's may be -- the next shown one stands in.
    val at = shown.indexOf(row).takeIf { it >= 0 } ?: shown.indexOfFirst { it > row }.takeIf { it >= 0 } ?: (shown.size - 1)
    return shown[(at + delta).coerceIn(0, shown.size - 1)]
}

/** The selected rows a change reaches (issue #1964): every row of [block] with no filter, else only the shown ones. */
fun GridState.selectedRows(block: GridBlock): List<Int> = (block.top..block.bottom).filter { isShown(it) }

/** The cursor moved by [dRow] rows -- shown rows, under a filter ([stepRow]) -- and [dCol] columns, the selection collapsed. */
fun GridState.move(dRow: Int, dCol: Int): GridState {
    val from = active ?: return this
    val to = clamp(GridCell(stepRow(from.row, dRow), from.col + dCol))
    return copy(active = to, anchor = to, editing = null)
}

/** The cursor put on [cell], held to the grid, the selection collapsed to it. */
fun GridState.moveTo(cell: GridCell): GridState {
    val to = clamp(cell)
    return copy(active = to, anchor = to, editing = null)
}

/** The selection stretched by moving the cursor [dRow] rows and [dCol] columns, the anchor where it was. */
fun GridState.extend(dRow: Int, dCol: Int): GridState {
    val from = active ?: return this
    return copy(active = clamp(GridCell(stepRow(from.row, dRow), from.col + dCol)), anchor = anchor ?: from, editing = null)
}

/** The selection stretched to [cell], from the anchor. */
fun GridState.extendTo(cell: GridCell): GridState {
    val from = active ?: return moveTo(cell)
    return copy(active = clamp(cell), anchor = anchor ?: from, editing = null)
}

/**
 * Editing the active cell, its editor starting with [initial] -- a key typed, which replaces the cell -- or its text. A
 * computed cell (issue #1952) is never edited: nothing opens.
 */
fun GridState.startEdit(initial: String? = null): GridState {
    val at = active ?: return this
    if (columns.getOrNull(at.col)?.isComputed == true) return this
    return copy(editing = GridEdit(at, initial ?: text(at), typed = initial != null), anchor = at)
}

/** The editor's text changed to [text]. */
fun GridState.editText(text: String): GridState = editing?.let { copy(editing = it.copy(text = text)) } ?: this

/** The edit abandoned: the cell keeps what it had. */
fun GridState.cancelEdit(): GridState = copy(editing = null)

/**
 * The edit committed: its text, as stored ([canonicalText]), put in its cell, the row checked again, and then the
 * cursor moved [dRow] rows and [dCol] columns. With [addRowAtEnd], committing on the last row and moving down adds a
 * row, while the grid may hold another.
 */
fun GridState.commitEdit(dRow: Int = 0, dCol: Int = 0, addRowAtEnd: Boolean = false): GridState {
    val edit = editing ?: return this
    // A number in the locale's spelling (issue #1959) only from an edit begun by typing a key: one opened on the cell's
    // text edits the plain spelling the grid shows, so a German `1.234` changed to `1.235` stays one point two three five.
    val changed = setCells(mapOf(edit.at to edit.text), localeNumbers = edit.typed).copy(editing = null)
    val pastEnd = dRow > 0 && edit.at.row == changed.rows.size - 1
    if (addRowAtEnd && pastEnd && changed.canAddRow) {
        return changed.addRow(after = edit.at.row).moveTo(GridCell(edit.at.row + 1, edit.at.col))
    }
    return changed.moveTo(GridCell(changed.stepRow(edit.at.row, dRow), edit.at.col + dCol))
}

/** Every selected cell emptied. */
fun GridState.clear(): GridState {
    val block = selection ?: return this
    val cells = selectedRows(block).flatMap { r -> (block.left..block.right).map { c -> GridCell(r, c) to "" } }.toMap()
    return setCells(cells).copy(editing = null)
}

/**
 * **Fill down** (issue #1960, Ctrl+D): the top cell of each selected column copied into the cells below it in the
 * selection, as a spreadsheet does -- a category or a day set down a run of lines in one change, which undo takes back
 * whole. **A selection of one row** -- the cursor's cell alone, or a row of cells -- takes each cell from the row above
 * instead, as Excel and Google Sheets do, so the line above's receipt or category is one key away; on the first row there
 * is none, and nothing is filled. Each changed row is checked again, and a computed column (issue #1952) is skipped, as
 * every edit skips one. The text copied is the grid's own, so it is set as it is: a number is never read again in the
 * locale's marks (issue #1959), nor a moment in the zone. An open edit is committed first; the selection stays where it
 * is.
 */
fun GridState.fillDown(): GridState {
    val g = committed()
    val block = g.selection ?: return g
    // Under a quick filter (issue #1964), the shown rows only: the row above is the shown one above.
    val rows = g.selectedRows(block)
    if (rows.isEmpty()) return g
    // One row: from the row above, when there is one.
    val from = if (rows.size == 1) g.stepRow(rows[0], -1).takeIf { it != rows[0] && it >= 0 } ?: return g else rows[0]
    val targets = if (rows.size == 1) rows else rows.drop(1)
    val cells = (block.left..block.right).flatMap { c ->
        val top = g.text(GridCell(from, c))
        targets.map { r -> GridCell(r, c) to top }
    }.toMap()
    return g.setCells(cells, localeNumbers = false)
}

/**
 * **Fill right** (issue #1960, Ctrl+R): the leftmost cell of each selected row copied into the cells to its right in the
 * selection -- [fillDown] across. **A selection of one column** takes each cell from the column to its left, as a
 * spreadsheet does; in the first column there is none. A computed column is skipped.
 */
fun GridState.fillRight(): GridState {
    val g = committed()
    val block = g.selection ?: return g
    // One column: from the column to the left, when there is one.
    val from = if (block.left == block.right) block.left - 1 else block.left
    if (from < 0) return g
    val cells = g.selectedRows(block).flatMap { r ->
        val first = g.text(GridCell(r, from))
        (from + 1..block.right).map { c -> GridCell(r, c) to first }
    }.toMap()
    return g.setCells(cells, localeNumbers = false)
}

/**
 * [text] -- typed, picked, pasted, or loaded into a cell of [column] -- as the cell stores it ([canonicalText]). For a
 * **moment** column (issue #1958), a bare date and time ([localWallOrNull]) is read in [zone], the client's, as a form's
 * date-time field reads its picker ([instantOfWallClock]: a time the clocks pass twice is the earlier moment), and
 * stored in UTC. **A wall clock the cell already reads in [zone] keeps the cell as it is**: [current], its text before,
 * is a later occurrence of a repeated hour -- `07:30Z` reads 01:30 in Chicago on the night clocks fall back, as `06:30Z`
 * does -- or carries seconds or milliseconds the wall clock drops, and an editor opened and closed without a change must
 * not move it. A wall clock given only to the minute -- the picker's box shows no seconds -- is compared to the minute,
 * so `…15:00:30Z` is kept when the box says `07:00`. A moment written with its zone is read as it says. With no [zone],
 * a bare date and time stays as typed, marked.
 *
 * A **number** written with the marks of the person's locale ([marks], issue #1959) -- `1.234,56` in German, `1 234,56`
 * in French, `1,234.56` in English -- is stored in the plain spelling ([localeNumberText]); with none, only the plain
 * spelling reads. And the cell's own text again is the cell as it is, whatever its column.
 */
fun gridCellText(
    text: String,
    column: TableColumn,
    zone: String,
    current: String = "",
    marks: NumberMarks? = null,
    /** The choices the cell's row offers (issue #2169), among which a label is read. */
    choices: List<SchOption>? = column.type.options,
): String {
    // The cell's own text again -- an editor closed without a change -- is the cell as it is.
    if (current.isNotEmpty() && text == current) return current
    // A number in the person's locale's spelling (issue #1959), stored in the plain one.
    if (column.numeric && marks != null) localeNumberText(text, marks)?.let { return canonicalText(it, column, choices) }
    if (!column.moment || zone.isEmpty()) return canonicalText(text, column, choices)
    val wall = localWallOrNull(text) ?: return canonicalText(text, column, choices)
    val reads = current.takeIf { it.isNotBlank() }?.let { pickerWallOf(it, zone) }?.let { localWallOrNull(it) }
    if (reads != null) {
        val toTheMinute = localWallPattern.matchEntire(text.trim())?.groupValues?.get(3).isNullOrEmpty()
        val same = if (toTheMinute) reads.take(GRIDK.wallMinuteLength) == wall.take(GRIDK.wallMinuteLength) else reads == wall
        if (same) return current
    }
    return instantOfWallClock(wall, zone)?.let { momentCellText(it) } ?: text
}


/**
 * The marks a locale writes a number with (issue #1959): its [decimal] mark and its [group] mark between thousands, or
 * null when it writes none -- `,` and `.` in German, `.` and `,` in English, `,` and a narrow space in French.
 */
data class NumberMarks(val decimal: Char, val group: Char?)

/**
 * [text], a number written with [marks], in the plain spelling a cell stores (`1234.56`) -- or null when it is not one
 * written in the locale's own way, which the plain reading then judges:
 *
 * - **The locale's own marks only.** The text must use the locale's decimal mark where it is not `.`, or group its whole
 *   part with the group mark, three digits a group after the first: `1.234,56` and `1.234` in German, `1,234` in
 *   English, `1 234,56` in French (any space, a no-break space, or a narrow one, for a locale grouping with one). Text
 *   the plain reading would read the same is left to it, so `12.5` in English is plain; and a German `1.5`, not grouped
 *   in threes, is plain too.
 * - **Grouped text is the locale's**, though a plain reading would take it too: a German spreadsheet's `1.234` is one
 *   thousand two hundred thirty-four, which a German reader means, never one point two three four.
 * - **A sign** in front, `-`, `+`, or the minus sign `Intl` writes (`−`). No exponent, currency, or percent.
 */
fun localeNumberText(text: String, marks: NumberMarks): String? {
    val t = text.trim()
    if (t.isEmpty()) return null
    var i = 0
    val sign = when (t[0]) {
        '-', '\u2212' -> { i++; "-" }
        '+' -> { i++; "" }
        else -> ""
    }
    val spaceGroup = marks.group?.let { it.isWhitespace() || it == '\u00A0' || it == '\u202F' } == true
    fun isGroup(c: Char) = if (spaceGroup) c == ' ' || c == '\u00A0' || c == '\u202F' else c == marks.group
    val whole = StringBuilder()
    var groups = 0
    var run = 0
    while (i < t.length && (t[i] in '0'..'9' || isGroup(t[i]))) {
        if (isGroup(t[i])) {
            // A group follows one to three digits at first, and exactly three after.
            if (run == 0 || (groups > 0 && run != 3) || run > 3) return null
            groups++
            run = 0
        } else {
            whole.append(t[i])
            run++
        }
        i++
    }
    if (whole.isEmpty() || (groups > 0 && run != 3)) return null
    var fraction = ""
    var localDecimal = false
    if (i < t.length && t[i] == marks.decimal) {
        i++
        val start = i
        while (i < t.length && t[i] in '0'..'9') i++
        if (i == start) return null
        fraction = t.substring(start, i)
        localDecimal = marks.decimal != '.'
    }
    if (i != t.length) return null
    // Nothing of the locale's own: the plain reading's to judge.
    if (groups == 0 && !localDecimal) return null
    return sign + whole + if (fraction.isEmpty()) "" else ".$fraction"
}

/**
 * The marks [locale] writes a number with (issue #1959), as `Intl.NumberFormat` writes one -- or null for a locale it
 * does not know, or one that writes no decimal mark. Pure over its argument (it reads `Intl`), and covered under
 * `jsNodeTest`.
 */
@Suppress("UNUSED_PARAMETER")
fun numberMarksOf(locale: String): NumberMarks? {
    val parts = try {
        // Made first, then used: `js()` reads `new X(...).method(...)` as a constructor of `X(...).method`.
        val format: dynamic = js("new Intl.NumberFormat(locale)")
        format.formatToParts(1234567.5).unsafeCast<Array<dynamic>>()
    } catch (_: Throwable) {
        return null
    }
    fun mark(type: String): Char? {
        val part: dynamic = parts.firstOrNull { it.type == type } ?: return null
        return (part.value as String).firstOrNull()
    }
    val decimal = mark("decimal") ?: return null
    return NumberMarks(decimal, mark("group"))
}

/** The browser's locale's number marks ([numberMarksOf] of `navigator.language`), or null without one. */
fun browserNumberMarks(): NumberMarks? =
    (js("(typeof navigator !== 'undefined' && navigator.language) || ''") as String).takeIf { it.isNotEmpty() }?.let { numberMarksOf(it) }

/**
 * [text] as a bare date and time (issue #1958) -- `yyyy-MM-dd HH:mm`, a `T` for the space, seconds or not, no zone --
 * as the picker's wall clock, `yyyy-MM-ddTHH:mm:ss`; null for anything else, a moment that says its zone among them.
 */
fun localWallOrNull(text: String): String? {
    val m = localWallPattern.matchEntire(text.trim()) ?: return null
    return "${m.groupValues[1]}T${m.groupValues[2]}${m.groupValues[3].ifEmpty { ":00" }}"
}

private val localWallPattern = Regex("""^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2})(:\d{2})?$""")

/**
 * The cells of [changes] set, each to its stored text ([gridCellText]), and each row they touch checked again. Cells
 * past the grid, and a computed column's (issue #1952) -- an edit, a clear, a paste, a toggle -- are ignored. In a row, a
 * column whose choices follow another (issue #2169) is set after it, so a label pasted beside a new section is that
 * section's; and a label entered before its section was, still text, is stored as the value once the section makes it one.
 * Dirty when any cell changed.
 */
fun GridState.setCells(changes: Map<GridCell, String>, localeNumbers: Boolean = true): GridState {
    if (changes.isEmpty()) return this
    val byRow = changes.entries.groupBy { it.key.row }
    var changed = false
    val next = rows.mapIndexed { r, row ->
        val edits = byRow[r] ?: return@mapIndexed row
        val cells = row.cells.toMutableList()
        for ((cell, text) in edits.sortedBy { columns.getOrNull(it.key.col)?.followDepth(columns) ?: 0 }) {
            val column = columns.getOrNull(cell.col)?.takeIf { !it.isComputed } ?: continue
            val stored = gridCellText(
                text, column, zone, cells[cell.col], numberMarks?.takeIf { localeNumbers }, column.choicesInRow(columns, cells),
            )
            if (cells[cell.col] != stored) {
                cells[cell.col] = stored
                changed = true
            }
        }
        if (cells != row.cells) {
            val edited = edits.map { it.key.col }.toSet()
            val waiting = columns.indices.filter { c ->
                columns[c].type.optionsBy != null && c !in edited && cells[c].isNotBlank() && !columns[c].holdsValues(cells[c])
            }
            for (c in waiting.sortedBy { columns[it].followDepth(columns) }) {
                cells[c] = canonicalText(cells[c], columns[c], columns[c].choicesInRow(columns, cells))
            }
        }
        if (cells == row.cells) row else gridRow(row.id, cells, rowType, columns)
    }
    return if (changed) copy(rows = next, dirty = true) else this
}

/**
 * An empty row added after row [after] -- the cursor's when not given -- or at the end when there is none, while the grid
 * may hold another ([GridState.canAddRow]). The cursor goes to it.
 */
fun GridState.addRow(after: Int? = null): GridState {
    if (!canAddRow) return this
    val at = ((after ?: active?.row ?: (rows.size - 1)) + 1).coerceIn(0, rows.size)
    val row = gridRow(nextId, List(columns.size) { "" }, rowType, columns)
    val next = rows.toMutableList().apply { add(at, row) }
    val cell = if (columns.isEmpty()) null else GridCell(at, active?.col ?: 0)
    // A row added under a quick filter shows (issue #1964), though it matches nothing yet.
    return copy(
        rows = next, active = cell, anchor = cell, editing = null, dirty = true, nextId = nextId + 1, filtered = filtered?.plus(nextId),
    )
}

/** The selected rows removed -- every row the selection touches -- and the cursor kept where it was, or the row above. */
fun GridState.removeRows(): GridState {
    val block = selection ?: return this
    // Under a quick filter (issue #1964), the shown rows of the selection only: a hidden row is never removed unseen.
    val removed = selectedRows(block).toSet()
    if (removed.isEmpty()) return this
    val next = rows.filterIndexed { r, _ -> r !in removed }
    val kept = copy(rows = next, editing = null, dirty = true)
    // The cursor on the shown row now where the first removed was, else the last shown one; none when none is shown.
    val shown = kept.shownRows
    val row = shown.firstOrNull { it >= block.top } ?: shown.lastOrNull()
    val cell = if (row == null || columns.isEmpty()) null else GridCell(row, block.left)
    return kept.copy(active = cell, anchor = cell)
}

/** What [GridState.duplicateRows] made: the grid, and how many of the selected rows' copies did not fit. */
class GridDuplicate(val state: GridState, val droppedRows: Int)

/**
 * The selected rows duplicated (issue #1961, Ctrl+Shift+D): every row the selection touches copied, in order, as a block
 * just after the last of them -- rows 2 and 3 become 2, 3, 2, 3 -- each copy a new row checked as any is. The copies are
 * then selected over the columns the selection had, the cursor on the first, so the next step -- a new day typed, a
 * column filled down -- reaches all of them. Held to the field's row limit: the copies that do not fit are left out and
 * counted ([GridDuplicate.droppedRows]), and when none fits nothing changes. A table with a primary key repeats it in the
 * copies, which the problem list then marks, as a typed repeat: the person changes the day or the key. A header's sort
 * arrow ([GridState.sort]) is cleared when several rows are copied, since a block after a block leaves that order; one
 * row's copy sits beside its equal, so the order holds and the arrow stays. An open edit is committed first.
 */
fun GridState.duplicateRows(): GridDuplicate {
    val g = committed()
    val block = g.selection ?: return GridDuplicate(g, 0)
    // Under a quick filter (issue #1964), the shown rows of the selection only, the copies after the last of them.
    val selectedAt = g.selectedRows(block)
    if (selectedAt.isEmpty()) return GridDuplicate(g, 0)
    val selected = selectedAt.map { g.rows[it] }
    val fits = selected.take((g.maxRows - g.rows.size).coerceAtLeast(0))
    val dropped = selected.size - fits.size
    if (fits.isEmpty()) return GridDuplicate(g, dropped)
    val copies = fits.mapIndexed { i, row -> gridRow(g.nextId + i, row.cells, g.rowType, g.columns) }
    val first = selectedAt.last() + 1
    val next = g.rows.toMutableList().apply { addAll(first, copies) }
    val state = g.copy(
        rows = next,
        active = GridCell(first, block.left),
        anchor = GridCell(first + copies.size - 1, block.right),
        editing = null,
        dirty = true,
        nextId = g.nextId + copies.size,
        sort = if (copies.size > 1) null else g.sort,
        // The copies show under a quick filter, as every row added does.
        filtered = g.filtered?.plus(copies.map { it.id }),
    )
    return GridDuplicate(state, dropped)
}

/**
 * The selected rows moved [delta] places (issue #1962, Alt+↑ and Alt+↓): every row the selection touches, as a block,
 * the rows it passes closing up behind it -- so lines are put in the order a person wants without sorting by a column.
 * The cursor and the selection go with the rows. A move past either end changes nothing (an open edit is still
 * committed), and so does any move while a quick filter hides rows (issue #1964), since it would pass rows not shown.
 * The header's sort arrow ([GridState.sort]) is cleared, since the order is no longer that sort's; undo brings both
 * back.
 */
fun GridState.moveRows(delta: Int): GridState {
    val g = committed()
    // Off under a quick filter (issue #1964): a move would pass rows the person cannot see.
    if (g.filtered != null) return g
    val block = g.selection ?: return g
    if (delta == 0 || block.top + delta < 0 || block.bottom + delta >= g.rows.size) return g
    val moving = g.rows.subList(block.top, block.bottom + 1)
    val next = g.rows.filterIndexed { r, _ -> r !in block.top..block.bottom }.toMutableList()
    next.addAll(block.top + delta, moving)
    fun moved(cell: GridCell?) = cell?.let { GridCell(it.row + delta, it.col) }
    return g.copy(rows = next, active = moved(g.active), anchor = moved(g.anchor ?: g.active), editing = null, dirty = true, sort = null)
}

/** What a duplicate that did not fit says: how many copies were left out, and why. */
fun duplicateDroppedText(dropped: Int, maxRows: Int): String? = when (dropped) {
    0 -> null
    1 -> "1 copy did not fit: this field holds at most $maxRows rows."
    else -> "$dropped copies did not fit: this field holds at most $maxRows rows."
}

/** Whether a key on the grid duplicates the selected rows (issue #1961): Ctrl+Shift+D, or ⌘⇧D on a Mac. */
fun isDuplicateRowsKey(key: String, shift: Boolean, ctrl: Boolean): Boolean = ctrl && shift && (key == "d" || key == "D")

/**
 * Whether [cells], a pasted row, is a header: each cell names, in order, a column -- by its name or its label, ignoring
 * case and the spaces around it -- and at least one cell is not empty.
 */
fun isHeaderRow(cells: List<String>, columns: List<TableColumn>, fromCol: Int): Boolean =
    cells.any { it.isNotBlank() } && cells.withIndex().all { (i, cell) ->
        val column = columns.getOrNull(fromCol + i) ?: return@all true
        val text = cell.trim()
        text.isEmpty() || text.equals(column.name, ignoreCase = true) || text.equals(column.label, ignoreCase = true)
    }

/**
 * [text] -- a spreadsheet's clipboard, tab-separated -- pasted from the top left of the selection: each row into a grid
 * row, rows added as needed while the grid may hold them, columns past the grid's last dropped, and a first row that
 * names the columns ([isHeaderRow]) skipped. The text is read by the kernel's codec, lenient about quotes
 * ([Csv.parse]): a spreadsheet quotes a cell holding a line break, but leaves `5" screen` as typed. Nothing at all
 * changes nothing; a single value fills only the cursor's cell. The cursor and selection then cover what was pasted,
 * and the outcome says how many rows did not fit ([GridPaste.droppedRows]) -- or, for text the codec refuses (a control
 * character, a cell too long), why nothing was pasted ([GridPaste.refusal]), rather than letting in what a save's
 * upload would then refuse.
 */
fun GridState.paste(text: String, plainNumbers: Boolean = false): GridPaste {
    if (columns.isEmpty()) return GridPaste(this, 0)
    val parsed = Csv.parse(text, CSVT.tab, header = false, lenientQuotes = true)
    if (!parsed.ok) return GridPaste(this, 0, "Nothing was pasted. ${parsed.problems.first().message}")
    val start = selection?.let { GridCell(it.top, it.left) } ?: GridCell(rows.size, 0)
    val lines = parsed.rows.let { if (it.isNotEmpty() && isHeaderRow(it.first(), columns, start.col)) it.drop(1) else it }
    if (lines.isEmpty()) return GridPaste(this, 0)
    var state = this
    // The rows pasted into: the shown rows from the cursor's on -- every row, with no quick filter (issue #1964) -- then
    // rows added at the end for the lines left over, as many as the grid may hold.
    val targets = state.shownRows.filter { it >= start.row }.toMutableList()
    while (targets.size < lines.size && state.canAddRow) {
        state = state.addRow(after = state.rows.size - 1)
        targets.add(state.rows.size - 1)
    }
    val changes = LinkedHashMap<GridCell, String>()
    lines.forEachIndexed { i, cells ->
        val r = targets.getOrNull(i) ?: return@forEachIndexed
        cells.forEachIndexed { j, cell ->
            val c = start.col + j
            if (c < columns.size) changes[GridCell(r, c)] = cell
        }
    }
    val pasted = state.setCells(changes, localeNumbers = !plainNumbers).copy(editing = null)
    // A computed column a pasted value fell in: left as it is, and said (issue #1952).
    val skipped = lines.flatMap { cells ->
        cells.withIndex().mapNotNull { (j, cell) -> columns.getOrNull(start.col + j)?.takeIf { it.isComputed && cell.isNotBlank() } }
    }.distinct().map { it.label }
    val lastRow = targets.getOrNull(minOf(lines.size, targets.size) - 1) ?: return GridPaste(pasted, lines.size, skippedComputed = skipped)
    val lastCol = minOf(start.col + lines.maxOf { it.size }, columns.size) - 1
    val dropped = (lines.size - targets.size).coerceAtLeast(0)
    return GridPaste(pasted.copy(active = GridCell(lastRow, lastCol), anchor = start), dropped, skippedComputed = skipped)
}

/** Whether a file's rows take the place of the grid's or follow them (issue #1955). */
@Suppress("EnumEntryName")
enum class GridLoadMode { replace, append }

/**
 * A file's load ([GridState.loadFile]): the grid after it, how many of the file's rows did not fit -- past the most rows
 * the field holds -- which the grid says, as a paste's, whether the file was [cut] short at the most rows a table's file
 * holds ([CSVT.maxRows], so more were never read), and, for a file that is not a table this grid reads, the [refusal] it
 * shows, nothing loaded.
 */
class GridFileLoad(val state: GridState, val droppedRows: Int, val refusal: String? = null, val cut: Boolean = false)

/**
 * Whether this parse stopped at the most rows a table's file holds ([CSVT.maxRows]): its rows are then the first of the
 * file's, which a load takes as far as they fit, as it takes a shorter file's.
 */
val CsvParsed.cutShort: Boolean get() = problems.any { it.error == CsvError.tooManyRows }

/** How many rows [parsed] has, in words: "more than 5000 rows" for one [cutShort]. */
fun fileRowCountText(parsed: CsvParsed): String =
    if (parsed.cutShort) "more than ${CSVT.maxRows} rows" else tableRowCountText(parsed.rows.size)

/**
 * Why [parsed], a picked file read as CSV with its header ([Csv.parse], [Csv.parseBytes]), cannot be loaded into this
 * grid, or null when it can: what the codec found -- not UTF-8, a quote out of place, a ragged row, a cell too long --
 * or what the header leaves out or names wrongly, by the rule a save reads a table by ([tableHeaderProblems]). The same
 * words an upload of the file would be refused with, the first [GRIDK.loadProblemsShown] of them and how many more. A
 * file only too long is not refused ([cutShort]): its rows load as far as they fit.
 */
fun GridState.fileProblem(parsed: CsvParsed): String? {
    val problems = parsed.problems.filter { it.error != CsvError.tooManyRows }.map { it.message }
        .ifEmpty { tableHeaderProblems(columns, parsed.header) }
    if (problems.isEmpty()) return null
    val more = problems.size - GRIDK.loadProblemsShown
    val rest = when {
        more <= 0 -> ""
        more == 1 -> " There is 1 more problem like these."
        else -> " There are $more more problems like these."
    }
    return "Nothing was loaded. ${problems.take(GRIDK.loadProblemsShown).joinToString(" ")}$rest"
}

/**
 * [parsed], a picked CSV file (issue #1955), loaded into the grid: its rows matched to the columns by its header, in any
 * order, as a save reads a table -- a column it leaves out empty -- and each cell stored as a typed one is
 * ([canonicalText]: a choice by its label read as its value). With [GridLoadMode.replace] they take the place of the
 * grid's rows; with [GridLoadMode.append] they follow them. Rows past the most the field holds are left out and counted
 * ([GridFileLoad.droppedRows]); a row whose cells do not fit their columns is loaded anyway, its problems marked, to be
 * fixed in place -- the grid's checks stop a save. An open edit is committed first; the cursor and selection then cover
 * what was loaded, and the header's sort arrow goes, the rows no longer in its order. Like any change, it is saved with
 * the form, and undo takes it back. A file the grid cannot read ([fileProblem]) loads nothing and says why.
 */
fun GridState.loadFile(parsed: CsvParsed, mode: GridLoadMode): GridFileLoad {
    fileProblem(parsed)?.let { return GridFileLoad(this, 0, it) }
    val g = committed()
    val at = parsed.header.map { name -> columns.indexOfFirst { it.name == name } }
    val kept = if (mode == GridLoadMode.append) g.rows else emptyList()
    val taken = parsed.rows.take((maxRows - kept.size).coerceAtLeast(0))
    val dropped = parsed.rows.size - taken.size
    // Nothing loaded and nothing taken away: an empty file appended, or loaded into an empty grid.
    if (taken.isEmpty() && kept.size == g.rows.size) return GridFileLoad(g, dropped, cut = parsed.cutShort)
    val added = taken.mapIndexed { i, cells ->
        val ordered = MutableList(columns.size) { "" }
        // A column whose choices follow another after it (issue #2169), as a paste sets them ([setCells]).
        val placed = cells.mapIndexedNotNull { j, cell -> at.getOrNull(j)?.takeIf { it >= 0 }?.let { it to cell } }
        for ((c, cell) in placed.sortedBy { (c, _) -> columns[c].followDepth(columns) }) {
            // A file's numbers are plain, as a table's file holds them -- a download of this grid's among them -- so
            // the locale's marks (issue #1959) are not read here: a German browser would make a plain 1.234 a thousand.
            ordered[c] = gridCellText(cell, columns[c], zone, choices = columns[c].choicesInRow(columns, ordered))
        }
        gridRow(g.nextId + i, ordered, rowType, columns)
    }
    val first = kept.size
    val anchor = if (added.isEmpty() || columns.isEmpty()) null else GridCell(first, 0)
    val active = anchor?.let { GridCell(first + added.size - 1, columns.size - 1) }
    val loaded = g.copy(
        rows = kept + added, active = active, anchor = anchor, editing = null, dirty = true, nextId = g.nextId + added.size,
        // A file's rows are not the filter's to hide (issue #1964): a load clears it, so all of them are seen.
        sort = null, filter = "", filtered = null,
    )
    return GridFileLoad(loaded, dropped, cut = parsed.cutShort)
}

/**
 * Why a picked file of [size] bytes is not read into a grid (issue #1955), or null: larger than [limit], the most a save's
 * upload of this field's table takes -- the field's own `g-fileMaxSize` within a table's file's ([FileKinds.csv],
 * `fileSizeLimit`), or a table's file's for a list -- which that upload would refuse too.
 */
fun csvFileSizeProblem(size: Long, limit: Long = FileKinds.csv.maxSize): String? = limit.takeIf { size > it }?.let {
    "Nothing was loaded. This file is ${byteSizeText(size)}; this table's file may be at most ${byteSizeText(it)}."
}

/**
 * What a load says it did (issue #1955): how many of the file [name]'s rows it put in the grid, and any left out -- or,
 * for a file [cut] short at the most rows a table's file holds, that the rest were not read.
 */
fun loadDoneText(name: String, loaded: Int, dropped: Int, maxRows: Int, cut: Boolean = false): String =
    listOfNotNull(
        "Loaded ${tableRowCountText(loaded)} from $name.",
        if (cut) "The file has more than ${CSVT.maxRows} rows, the most a table's file holds; the rest were not loaded."
        else loadDroppedText(dropped, maxRows),
    ).joinToString(" ")

/** What a load that did not fit says: how many of the file's rows were left out, and why. */
fun loadDroppedText(dropped: Int, maxRows: Int): String? = when (dropped) {
    0 -> null
    1 -> "1 row of the file did not fit: this field holds at most $maxRows rows."
    else -> "$dropped rows of the file did not fit: this field holds at most $maxRows rows."
}

/**
 * Why [column], a computed column, is not typed into (issue #1952): what it is worked out from, its inputs named by their
 * labels in the order the columns are -- "Amount is worked out from Quantity and Unit price: change those instead."
 */
fun computedColumnMessage(column: TableColumn, columns: List<TableColumn>): String {
    val paths = column.computed?.paths ?: return "${column.label} is worked out, not typed into."
    val read = (paths.required + paths.optional).map { it.substringBefore('.').substringBefore('[') }.toSet()
    val inputs = columns.filter { it.name in read }.map { it.label }
    if (inputs.isEmpty()) return "${column.label} is worked out, not typed into."
    val named = when (inputs.size) {
        1 -> inputs.single()
        2 -> "${inputs[0]} and ${inputs[1]}"
        else -> inputs.dropLast(1).joinToString(", ") + ", and " + inputs.last()
    }
    return "${column.label} is worked out from $named: change ${if (inputs.size == 1) "that" else "those"} instead."
}

/**
 * What [key] on the grid, no cell being edited, would do to a computed cell (issue #1952) -- an edit, a toggle, or a
 * clear that reaches nothing else -- refused, with why ([computedColumnMessage]); null for a key that edits nothing, or
 * reaches a cell a person types into. A clear of a selection holding typed cells too clears those, so it is not refused.
 */
fun GridState.refusalOfKey(key: String, ctrl: Boolean): GridRefusal? {
    if (editing != null) return null
    val at = active ?: return null
    val clears = key == "Delete" || key == "Backspace"
    val edits = key == "Enter" || key == "F2" || key == " " || (key.length == 1 && !ctrl)
    if (!clears && !edits) return null
    val block = if (clears) selection ?: return null else GridBlock(at.row, at.col, at.row, at.col)
    if ((block.left..block.right).any { columns.getOrNull(it)?.isComputed != true }) return null
    return GridRefusal(at, computedColumnMessage(columns[at.col], columns))
}

/** A double-click on [cell] refused when it is a computed column's (issue #1952): why; else null. */
fun GridState.refusalAt(cell: GridCell): GridRefusal? =
    columns.getOrNull(cell.col)?.takeIf { it.isComputed }?.let { GridRefusal(cell, computedColumnMessage(it, columns)) }

/** What a paste says of the computed columns it skipped ([GridPaste.skippedComputed]), or null when it skipped none. */
fun pasteSkippedText(labels: List<String>): String? = when (labels.size) {
    0 -> null
    1 -> "${labels.single()} is worked out, so its pasted values were skipped."
    else -> "${labels.dropLast(1).joinToString(", ")} and ${labels.last()} are worked out, so their pasted values were skipped."
}

/** The selected block's text, tab-separated, as a spreadsheet takes a paste: what Copy puts on the clipboard. */
fun GridState.copyText(): String {
    val block = selection ?: return ""
    val lines = selectedRows(block).map { r -> (block.left..block.right).map { c -> text(GridCell(r, c)) } }
    return Csv.write(lines, CSVT.tab, bom = false)
}

/** The rows as their values, by column name, as a summary reads them: each row's kept [GridRow.typed]. */
fun GridState.typedRows(): List<Map<String, Any?>> = rows.map { it.typed }

/**
 * Each column's summary for the grid's footer: [combines] by column name -- a column not named gets its default
 * ([TableSummary.defaultFor]) -- computed by the kernel ([TableSummary.summarize]), as a save stores one; and for a
 * column of several choices to a cell (issue #2011), how many rows hold each ([TableSummary.perChoice]). Null where there
 * is nothing to sum up.
 */
fun GridState.summaries(combines: Map<String, ReportCombine> = emptyMap()): Map<String, Any?> {
    val typed = typedRows()
    return columns.associate { column ->
        // Several choices to a cell (issue #2011): how many rows hold each, which says more than a count of any.
        if (column.multiple) return@associate column.name to TableSummary.perChoice(typed, column, columns)
        val combine = combines[column.name]?.takeIf { TableSummary.allows(column, it) } ?: TableSummary.defaultFor(column)
        column.name to TableSummary.summarize(typed, column, combine)
    }
}

/**
 * Every problem of the grid, in order -- each row's, then each repeat of the row type's key -- at most [limit] of them:
 * the list under the grid, whose first is where a save that cannot go sends the cursor.
 */
fun GridState.problems(limit: Int = 10): List<GridProblem> {
    val out = ArrayList<GridProblem>()
    rows.forEachIndexed { r, row ->
        for ((c, message) in row.problems) {
            if (out.size >= limit) return out
            out.add(GridProblem(GridCell(r, c), "Row ${r + 1}, ${columns[c].label}: $message"))
        }
    }
    val key = rowType.primaryKey
    if (key.isNotEmpty()) {
        val seen = HashMap<String, Int>()
        rows.forEachIndexed { r, row ->
            if (row.problems.isNotEmpty()) return@forEachIndexed
            val k = key.joinToString("|") { uniquenessKey(row.typed[it]) }
            val first = seen[k]
            if (first == null) {
                seen[k] = r
            } else if (out.size < limit) {
                val labels = key.map { name -> columns.firstOrNull { it.name == name }?.label ?: name }
                out.add(GridProblem(GridCell(r, 0), "Row ${r + 1} repeats row ${first + 1}'s ${labels.joinToString(", ")}, which tell rows apart."))
            }
        }
    }
    return out
}

/**
 * What the form's validator -- or a save the server refused -- found below a list edited as a grid (issue #1953), [base]
 * the list's path: [failures] as the grid's problems, each placed in its row and column ("Row 2, Quantity: ..."), with
 * those the grid already marks left out, since it checks each row by the same validator. A failure about a whole row
 * is left out when the grid marks anything in that row, and so is a key repeated across rows, which the grid says itself
 * ([problems]); one at no row is the list's own, which its field shows.
 */
fun GridState.placedFailures(base: String, failures: List<SchFailure>): List<GridProblem> = failures.mapNotNull { failure ->
    if (!failure.path.startsWith("$base[")) return@mapNotNull null
    if (failure.code == SchFailCode.duplicateItem && rowType.primaryKey.isNotEmpty()) return@mapNotNull null
    val placed = elementPathRegex.find(failure.path.substring(base.length)) ?: return@mapNotNull null
    val r = placed.groupValues[1].toInt()
    val c = columns.indexOfFirst { it.name == placed.groupValues[2] }
    val row = rows.getOrNull(r)
    if (row != null && (if (c >= 0) c in row.problems else row.problems.isNotEmpty())) return@mapNotNull null
    val message = failure.userMessage ?: failure.message
    val where = "Row ${r + 1}" + (columns.getOrNull(c)?.let { ", ${it.label}" } ?: "")
    GridProblem(if (row != null) GridCell(r, maxOf(c, 0)) else null, "$where: $message")
}

/** An element's index and, when there is one, the field below it: `[2].quantity`. */
private val elementPathRegex = Regex("""^\[(\d+)\](?:\.([^.\[\]]+))?""")

/** The grid as its table's CSV, as a save stores it ([writeTable]): a header of the column names, then each row's cells. */
fun GridState.csvText(): String = writeTable(rowType, rows.map { it.cells })

/**
 * Whether a key event is a **Ctrl (or Command) chord** to the grid: Ctrl or Command held -- but not AltGr, which a
 * Windows browser reports as Ctrl and Alt together, and with which a layout types characters (`€` is AltGr+E on a
 * German keyboard, `@` AltGr+Q). Such a character is typed into the cell, as any other is, rather than taken for a
 * shortcut and dropped.
 */
fun gridChordCtrl(ctrlKey: Boolean, metaKey: Boolean, altKey: Boolean): Boolean = metaKey || (ctrlKey && !altKey)

/** The grid's keyboard numbers (issue #1885). Each name matches its value. */
@Suppress("ConstPropertyName")
object GRIDK {
    /** How many rows Page Up and Page Down move. */
    const val pageRows = 20

    /** How long a refused edit's pop-up stays at a computed cell (issue #1952), unless the next key takes it first. */
    const val refusalShownMs = 4000L

    /** How many changes the grid can take back (issue #1954): the oldest goes once there are more. */
    const val historyLimit = 50

    /** How many of a refused file's problems the grid says (issue #1955), before how many more there are. */
    const val loadProblemsShown = 2

    /** How long a wall clock is to the minute, `yyyy-MM-ddTHH:mm` (issue #1958): what a picker's box shows. */
    const val wallMinuteLength = 16

    /** How many rows a table has before it offers its quick filter (issue #1964): a filter is for a long table. */
    const val filterFromRows = 10

    /** How many of a column's choices its header's tooltip names (issue #1965), before how many more there are. */
    const val titleChoices = 20

    /** How long the pointer rests on a column's header before its tooltip shows (issue #1965), in seconds: antd's unit. */
    const val tipDelaySeconds = 0.3
}

/**
 * Whether [cells], a row's cells under [columns], match a quick filter's [needle] (issue #1964): any cell whose text as
 * the table shows it ([tableCellText] -- a choice's label, Yes or No, a moment in the client's zone) holds the needle,
 * case ignored. An empty needle matches every row.
 */
fun rowMatchesFilter(cells: List<String>, columns: List<TableColumn>, needle: String): Boolean {
    val wanted = needle.trim().lowercase()
    if (wanted.isEmpty()) return true
    return cells.indices.any { c ->
        columns.getOrNull(c)?.let { tableCellText(cells[c], it, it.choicesInRow(columns, cells)).lowercase().contains(wanted) } == true
    }
}

/**
 * The grid with a quick filter of [text] (issue #1964): the rows it shows are picked now -- those that match
 * ([rowMatchesFilter]) -- and stay picked until the text changes, so an edit never hides the row being edited; rows
 * added later show as well. It is a view, not a change: the rows are as they were, and nothing is recorded to undo.
 * The cursor stays on a shown row (the first, when its own is hidden, and none when nothing matches). Blank text
 * clears the filter, the cursor kept, or on the first cell when it had none.
 */
fun GridState.withFilter(text: String): GridState {
    val g = committed()
    if (text.isBlank()) {
        val cell = g.active ?: if (g.rows.isEmpty() || g.columns.isEmpty()) null else GridCell(0, 0)
        return g.copy(filter = "", filtered = null, active = cell, anchor = if (cell == g.active) g.anchor else cell)
    }
    val ids = g.rows.filter { rowMatchesFilter(it.cells, g.columns, text) }.map { it.id }.toSet()
    val picked = g.copy(filter = text, filtered = ids)
    val at = g.active
    if (at != null && picked.isShown(at.row)) return picked.copy(anchor = g.anchor?.takeIf { picked.isShown(it.row) } ?: at)
    val first = picked.shownRows.firstOrNull()
    val cell = if (first == null || g.columns.isEmpty()) null else GridCell(first, at?.col ?: 0)
    return picked.copy(active = cell, anchor = cell)
}

/** The grid with [cell] in view (issue #1964): as it is, unless the quick filter hides its row, when the filter is cleared. */
fun GridState.showing(cell: GridCell): GridState = if (isShown(cell.row)) this else withFilter("")

/**
 * [this] -- a state undo or redo brings back -- under [current]'s quick filter (issue #1964): the filter is a view, not
 * part of a change, so stepping through changes keeps it as it is. The rows it shows are [current]'s, and those
 * [this] has that [current] does not -- a row a redo brings back -- show too, as a row added does; and so do the rows
 * of the cursor and anchor it returns to, which the change was made at: an undo never leaves the cursor, and the next
 * key typed, on a row nobody can see.
 */
fun GridState.keepingFilterOf(current: GridState): GridState {
    val shown = current.filtered ?: return copy(filter = "", filtered = null)
    val known = current.rows.map { it.id }.toSet()
    val added = rows.map { it.id }.filter { it !in known }
    val atCursor = listOfNotNull(active, anchor).mapNotNull { rows.getOrNull(it.row)?.id }
    return copy(filter = current.filter, filtered = shown + added + atCursor)
}

/**
 * What a table under a quick filter (issue #1964) says of its rows: how many of them are shown, and that its footer's
 * summaries are of every row, which a save stores -- "12 of 180 rows shown · totals are of all 180". Null with no
 * filter.
 */
fun filterCountText(shown: Int, total: Int, filtering: Boolean): String? =
    if (!filtering) null else "$shown of $total rows shown · totals are of all $total"

/** This grid, its field's table saved as [fileId]: the new base, with nothing unsaved. */
fun GridState.savedAs(fileId: String): GridState =
    GridState(rowType, columns, rows, active, anchor, null, false, fileId, maxRows, nextId, sort, zone, numberMarks)

/**
 * This grid on a new base file, [fileId], holding [uploaded] -- the rows the save sent -- its unsaved rows kept: rows
 * typed while the save went up. Rows other than those sent are unsaved however the grid came by them: an undo during the
 * upload (issue #1954) can return to rows as loaded, which were not unsaved against the old base and are against the new.
 */
fun GridState.rebasedOn(fileId: String, uploaded: List<GridRow>): GridState =
    GridState(rowType, columns, rows, active, anchor, editing, dirty || rows !== uploaded, fileId, maxRows, nextId, sort, zone, numberMarks)

/** The active cell's yes or no turned the other way, when its column is a yes or no; an empty one becomes yes. */
fun GridState.toggleBoolean(): GridState {
    val at = active ?: return this
    val column = columns.getOrNull(at.col) ?: return this
    if (column.kind != ReportKind.boolean) return this
    val now = typedCell(text(at), column).value as? Boolean
    return setCells(mapOf(at to (now != true).toString()))
}

/**
 * A key pressed on the grid while no cell is edited, as `KeyboardEvent.key` names it, or null when the grid does not
 * take it -- a Tab among them, which leaves the grid, its one stop in the page's order:
 *
 * - the arrows move the cursor, and with Shift stretch the selection;
 * - Home and End go to the row's first and last cell, and with Ctrl (or ⌘) to the grid's; Page Up and Page Down move
 *   [GRIDK.pageRows] rows;
 * - Enter and F2 edit the cell, and a character typed starts an edit with it, replacing what was there;
 * - Delete and Backspace empty the selection; Space turns a yes or no the other way;
 * - Ctrl+D (⌘D) fills down and Ctrl+R (⌘R) fills right ([fillDown], [fillRight], issue #1960) -- taken from the
 *   browser, which would otherwise bookmark the page or reload it. Ctrl+Shift+R (a hard reload) stays the browser's;
 *   Ctrl+Shift+D duplicates the selected rows (issue #1961), which the grid takes before this, for the note a duplicate
 *   that did not fit gives ([isDuplicateRowsKey], [duplicateRows]);
 * - Alt+↑ and Alt+↓ (⌥↑ and ⌥↓ on a Mac) move the selected rows a place up or down ([moveRows], issue #1962), and
 *   Alt+← and Alt+→ are left to the browser, whose Back and Forward they are on Windows and Linux.
 *
 * [ctrl] is a chord's Ctrl or Command ([gridChordCtrl]), never AltGr, whose characters are typed; [alt] is Alt (a Mac's
 * Option) held alone -- the caller leaves it false with Ctrl or ⌘ -- which moves rows with an arrow up or down, leaves
 * an arrow left or right to the browser, and is ignored with any other key.
 */
fun GridState.onGridKey(key: String, shift: Boolean, ctrl: Boolean, alt: Boolean = false): GridState? {
    val at = active ?: return null
    fun go(cell: GridCell) = if (shift) extendTo(cell) else moveTo(cell)
    val movesRows = alt && !ctrl
    return when (key) {
        "ArrowUp" -> if (movesRows) moveRows(-1) else if (shift) extend(-1, 0) else move(-1, 0)
        "ArrowDown" -> if (movesRows) moveRows(1) else if (shift) extend(1, 0) else move(1, 0)
        "ArrowLeft" -> if (movesRows) null else if (shift) extend(0, -1) else move(0, -1)
        "ArrowRight" -> if (movesRows) null else if (shift) extend(0, 1) else move(0, 1)
        // The first and last shown rows, and a page of shown rows, under a quick filter (issue #1964).
        "Home" -> go(if (ctrl) GridCell(shownRows.firstOrNull() ?: 0, 0) else GridCell(at.row, 0))
        "End" -> go(if (ctrl) GridCell(shownRows.lastOrNull() ?: (rows.size - 1), columns.size - 1) else GridCell(at.row, columns.size - 1))
        "PageUp" -> go(GridCell(stepRow(at.row, -GRIDK.pageRows), at.col))
        "PageDown" -> go(GridCell(stepRow(at.row, GRIDK.pageRows), at.col))
        "Enter", "F2" -> startEdit()
        "Delete", "Backspace" -> clear()
        " " -> if (columns.getOrNull(at.col)?.kind == ReportKind.boolean) toggleBoolean() else startEdit(key)
        // Unshifted only: Ctrl+Shift+R (a hard reload) stays the browser's, and Ctrl+Shift+D duplicates rows, which the
        // grid takes before this (isDuplicateRowsKey) for what it says.
        "d", "D" -> if (!ctrl) startEdit(key) else if (!shift) fillDown() else null
        "r", "R" -> if (!ctrl) startEdit(key) else if (!shift) fillRight() else null
        else -> if (key.length == 1 && !ctrl) startEdit(key) else null
    }
}

/**
 * A key pressed in a cell's editor, or null when the editor keeps it (a character, an arrow within the text): Enter
 * commits and moves down -- adding a row on the last, while the grid may hold one -- and Shift+Enter up; Tab commits and
 * moves right, Shift+Tab left; Escape drops the edit.
 */
fun GridState.onEditorKey(key: String, shift: Boolean): GridState? = when (key) {
    "Enter" -> if (shift) commitEdit(dRow = -1) else commitEdit(dRow = 1, addRowAtEnd = true)
    "Tab" -> commitEdit(dCol = if (shift) -1 else 1)
    "Escape" -> cancelEdit()
    else -> null
}

/** The grid with its open edit committed where it is, or as it is when nothing is edited. */
fun GridState.committed(): GridState = if (editing != null) commitEdit() else this

/**
 * A click on [cell], with Shift held or not: an open edit is committed first -- clicking another cell is how a spreadsheet
 * finishes one -- then the cursor put there, or the selection stretched to it.
 */
fun GridState.clickCell(cell: GridCell, shift: Boolean): GridState =
    committed().let { if (shift) it.extendTo(cell) else it.moveTo(cell) }

/**
 * A click on row [row]'s number (issue #1989), with Shift held or not: an open edit committed, then the whole row
 * selected -- every column, the cursor on its first cell -- as a spreadsheet's row header selects one. With Shift, every
 * row from the selection's anchor to [row] is selected, whole, the cursor on [row]'s first cell. So a row to fill (Ctrl+D
 * from the row above), copy, or remove is one click, not Home then Shift+End.
 */
fun GridState.clickRowNumber(row: Int, shift: Boolean): GridState {
    val g = committed()
    if (g.columns.isEmpty() || row !in g.rows.indices) return g
    val last = g.columns.size - 1
    val from = if (shift) (g.anchor ?: g.active)?.row ?: row else row
    return g.copy(active = GridCell(row, 0), anchor = GridCell(from, last), editing = null)
}

/** A double click on [cell]: an open edit committed, then [cell] edited. */
fun GridState.openCell(cell: GridCell): GridState = committed().moveTo(cell).startEdit()

/**
 * Whether the grid holds what is not saved: a change committed ([GridState.dirty]), or an edit still open whose text is
 * not its cell's -- so Save is on before the click that commits it, which a disabled button would not take.
 */
val GridState.unsaved: Boolean get() = dirty || editing?.let { it.text != text(it.at) } == true

/** The sort a grid's header shows: the column sorted by, and whether from greatest to least. */
data class GridSort(val col: Int, val descending: Boolean)

/** The sort a click on column [col]'s header asks for, after [current]: ascending first, then the other way. */
fun nextSort(current: GridSort?, col: Int): GridSort =
    if (current?.col == col) GridSort(col, !current.descending) else GridSort(col, false)

/**
 * What a row sorts by in [column]: its typed value -- a choice by its label, so the order is the one a person reads, but
 * a number by the number (issue #2169), so episode 10 comes after 9 -- or null when the cell is empty or has a problem.
 */
private fun sortKey(row: GridRow, column: TableColumn, columns: List<TableColumn>): Any? {
    val value = row.typed[column.name] ?: return null
    if (value is Number) return value
    val options = column.choicesInRow(columns, row.cells) ?: return value
    // Several choices (issue #2011): by their labels, as the cell shows them.
    if (value is List<*>) return value.joinToString(", ") { v -> options.firstOrNull { it.value == v }?.label ?: v.toString() }
    return options.firstOrNull { it.value == value }?.label ?: value
}

/**
 * The rows sorted by column [col] (issue #1885), as a spreadsheet's Sort does: the table itself reordered, which the
 * form then saves, so a change of order is unsaved (undo or Reset table takes it back). Values compare by their kind, as
 * a report's do ([compareReportValues]) -- numbers by value, days in time, a choice by its label, text without regard to
 * case, no before yes -- and an empty cell, or one with a problem, goes last whichever way. Rows that compare equal keep
 * their order, so sorting by one column and then another groups by the second, ordered by the first. An open edit is
 * committed first; the cursor and the selection keep their places; the sort is the one the header's arrow shows
 * ([GridState.sort]), whether or not the rows moved.
 */
fun GridState.sortBy(col: Int, descending: Boolean): GridState {
    val column = columns.getOrNull(col) ?: return this
    val g = committed()
    val sorted = g.rows.sortedWith { a, b ->
        val ka = sortKey(a, column, columns)
        val kb = sortKey(b, column, columns)
        when {
            ka == null && kb == null -> 0
            ka == null -> 1
            kb == null -> -1
            descending -> compareReportValues(kb, ka)
            else -> compareReportValues(ka, kb)
        }
    }
    val moved = sorted.zip(g.rows).any { (a, b) -> a !== b }
    val asked = GridSort(col, descending)
    return if (moved) g.copy(rows = sorted, dirty = true, sort = asked) else g.copy(sort = asked)
}

/** The header's click on column [col]: the rows sorted the way [nextSort] asks after the last ([GridState.sort]). */
fun GridState.sortByHeader(col: Int): GridState = nextSort(sort, col).let { sortBy(it.col, it.descending) }

/**
 * The grid's undo history (issue #1954): the states its changes left behind ([past], the latest last) and those undo took
 * back ([future], the next to redo last), each at most [GRIDK.historyLimit]. A [GridState] is immutable, so a state is
 * kept whole -- rows not changed are shared with the states beside it, so a kept state costs a list, not a table.
 *
 * A change is what alters the rows ([record]): an edit, a clear, a paste, a toggle, a row added or removed, a sort.
 * Moving the cursor or the selection, and typing in a cell's editor, change nothing to take back. The grid starts a new
 * history whenever it loads -- its table's file or a list's value, a Reset -- and when a save makes its rows a new file.
 *
 * Theme: #DTABL.
 */
class GridHistory(val past: List<GridState> = emptyList(), val future: List<GridState> = emptyList()) {
    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()
}

/**
 * Where undo or redo leaves the grid: the [history] after it, and the [state] it returns to -- with that state's cursor
 * and selection, and no editor open.
 */
class GridStep(val history: GridHistory, val state: GridState)

/** A state as history keeps it: as it was, but with no editor open, which undo would otherwise reopen. */
private fun GridState.settled(): GridState = if (editing == null) this else copy(editing = null)

/**
 * The history after [before] became [after]: when the rows changed, [before] is kept to go back to -- the oldest dropped
 * past [GRIDK.historyLimit] -- and what undo had taken back is gone, as a new change in any editor ends its redo.
 * Anything else, a move or an edit's typing, leaves it as it was.
 */
fun GridHistory.record(before: GridState?, after: GridState?): GridHistory {
    if (before == null || after == null || after.rows === before.rows) return this
    return GridHistory((past + before.settled()).takeLast(GRIDK.historyLimit), emptyList())
}

/** The last change taken back from [current]: the grid as it was before it, and [current] kept to redo; null with none. */
fun GridHistory.undo(current: GridState): GridStep? {
    val back = past.lastOrNull() ?: return null
    return GridStep(GridHistory(past.dropLast(1), (future + current.settled()).takeLast(GRIDK.historyLimit)), back)
}

/** The last change undo took back, made again from [current]: null when there is none. */
fun GridHistory.redo(current: GridState): GridStep? {
    val again = future.lastOrNull() ?: return null
    return GridStep(GridHistory((past + current.settled()).takeLast(GRIDK.historyLimit), future.dropLast(1)), again)
}

/** Which way a key moves through the grid's history (issue #1954). */
@Suppress("EnumEntryName")
enum class GridHistoryMove { undo, redo }

/**
 * The history move [key] asks for on the grid, no cell being edited, or null: Ctrl+Z (⌘Z on a Mac, [ctrl] either) undoes,
 * and Ctrl+Shift+Z or Ctrl+Y redoes. In a cell's editor the keys are the text box's own, and never reach here.
 */
fun historyMoveOf(key: String, shift: Boolean, ctrl: Boolean): GridHistoryMove? {
    if (!ctrl) return null
    return when (key.lowercase()) {
        "z" -> if (shift) GridHistoryMove.redo else GridHistoryMove.undo
        "y" -> if (shift) null else GridHistoryMove.redo
        else -> null
    }
}

/** [move] made through this history from [current]: the step, or null when there is nothing that way. */
fun GridHistory.step(move: GridHistoryMove, current: GridState): GridStep? = when (move) {
    GridHistoryMove.undo -> undo(current)
    GridHistoryMove.redo -> redo(current)
}
