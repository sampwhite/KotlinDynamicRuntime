package com.dynamicruntime.webapp

import com.dynamicruntime.common.datafile.DFILE
import com.dynamicruntime.common.filekind.FileKinds
import com.dynamicruntime.common.gedra.report.ReportKind
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.gridListRowType
import com.dynamicruntime.common.schema.listRowLimit
import com.dynamicruntime.common.schema.parseExactBool
import com.dynamicruntime.common.schema.tableRowLimit
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.table.Csv
import com.dynamicruntime.common.table.CsvParsed
import com.dynamicruntime.common.table.DTAB
import com.dynamicruntime.common.table.TableColumn
import com.dynamicruntime.common.table.TableSummary
import com.dynamicruntime.common.table.momentCellText
import com.dynamicruntime.common.table.parseMomentOrNull
import com.dynamicruntime.common.table.tableColumns
import com.dynamicruntime.common.util.byteSizeText
import com.dynamicruntime.common.util.fmt
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import react.FC
import react.Key
import react.Props
import react.ChildrenBuilder
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.span
import react.dom.html.ReactHTML.table
import react.dom.html.ReactHTML.tbody
import react.dom.html.ReactHTML.td
import react.dom.html.ReactHTML.tfoot
import react.dom.html.ReactHTML.th
import react.dom.html.ReactHTML.thead
import react.dom.html.ReactHTML.tr
import react.useEffect
import kotlin.time.Instant
import react.useMemo
import react.useRef
import react.useState
import web.cssom.ClassName

/**
 * A table field's file shown as its table (issue #1884), and a CSV file saved as a copy made safe for a spreadsheet:
 * what a read-only form draws for a table field ([DataTableValue]), and what every page offering a CSV file's content
 * offers instead of the stored text ([SpreadsheetCopyLink]).
 *
 * Theme: #DTABL.
 */

private val tableScope = MainScope()

/**
 * A table file's requests: its text, read once and kept with its parse -- a file's content never changes under its id --
 * so the table drawn and the copy downloaded come from one read.
 */
object DataTableApi {
    /** How many files a page keeps, the least recently used given up first: each at most a 4 MiB file and its rows. */
    const val cacheSize = 16

    private class Kept(val text: String) {
        val parsed: CsvParsed by lazy { Csv.parse(text) }
    }

    // In the order they were last used, the least recent first.
    private val kept = LinkedHashMap<String, Kept>()

    /** [fileId]'s content, kept: read through `/files/content` when it is not, a non-2xx the server's refusal (`ApiError`). */
    private suspend fun keptOf(fileId: String): Kept {
        kept.remove(fileId)?.let { hit ->
            kept[fileId] = hit
            return hit
        }
        val read = Kept(Http.getApiText(DFILE.contentPath + queryString(mapOf(DFILE.fileId to fileId))))
        kept[fileId] = read
        while (kept.size > cacheSize) kept.remove(kept.keys.first())
        return read
    }

    /** [text] kept as [fileId]'s content: a table a grid just saved, which it need not read back. */
    fun remember(fileId: String, text: String) {
        kept.remove(fileId)
        kept[fileId] = Kept(text)
        while (kept.size > cacheSize) kept.remove(kept.keys.first())
    }

    /** [fileId]'s content as text. */
    suspend fun readText(fileId: String): String = keptOf(fileId).text

    /** [fileId]'s content parsed as a CSV table, with its header ([Csv.parse]). */
    suspend fun read(fileId: String): CsvParsed = keptOf(fileId).parsed

    /** [fileId]'s content as a copy made safe for a spreadsheet ([Csv.spreadsheetCopy]). */
    suspend fun spreadsheetCopy(fileId: String): String =
        Csv.spreadsheetCopy(readText(fileId)) ?: throw IllegalStateException("The file is not CSV that can be read.")

