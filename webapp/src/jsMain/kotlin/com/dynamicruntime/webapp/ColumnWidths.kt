package com.dynamicruntime.webapp

import com.dynamicruntime.common.table.TableColumn
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.awaitCancellation
import org.w3c.dom.Element
import react.FC
import react.Props
import react.dom.html.ReactHTML.div
import react.useEffect
import react.useMemo
import react.useRef
import react.useState
import web.cssom.ClassName
import web.html.HTMLDivElement

/*
 * Resizable columns (issue #1963), in the data grid and the read-only table alike. Each header has a grip on its right
 * edge: dragged, it widens or narrows its column; double-clicked, it fits the column to its widest cell; focused, the
 * arrow keys move it. The widths are remembered in this browser (`localStorage`) for a table of the same columns,
 * wherever it is drawn -- the form's edit page, its view, a workflow's step -- and nothing is stored on the server.
 *
 * A table no one has resized lays itself out, as it always has. The first resize takes the width every column is drawn
 * at as its own, and from then the table is laid out by those widths (`table-layout: fixed`), as wide as they add up
 * to, scrolling sideways in its box past the card's width.
 *
 * Theme: #DTABL.
 */

/** Column widths' sizes and names (issue #1963). */
@Suppress("ConstPropertyName")
object COLW {
    /** Where the browser remembers a table's widths: this, then its columns' names ([columnWidthsKey]). */
    const val keyPrefix = "kdr.tableColumns."

    /** The narrowest any column is dragged to; a header's label may hold it wider ([columnMinWidth]). */
    const val minWidth = 56

    /** The widest a column is dragged or fitted to. */
    const val maxWidth = 1200

    /** The width of a column the remembered widths lack -- one the row type has gained since. */
    const val defaultWidth = 120

    /** The row number column's width in a grid whose widths are set. */
    const val rowNumberWidth = 56

    /** How far one arrow key press moves a grip. */
    const val keyStep = 16

    /** The room a header keeps beside its label for the grip, as wide as the grip (`.column-grip` in `app.css`). */
    const val gripRoom = 10

    /** The body class held while a column is dragged: no text selection, and the resize cursor throughout. */
    const val resizingClass = "col-resizing"

    /** What a storage report calls the remembered widths. */
    const val what = "a table's column widths"

    /** The attribute naming a header's column, by which a grip finds the width each header is drawn at. */
    const val columnAttr = "data-col"
}

/** Where the browser remembers the widths of a table of [columns]: the same for every table of those columns. */
fun columnWidthsKey(columns: List<TableColumn>): String = COLW.keyPrefix + columns.joinToString(",") { it.name }

/**
 * Widths as the browser remembers them, `day=120,amount=90`: each a column's name and its width in pixels, held to
 * [COLW.minWidth] and [COLW.maxWidth]. Anything else -- a part with no width, a width that is not a number -- is left
 * out, so a damaged entry costs its column's width, not the table's.
 */
fun parseColumnWidths(text: String?): Map<String, Int> =
    text.orEmpty().split(',').mapNotNull { part ->
        val name = part.substringBefore('=', "").trim().ifEmpty { return@mapNotNull null }
        val width = part.substringAfter('=').trim().toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        name to width.coerceIn(COLW.minWidth, COLW.maxWidth)
    }.toMap()

/** [widths] as the browser remembers them ([parseColumnWidths] reads them back). */
fun columnWidthsText(widths: Map<String, Int>): String = widths.entries.joinToString(",") { "${it.key}=${it.value}" }

/** A column's width for [wanted] pixels: at least its header's [min] and [COLW.minWidth], at most [COLW.maxWidth]. */
fun columnWidthFor(wanted: Int, min: Int = COLW.minWidth): Int =
    wanted.coerceIn(maxOf(min, COLW.minWidth), maxOf(min, COLW.maxWidth))

/** The width of a table of [columns] laid out by [widths]: each column's, or [COLW.defaultWidth] for one they lack. */
fun columnsWidth(columns: List<TableColumn>, widths: Map<String, Int>): Int =
    columns.sumOf { widths[it.name] ?: COLW.defaultWidth }

