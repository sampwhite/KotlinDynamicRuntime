package com.dynamicruntime.webapp

import com.dynamicruntime.common.filekind.FileKinds
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.gedra.report.ReportKind
import com.dynamicruntime.common.home.PFRAG
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.gridListRowType
import com.dynamicruntime.common.schema.listRowLimit
import com.dynamicruntime.common.schema.fileSizeLimit
import com.dynamicruntime.common.schema.parseExactBool
import com.dynamicruntime.common.schema.tableRowLimit
import com.dynamicruntime.common.table.Csv
import com.dynamicruntime.common.table.CsvParsed
import com.dynamicruntime.common.table.DTAB
import com.dynamicruntime.common.table.TableColumn
import com.dynamicruntime.common.table.TableSummary
import com.dynamicruntime.common.table.momentCellText
import com.dynamicruntime.common.table.typedCell
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.await
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import react.ChildrenBuilder
import react.FC
import react.Key
import react.Props
import react.StateSetter
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.input
import react.dom.html.ReactHTML.li
import react.dom.html.ReactHTML.span
import react.dom.html.ReactHTML.table
import react.dom.html.ReactHTML.tbody
import react.dom.html.ReactHTML.td
import react.dom.html.ReactHTML.tfoot
import react.dom.html.ReactHTML.th
import react.dom.html.ReactHTML.thead
import react.dom.html.ReactHTML.tr
import react.dom.html.ReactHTML.ul
import react.memo
import react.use
import react.useEffect
import react.useMemo
import react.useRef
import react.useState
import web.cssom.ClassName
import web.html.HTMLDivElement
import kotlin.time.Instant
import kotlin.js.Promise

/**
 * The data grid (issue #1885): a table field's rows edited in the page, as a spreadsheet is, and saved with the form. Its
 * rules are the pure model's ([GridState], `DataGridModel.kt`); this is the drawing and the wiring.
 *
 * - **One stop in the page's Tab order**: the grid box takes the keys ([onGridKey]) and says which cell is active
 *   (`aria-activedescendant`); Tab leaves it. A cell's editor takes its own ([onEditorKey]).
 * - **Copy and paste** go through the clipboard's own events, as tab-separated text a spreadsheet reads and writes.
 * - **Saved with the form**: the grid registers with the page's [TableDrafts], which flushes it on Save -- a new CSV
 *   file uploaded, which the page then names in the field. Outside a form surface (no [TableDraftsContext]) a table
 *   field is uploaded as a file instead ([DataFileField]).
 * - **Rows are drawn by a memoized row component**, so an edit redraws its own row, and a thousand rows stay quick.
 * - **A list of objects** (issue #1953, [ListGrid]) is edited by the same grid, its rows the form's own data: loaded
 *   from the field's value, and the list emitted into it on every change, so the form's Save and Reset are its own.
 * - **Undo and redo** (issue #1954): each change the grid makes to its rows is kept in a [GridHistory], which Ctrl+Z and
 *   Ctrl+Shift+Z (or Ctrl+Y) walk; a load, a Reset, and a save start it afresh.
 * - **Load from file** (issue #1955): a picked CSV read in the page ([GridState.loadFile]), its rows replacing the grid's
 *   or following them -- asked when the grid has rows -- and saved with the form, as any change is.
 * - **Duplicate rows** (issue #1961, [GridState.duplicateRows]): Ctrl+Shift+D or the bar's button copies the selected
 *   rows as a block after them, the copies selected; what did not fit is said.
 * - **Move rows** (issue #1962, [GridState.moveRows]): Alt+↑ and Alt+↓ (⌥↑, ⌥↓), or the bar's arrows, move the selected
 *   rows a place, the selection with them.
 * - **A quick filter** (issue #1964, [GridState.withFilter]) above a long grid shows only the rows holding its text; the
 *   keys and row changes reach the shown rows only, and the footer still sums every row.
 * - **A row's number selects the row** (issue #1989, [GridState.clickRowNumber]), and Shift+click the rows between; and
 *   **Keyboard and shortcuts** in the bar opens a guide to the keys under the grid (`GridGuide.kt`), its words the
 *   `grid` page file's.
 *
 * Theme: #DTABL.
 */

private val gridScope = MainScope()

/**
 * The text a grid on this page last put on the clipboard (issue #1959): its numbers in the plain spelling, which a paste
 * of it must not read in a locale's marks -- a German browser would take a copied 1.234 for a thousand.
 */
private var lastGridCopy: String? = null

/** Whether [text], being pasted, is what a grid here last copied, line ends aside. */
private fun isGridCopy(text: String): Boolean = lastGridCopy?.let { it.replace("\r", "") == text.replace("\r", "") } == true

/** How many grids this page has drawn: each one's own prefix for its cells' ids. */
private var gridsMade = 0

/** What a column's summary function is called in the footer's picker. */
fun combineLabel(combine: ReportCombine): String = when (combine) {
    ReportCombine.count -> "Count"
    ReportCombine.sum -> "Sum"
    ReportCombine.avg -> "Average"
    ReportCombine.min -> "Least"
    ReportCombine.max -> "Greatest"
    else -> combine.name
}

/** A summary's value in words, without its function: a whole number whole, a day as it is. */
fun summaryValueText(value: Any?): String = when (value) {
    null -> "—"
    is Double -> wholeNumberTextOrNull(value) ?: value.toString()
    // A moment's least or greatest (issue #1958), in the client's zone, as its cells are shown.
    is Instant -> formatTimestamp(momentCellText(value))
    else -> value.toString()
}

/** What a paste that did not fit says: how many rows were left out, and why. */
fun pasteDroppedText(dropped: Int, maxRows: Int): String? = when (dropped) {
    0 -> null
    1 -> "1 pasted row did not fit: this field holds at most $maxRows rows."
    else -> "$dropped pasted rows did not fit: this field holds at most $maxRows rows."
}

/** The rows a grid holds, in words, with its limit. */
fun gridRowCountText(rows: Int, maxRows: Int): String = "${tableRowCountText(rows)} · at most $maxRows"

external interface DataGridProps : Props {
    /** The table field's schema. */
    var type: SchType

    /** The field's file id, or null for a table not saved yet. */
    var value: String?

    /** The field's path in its form's values, which the page sets the saved file at. */
    var path: String

    /** What the field is called, for a problem that stops a save. */
    var label: String?
    var describedBy: String?
    var onEmit: (String?) -> Unit
    var onCommit: (() -> Unit)?
}

/** A table field edited as a grid, or -- outside a form surface, or with no columns -- uploaded as a file. */
val DataGrid = FC<DataGridProps> { props ->
    val drafts = use(TableDraftsContext)
    if (drafts == null || props.type.fileRowType == null) {
        DataFileField {
            type = props.type
            value = props.value
            describedBy = props.describedBy
            onEmit = props.onEmit
            onCommit = props.onCommit
        }
        return@FC
    }
    GridEditor {
        type = props.type
        rowType = props.type.fileRowType!!
        maxRows = props.type.tableRowLimit()
        value = props.value
        path = props.path
        label = props.label
        describedBy = props.describedBy
        this.drafts = drafts
    }
}

external interface ListGridProps : Props {
    /** The list's schema, whose item type is a row type ([gridListRowType]). */
    var type: SchType

    /** The list as the form holds it: its items, or null for none. */
    var items: List<Any?>?

    /** The list's path in its form's values. */
    var path: String

    /** What the field is called. */
    var label: String?
    var describedBy: String?

    /** What the form's validator found below the list, which the grid lists where it does not already mark them. */
    var failures: List<SchFailure>

    /** The list, as the grid's rows now are. */
    var onItems: (List<Map<String, Any?>>) -> Unit
}