    /** Saves [view]'s spreadsheet copy under its name ending `.csv` ([spreadsheetCopyName]). */
    suspend fun saveSpreadsheetCopy(view: DataFileView) {
        saveTextFile(spreadsheetCopyName(view), FileKinds.csv.mimeType + ";charset=utf-8", spreadsheetCopy(view.fileId))
    }
}

external interface SpreadsheetCopyLinkProps : Props {
    var view: DataFileView

    /** What the link says: the file's name when not given. */
    var label: String?
}

/**
 * A CSV file's content offered as a download (issue #1881): a link-styled button that saves a copy made safe for a
 * spreadsheet, never the stored text, since a spreadsheet would run a formula a cell begins with. A failure is said
 * beside it.
 */
val SpreadsheetCopyLink = FC<SpreadsheetCopyLinkProps> { props ->
    var failure by useState<DisplayError?>(null)
    span {
        className = ClassName("spreadsheet-copy-link")
        Button {
            type = "link"
            size = "small"
            onClick = {
                failure = null
                tableScope.launch {
                    try {
                        DataTableApi.saveSpreadsheetCopy(props.view)
                    } catch (e: Throwable) {
                        failure = userFacingError(e)
                    }
                }
            }
            +(props.label ?: props.view.title)
        }
    }
    failure?.let { errorText("Couldn't download the file.", it) }
}

/** What [DataTableValue] has read: the parsed file, or why not, or neither yet. */
class TableFileState(val parsed: CsvParsed?, val failure: DisplayError?)

/** [fileId]'s parsed CSV, read when the id is first seen; an answer about an id the caller has moved on from is dropped. */
fun useTableFile(fileId: String?): TableFileState {
    var state by useState(TableFileState(null, null))
    val latest = useRef<String>(null)
    useEffect(fileId) {
        latest.current = fileId
        state = TableFileState(null, null)
        if (fileId == null) return@useEffect
        tableScope.launch {
            val next = try {
                TableFileState(DataTableApi.read(fileId), null)
            } catch (e: Throwable) {
                TableFileState(null, userFacingError(e))
            }
            if (latest.current == fileId) state = next
        }
    }
    return state
}

/**
 * A cell of [column] as a table shows it: a choice by its label, several choices (issue #2011) by their labels joined by
 * commas -- "Meal, Taxi" for `meal;taxi` -- a yes or no in words -- any spelling a save reads as one ([parseExactBool])
 * -- and anything else as stored. A choice's label is its row's: [choices] are those the row offers
 * ([TableColumn.choicesInRow], issue #2169), so a value two rows share is named as each row's choice of it.
 */
fun tableCellText(text: String, column: TableColumn, choices: List<SchOption>? = column.type.options): String {
    val cell = text.trim()
    if (cell.isEmpty()) return ""
    if (column.multiple) {
        val options = choices.orEmpty()
        return cell.split(DTAB.choiceSeparator).map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString(", ") { value -> options.firstOrNull { it.value == value }?.label ?: value }
    }
    // A moment (issue #1958) in the client's zone, labeled with it, as every moment is shown; one that does not read is
    // shown as it is, marked.
    if (column.moment) return parseMomentOrNull(cell)?.let { formatTimestamp(momentCellText(it)) } ?: text
    choices?.firstOrNull { it.value == cell }?.let { return it.label }
    if (column.kind == ReportKind.boolean) parseExactBool(cell)?.let { return if (it) "Yes" else "No" }
    return text
}

/**
 * The tooltip of a moment's cell (issue #1958), in the client's zone ([momentDetailText]), or null for an empty cell or
 * one that does not read: the grid's and the read-only table's alike.
 */
fun momentCellTip(text: String): String? = parseMomentOrNull(text)?.let { momentDetailText(it, entryZone()) }

/**
 * [cell]'s tooltip set to the moment [text]'s ([momentCellTip]) as the pointer reaches it: worked out then, for the one
 * cell, rather than for every moment cell each time a table is drawn.
 */