/**
 * A table's column widths as a person has set them (issue #1963), by column name -- empty while the table lays itself
 * out -- and [update], which sets them and, when told to `remember`, keeps them in the browser (an empty set forgets
 * them). A drag updates without remembering as it goes, and remembers once it ends.
 */
class ColumnWidths(
    val columns: List<TableColumn>,
    val widths: Map<String, Int>,
    val update: (widths: Map<String, Int>, remember: Boolean) -> Unit,
) {
    /** Whether the table is laid out by these widths rather than by itself. */
    val fixed: Boolean get() = widths.isNotEmpty()

    /** The width the table is laid out at, its columns' widths added up, when [fixed]. */
    val tableWidth: Int get() = columnsWidth(columns, widths)
}

/**
 * The widths set since the page loaded, by key, and the tables drawn of each key: a change to one table's widths is
 * told to every table of its columns on the page at once -- a claim's lines read-only in one step and as a grid in
 * another -- not only after a reload, as the browser's copy would tell them.
 */
private object PageColumnWidths {
    val set = HashMap<String, Map<String, Int>>()
    val tables = HashMap<String, MutableSet<(Map<String, Int>) -> Unit>>()

    fun put(key: String, widths: Map<String, Int>) {
        set[key] = widths
        tables[key]?.toList()?.forEach { it(widths) }
    }
}

/**
 * The widths of a table of [columns]: those set on this page for a table of its columns, else those the browser
 * remembers for them -- and as the person sets them, here or in another table of the same columns.
 */
fun useColumnWidths(columns: List<TableColumn>): ColumnWidths {
    val key = columnWidthsKey(columns)
    val stored = useMemo(key) { parseColumnWidths(localStorageGet(key, COLW.what)) }
    val heardState = useState<Pair<String, Map<String, Int>>?>(null)
    val heard = heardState.component1()?.takeIf { it.first == key }?.second
    val setHeard = heardState.component2()
    // Told of every change to a table of these columns while drawn, this one's included.
    useEffect(key) {
        val listener: (Map<String, Int>) -> Unit = { widths -> setHeard(key to widths) }
        PageColumnWidths.tables.getOrPut(key) { mutableSetOf() }.add(listener)
        try {
            awaitCancellation()
        } finally {
            PageColumnWidths.tables[key]?.remove(listener)
        }
    }
    return ColumnWidths(columns, heard ?: PageColumnWidths.set[key] ?: stored) { next, remember ->
        PageColumnWidths.put(key, next)
        if (remember) {
            if (next.isEmpty()) localStorageRemove(key, COLW.what) else localStorageSet(key, columnWidthsText(next), COLW.what)
        }
    }
}

/** A style object setting an element's width to [width] pixels. */
fun widthStyle(width: Int): dynamic {
    val style: dynamic = js("({})")
    style.width = "${width}px"
    return style
}

/** A table's style once its widths are set: laid out by its columns' widths, and [width] pixels wide in all. */
fun fixedTableStyle(width: Int): dynamic {
    val style: dynamic = js("({})")
    style.tableLayout = "fixed"
    style.width = "${width}px"
    return style
}

/** The widths every column of [th]'s header row is drawn at, by column name (each header's `data-col`). */
private fun drawnWidths(th: dynamic): Map<String, Int> {
    val row = th.parentElement ?: return emptyMap()
    val cells = row.children
    val count = (cells.length as Number).toInt()
    return (0 until count).mapNotNull { i ->
        val cell = cells[i]
        val name = cell.getAttribute(COLW.columnAttr) as? String ?: return@mapNotNull null
        name to (cell.offsetWidth as Number).toInt()
    }.toMap()
}

/** An element's left and right padding added up, in pixels. */
private fun horizontalPadding(element: dynamic): Double {
    val style = window.getComputedStyle(element.unsafeCast<Element>())
    return (style.paddingLeft.removeSuffix("px").toDoubleOrNull() ?: 0.0) + (style.paddingRight.removeSuffix("px").toDoubleOrNull() ?: 0.0)
}

/** A canvas's 2D context, for measuring text in a cell's font. */
private fun measuringContext(): dynamic = document.createElement("canvas").asDynamic().getContext("2d")