/** A list of objects edited as a grid (issue #1953), its rows the form's own data, saved and reset with the form. */
val ListGrid = FC<ListGridProps> { props ->
    GridEditor {
        type = props.type
        rowType = props.type.gridListRowType()!!
        maxRows = props.type.listRowLimit()
        listMode = true
        items = props.items
        failures = props.failures
        onItems = props.onItems
        path = props.path
        label = props.label
        describedBy = props.describedBy
    }
}

private external interface GridEditorProps : Props {
    var type: SchType
    var rowType: SchType
    var maxRows: Int

    /** A table field's file id, or null for a table not saved yet. */
    var value: String?
    var path: String
    var label: String?
    var describedBy: String?

    /** The page's table drafts, which save a table field; null for a list ([listMode]), which the form saves itself. */
    var drafts: TableDrafts?

    /** Whether the grid edits a list of objects (issue #1953) -- [items], emitted by [onItems] -- rather than a file. */
    var listMode: Boolean?
    var items: List<Any?>?
    var failures: List<SchFailure>?
    var onItems: ((List<Map<String, Any?>>) -> Unit)?
}

/** A picked file read and waiting on whether its rows replace the grid's or follow them (issue #1955). */
private class GridPendingLoad(val name: String, val parsed: CsvParsed)

/** What a row's cells do, the same object across renders, so the memoized rows are not redrawn for a new callback. */
private class GridHandlers(
    val down: (GridCell, Boolean) -> Unit,
    /** A press on a row's number (issue #1989), with Shift or not: the whole row selected, or the rows between. */
    val rowDown: (Int, Boolean) -> Unit,
    val open: (GridCell) -> Unit,
    val editText: (String) -> Unit,
    val editorKey: (String, Boolean) -> Boolean,
    val commit: () -> Unit,
    val choose: (String) -> Unit,
    /** The editor's text set to what its box holds, then committed: a day's picker, whose box the grid does not follow. */
    val commitText: (String) -> Unit,
    /** A key in an editor whose text the grid does not follow, with that text: true when the grid took the key. */
    val keyWithText: (String, Boolean, String) -> Boolean,
)