fun showMomentTip(cell: Any, text: String) {
    cell.asDynamic().title = momentCellTip(text) ?: ""
}

/**
 * How many rows hold each choice of [column] (issue #2011, [TableSummary.perChoice]), in words for a footer: each by its
 * label, "Meal 3 · Taxi 2".
 */
fun choiceCountsText(column: TableColumn, counts: Map<*, *>): String {
    val options = column.type.options.orEmpty()
    return counts.entries.joinToString(" · ") { (value, count) ->
        "${options.firstOrNull { it.value == value }?.label ?: value} $count"
    }
}

/**
 * A column's summary in words for a table's footer: its function and its value, or nothing when it has none -- or, for a
 * column of several choices, how many rows hold each ([choiceCountsText]).
 */
fun tableSummaryText(column: TableColumn, value: Any?): String {
    if (value == null) return ""
    if (value is Map<*, *>) return choiceCountsText(column, value)
    val combine = TableSummary.defaultFor(column)
    val shown = when (value) {
        is Double -> wholeNumberTextOrNull(value) ?: value.fmt()
        is Instant -> formatTimestamp(momentCellText(value))
        else -> value.fmt()
    }
    return "${combine.name.replaceFirstChar { it.uppercase() }} $shown"
}

/**
 * What a choice column's header says under the pointer (issue #1965): its choices by label -- "Choices: Meals, Travel"
 * for a closed list, "Suggestions: Meals, Travel; or type your own" for an open one -- the first [GRIDK.titleChoices]
 * of them, and how many more. Null for a column with no list.
 */
fun choicesTitle(column: TableColumn, columns: List<TableColumn> = emptyList()): String? {
    val options = column.type.options?.takeIf { it.isNotEmpty() } ?: return null
    // Choices that follow another column (issue #2169) differ by row, so the header names what they follow.
    column.type.optionsBy?.let { by ->
        val follows = columns.firstOrNull { it.name == by }?.label ?: by
        return if (column.closedChoices) "Choices: those of the row's $follows" else "Suggestions: those of the row's $follows; or type your own"
    }
    val named = options.take(GRIDK.titleChoices).joinToString(", ") { it.label }
    val more = (options.size - GRIDK.titleChoices).takeIf { it > 0 }?.let { ", and $it more" }.orEmpty()
    return if (column.closedChoices) "Choices: $named$more" else "Suggestions: $named$more; or type your own"
}

/**
 * What an open choice's editor shows in its box (issue #1965): while the edit's text is still the cell's own stored value,
 * that value's label, as the cell shows it -- "Other", not "misc" -- so the text does not change as the editor opens; once
 * anything is typed, what was typed. A label is read back to its value (`typedCell`), so an editor closed on it stores
 * the cell unchanged.
 */
fun openChoiceBoxText(editText: String, cellText: String, options: List<SchOption>): String =
    if (editText != cellText) editText else options.firstOrNull { it.value == editText }?.label ?: editText

/** How many rows a table has, in words. */
fun tableRowCountText(rows: Int): String = if (rows == 1) "1 row" else "$rows rows"

external interface DataTableValueProps : Props {
    /** The table field's file. */
    var fileId: String

    /** The table field's schema, whose row type is the table's columns. */
    var type: SchType
}

/**
 * A table field shown read-only (issue #1884): the file -- its name, and a download of a copy made safe for a
 * spreadsheet -- then its rows under the field's columns, in the order the row type declares them, numbers to the
 * right; a footer summing up each column as a grid's does ([TableSummary.defaultFor]: a total for a number, how many
 * are filled in otherwise); and how many rows there are. A file whose header names other columns than the field's
 * shows the columns it has in common; one that cannot be read says so.
 */
