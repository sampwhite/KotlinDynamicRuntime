package com.dynamicruntime.common.table

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.report.ReportKind
import com.dynamicruntime.common.gedra.report.plainNumberOrNull
import com.dynamicruntime.common.gedra.report.reportKindOf
import com.dynamicruntime.common.gedra.report.reportNumber
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.schema.SchOuterWhitespace
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.choiceText
import com.dynamicruntime.common.schema.choicesFor
import com.dynamicruntime.common.schema.coerceAndValidate
import com.dynamicruntime.common.schema.parseExactBool
import com.dynamicruntime.common.schema.uniquenessKey
import com.dynamicruntime.common.util.ScriptError
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.formatDay
import com.dynamicruntime.common.util.parseDayOrNull
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/** A table's bounds and defaults (issue #1882). Each name matches its value. */
@Suppress("ConstPropertyName")
object DTAB {
    /** The most rows a table field's table holds when the field does not say (`g-fileMaxRows`). */
    const val defaultMaxRows = 1000

    /** The most problems a read of a table reports: enough to fix a file by, a page's worth. */
    const val maxProblems = 20

    /**
     * What joins the choices of a cell holding several (issue #2011): `meals;taxi`, each a choice's value. Never the CSV's
     * own comma, so such a cell needs no quoting; a choice whose value holds it is refused for such a column.
     */
    const val choiceSeparator = ";"

    /**
     * How many columns deep choices may follow one another (issue #2169): a chapter its section, a section its volume. Far
     * past any table's; the schema parser refuses a circle.
     */
    const val maxFollowDepth = 20
}

/**
 * One column of a table (issue #1882): a property of the table field's row type -- its [name], which the CSV's header
 * names it by, the [label] a person reads, its [type], whether a row must have it ([required]), and its [kind], which
 * says how its cells are read and combined. A **computed** column (issue #1952) carries the expression its value is
 * worked out from ([computed], `g-computed`), and is never typed into. A column holding **several choices** in a cell
 * (issue #2011, [multiple]) is a list of text choices; its [type] is then the list's item type, which holds the choices,
 * so they read as a single choice's do.
 */
class TableColumn(
    val name: String,
    val label: String,
    val type: SchType,
    val required: Boolean,
    val kind: ReportKind,
    val computed: ScriptExpression? = null,
    /**
     * Whether a cell holds several choices (issue #2011): its value a list of the choices' values, written in the cell
     * joined by [DTAB.choiceSeparator] (`meals;taxi`). An empty cell is no value, so a required column needs one choice.
     */
    val multiple: Boolean = false,
) {
    /** Whether this column's value is worked out from the row's other cells ([computeRow]), not typed. */
    val isComputed: Boolean get() = computed != null

    /** Whether this column's cells are numbers: a [ReportKind.number], drawn right-aligned and summed. */
    val numeric: Boolean get() = kind == ReportKind.number

    /** Whether this column holds whole numbers only. */
    val whole: Boolean get() = type.jsonType == SCT.integer

    /**
     * Whether this column holds a **moment** -- a date and time (`date-time`, issue #1958) -- rather than a day: stored
     * in UTC with its zone (`2026-11-01T07:30:00Z`), so a file means one thing wherever it is read, and shown and
     * entered in the client's zone, which is the browser's to apply ([typedCell] reads only a moment that says its zone).
     */
    val moment: Boolean get() = type.format == SFMT.dateTime

    /** Whether a cell must be one of a closed list of choices: its value, or its label, which reads as the value. */
    val closedChoices: Boolean get() = type.options != null && !type.openOptions

    /**
     * Whether a cell is picked from a list (issue #1965): a choice, closed or open -- its list written in the schema, or
     * a sourced one (`g-optionsSource`) the served schema carries filled in -- or a yes or no.
     */
    val picksFromList: Boolean get() = !isComputed && (type.options != null || kind == ReportKind.boolean)

    /**
     * The choices this column offers in a row whose cells, in [columns]' order, are [cells] (issue #2169): those for the
     * row's value of the column its `g-optionsBy` names ([choicesFor]), or all of them when it names none. Null when the
     * column has no choices. That column's cell is read as any is ([typedCell]), so a section written `2.0`, or by its
     * label as a file's may be, is section 2 -- the label among that column's own choices in this row, since what it
     * follows may itself follow another ([depth] deep).
     */
    fun choicesInRow(columns: List<TableColumn>, cells: List<String>, depth: Int = 0): List<SchOption>? {
        val by = type.optionsBy ?: return type.options
        if (depth > DTAB.maxFollowDepth) throw KdrException("The choices of '$name' follow more than ${DTAB.maxFollowDepth} other columns.")
        val at = columns.indexOfFirst { it.name == by }
        val cell = cells.getOrNull(at) ?: return type.choicesFor(null)
        val offered = columns[at].choicesInRow(columns, cells, depth + 1)
        val value = typedCell(cell, columns[at], offered).value
        return type.choicesFor(value as? Number ?: canonicalText(cell, columns[at], offered))
    }

    /**
     * How many columns must be set before this one's cell can be read among its row's choices (issue #2169): none when its
     * choices follow no other, else one more than the column they follow.
     */
    fun followDepth(columns: List<TableColumn>, depth: Int = 0): Int {
        if (depth > DTAB.maxFollowDepth) throw KdrException("The choices of '$name' follow more than ${DTAB.maxFollowDepth} other columns.")
        val followed = type.optionsBy?.let { by -> columns.firstOrNull { it.name == by } } ?: return 0
        return 1 + followed.followDepth(columns, depth + 1)
    }

    /**
     * Whether [cell] already holds only values of this column -- a number, or the values of its choices -- rather than a
     * label, or text that may become one once the column its choices follow is set (issue #2169).
     */
    fun holdsValues(cell: String): Boolean {
        if (numeric) return plainNumberOrNull(cell.trim()) != null
        val values = type.options.orEmpty().map { it.value }.toSet()
        val parts = if (multiple) cell.split(DTAB.choiceSeparator).map { it.trim() }.filter { it.isNotEmpty() } else listOf(cell.trim())
        return parts.all { it in values }
    }

    override fun toString(): String = name
}