private val GridEditor = FC<GridEditorProps> { props ->
    val scope = use(TableDraftsScopeContext)
    val rowType = props.rowType
    val maxRows = props.maxRows
    val listMode = props.listMode == true
    val gridId = useMemo(*emptyArray<Any>()) { "data-grid-${++gridsMade}" }
    val gridState = useState<GridState?>(null)
    val grid = gridState.component1()
    val setGrid: StateSetter<GridState?> = gridState.component2()
    var loadError by useState<DisplayError?>(null)
    var note by useState<String?>(null)
    // An edit just refused on a computed cell (issue #1952), said in a pop-up at the cell until the next key, or a while.
    val refusedState = useState<GridRefusal?>(null)
    val refused = refusedState.component1()
    val setRefused: StateSetter<GridRefusal?> = refusedState.component2()
    var combines by useState(emptyMap<String, ReportCombine>())
    // The keyboard guide (issue #1989): its words the grid file's, its keys named for the platform, open or not.
    val gridCopy = usePageCopy(PFRAG.grid)
    val apple = useMemo(*emptyArray<Any>()) { browserIsApple() }
    val guide = useMemo(gridCopy, apple) { gridGuideSections(gridCopy, apple) }
    var guideOpen by useState(false)
    // The columns' widths (issue #1963): as the browser remembers them for a table of these columns, then as dragged.
    val columnWidths = useColumnWidths(grid?.columns ?: emptyList())
    // A picked file (issue #1955) while it is read, and once read, while the grid asks what to do with its rows.
    var readingFile by useState(false)
    var pendingLoad by useState<GridPendingLoad?>(null)
    val loadQuestion = useRef<HTMLDivElement>(null)
    useEffect(pendingLoad) {
        if (pendingLoad != null) loadQuestion.current?.querySelector("button")?.asDynamic()?.focus()
    }
    val reloadState = useState(0)
    val reloadAsk = reloadState.component1()
    val setReloadAsk = reloadState.component2()
    val latest = useRef<GridState>(null)
    latest.current = grid
    val box = useRef<HTMLDivElement>(null)
    // What the grid holds is the field's file at this reload: a file the grid itself saved is not read back.
    val loadedFor = useRef<String>(null)
    // The changes undo can take back and redo make again (issue #1954), started afresh by each load and save.
    val history = useRef(GridHistory())
    // Whether a press -- a mouse button, a finger -- is under way anywhere on the page, and the problem list held while
    // one is. A press outside an open editor blurs it, and the blur commits the edit as the press begins: a list grown or
    // shrunk by that commit moved what is below the grid -- the form's Save or Reset -- before the press ended, so its
    // click missed (a Reset after a required cell was emptied took two clicks). The list is held as it was until the
    // press ends, and follows the grid again once its click is made -- or at once when the window loses focus, where a
    // press may end unheard (released in another window).
    val pressing = useRef(false)
    val holding = useRef(false)
    val shownProblems = useRef<List<GridProblem>>(null)
    val heldState = useState<List<GridProblem>?>(null)
    val heldProblems = heldState.component1()
    val setHeldProblems: StateSetter<List<GridProblem>?> = heldState.component2()
    useEffect(gridId) {
        val onDown: (dynamic) -> Unit = { pressing.current = true }
        val onUp: (dynamic) -> Unit = {
            pressing.current = false
            if (holding.current == true) {
                holding.current = false
                // After the click this release makes: a change now would move its target before it lands.
                window.setTimeout({ setHeldProblems(null) }, 0)
            }
        }
        val onWindowBlur: (dynamic) -> Unit = {
            pressing.current = false
            if (holding.current == true) {
                holding.current = false
                setHeldProblems(null)
            }
        }
        val options = js("({ capture: true })")
        document.asDynamic().addEventListener("pointerdown", onDown, options)
        document.asDynamic().addEventListener("pointerup", onUp, options)
        document.asDynamic().addEventListener("pointercancel", onUp, options)
        window.asDynamic().addEventListener("blur", onWindowBlur)
        try {
            awaitCancellation()
        } finally {
            document.asDynamic().removeEventListener("pointerdown", onDown, options)
            document.asDynamic().removeEventListener("pointerup", onUp, options)
            document.asDynamic().removeEventListener("pointercancel", onUp, options)
            window.asDynamic().removeEventListener("blur", onWindowBlur)
        }
    }

    fun focusBox() {
        box.current?.focus()
    }

    // Loads the field's file -- or starts empty -- when the field names another file than the grid holds, or on a Reset.
    useEffect(props.value, reloadAsk) {
        if (listMode) return@useEffect
        val id = props.value
        val wanted = "$id|$reloadAsk"
        if (loadedFor.current == wanted) return@useEffect
        loadedFor.current = wanted
        history.current = GridHistory()
        loadError = null
        note = null
        pendingLoad = null
        // Rows this grid had unsaved when it was last taken off the page, on the file the field still names.
        val kept = props.drafts?.takeKept(TableDraftKey(scope, props.path))
        if (kept != null && kept.baseFileId == id) {
            setGrid(kept)
            return@useEffect
        }
        if (id == null) {
            setGrid(loadGrid(rowType, maxRows, null, null, entryZone(), browserNumberMarks()))
            return@useEffect
        }
        gridScope.launch {
            try {
                val parsed = DataTableApi.read(id)
                if (loadedFor.current != wanted) return@launch
                if (!parsed.ok) {
                    loadError = DisplayError.expected("The field's file is not a table that can be read: ${parsed.problems.first().message}")
                    return@launch
                }
                setGrid(loadGrid(rowType, maxRows, parsed, id, entryZone(), browserNumberMarks()))
            } catch (e: Throwable) {
                if (loadedFor.current == wanted) loadError = userFacingError(e)
            }
        }
    }

    // A list (issue #1953): the list the grid holds as its field's value -- the one it last loaded or emitted -- and it is
    // loaded from the field's value whenever that is another list: the first draw, the form's Reset, a save's stored
    // copy, a value set from elsewhere. A list equal to the one held, if a new object, is the same rows: nothing reloads,
    // so an open edit and the sort's arrow stay. A reload keeps the cursor where it was; its arrow starts afresh.
    val held = useRef<List<Any?>>(null)
    useEffect(props.items) {
        if (!listMode) return@useEffect
        val items = props.items.orEmpty()
        if (held.current != null && items == held.current) return@useEffect
        held.current = items
        history.current = GridHistory()
        note = null
        pendingLoad = null
        setGrid { old ->
            val fresh = loadGridFromList(rowType, maxRows, items, entryZone(), browserNumberMarks())
            old?.active?.let { fresh.moveTo(it) } ?: fresh
        }
    }
    val onItems = useRef(props.onItems)
    onItems.current = props.onItems

    // The grid shown as [next], at once. For a list, its rows are emitted as the field's value in the same event, not after
    // the redraw: a Save clicked straight from a cell's editor -- whose blur commits it -- then sends what the grid shows,
    // as a table's flush commits the open edit first. Whenever the rows change, an undo back to the list as loaded too.
    val show: (GridState?) -> Unit = useMemo(setGrid) {
        { next ->
            val before = latest.current
            latest.current = next
            setGrid(next)
            if (listMode && next != null && next.rows !== before?.rows) {
                val value = next.listValue()
                if (value != held.current) {
                    held.current = value
                    onItems.current?.invoke(value)
                }
            }
        }
    }
    // A person's change to the grid, applied at once, and kept to take back when it changed the rows (issue #1954).
    val change: ((GridState?) -> GridState?) -> Unit = useMemo(show) {
        { update ->
            val before = latest.current
            val next = update(before)
            history.current = history.current!!.record(before, next)
            show(next)
        }
    }

    // The flush the page calls on Save: the open edit committed, a problem refused with the cursor on it, else the table
    // uploaded as a new CSV file and the grid rebased on it.
    val flush: suspend () -> TableFlush = {
        val before = latest.current
        val g = before?.let { if (it.editing != null) it.commitEdit() else it }
        when {
            g == null || !g.dirty -> TableFlush.Unchanged
            else -> {
                val problem = g.problems(1).firstOrNull()
                if (problem != null) {
                    // A problem in a row the quick filter hides (issue #1964) clears the filter, so the cell is seen.
                    setGrid(problem.cell?.let { cell -> g.showing(cell).moveTo(cell) } ?: g)
                    focusBox()
                    TableFlush.Refused("${props.label ?: props.path}: ${problem.message}")
                } else {
                    val text = g.csvText()
                    val name = (props.path.substringAfterLast('.').substringBefore('[').ifEmpty { "table" }) + ".csv"
                    val file: dynamic = js("new File([text], name, { type: 'text/csv' })")
                    val view = DataFileApi.upload(file, FileKinds.csv, null, {}, {})
                    DataFileCache.remember(view)
                    DataTableApi.remember(view.fileId, text)
                    loadedFor.current = "${view.fileId}|${reloadAsk}"
                    // The rows are a new file now: what came before it is not taken back (issue #1954).
                    history.current = GridHistory()
                    // Rows typed while it went up -- or undone to others -- stay unsaved, on the new base.
                    setGrid { current ->
                        if (current == null || current === before || current === g) {
                            g.savedAs(view.fileId)
                        } else {
                            current.rebasedOn(view.fileId, g.rows)
                        }
                    }
                    TableFlush.Saved(view.fileId)
                }
            }
        }
    }
    val flushRef = useRef(flush)
    flushRef.current = flush

    // Registered with the page while shown, under its field: the page asks it whether it has unsaved rows, flushes it on
    // Save, and resets it on Reset.
    useEffect(props.drafts, scope, props.path) {
        val drafts = props.drafts ?: return@useEffect
        val key = TableDraftKey(scope, props.path)
        drafts.register(
            key,
            TableDraft(
                dirty = { latest.current?.unsaved == true },
                flush = { flushRef.current!!.invoke() },
                reset = { setReloadAsk { it + 1 } },
                rows = { latest.current?.typedRows() },
            ),
        )
        // An effect is a coroutine here, cancelled when the grid goes: that is when it leaves the page's grids, its unsaved
        // rows kept with the page until it is drawn again, and saved ones left there for what follows from them (issue #2126).
        try {
            awaitCancellation()
        } finally {
            val last = latest.current
            last?.takeIf { !it.unsaved }?.baseFileId?.let { fileId -> drafts.leave(key, fileId, last.typedRows()) }
            drafts.unregister(key)
            if (last != null && last.unsaved) drafts.keep(key, last.committed())
        }
    }
    // The page's Save and Reset follow whether the grid has unsaved rows.
    useEffect(grid?.unsaved) { props.drafts?.onChange() }
    // And the form's stored summaries follow its rows (issue #1956): whoever shows one reads them again.
    useEffect(grid?.rows, grid?.dirty) { props.drafts?.rowsChanged(TableDraftKey(scope, props.path)) }

    // A refusal's pop-up goes by itself after a few seconds; a new refusal starts the wait again.
    useEffect(refused) {
        if (refused != null) {
            delay(GRIDK.refusalShownMs)
            setRefused(null)
        }
    }

    val handlers = useMemo(setGrid) {
        // An editor's blur during a press holds the problem list where it is until the press ends (see [pressing]).
        val holdWhilePressed = {
            if (pressing.current == true) {
                holding.current = true
                setHeldProblems(shownProblems.current ?: emptyList())
            }
        }
        GridHandlers(
            // A click elsewhere commits the open edit, as a spreadsheet's does, rather than dropping it.
            down = { cell, shift ->
                setRefused(null)
                change { it?.clickCell(cell, shift) }
            },
            rowDown = { row, shift ->
                setRefused(null)
                change { it?.clickRowNumber(row, shift) }
            },
            // A computed cell opens no editor: a double-click there says why instead (issue #1952).
            open = { cell ->
                val refusal = latest.current?.refusalAt(cell)
                if (refusal != null) setRefused(refusal) else change { it?.openCell(cell) }
            },
            editText = { text -> change { it?.editText(text) } },
            editorKey = { key, shift ->
                val handled = latest.current?.onEditorKey(key, shift) != null
                if (handled) change { it?.onEditorKey(key, shift) ?: it }
                handled
            },
            commit = {
                holdWhilePressed()
                change { it?.commitEdit() }
            },
            choose = { value -> change { it?.editText(value)?.commitEdit() } },
            commitText = { text ->
                holdWhilePressed()
                change { it?.takeIf { g -> g.editing != null }?.editText(text)?.commitEdit() ?: it }
            },
            keyWithText = { key, shift, text ->
                val handled = latest.current?.editText(text)?.onEditorKey(key, shift) != null
                if (handled) change { it?.editText(text)?.onEditorKey(key, shift) ?: it }
                handled
            },
        )
    }

    // The box takes focus back once an edit ends -- its editor gone, the focus with it -- so the keys keep working. Not
    // when the edit ended because focus went elsewhere: a click on Save, or on another field, keeps its focus.
    val wasEditing = useRef(false)
    useEffect(grid?.editing == null) {
        val editingNow = grid?.editing != null
        val ended = wasEditing.current == true && !editingNow
        wasEditing.current = editingNow
        val focused = web.dom.document.activeElement
        if (ended && (focused == null || focused == web.dom.document.body || box.current?.contains(focused) == true)) focusBox()
    }

    // The selected rows duplicated (issue #1961), by the key or the button: a change undo takes back, and the copies that
    // did not fit said on the note line.
    fun duplicate() {
        val made = latest.current?.duplicateRows() ?: return
        change { made.state }
        note = duplicateDroppedText(made.droppedRows, maxRows)
    }

    // A file's rows put in the grid (issue #1955), in place of its rows or after them: a change like any other, which
    // undo takes back and the form's Save keeps.
    fun applyLoad(pending: GridPendingLoad, mode: GridLoadMode) {
        pendingLoad = null
        val load = latest.current?.loadFile(pending.parsed, mode) ?: return
        if (load.refusal == null) change { load.state }
        note = load.refusal ?: loadDoneText(pending.name, pending.parsed.rows.size - load.droppedRows, load.droppedRows, maxRows, load.cut)
        focusBox()
    }

    // A picked file read in the page, as a save would read it: refused with why, loaded at once into an empty grid, or
    // held while the grid asks whether its rows replace the grid's or follow them.
    fun pickFile(file: dynamic, size: Long) {
        pendingLoad = null
        // What the last file -- or anything else -- said is gone: what is said next is about this one.
        note = null
        val name = (file.name as? String)?.ifBlank { null } ?: "the file"
        // A table's file is held to its field's limit as well as a table's; a list's rows go into the form, not a file.
        val sizeLimit = (if (listMode) null else props.type.fileSizeLimit(FileKinds.csv)) ?: FileKinds.csv.maxSize
        csvFileSizeProblem(size, sizeLimit)?.let {
            note = it
            return
        }
        readingFile = true
        gridScope.launch {
            try {
                val buffer = (file.arrayBuffer() as Promise<dynamic>).await()
                val parsed = Csv.parseBytes(js("new Int8Array(buffer)").unsafeCast<ByteArray>())
                val current = latest.current ?: return@launch
                val problem = current.fileProblem(parsed)
                when {
                    problem != null -> note = problem
                    current.rows.isEmpty() -> applyLoad(GridPendingLoad(name, parsed), GridLoadMode.replace)
                    else -> pendingLoad = GridPendingLoad(name, parsed)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                note = "Nothing was loaded: $name could not be read."
            } finally {
                readingFile = false
            }
        }
    }

    val g = grid
    div {
        className = ClassName("data-grid-field")
        loadError?.let { errorText("Couldn't read the table.", it) }
        if (g == null) {
            if (loadError == null) span { className = ClassName("type-hint"); +"Reading the table…" }
            return@div
        }
        val selection = g.selection
        val activeId = g.active?.let { cellId(gridId, g, it) }
        // The quick filter (issue #1964): a view, so it is shown rather than recorded as a change undo takes back.
        tableFilterBox(g.filter, g.shownRows.size, g.rows.size) { text -> show(latest.current?.withFilter(text)) }
        div {
            ref = box
            className = ClassName("data-grid-box")
            tabIndex = 0
            asDynamic()["role"] = "grid"
            asDynamic()["aria-label"] = props.label ?: "Table"
            activeId?.let { asDynamic()["aria-activedescendant"] = it }
            // The zone its dates and times are in (issue #1958) is read out with the grid, as a form's date-time field's is.
            listOfNotNull(props.describedBy, zoneNoteId(gridId).takeIf { showsZone(g) }).ifEmpty { null }
                ?.let { asDynamic()["aria-describedby"] = it.joinToString(" ") }
            onKeyDown = { e ->
                // Only the box's own keys: an editor's and a footer picker's are theirs.
                if (e.target == e.currentTarget) {
                    // AltGr types characters: it is no chord, though the browser reports Ctrl with it.
                    val ctrl = gridChordCtrl(e.ctrlKey, e.metaKey, e.altKey)
                    // Undo and redo (issue #1954): back to the state before the last change, its cursor, selection, and
                    // sort arrow with it, or forward again.
                    val move = historyMoveOf(e.key, e.shiftKey, ctrl)
                    // An edit tried on a computed cell is refused, and why said at the cell (issue #1952).
                    val refusal = if (move != null) null else latest.current?.refusalOfKey(e.key, ctrl)
                    if (move != null) {
                        e.preventDefault()
                        val current = latest.current?.takeIf { it.editing == null }
                        val step = current?.let { history.current!!.step(move, it) }
                        if (step != null) {
                            history.current = step.history
                            // The quick filter (issue #1964) is a view, not a change: undo and redo keep it as it is.
                            show(step.state.keepingFilterOf(current))
                            note = null
                            if (refused != null) setRefused(null)
                        }
                    } else if (isDuplicateRowsKey(e.key, e.shiftKey, ctrl)) {
                        // Taken from the browser, which would bookmark every tab (issue #1961).
                        e.preventDefault()
                        if (refused != null) setRefused(null)
                        duplicate()
                    } else if (refusal != null) {
                        e.preventDefault()
                        setRefused(refusal)
                    } else {
                        if (refused != null) setRefused(null)
                        // Alt (Option) alone: Ctrl with Alt is AltGr to gridChordCtrl, and is no row move either.
                        val alt = e.altKey && !e.ctrlKey && !e.metaKey
                        val next = latest.current?.onGridKey(e.key, e.shiftKey, ctrl, alt)
                        if (next != null) {
                            e.preventDefault()
                            change { next }
                            note = null
                        }
                    }
                }
            }
            onCopy = { e ->
                val current = latest.current
                if (current != null && current.editing == null && e.target == e.currentTarget) {
                    val copied = current.copyText()
                    e.asDynamic().clipboardData.setData("text/plain", copied)
                    lastGridCopy = copied
                    e.preventDefault()
                }
            }
            onPaste = { e ->
                val current = latest.current
                if (current != null && current.editing == null && e.target == e.currentTarget) {
                    val text = e.asDynamic().clipboardData.getData("text/plain") as? String
                    if (text != null) {
                        e.preventDefault()
                        // What a grid itself copied holds plain numbers: not read in the locale's marks (issue #1959).
                        val pasted = current.paste(text, plainNumbers = isGridCopy(text))
                        change { pasted.state }
                        val said = listOfNotNull(
                            pasted.refusal ?: pasteDroppedText(pasted.droppedRows, current.maxRows),
                            pasteSkippedText(pasted.skippedComputed),
                        )
                        note = said.joinToString(" ").ifEmpty { null }
                    }
                }
            }
            table {
                // Laid out by the widths a person set (issue #1963), once there are any: as wide as they add up to, with
                // the row numbers' column.
                className = ClassName(if (columnWidths.fixed) "op-table data-grid columns-fixed" else "op-table data-grid")
                if (columnWidths.fixed) asDynamic()["style"] = fixedTableStyle(columnWidths.tableWidth + COLW.rowNumberWidth)
                thead {
                    tr {
                        th {
                            className = ClassName("data-grid-rownum")
                            if (columnWidths.fixed) asDynamic()["style"] = widthStyle(COLW.rowNumberWidth)
                            +"#"
                        }
                        g.columns.forEachIndexed { col, column ->
                            val label = column.label + if (column.required) " *" else ""
                            sortableHeader(column, label, g.sort?.takeIf { it.col == col }, columnWidths, g.columns) {
                                change { it?.sortByHeader(col) }
                            }
                        }
                    }
                }
                tbody {
                    g.rows.forEachIndexed { index, row ->
                        // A row the quick filter hides is not drawn; its number keeps its place in the table.
                        if (!g.isShown(index)) return@forEachIndexed
                        GridRowView {
                            key = row.id.toString().unsafeCast<Key>()
                            this.row = row
                            this.index = index
                            this.columns = g.columns
                            this.gridId = gridId
                            activeCol = if (g.active?.row == index) g.active.col else -1
                            selFrom = if (selection != null && index in selection.top..selection.bottom) selection.left else -1
                            selTo = if (selection != null && index in selection.top..selection.bottom) selection.right else -1
                            editing = g.editing?.takeIf { it.at.row == index }
                            refusedCol = refused?.cell?.takeIf { it.row == index }?.col ?: -1
                            refusal = refused?.takeIf { it.cell.row == index }?.message
                            this.handlers = handlers
                        }
                    }
                }
                gridFooter(g, combines) { name, combine -> combines = combines + (name to combine) }
            }
            if (g.rows.isEmpty()) div { className = ClassName("type-hint data-grid-empty"); +"No rows yet. Add one, or paste rows from a spreadsheet." }
            else if (g.shownRows.isEmpty()) div { className = ClassName("type-hint data-grid-empty"); +"No rows match the filter." }
        }
        div {
            className = ClassName("data-grid-bar")
            // How many rows the selection touches: what Duplicate and Remove act on -- the shown ones, under a quick filter
            // (issue #1964), so the button never counts a hidden row it will not touch.
            val selectedRows = selection?.let { g.selectedRows(it).size } ?: 0
            Button {
                size = "small"
                disabled = !g.canAddRow
                onClick = {
                    change { it?.addRow() }
                    focusBox()
                }
                +"Add row"
            }
            Button {
                size = "small"
                disabled = selectedRows == 0 || !g.canAddRow
                onClick = {
                    duplicate()
                    focusBox()
                }
                +(if (selectedRows > 1) "Duplicate $selectedRows rows" else "Duplicate row")
            }
            // The selected rows a place up or down (issue #1962), as Alt+↑ and Alt+↓ do; off at either end.
            // Off under a quick filter (issue #1964), which a move would pass rows hidden by.
            val unfiltered = g.filtered == null
            moveRowsButton(-1, unfiltered && selection != null && selection.top > 0, apple) { delta ->
                change { it?.moveRows(delta) }
                focusBox()
            }
            moveRowsButton(1, unfiltered && selection != null && selection.bottom < g.rows.size - 1, apple) { delta ->
                change { it?.moveRows(delta) }
                focusBox()
            }
            FilePickButton {
                label = "Load from file…"
                accept = listOf(".csv", "text/csv")
                busy = readingFile
                disabled = pendingLoad != null
                primary = false
                small = true
                onPicked = { file, size -> pickFile(file.asDynamic(), size) }
            }
            Button {
                size = "small"
                disabled = selectedRows == 0
                onClick = {
                    change { it?.removeRows() }
                    focusBox()
                }
                +(if (selectedRows > 1) "Remove $selectedRows rows" else "Remove row")
            }
            // Back to the field's saved table -- its file, or none -- this grid's unsaved changes dropped; the form's other
            // fields keep theirs. A list has none: its rows are the form's, which the form's own Reset takes back.
            if (!listMode) Button {
                size = "small"
                disabled = !g.unsaved
                onClick = {
                    setReloadAsk { it + 1 }
                    note = null
                    focusBox()
                }
                +"Reset table"
            }
            span { className = ClassName("type-hint"); +gridRowCountText(g.rows.size, g.maxRows) }
            if (g.unsaved && !listMode) span { className = ClassName("type-hint"); +" · Unsaved: saved with the form" }
            // What the keys do (issue #1989), offered while the copy says anything.
            if (guide.isNotEmpty()) gridGuideLink(gridCopy, gridId, guideOpen) { guideOpen = !guideOpen }
        }
        if (guideOpen && guide.isNotEmpty()) gridGuidePanel(gridId, guide)
        // What to do with a file's rows when the grid has its own (issue #1955): in their place, or after them. Focused
        // when it appears, its words the group's label, so a keyboard or a screen reader is told the grid is waiting.
        pendingLoad?.let { pending ->
            div {
                ref = loadQuestion
                className = ClassName("data-grid-load")
                val question = "${pending.name} has ${fileRowCountText(pending.parsed)}; the table has ${tableRowCountText(g.rows.size)}."
                asDynamic()["role"] = "group"
                asDynamic()["aria-label"] = question
                span { +question }
                Button {
                    size = "small"
                    onClick = { applyLoad(pending, GridLoadMode.replace) }
                    +"Replace the table's rows"
                }
                Button {
                    size = "small"
                    disabled = !g.canAddRow
                    onClick = { applyLoad(pending, GridLoadMode.append) }
                    +"Add them after"
                }
                Button {
                    size = "small"
                    type = "link"
                    onClick = {
                        pendingLoad = null
                        focusBox()
                    }
                    +"Cancel"
                }
            }
        }
        note?.let { div { className = ClassName("type-hint"); +it } }
        // The zone its dates and times are shown and entered in (issue #1958), as a form's date-time field names it.
        if (showsZone(g)) {
            div {
                asDynamic()["id"] = zoneNoteId(gridId)
                className = ClassName("type-hint entry-zone")
                +"Dates and times are in ${entryZoneNote(g.zone)}."
            }
        }
        // The refusal said to a screen reader too: the pop-up is drawn apart from the grid, so it is not read with it.
        div {
            className = ClassName("visually-hidden")
            asDynamic()["role"] = "status"
            asDynamic()["aria-live"] = "polite"
            +(refused?.message ?: "")
        }
        // A list's are also what the form's validator found that the grid does not already mark (issue #1953). Held as
        // they were while a press that committed an edit is under way, so what is below the grid stays put under it.
        val problems = heldProblems ?: (g.problems() + if (listMode) g.placedFailures(props.path, props.failures.orEmpty()) else emptyList())
        shownProblems.current = problems
        if (problems.isNotEmpty()) {
            ul {
                className = ClassName("data-grid-problems")
                problems.forEachIndexed { at, problem ->
                    li {
                        key = at.toString().unsafeCast<Key>()
                        Button {
                            type = "link"
                            size = "small"
                            onClick = {
                                // One in a row the quick filter hides (issue #1964) clears the filter, so the cell is seen.
                                problem.cell?.let { cell -> change { it?.showing(cell)?.moveTo(cell) } }
                                focusBox()
                            }
                            +problem.message
                        }
                    }
                }
            }
        }
    }
}

/**
 * A button that moves the selected rows a place ([delta] -1 up, 1 down; issue #1962): an arrow, named for a screen
 * reader and titled with its key -- ⌥↑ on a Mac ([apple]), Alt+↑ elsewhere.
 */
private fun ChildrenBuilder.moveRowsButton(delta: Int, enabled: Boolean, apple: Boolean, onMove: (Int) -> Unit) {
    val up = delta < 0
    Button {
        size = "small"
        disabled = !enabled
        asDynamic()["aria-label"] = if (up) "Move rows up" else "Move rows down"
        val key = (if (apple) "⌥" else "Alt+") + (if (up) "↑" else "↓")
        asDynamic()["title"] = (if (up) "Move up" else "Move down") + " ($key)"
        onClick = { onMove(delta) }
        +(if (up) "↑" else "↓")
    }
}

/** Whether [g] says the zone its dates and times are in (issue #1958): it has a moment column, and a zone to read them in. */
private fun showsZone(g: GridState): Boolean = g.zone.isNotEmpty() && g.columns.any { it.moment }

/** The id of a grid's zone note, which its box names as part of its description. */
private fun zoneNoteId(gridId: String): String = "$gridId-zone"

/** The id of [cell]'s element, which the box names as its active descendant. */
private fun cellId(gridId: String, g: GridState, cell: GridCell): String? =
    g.rows.getOrNull(cell.row)?.let { "$gridId-r${it.id}-c${cell.col}" }

/** The footer: each column's summary, by the function picked for it ([TableSummary.defaultFor] until one is). */
private fun ChildrenBuilder.gridFooter(g: GridState, combines: Map<String, ReportCombine>, pick: (String, ReportCombine) -> Unit) {
    if (g.rows.isEmpty()) return
    val values = g.summaries(combines)
    tfoot {
        tr {
            td { className = ClassName("data-grid-rownum") }
            for (column in g.columns) {
                td {
                    key = column.name.unsafeCast<Key>()
                    className = ClassName(if (column.numeric) "op-num data-table-summary" else "data-table-summary")
                    summaryCell(column, combines[column.name] ?: TableSummary.defaultFor(column), values[column.name], pick)
                }
            }
        }
    }
}

private fun ChildrenBuilder.summaryCell(column: TableColumn, combine: ReportCombine, value: Any?, pick: (String, ReportCombine) -> Unit) {
    // Several choices to a cell (issue #2011): how many rows hold each, with no function to pick.
    if (column.multiple) {
        div {
            className = ClassName("data-grid-summary")
            span { +((value as? Map<*, *>)?.let { choiceCountsText(column, it) } ?: "—") }
        }
        return
    }
    div {
        className = ClassName("data-grid-summary")
        Select {
            size = "small"
            this.value = combine.name
            options = optionsToJs(TableSummary.combines.filter { TableSummary.allows(column, it) }.map { SchOptionOf(it.name, combineLabel(it)) })
            virtual = false
            asDynamic()["popupMatchSelectWidth"] = false
            onChange = { v -> ReportCombine.entries.firstOrNull { it.name == v.toString() }?.let { pick(column.name, it) } }
        }
        span { +" ${summaryValueText(value)}" }
    }
}

private fun SchOptionOf(value: String, label: String) = com.dynamicruntime.common.schema.SchOption(value, label)

private external interface GridRowProps : Props {
    var row: GridRow
    var index: Int
    var columns: List<TableColumn>
    var gridId: String
    var activeCol: Int
    var selFrom: Int
    var selTo: Int
    var editing: GridEdit?
    /** The column of this row's cell whose edit was just refused (issue #1952), or -1; [refusal] says why. */
    var refusedCol: Int
    var refusal: String?
    var handlers: GridHandlers
}

/** One row, redrawn only when its row, its part of the cursor or selection, or its edit changes. */
private val GridRowView = memo(
    FC<GridRowProps> { props ->
        val row = props.row
        tr {
            // The row's number selects the row (issue #1989), and with Shift the rows between, as a spreadsheet's does.
            td {
                className = ClassName("data-grid-rownum data-grid-rownum-select")
                asDynamic()["role"] = "rowheader"
                title = "Select row ${props.index + 1}"
                onMouseDown = { e -> props.handlers.rowDown(props.index, e.shiftKey) }
                +"${props.index + 1}"
            }
            props.columns.forEachIndexed { col, column ->
                val cell = GridCell(props.index, col)
                val problem = row.problems[col]
                val classes = listOfNotNull(
                    "data-grid-cell",
                    if (column.numeric) "op-num" else null,
                    // Worked out, never typed into (issue #1952): drawn apart from the cells a person fills in.
                    if (column.isComputed) "data-grid-computed table-computed" else null,
                    if (col == props.activeCol) "data-grid-active" else null,
                    if (props.selFrom >= 0 && col in props.selFrom..props.selTo) "data-grid-selected" else null,
                    if (problem != null) "data-grid-invalid" else null,
                    // A cell picked from a list -- a choice, or a yes or no -- shows a caret, so it reads as one before
                    // it is opened (issue #1965); not while its editor, which has its own, is open.
                    if (column.picksFromList && props.editing?.at?.col != col) "data-grid-choice" else null,
                )
                td {
                    key = col.toString().unsafeCast<Key>()
                    asDynamic()["id"] = "${props.gridId}-r${row.id}-c$col"
                    asDynamic()["role"] = "gridcell"
                    className = ClassName(classes.joinToString(" "))
                    asDynamic()["aria-selected"] = col == props.activeCol
                    // Worked out, never typed into (issue #1952): said before Enter or a key finds nothing opens.
                    if (column.isComputed) asDynamic()["aria-readonly"] = true
                    if (problem != null) {
                        asDynamic()["aria-invalid"] = true
                        title = problem
                    } else if (column.moment) {
                        // A moment's zone in full, its offset, and UTC (issue #1958): what its short label leaves out --
                        // worked out when the pointer reaches the cell, not for every cell on every render.
                        onMouseEnter = { e -> showMomentTip(e.currentTarget, row.cells[col]) }
                    }
                    onMouseDown = { e ->
                        if (props.editing?.at != cell) {
                            props.handlers.down(cell, e.shiftKey)
                        }
                    }
                    onDoubleClick = { props.handlers.open(cell) }
                    val edit = props.editing?.takeIf { it.at.col == col }
                    val needs = row.waiting[col]
                    val content: ChildrenBuilder.() -> Unit = {
                        when {
                            edit != null -> cellEditor(column, edit, row.cells[col], props.handlers, column.choicesInRow(props.columns, row.cells))
                            // An empty computed cell of a row being filled in says what it waits on, not nothing.
                            needs != null && row.cells.any { it.isNotBlank() } -> span {
                                className = ClassName("data-grid-waiting")
                                +"needs ${needs.joinToString(", ")}"
                            }
                            else -> +tableCellText(row.cells[col], column, column.choicesInRow(props.columns, row.cells))
                        }
                    }
                    val refusal = props.refusal?.takeIf { col == props.refusedCol }
                    if (refusal != null) {
                        // Why the edit just tried here was refused (issue #1952), at the cell, drawn in its own layer so
                        // the grid's scroll box does not clip it.
                        Tooltip {
                            open = true
                            title = refusal
                            placement = "top"
                            span { content() }
                        }
                    } else {
                        content()
                    }
                }
            }
        }
    },
)

/**
 * The editor of the cell being edited: a choice's list; a yes or no's list of the two, as a form's yes-or-no field
 * offers them; a day's calendar; or a box of text for anything else. A yes or no and a day begin with a box of text
 * instead when the edit began with a key typed, so `y` or a day typed goes where it is typed.
 */
private fun ChildrenBuilder.cellEditor(
    column: TableColumn,
    edit: GridEdit,
    cellText: String,
    handlers: GridHandlers,
    /** The choices the cell's row offers ([TableColumn.choicesInRow], issue #2169). */
    choices: List<SchOption>? = column.type.options,
) {
    if (column.moment && !edit.typed) {
        momentEditor(edit, handlers)
        return
    }
    if (column.kind == ReportKind.date && !edit.typed) {
        dayEditor(edit, handlers)
        return
    }
    // Several choices to a cell (issue #2011): a list to pick any of, or -- begun by a key -- a box of text, where they
    // are typed joined by ';' or ','.
    if (column.multiple && !edit.typed && column.type.options != null) {
        multiChoiceEditor(column, edit.text, handlers, choices.orEmpty())
        return
    }
    if (column.multiple) {
        input {
            className = ClassName("data-grid-input")
            value = edit.text
            autoFocus = true
            onChange = { e -> handlers.editText(e.target.value) }
            onKeyDown = { e ->
                if (handlers.editorKey(e.key, e.shiftKey)) {
                    e.preventDefault()
                    e.stopPropagation()
                }
            }
            onBlur = { handlers.commit() }
        }
        return
    }
    if (column.kind == ReportKind.boolean && !edit.typed) {
        val now = parseExactBool(edit.text.trim())?.toString()
        choiceEditor(friendlyBooleanOptions, now, column.required, handlers)
        return
    }
    val options = choices
    if (options != null && column.closedChoices) {
        val now = options.firstOrNull { it.value == edit.text || it.label.equals(edit.text, ignoreCase = true) }?.value
        choiceEditor(options, now, column.required, handlers)
        return
    }
    // Suggestions with free entry (issue #1965), as a form's open choice is edited: typed or begun by a key alike, since
    // its box takes the key typed.
    if (options != null) {
        openChoiceEditor(options, openChoiceBoxText(edit.text, cellText, options), handlers)
        return
    }
    input {
        className = ClassName("data-grid-input")
        value = edit.text
        autoFocus = true
        onChange = { e -> handlers.editText(e.target.value) }
        onKeyDown = { e ->
            if (handlers.editorKey(e.key, e.shiftKey)) {
                e.preventDefault()
                e.stopPropagation()
            }
        }
        onBlur = { handlers.commit() }
    }
}

/**
 * An open choice's editor (issue #1965, `g-openOptions`): antd's `AutoComplete`, as a form's open choice field is
 * ([OpenChoiceField]) -- its suggestions all shown, whatever is typed, and its box the cell's text, so anything may be
 * typed, starting on what the cell shows ([openChoiceBoxText]). A suggestion picked commits it. Enter, Tab, and Escape are the grid's, as in every editor -- except Enter on a
 * suggestion arrowed to, which picks it. The box always names an active suggestion (`aria-activedescendant`), with an
 * index of -1 when there is none, so a suggestion is arrowed to only when the element it names exists.
 */
private fun ChildrenBuilder.openChoiceEditor(options: List<SchOption>, boxText: String, handlers: GridHandlers) {
    AutoComplete {
        this.options = optionsToJs(options)
        value = boxText
        filterOption = false
        defaultActiveFirstOption = false
        asDynamic()["autoFocus"] = true
        asDynamic()["defaultOpen"] = true
        style = js("({ width: '100%' })")
        onChange = { v -> handlers.editText((v as? String).orEmpty()) }
        onSelect = { v -> handlers.choose(v?.toString().orEmpty()) }
        onInputKeyDown = { e ->
            val key = e.key as String
            val active = (e.target.getAttribute("aria-activedescendant") as? String).orEmpty()
            val arrowedTo = active.isNotEmpty() && e.target.getAttribute("aria-expanded") == "true" &&
                document.getElementById(active) != null
            val grids = key == "Escape" || key == "Tab" || (key == "Enter" && !arrowedTo)
            if (grids && handlers.editorKey(key, e.shiftKey == true)) {
                e.preventDefault()
                e.stopPropagation()
            }
        }
        onBlur = { handlers.commit() }
    }
}

/**
 * The editor of a cell holding several choices (issue #2011): antd's `Select` in `multiple` mode for a closed list, and
 * `tags` -- a value of one's own typed in too -- for an open one, open for as long as the cell is edited, its picks the
 * cell's values in the order chosen. Each pick or removal is held in the edit's text, the values joined by
 * [DTAB.choiceSeparator]. A pick does not end the edit, since another may follow: Enter is the list's, picking or
 * dropping the choice it is on (or, for an open list, adding what was typed); Tab or a click elsewhere commits, and
 * Escape drops the edit. Tab and Escape are taken as they go down to the box (capture), before the list: its own Tab
 * picks or drops the choice it is on -- the one just clicked -- which would undo that pick as the edit commits. In an
 * open list, a value typed and not yet added (by Enter) is added by Tab, as the list's own blur would add it; and a
 * value holding the separator is split as it is added, so the box shows the values the cell will hold.
 */
private fun ChildrenBuilder.multiChoiceEditor(column: TableColumn, text: String, handlers: GridHandlers, options: List<SchOption>) {
    val chosen = (typedCell(text, column, options).value as? List<*>)?.map { it.toString() }
        ?: text.split(DTAB.choiceSeparator).map { it.trim() }.filter { it.isNotEmpty() }
    div {
        className = ClassName("data-grid-multi-editor")
        asDynamic()["onKeyDownCapture"] = { e: dynamic ->
            val key = e.key as String
            val typed = (e.target.value as? String).orEmpty().trim()
            val taken = when {
                key == "Tab" && typed.isNotEmpty() && !column.closedChoices ->
                    handlers.keyWithText(key, e.shiftKey == true, splitChoices(chosen + typed).joinToString(DTAB.choiceSeparator))
                key == "Escape" || key == "Tab" -> handlers.editorKey(key, e.shiftKey == true)
                else -> false
            }
            if (taken) {
                e.preventDefault()
                e.stopPropagation()
            }
        }
        multiChoiceSelect(column, options, chosen, handlers)
    }
}

/** The list of [multiChoiceEditor], its keys already the grid's. */
private fun ChildrenBuilder.multiChoiceSelect(column: TableColumn, options: List<SchOption>, chosen: List<String>, handlers: GridHandlers) {
    Select {
        size = "small"
        mode = if (column.closedChoices) "multiple" else "tags"
        value = chosen.toTypedArray()
        this.options = optionsToJs(options)
        asDynamic()["autoFocus"] = true
        asDynamic()["open"] = true
        virtual = false
        showSearch = true
        style = js("({ width: '100%' })")
        onChange = { v ->
            val picked = (v as? Array<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            handlers.editText(splitChoices(picked).joinToString(DTAB.choiceSeparator))
        }
        asDynamic()["onBlur"] = { handlers.commit() }
    }
}

/**
 * [values], a several-choices editor's picks, each split on [DTAB.choiceSeparator] -- a value typed into an open list
 * holding one is the values the cell will hold, not one -- without the spaces around them, empty ones dropped, and each
 * once, in order.
 */
fun splitChoices(values: List<String>): List<String> =
    values.flatMap { it.split(DTAB.choiceSeparator) }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

/**
 * A list's editor, open on the cell's value ([selected]): one of [options] picked commits it; an optional column's
 * value may be cleared, as a form's choice may. Tab and Escape are the grid's, as in every editor.
 */
private fun ChildrenBuilder.choiceEditor(options: List<SchOption>, selected: String?, required: Boolean, handlers: GridHandlers) {
    Select {
        size = "small"
        value = selected
        this.options = optionsToJs(options)
        asDynamic()["autoFocus"] = true
        // Open for as long as the cell is edited, not only at first (issue #1965): no click leaves it closed.
        asDynamic()["open"] = true
        virtual = false
        showSearch = true
        allowClear = !required
        style = js("({ width: '100%' })")
        // Cleared, the value is undefined: the cell is emptied.
        onChange = { v -> handlers.choose(v?.toString().orEmpty()) }
        asDynamic()["onKeyDown"] = { e: dynamic ->
            val key = e.key as String
            if ((key == "Escape" || key == "Tab") && handlers.editorKey(key, e.shiftKey == true)) {
                e.preventDefault()
                e.stopPropagation()
            }
        }
        asDynamic()["onBlur"] = { handlers.commit() }
    }
}

/**
 * A day's editor: antd's `DatePicker`, its calendar open, on the cell's day. A day picked commits it as `yyyy-MM-dd`, the
 * CSV's spelling; a day typed into its box is committed as typed when the box is left, and checked as any cell is. Tab
 * and Escape are the grid's, as in every editor.
 */
private fun ChildrenBuilder.dayEditor(edit: GridEdit, handlers: GridHandlers) {
    DatePicker {
        value = edit.text.trim().takeIf { it.isNotEmpty() }?.let { dayjs(it) }?.takeIf { it.isValid() }
        asDynamic()["autoFocus"] = true
        // Open for as long as the cell is edited, not only at first (issue #1965): no click leaves it closed.
        asDynamic()["open"] = true
        asDynamic()["format"] = DAYF.pattern
        asDynamic()["size"] = "small"
        style = js("({ width: '100%' })")
        onChange = { date, dateString -> handlers.choose(if (date == null) "" else dateString) }
        asDynamic()["onKeyDown"] = { e: dynamic ->
            val key = e.key as String
            if ((key == "Escape" || key == "Tab") && handlers.keyWithText(key, e.shiftKey == true, (e.target.value as? String).orEmpty())) {
                e.preventDefault()
                e.stopPropagation()
            }
        }
        asDynamic()["onBlur"] = { e: dynamic -> pickerBlur(e, handlers) }
    }
}

/**
 * A moment's editor (issue #1958): antd's `DatePicker` with its time, its calendar open, on the cell's moment as its wall
 * clock in the client's zone ([zonedPickerValue]), as a form's date-time field is. What is picked -- or typed into its
 * box and left -- goes to the cell as that wall clock, which the grid reads in the zone ([gridCellText]); one it already
 * reads keeps the cell as it is, so opening and closing the editor never moves a stored moment. Tab and Escape are the
 * grid's, as in every editor.
 */
private fun ChildrenBuilder.momentEditor(edit: GridEdit, handlers: GridHandlers) {
    val zone = entryZone()
    DatePicker {
        value = zonedPickerValue(edit.text, zone)
        showTime = true
        // antd's now is the browser's wall clock, not the client's: as a form's date-time field leaves it out.
        showNow = false
        asDynamic()["autoFocus"] = true
        // Open for as long as the cell is edited, not only at first (issue #1965): no click leaves it closed.
        asDynamic()["open"] = true
        asDynamic()["format"] = DAYF.moment
        asDynamic()["size"] = "small"
        style = js("({ width: '100%' })")
        onChange = { date, _ -> handlers.choose(date?.format(pickerWallFormat).orEmpty()) }
        asDynamic()["onKeyDown"] = { e: dynamic ->
            val key = e.key as String
            if ((key == "Escape" || key == "Tab") && handlers.keyWithText(key, e.shiftKey == true, (e.target.value as? String).orEmpty())) {
                e.preventDefault()
                e.stopPropagation()
            }
        }
        asDynamic()["onBlur"] = { e: dynamic -> pickerBlur(e, handlers) }
    }
}

/**
 * A day or moment editor's box losing focus (issue #2137). Focus moving into the picker's own calendar -- a press on a
 * day, which antd draws outside the grid -- is no leave: the box takes focus back and the edit stays open, so the pick
 * that follows commits the day picked. Committing here would end the edit with the box's old text before the pick reached
 * it. A blur anywhere else commits the box's text, as every editor's does.
 */
private fun pickerBlur(e: dynamic, handlers: GridHandlers) {
    if (blursIntoPicker(e.relatedTarget)) {
        e.target.focus()
        return
    }
    handlers.commitText((e.target.value as? String).orEmpty())
}

/** Whether [target], an element focus moves to, is in an antd picker's dropdown: its calendar or its time columns. */
private fun blursIntoPicker(target: dynamic): Boolean =
    target != null && target.closest != undefined && target.closest(".${GRIDC.pickerDropdown}") != null

/** How a day, and a moment's wall clock (issue #1958), are spelled in a grid's pickers: the day the CSV's own spelling. */
/** antd's class names the grid's pickers rely on (issue #2137). */
@Suppress("ConstPropertyName")
object GRIDC {
    /** The dropdown antd draws a `DatePicker`'s calendar in, outside the grid. */
    const val pickerDropdown = "ant-picker-dropdown"
}

@Suppress("ConstPropertyName")
object DAYF {
    const val pattern = "YYYY-MM-DD"
    const val moment = "YYYY-MM-DD HH:mm"
}

/**
 * A column's header, sortable: its [label] on a link-styled button that asks for [onSort], with an arrow and
 * `aria-sort` while the rows are sorted by it ([sorted]). The grid's and the read-only table's alike. Given the table's
 * [widths] (issue #1963), it carries a grip on its right edge that resizes the column ([ColumnGrip]), and is drawn at
 * the width set for it once the table has any.
 */
internal fun ChildrenBuilder.sortableHeader(
    column: TableColumn,
    label: String,
    sorted: GridSort?,
    widths: ColumnWidths? = null,
    /** The table's columns, which a column whose choices follow another names it by (issue #2169). */
    columns: List<TableColumn> = emptyList(),
    onSort: () -> Unit,
) {
    th {
        key = column.name.unsafeCast<Key>()
        className = ClassName(
            listOfNotNull(
                if (column.numeric) "op-num" else null,
                "data-grid-sortable",
                if (column.isComputed) "table-computed" else null,
                if (widths != null) "column-resizable" else null,
            ).joinToString(" "),
        )
        // The column's name, by which a grip finds the width each header is drawn at (issue #1963).
        asDynamic()[COLW.columnAttr] = column.name
        if (widths != null && widths.fixed) asDynamic()["style"] = widthStyle(widths.widths[column.name] ?: COLW.defaultWidth)
        asDynamic()["aria-sort"] = when {
            sorted == null -> "none"
            sorted.descending -> "descending"
            else -> "ascending"
        }
        // A computed column (issue #1952) says what it is worked out from, and a choice column its choices (issue #1965),
        // in antd's tooltip on the label: a browser's own title waits a second or more, and this one a moment.
        val tip = column.computed?.let { "Worked out from: ${it.text}" } ?: choicesTitle(column, columns)
        val sortButton: ChildrenBuilder.() -> Unit = { headerSortButton(column, label, sorted, onSort) }
        if (tip == null) {
            sortButton()
        } else {
            Tooltip {
                title = tip
                placement = "top"
                asDynamic()["mouseEnterDelay"] = GRIDK.tipDelaySeconds
                sortButton()
            }
        }
        if (widths != null) {
            ColumnGrip {
                this.column = column
                this.widths = widths
            }
        }
    }
}

/** A column header's label, a link-styled button asking for [onSort], with its computed pill and its sort arrow. */
private fun ChildrenBuilder.headerSortButton(column: TableColumn, label: String, sorted: GridSort?, onSort: () -> Unit) {
    Button {
        type = "link"
        size = "small"
        onClick = { onSort() }
        +label
        if (column.isComputed) {
            span {
                className = ClassName("data-grid-computed-pill")
                asDynamic()["aria-hidden"] = true
                +"ƒx"
            }
            span {
                className = ClassName("visually-hidden")
                +" (computed)"
            }
        }
        span {
            className = ClassName("data-grid-sort-mark")
            +when {
                sorted == null -> ""
                sorted.descending -> " ▼"
                else -> " ▲"
            }
        }
    }
}