/** Sets [context]'s font to [cell]'s, and answers the cell's padding: what its text is measured with. */
private fun measureLike(cell: dynamic, context: dynamic): Double {
    val style = window.getComputedStyle(cell.unsafeCast<Element>())
    context.font = "${style.fontStyle} ${style.fontWeight} ${style.fontSize} ${style.fontFamily}"
    return horizontalPadding(cell)
}

/** The width [source]'s lines need in [context]'s font as it is set, with [padding]. */
private fun linesWidth(source: dynamic, context: dynamic, padding: Double): Double {
    val text = (source.innerText as? String).orEmpty()
    val widest = text.split('\n').maxOfOrNull { (context.measureText(it).width as Number).toDouble() } ?: 0.0
    return widest + padding
}

/** The width [cell]'s own lines need -- of [source], its text by default -- in the cell's font, with its padding. */
private fun textWidth(cell: dynamic, context: dynamic, source: dynamic = cell): Double =
    linesWidth(source, context, measureLike(cell, context))

/**
 * The width [th]'s column's footer needs, 0 with none: a grid's summary -- its function's picker and its value, side by
 * side, as wide as they draw however narrow the column -- or a read-only table's summary text.
 */
private fun footerWidth(th: dynamic, context: dynamic): Double {
    val cell = th.closest("table")?.tFoot?.rows?.item(0)?.cells?.item((th.cellIndex as Number).toInt()) ?: return 0.0
    val summary = cell.querySelector(".data-grid-summary") ?: return textWidth(cell, context)
    val parts = summary.children
    val count = (parts.length as Number).toInt()
    val gapText = window.getComputedStyle(summary.unsafeCast<Element>()).asDynamic().columnGap as? String
    val gap = gapText?.removeSuffix("px")?.toDoubleOrNull() ?: 0.0
    val drawn = (0 until count).sumOf { (parts[it].offsetWidth as Number).toDouble() } + gap * maxOf(0, count - 1)
    return drawn + horizontalPadding(cell)
}

/**
 * The narrowest [th]'s column is drawn: wide enough for its header's label -- the sort button, its marks with it -- and
 * the grip, and for its footer's summary ([footerWidth]), which would otherwise spill into the next column.
 */
private fun columnMinWidth(th: dynamic): Int {
    val label = th.querySelector("button")
    val labelWidth = ((label?.scrollWidth as? Number)?.toInt() ?: 0) + horizontalPadding(th) + COLW.gripRoom
    return columnWidthFor(maxOf(labelWidth, footerWidth(th, measuringContext())).toInt() + 1)
}

/**
 * The width that fits [th]'s column to its widest cell: the header's label and each body cell's lines, measured in the
 * cell's own font with its padding ([textWidth]), and its footer ([columnMinWidth]); at most [COLW.maxWidth]. A column's
 * body cells share one font and padding, so they are read from its first cell alone: a thousand rows cost one style
 * read, not a thousand.
 */
private fun fittedWidth(th: dynamic): Int {
    val table = th.closest("table") ?: return COLW.defaultWidth
    val index = (th.cellIndex as Number).toInt()
    val context = measuringContext()
    var widest = textWidth(th, context, th.querySelector("button") ?: th)
    val bodies = table.tBodies
    for (b in 0 until (bodies.length as Number).toInt()) {
        val rows = bodies[b].rows
        var padding: Double? = null
        for (r in 0 until (rows.length as Number).toInt()) {
            val cell = rows[r].cells[index] ?: continue
            val cellPadding = padding ?: measureLike(cell, context).also { padding = it }
            widest = maxOf(widest, linesWidth(cell, context, cellPadding))
        }
    }
    return columnWidthFor(widest.toInt() + COLW.gripRoom + 2, columnMinWidth(th))
}

/** A drag under way: the widths it started from, where the pointer went down, the column's width then, and its least. */
class ColumnDrag(val base: Map<String, Int>, val startX: Double, val startWidth: Int, val min: Int) {
    var moved: Map<String, Int>? = null
}

external interface ColumnGripProps : Props {
    /** The column the grip resizes. */
    var column: TableColumn

    /** The table's widths, which the grip changes. */
    var widths: ColumnWidths
}