/**
 * The columns of [rowType], in the order it declares them (issue #1882). The parser holds a table field's row type to
 * scalar columns and lists of text choices (issue #2011), so each has a kind; a property with none -- reached only
 * through a type the parser never judged -- is left out rather than read as text.
 */
fun tableColumns(rowType: SchType): List<TableColumn> = rowType.properties.values.mapNotNull { prop ->
    val type = prop.valueType
    // A list of choices: its cells read as its items, several to a cell.
    val multiple = type.jsonType == SCT.array
    val cellType = if (multiple) type.itemType ?: return@mapNotNull null else type
    val kind = reportKindOf(cellType) ?: return@mapNotNull null
    // Parsed again from the text the schema parser already judged, so it does not fail here.
    val computed = type.computed?.let { ScriptExpression.parse(it) }
    TableColumn(prop.name, prop.title ?: type.title ?: prop.name, cellType, prop.name in rowType.required, kind, computed, multiple)
}

/**
 * A row's computed cells (issue #1952), worked out by [computeRow]: each computed column's [values] by name (an empty
 * one left out), its stored [texts] -- what a grid shows and a file holds -- the [problems] of those that could not be
 * worked out, and, for each left empty for want of an input, the labels of the inputs it is [waiting] on.
 */
class ComputedRow(
    val values: Map<String, Any?>,
    val texts: Map<String, String>,
    val problems: Map<String, String>,
    val waiting: Map<String, List<String>>,
)

/**
 * The computed cells of a row whose typed cells are [typed] (issue #1952), by the same code in the browser and on the
 * server, so a grid and a save cannot disagree. Each computed column of [columns] is worked out in the order its inputs
 * allow -- one computed from another after it -- over the row's values, a day as its `yyyy-MM-dd` text:
 *
 * - **Its result read as its column's type**, through its text and [typedCell], so a number, a day, or a choice is held
 *   to what a typed cell is. A fraction is first rounded to [TableSummary.avgPlaces] places -- binary floating point's
 *   noise, not an amount's digits -- so `3 * 1.10` is `3.3`.
 * - **An input not filled in** leaves the cell empty, which is no problem: a row part-way typed is normal. It is
 *   [ComputedRow.waiting] on those inputs, which a grid says.
 * - **Anything else** -- a division by zero, a value of the wrong kind -- is the cell's problem, which stops a save.
 *
 * Theme: #DTABL.
 */