val DataTableValue = FC<DataTableValueProps> { props ->
    val file = useDataFile(props.fileId)
    val table = useTableFile(props.fileId)
    val rowType = props.type.fileRowType
    val parsed = table.parsed
    // Typed once per file and field, not on every render: a table may hold a thousand rows.
    val grid = useMemo(parsed, rowType) {
        if (parsed != null && parsed.ok && rowType != null) loadGrid(rowType, props.type.tableRowLimit(), parsed, props.fileId) else null
    }
    div {
        className = ClassName("data-table-value")
        div {
            className = ClassName("data-table-file")
            val view = file.view
            if (view != null) {
                span { className = ClassName("field-value"); +view.title }
                view.size?.let { span { className = ClassName("type-hint"); +" · ${byteSizeText(it)} · " } }
                SpreadsheetCopyLink {
                    this.view = view
                    label = "Download CSV"
                }
            } else {
                span { className = ClassName("type-hint"); +(if (file.missing) "File unavailable" else "Reading the file…") }
            }
        }
        when {
            table.failure != null -> errorText("Couldn't read the table.", table.failure)
            rowType == null -> span { className = ClassName("type-hint"); +"This field declares no columns." }
            parsed == null -> span { className = ClassName("type-hint"); +"Reading the table…" }
            grid == null -> span { className = ClassName("type-hint"); +"The file is not a table that can be read: ${parsed.problems.first().message}" }
            else -> GridTable { this.grid = grid }
        }
    }
}

external interface ListTableValueProps : Props {
    /** The list's schema, whose item type is a row type ([gridListRowType]). */
    var type: SchType

    /** The list's items. */
    var items: List<Any?>

    /** The list's field name, which its download is named after (`days.csv`). */
    var name: String?
}

/**
 * A list of objects shown read-only as a table (issue #1953): its items as a grid shows them, under the item type's
 * fields, sortable, with a footer summing up each column, as a table field's rows are ([DataTableValue]) -- and, as a
 * table field's file is, offered as a **Download CSV**: the rows written as a table's file would be, a copy made safe
 * for a spreadsheet ([listSpreadsheetCopy]).
 */
val ListTableValue = FC<ListTableValueProps> { props ->
    val rowType = props.type.gridListRowType()
    val grid = useMemo(props.items, rowType) { rowType?.let { loadGridFromList(it, props.type.listRowLimit(), props.items) } }
    if (grid == null) return@FC
    div {
        className = ClassName("data-table-value")
        div {
            className = ClassName("data-table-file")
            Button {
                type = "link"
                size = "small"
                onClick = {
                    saveTextFile(listCsvName(props.name), FileKinds.csv.mimeType + ";charset=utf-8", listSpreadsheetCopy(grid))
                }
                +"Download CSV"
            }
        }
        GridTable { this.grid = grid }
    }
}

/**
 * A list's rows (issue #1953) as a spreadsheet copy: written as a table field's file is ([GridState.csvText] -- a header
 * of the field names, a day and a moment in their stored spellings), then made safe for a spreadsheet as a table field's
 * download is ([Csv.spreadsheetCopy]), so a cell beginning `=` is not run as a formula.
 */
fun listSpreadsheetCopy(grid: GridState): String = Csv.spreadsheetCopy(grid.csvText()).orEmpty()

/** A list's download's name: its field's name, or `table`, ending `.csv`. */
fun listCsvName(name: String?): String = "${name?.takeIf { it.isNotBlank() } ?: "table"}.csv"

private external interface GridTableProps : Props {
    var grid: GridState
}

/**
 * A table's quick filter (issue #1964), above it: a box whose text shows only the rows holding it ([rowMatchesFilter]),
 * cleared by its ✕ or Escape, with how many rows are shown beside it while it filters ([filterCountText]). Offered on a
 * table of more than [GRIDK.filterFromRows] rows, and on any while a filter is set, so a table cut short can be shown
 * whole again.
 */