/**
 * The grip on a header's right edge (issue #1963). Dragged, it moves the edge as far as the pointer moves, and remembers
 * the widths when the drag ends, however it ends; a click without a move changes nothing. The first resize of a table
 * takes the widths its columns are drawn at as their own ([drawnWidths]), so only the column dragged changes. A
 * double-click fits the column to its widest cell ([fittedWidth]); ← and → move the edge by [COLW.keyStep] while the
 * grip has focus. No column goes narrower than its header's label ([columnMinWidth]).
 */
val ColumnGrip = FC<ColumnGripProps> { props ->
    val name = props.column.name
    val drag = useRef<ColumnDrag>(null)
    val latest = useRef(props.widths)
    latest.current = props.widths

    /** The widths to start from: those set, and for any column without one, the width it is drawn at. */
    fun base(th: dynamic): Map<String, Int> = drawnWidths(th) + latest.current!!.widths

    fun finish() {
        drag.current?.moved?.let { latest.current!!.update(it, true) }
        drag.current = null
        document.body?.classList?.remove(COLW.resizingClass)
    }

    // The width the column is drawn at, which a focusable separator must say (aria-valuenow): read once it is drawn, set
    // or not, and set on the grip directly, so reading it redraws nothing.
    val grip = useRef<HTMLDivElement>(null)
    useEffect {
        val element = grip.current?.asDynamic() ?: return@useEffect
        val drawn = (element.parentElement?.offsetWidth as? Number)?.toInt() ?: return@useEffect
        element.setAttribute("aria-valuenow", drawn.toString())
    }
    div {
        ref = grip
        className = ClassName("column-grip")
        asDynamic()["role"] = "separator"
        asDynamic()["aria-orientation"] = "vertical"
        asDynamic()["aria-label"] = "Width of ${props.column.label}"
        asDynamic()["aria-valuemin"] = COLW.minWidth
        asDynamic()["aria-valuemax"] = COLW.maxWidth
        title = "Drag to resize; double-click to fit"
        tabIndex = 0
        onPointerDown = { e ->
            e.preventDefault()
            e.stopPropagation()
            val target = e.currentTarget.asDynamic()
            val th = target.parentElement
            val from = base(th)
            drag.current = ColumnDrag(from, e.clientX, from[name] ?: COLW.defaultWidth, columnMinWidth(th))
            document.body?.classList?.add(COLW.resizingClass)
            target.setPointerCapture(e.pointerId)
        }
        onPointerMove = { e ->
            drag.current?.let { d ->
                val next = columnWidthFor(d.startWidth + (e.clientX - d.startX).toInt(), d.min)
                if (next != d.startWidth || d.moved != null) {
                    val widths = d.base + (name to next)
                    d.moved = widths
                    latest.current!!.update(widths, false)
                }
            }
        }
        // Fires once a drag ends, by the pointer going up (the capture is released with it) or by the browser cancelling
        // it, so it is where a drag is finished.
        onLostPointerCapture = { finish() }
        // A drag whose capture never took hold has no capture to lose, so it ends with the pointer itself.
        onPointerUp = { e -> if (e.currentTarget.asDynamic().hasPointerCapture(e.pointerId) != true) finish() }
        onPointerCancel = { e -> if (e.currentTarget.asDynamic().hasPointerCapture(e.pointerId) != true) finish() }
        onDoubleClick = { e ->
            e.stopPropagation()
            val th = e.currentTarget.asDynamic().parentElement
            latest.current!!.update(base(th) + (name to fittedWidth(th)), true)
        }
        onKeyDown = { e ->
            val step = when (e.key) {
                "ArrowLeft" -> -COLW.keyStep
                "ArrowRight" -> COLW.keyStep
                else -> 0
            }
            if (step != 0) {
                e.preventDefault()
                e.stopPropagation()
                val th = e.currentTarget.asDynamic().parentElement
                val from = base(th)
                val next = columnWidthFor((from[name] ?: COLW.defaultWidth) + step, columnMinWidth(th))
                latest.current!!.update(from + (name to next), true)
            }
        }
    }
}