fun computeRow(columns: List<TableColumn>, typed: Map<String, Any?>): ComputedRow {
    val values = LinkedHashMap<String, Any?>()
    val texts = LinkedHashMap<String, String>()
    val problems = LinkedHashMap<String, String>()
    val waiting = LinkedHashMap<String, List<String>>()
    val computed = columns.filter { it.isComputed }
    if (computed.isEmpty()) return ComputedRow(values, texts, problems, waiting)
    val byName = columns.associateBy { it.name }
    // The row as the expressions read it ([scriptValue]): a number column's value a decimal, and a day its text.
    val data = LinkedHashMap<String, Any?>()
    typed.forEach { (name, value) ->
        val column = byName[name]
        if (column != null && !column.isComputed) data[name] = scriptValue(value, column)
    }
    fun inputsOf(column: TableColumn): Set<String> {
        val paths = column.computed!!.paths
        return (paths.required + paths.optional).map { it.substringBefore('.').substringBefore('[') }.toSet()
    }
    var pending = computed
    // Each pass works out those whose computed inputs are done; the parser refuses a cycle, which would stop it.
    while (pending.isNotEmpty()) {
        val ready = pending.filter { column -> inputsOf(column).none { input -> pending.any { it.name == input } } }
        if (ready.isEmpty()) break
        for (column in ready) {
            val result = try {
                column.computed!!.evaluate(data)
            } catch (e: KdrException) {
                val code = e.extraData[KdrException.errorCodeKey]
                if (code == ScriptError.missingKey || code == ScriptError.nullValue) {
                    val missing = column.computed!!.paths.required
                        .map { it.substringBefore('.').substringBefore('[') }
                        .filter { data[it] == null }
                        .map { byName[it]?.label ?: it }
                    waiting[column.name] = missing.distinct()
                } else {
                    problems[column.name] = "can't be worked out: ${e.message}"
                }
                continue
            }
            if (result == null) continue
            val text = when (result) {
                is Number -> computedNumberText(result) ?: run {
                    problems[column.name] = "can't be worked out: it is not a finite number."
                    continue
                }
                is Boolean, is String -> result.toString()
                else -> {
                    problems[column.name] = "works out to a list or an object, not a value a cell holds."
                    continue
                }
            }
            val read = typedCell(text, column)
            if (read.problem != null) {
                problems[column.name] = "works out to $text, which ${read.problem.removePrefix("'$text' ")}"
                continue
            }
            texts[column.name] = canonicalText(text, column)
            if (read.value != null) {
                values[column.name] = read.value
                data[column.name] = scriptValue(read.value, column)
            }
        }
        pending = pending - ready.toSet()
    }
    return ComputedRow(values, texts, problems, waiting)
}

/**
 * [value], a typed cell of [column], as an expression reads it. A number column's value is a decimal even when it is
 * whole -- a cell keeps `10` whole, and the language divides two whole numbers as whole numbers, so `total / quantity`
 * would give 2 for 10 and 4 -- so only two integer columns divide as whole numbers. A day is its `yyyy-MM-dd` text, a
 * moment its ISO UTC text ([momentCellText], issue #1958); anything else is as it is.
 */
fun scriptValue(value: Any?, column: TableColumn): Any? = when {
    value is LocalDate -> value.formatDay()
    value is Instant -> momentCellText(value)
    value is Long && column.kind == ReportKind.number && !column.whole -> value.toDouble()
    else -> value
}

/**
 * A computed number as a cell stores it -- a whole one without a fraction, and a fraction rounded to
 * [TableSummary.avgPlaces] places, written as the JVM and JS write it alike for an amount's digits -- or null for one
 * that is not finite.
 */
private fun computedNumberText(value: Number): String? {
    // Only a Long is told apart: in JS every other number passes `is Int`, a fraction too, which would skip the rounding.
    if (value is Long) return value.toString()
    return reportNumber(TableSummary.roundTo(value.toDouble(), TableSummary.avgPlaces))?.toString()
}

/** One cell's text read as its column's type: its [value] -- null for an empty cell -- or the [problem] with it. */
class TypedCell(val value: Any?, val problem: String? = null)