fun ChildrenBuilder.tableFilterBox(text: String, shown: Int, total: Int, onText: (String) -> Unit) {
    if (total <= GRIDK.filterFromRows && text.isEmpty()) return
    div {
        className = ClassName("table-filter")
        Input {
            value = text
            placeholder = "Filter rows"
            allowClear = true
            asDynamic()["size"] = "small"
            asDynamic()["aria-label"] = "Filter rows"
            onChange = { e -> onText((e.target.value as? String).orEmpty()) }
            asDynamic()["onKeyDown"] = { e: dynamic ->
                if (e.key == "Escape" && text.isNotEmpty()) {
                    e.preventDefault()
                    e.stopPropagation()
                    onText("")
                }
            }
        }
        filterCountText(shown, total, text.isNotBlank())?.let {
            span {
                className = ClassName("type-hint")
                asDynamic()["role"] = "status"
                +it
            }
        }
    }
}

/** A grid's rows read-only: sortable, filtered, each column summed up in the footer, and how many rows there are. */
private val GridTable = FC<GridTableProps> { props ->
    val grid = props.grid
    val footer = useMemo(grid) { grid.summaries() }
    // A sort here orders what is shown and nothing else: the stored rows are as they are.
    var sort by useState<GridSort?>(null)
    // And a quick filter (issue #1964) narrows what is shown, the footer still summing every row.
    var filter by useState("")
    val sortedRows = useMemo(grid, sort) { sort?.let { s -> grid.sortBy(s.col, s.descending).rows } ?: grid.rows }
    val shownRows = useMemo(sortedRows, filter) { sortedRows.filter { rowMatchesFilter(it.cells, grid.columns, filter) } }
    tableFilterBox(filter, shownRows.size, grid.rows.size) { filter = it }
    // The columns' widths (issue #1963), shared with a grid of the same columns through the browser.
    val widths = useColumnWidths(grid.columns)
    div {
        className = ClassName("op-table-scroll data-table-scroll")
        table {
            className = ClassName(if (widths.fixed) "op-table data-table columns-fixed" else "op-table data-table")
            if (widths.fixed) asDynamic()["style"] = fixedTableStyle(widths.tableWidth)
            thead {
                tr {
                    grid.columns.forEachIndexed { col, column ->
                        sortableHeader(column, column.label, sort?.takeIf { it.col == col }, widths, grid.columns) { sort = nextSort(sort, col) }
                    }
                }
            }
            tbody {
                for (row in shownRows) {
                    tr {
                        key = row.id.toString().unsafeCast<Key>()
                        grid.columns.forEachIndexed { at, column ->
                            td {
                                key = column.name.unsafeCast<Key>()
                                // A computed column (issue #1952) is tinted as the grid draws it.
                                val classes = listOfNotNull(
                                    if (column.numeric) "op-num" else null,
                                    if (column.isComputed) "table-computed" else null,
                                )
                                if (classes.isNotEmpty()) className = ClassName(classes.joinToString(" "))
                                // A moment's zone in full, its offset, and UTC (issue #1958), as the grid's cell says it.
                                if (column.moment) onMouseEnter = { e -> showMomentTip(e.currentTarget, row.cells[at]) }
                                +tableCellText(row.cells[at], column, column.choicesInRow(grid.columns, row.cells))
                            }
                        }
                    }
                }
            }
            if (grid.rows.isNotEmpty()) {
                tfoot {
                    tr {
                        for (column in grid.columns) {
                            td {
                                key = column.name.unsafeCast<Key>()
                                className = ClassName(if (column.numeric) "op-num data-table-summary" else "data-table-summary")
                                +tableSummaryText(column, footer[column.name])
                            }
                        }
                    }
                }
            }
        }
    }
    if (shownRows.isEmpty() && grid.rows.isNotEmpty()) div { className = ClassName("type-hint"); +"No rows match the filter." }
    div { className = ClassName("type-hint"); +tableRowCountText(grid.rows.size) }
}