/**
 * [text], a cell of [column], read as the column's type (issue #1882): an empty cell is no value; a number by
 * [plainNumberOrNull], the same on the JVM and in JS -- a whole number kept whole, and one written with a fraction that
 * is whole (`12.0`) read as the whole number it is ([reportNumber], a report's rule); a boolean by its spellings
 * ([parseExactBool]); a day as `yyyy-MM-dd`; and a choice by its value, then by its label, ignoring case. Every cell is
 * read without the spaces around it, as a form's field is (issue #765) -- free text too, unless its column keeps them
 * ([SchOuterWhitespace.keep]). What else the column asks -- bounds, required, a pattern -- is the validator's to judge
 * ([readTable]). A label is read only among [choices], those the cell's row offers ([TableColumn.choicesInRow], issue
 * #2169), since another row's names a value this row would name differently; any choice's value is read as itself.
 *
 * Theme: #DTABL.
 */
fun typedCell(text: String, column: TableColumn, choices: List<SchOption>? = column.type.options): TypedCell {
    val cell = text.trim()
    if (cell.isEmpty()) return TypedCell(null)
    if (column.multiple) return typedChoices(cell, column, choices)
    val shown = if (cell.length > 40) cell.take(40) + "…" else cell
    return when (column.kind) {
        ReportKind.number -> {
            val number = cell.toLongOrNull() ?: plainNumberOrNull(cell)?.let { reportNumber(it) }
            val all = column.type.options
            when {
                // A number field's choice by its label (issue #2169), one of the row's: its value is the number.
                number == null && all != null -> choices?.let { choiceNamed(cell, it) }
                    ?.let { typedCell(it.value, column, choices) }
                    ?: TypedCell(null, if (column.closedChoices) "'$shown' is not one of the choices." else "'$shown' is not a number.")
                number == null -> TypedCell(null, "'$shown' is not a number.")
                // Checked against all its choices, as the server checks it.
                column.closedChoices && all!!.none { it.value == choiceText(number) } -> TypedCell(null, "'$shown' is not one of the choices.")
                number is Long || !column.whole -> TypedCell(number)
                // Whole, but past what a Double holds exactly, which a Long would invent digits for.
                number.toDouble() == kotlin.math.floor(number.toDouble()) -> TypedCell(null, "'$shown' is too large a whole number.")
                else -> TypedCell(null, "'$shown' is not a whole number.")
            }
        }
        ReportKind.boolean -> parseExactBool(cell)?.let { TypedCell(it) }
            ?: TypedCell(null, "'$shown' is not yes or no (true or false).")
        ReportKind.date -> if (column.moment) {
            parseMomentOrNull(cell)?.let { TypedCell(it) }
                ?: TypedCell(null, "'$shown' is not a date and time with its zone (such as 2026-11-01T07:30:00Z).")
        } else {
            cell.parseDayOrNull()?.let { TypedCell(it) } ?: TypedCell(null, "'$shown' is not a day (yyyy-MM-dd).")
        }
        ReportKind.string -> {
            val options = column.type.options
            val free = if (column.type.outerWhitespace == SchOuterWhitespace.keep) text else cell
            if (options == null) return TypedCell(free)
            val chosen = rowChoiceNamed(cell, choices, options)
            when {
                chosen != null -> TypedCell(chosen.value)
                column.closedChoices -> TypedCell(null, "'$shown' is not one of the choices.")
                else -> TypedCell(free)
            }
        }
    }
}

/** The choice of [options] that [part] names: by its value, then by its label, then by its value ignoring case. */
private fun choiceNamed(part: String, options: List<SchOption>): SchOption? =
    options.firstOrNull { it.value == part }
        ?: options.firstOrNull { it.label.equals(part, ignoreCase = true) }
        ?: options.firstOrNull { it.value.equals(part, ignoreCase = true) }

/**
 * The choice [part] names in a row offering [choices] of a column's [all] (issue #2169): one of the row's by value or
 * label ([choiceNamed]), else any by its value alone.
 */
private fun rowChoiceNamed(part: String, choices: List<SchOption>?, all: List<SchOption>): SchOption? =
    choices?.let { choiceNamed(part, it) } ?: all.firstOrNull { it.value == part } ?: all.firstOrNull { it.value.equals(part, ignoreCase = true) }

/**
 * [cell], not blank, a cell of a column holding several choices (issue #2011), read as the list of their values: split
 * on [DTAB.choiceSeparator], each part read as a single choice is ([rowChoiceNamed]) without the spaces around it, a part
 * named twice kept once, in the order written. **Commas** separate them too where the cell has no semicolon and every
 * comma-separated part is one of the choices -- "Meals, Taxi", as a person types it or a spreadsheet pastes it -- so an
 * open choice of free text holding a comma stays one. A part off a closed list is the cell's problem; an open list keeps
 * it as written. Nothing but separators is no value.
 */
private fun typedChoices(cell: String, column: TableColumn, choices: List<SchOption>?): TypedCell {
    val all = column.type.options.orEmpty()
    fun parts(by: String) = cell.split(by).map { it.trim() }.filter { it.isNotEmpty() }
    val bySeparator = parts(DTAB.choiceSeparator)
    val byComma = if (DTAB.choiceSeparator !in cell && ',' in cell) parts(",") else emptyList()
    val written = byComma.takeIf { it.size > 1 && it.all { part -> rowChoiceNamed(part, choices, all) != null } } ?: bySeparator
    val values = LinkedHashSet<String>()
    for (part in written) {
        val chosen = rowChoiceNamed(part, choices, all)
        when {
            chosen != null -> values.add(chosen.value)
            column.closedChoices -> {
                val shown = if (part.length > 40) part.take(40) + "…" else part
                return TypedCell(null, "'$shown' is not one of the choices.")
            }
            else -> values.add(part)
        }
    }
    return if (values.isEmpty()) TypedCell(null) else TypedCell(values.toList())
}

/**
 * [text], a cell of [column], as it is stored (issue #1882): a choice as its value, a boolean as `true` or `false`, a
 * day as `yyyy-MM-dd`, several choices as their values joined by [DTAB.choiceSeparator] (issue #2011). Anything else --
 * a number above all, which is kept as typed rather than rounded through a format -- and a cell that does not read as
 * its type, is left as it is. A label is read among [choices], those the cell's row offers ([typedCell]).
 */
fun canonicalText(text: String, column: TableColumn, choices: List<SchOption>? = column.type.options): String {
    val typed = typedCell(text, column, choices)
    if (typed.problem != null) return text
    return when (val value = typed.value) {
        null -> ""
        is Boolean -> value.toString()
        is LocalDate -> value.formatDay()
        is Instant -> momentCellText(value)
        is String -> if (column.type.options != null) value else text
        // A number picked by its label (issue #2169) is stored as the number.
        is Number -> if (column.type.options != null) choiceText(value) ?: text.trim() else text.trim()
        is List<*> -> value.joinToString(DTAB.choiceSeparator)
        else -> text.trim()
    }
}

/**
 * [text] read as a **moment that says its zone** (issue #1958): ISO-8601, a date and a time to the minute or finer,
 * then `Z` or an offset (`2026-11-01T07:30:00Z`, `2026-11-01T01:30-05:00`). Null for anything else -- above all a bare
 * date and time, whose zone a cell cannot know: the grid reads one in the client's zone before it is stored, and a file
 * uploaded whole is refused one.
 */
fun parseMomentOrNull(text: String): Instant? {
    val cell = text.trim()
    val m = momentPattern.matchEntire(cell) ?: return null
    // Seconds written, so the ISO parser on both platforms reads it alike. A fraction follows only seconds.
    val full = if (m.groupValues[2].isEmpty()) "${m.groupValues[1]}:00${m.groupValues[3]}" else cell
    return try {
        Instant.parse(full)
    } catch (_: IllegalArgumentException) {
        null
    }
}

private val momentPattern = Regex("""^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2})(:\d{2}(?:\.\d{1,9})?)?(Z|[+-]\d{2}:\d{2})$""")

/**
 * A moment as a table stores it (issue #1958): ISO-8601 in UTC with `Z`, its fraction of a second written only when it
 * has one -- `2026-11-01T07:30:00Z`, `2026-11-01T07:30:00.123Z` -- so a round trip keeps milliseconds and adds none.
 */
fun momentCellText(at: Instant): String = at.toString()

/**
 * [value], a field of a list's item (issue #1953), as the text of [column]'s cell: what a grid edits it as. An absent
 * value is an empty cell; a yes or no and a day are spelled as a stored table spells them; a list of choices (issue
 * #2011) as their values joined; a whole number has no
 * fraction, and any other number is written in full, never rounded to a format's places; text, and a value of the
 * wrong type, is shown as it is -- so the grid marks it, as the form's validator would.
 *
 * Theme: #DTABL.
 */
fun cellTextOf(value: Any?, column: TableColumn, choices: List<SchOption>? = column.type.options): String = when (value) {
    null -> ""
    is String -> canonicalText(value, column, choices)
    // Several choices (issue #2011): the values joined, each read as the column reads one.
    is List<*> -> canonicalText(value.mapNotNull { it?.toString() }.joinToString(DTAB.choiceSeparator), column, choices)
    is Boolean -> value.toString()
    is LocalDate -> value.formatDay()
    is Instant -> momentCellText(value)
    is Long -> value.toString()
    // Before any other number: in JS every number is a Double (and an Int).
    // A fraction as its shortest exact text, which reads back as the same number on both platforms.
    is Double -> if (value.isFinite() && value == kotlin.math.floor(value) && kotlin.math.abs(value) < 1e15) {
        value.toLong().toString()
    } else {
        value.toString()
    }
    is Number -> value.toString()
    else -> value.toString()
}

/**
 * [value], a cell's typed value ([typedCell]), as it is stored in a form's JSON (issue #1953): a day as its
 * `yyyy-MM-dd` text, a moment as its ISO UTC text ([momentCellText], issue #1958), anything else as it is.
 */
fun jsonValueOf(value: Any?): Any? = when (value) {
    is LocalDate -> value.formatDay()
    is Instant -> momentCellText(value)
    else -> value
}

/** One problem with a table: the data [row] (from 1) and [column] it is in, when it is in one, and its [message]. */
class TableProblem(val row: Int?, val column: String?, val message: String) {
    override fun toString(): String = message
}

/**
 * A table read against its row type ([readTable]): its [columns], the [header] its file named them by, its [rows] as
 * typed data -- each row's values by column name, an empty cell left out -- and its [problems].
 */
class TableRead(
    val columns: List<TableColumn>,
    val header: List<String>,
    val rows: List<Map<String, Any?>>,
    val problems: List<TableProblem>,
) {
    val ok: Boolean get() = problems.isEmpty()
}

/**
 * What keeps [header], a CSV table's, from naming [columns], each a sentence, or none when it names them: a name that is
 * no column, and a required column it leaves out (an optional one left out is empty in every row). What a save's
 * [readTable] refuses, and the grid's load of a file (issue #1955) too.
 *
 * Theme: #DTABL.
 */
fun tableHeaderProblems(columns: List<TableColumn>, header: List<String>): List<String> {
    val names = columns.map { it.name }.toSet()
    val unknown = header.filter { it !in names }
    val missing = columns.filter { it.required && it.name !in header }
    return listOfNotNull(
        unknown.takeIf { it.isNotEmpty() }?.let {
            "The header names ${it.joinToString(", ") { name -> "'$name'" }}, which ${if (it.size == 1) "is" else "are"} " +
                "not a column of this table. Its columns are: ${columns.joinToString(", ") { c -> c.name }}."
        },
        missing.takeIf { it.isNotEmpty() }?.let {
            "The header has no ${it.joinToString(", ") { c -> "'${c.name}'" }}, which every row must have."
        },
    )
}

/**
 * [text], a CSV table, read against [rowType] (issue #1882) -- what a save checks a table field's file against, and
 * what its summaries are computed from.
 *
 * - **The header** names the columns, in any order. A name that is no column is refused, as is a required column
 *   missing; an optional one missing is empty in every row.
 * - **Each cell** is read as its column's type ([typedCell]), and **each row** is then checked against [rowType]
 *   whole, by the validator -- required columns, bounds, patterns, choices -- with its failures named by row and column.
 * - **A key** (`g-primaryKey` on the row type) must not repeat across the rows.
 * - At most [maxRows] rows; and the codec's own limits ([CsvLimits]) bound what is read at all.
 *
 * Problems read as a person fixes them -- "Row 4, Amount: 'abc' is not a number." -- and at most [DTAB.maxProblems] of
 * them are reported.
 *
 * Theme: #DTABL.
 */
fun readTable(rowType: SchType, text: String, maxRows: Int = DTAB.defaultMaxRows): TableRead =
    readTable(rowType, Csv.parse(text), maxRows)

/** [readTable] over CSV already parsed ([parsed]). */
fun readTable(rowType: SchType, parsed: CsvParsed, maxRows: Int = DTAB.defaultMaxRows): TableRead {
    val columns = tableColumns(rowType)
    if (!parsed.ok) return TableRead(columns, parsed.header, emptyList(), parsed.problems.map { TableProblem(null, null, it.message) })
    val problems = ArrayList<TableProblem>()
    fun add(problem: TableProblem): Boolean {
        if (problems.size < DTAB.maxProblems) problems.add(problem)
        return problems.size < DTAB.maxProblems
    }
    val byName = columns.associateBy { it.name }
    for (problem in tableHeaderProblems(columns, parsed.header)) add(TableProblem(null, null, problem))
    if (parsed.rows.size > maxRows) {
        add(TableProblem(null, null, "The table has ${parsed.rows.size} rows; this field holds at most $maxRows."))
    }
    if (problems.isNotEmpty()) return TableRead(columns, parsed.header, emptyList(), problems)
    val at = parsed.header.map { byName.getValue(it) }
    val rows = ArrayList<Map<String, Any?>>(parsed.rows.size)
    val keys = HashMap<String, Int>()
    for ((index, cells) in parsed.rows.withIndex()) {
        val rowNumber = index + 1
        val row = LinkedHashMap<String, Any?>()
        var typed = true
        for ((i, cell) in cells.withIndex()) {
            val column = at[i]
            // A computed column's cell is what a file says it was, never trusted: worked out below instead.
            if (column.isComputed) continue
            val read = typedCell(cell, column, column.choicesInRow(at, cells))
            if (read.problem != null) {
                typed = false
                if (!add(TableProblem(rowNumber, column.name, "Row $rowNumber, ${column.label}: ${read.problem}"))) break
            } else if (read.value != null) {
                row[column.name] = read.value
            }
        }
        if (problems.size >= DTAB.maxProblems) break
        if (typed) {
            val worked = computeRow(columns, row)
            row.putAll(worked.values)
            for ((name, problem) in worked.problems) {
                if (!add(TableProblem(rowNumber, name, "Row $rowNumber, ${byName.getValue(name).label}: $problem"))) break
            }
        }
        if (problems.size >= DTAB.maxProblems) break
        if (typed) {
            // The row checked whole even when a computed cell has a problem, so one save names all a row's problems;
            // the validator's failure for a computed cell already reported is not said twice.
            val computedProblems = problems.filter { it.row == rowNumber }.mapNotNull { it.column }.toSet()
            val failures = coerceAndValidate(rowType, row).failures.filter {
                it.path.substringBefore('.').substringBefore('[') !in computedProblems
            }
            for (failure in failures) {
                val column = byName[failure.path.substringBefore('.').substringBefore('[')]
                val where = column?.let { "Row $rowNumber, ${it.label}" } ?: "Row $rowNumber"
                if (!add(TableProblem(rowNumber, column?.name, "$where: ${failure.userMessage ?: failure.message}"))) break
            }
            if (failures.isEmpty() && rowType.primaryKey.isNotEmpty()) {
                val key = rowType.primaryKey.joinToString("|") { uniquenessKey(row[it]) }
                val first = keys[key]
                if (first != null) {
                    val named = rowType.primaryKey.map { byName[it]?.label ?: it }
                    add(TableProblem(rowNumber, null, "Row $rowNumber repeats row $first's ${named.joinToString(", ")}, which tell rows apart."))
                } else {
                    keys[key] = rowNumber
                }
            }
        }
        if (problems.size >= DTAB.maxProblems) break
        rows.add(row)
    }
    return TableRead(columns, parsed.header, if (problems.isEmpty()) rows else emptyList(), problems)
}

/** The problems with [text] as a table of [rowType] holding at most [maxRows] rows ([readTable]); empty when it is one. */
fun checkTable(rowType: SchType, text: String, maxRows: Int = DTAB.defaultMaxRows): List<TableProblem> =
    readTable(rowType, text, maxRows).problems

/**
 * A table of [rowType]'s columns as CSV text (issue #1882): a header of its column names, then [rows], each a list of
 * cell text in the columns' order, as a grid holds them. Written with the codec ([Csv.write]): CRLF line ends and a
 * byte-order mark.
 */
fun writeTable(rowType: SchType, rows: List<List<String>>): String =
    Csv.write(listOf(tableColumns(rowType).map { it.name }) + rows)
