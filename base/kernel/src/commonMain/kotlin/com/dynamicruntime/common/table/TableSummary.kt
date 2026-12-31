package com.dynamicruntime.common.table

import com.dynamicruntime.common.datafile.STF
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.gedra.report.ReportKind
import com.dynamicruntime.common.gedra.report.coerceReportValue
import com.dynamicruntime.common.gedra.report.combineReportValues
import com.dynamicruntime.common.gedra.report.isEmptyReportValue
import com.dynamicruntime.common.gedra.report.reportNumber
import com.dynamicruntime.common.schema.SchFunctionUsage
import com.dynamicruntime.common.schema.SchResult
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.coerceAndValidate
import com.dynamicruntime.common.util.ScriptError
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.toOptStr
import kotlin.math.pow

/**
 * A table's column functions (issue #1883): one value summing up a column -- how many rows, a total, an average, the
 * least or the greatest -- computed by the same code where a grid shows it live and where a save stores it in a
 * trait's derived field, so the two cannot disagree.
 *
 * A summary is a report's rollup over the rows instead of over forms: each cell read as its column's kind
 * ([coerceReportValue]), empty cells left out ([isEmptyReportValue]), and the rest combined by [combineReportValues] --
 * a sum of whole numbers kept whole, and falling back to a fraction rather than overflowing; an average whole when it
 * comes out whole. **A total of decimals is rounded to the most decimal places among its cells**, so `1.10` and `2.20`
 * add to `3.3`, not to binary floating point's `3.3000000000000003`; an average to [avgPlaces], which drops the same
 * noise. A report's rollup does not round, since it is read and shown, never stored; a summary is stored in a form's
 * data, where an API reader or a workflow rule sees it as it is.
 *
 * Theme: #DTABL.
 */
@Suppress("ConstPropertyName")
object TableSummary {
    /** The functions a column offers, in the order a picker lists them: the five that say something of a column. */
    val combines: List<ReportCombine> =
        listOf(ReportCombine.count, ReportCombine.sum, ReportCombine.avg, ReportCombine.min, ReportCombine.max)

    /**
     * Whether [combine] may sum up [column]: one of [combines], allowed for the column's kind ([ReportCombine.allows]
     * -- arithmetic needs numbers, an order something ordered). With no column, only a count, which counts the rows; and
     * a column holding several choices (issue #2011) only a count, of the rows with any -- its count per choice is a
     * count grouped by it ([perChoice]).
     */
    fun allows(column: TableColumn?, combine: ReportCombine): Boolean = when {
        combine !in combines -> false
        column == null || column.multiple -> combine == ReportCombine.count
        else -> combine.allows(column.kind)
    }

    /** The kind of [combine]'s value over [column]: a count is a number, and the rest keep the column's kind. */
    fun resultKind(column: TableColumn?, combine: ReportCombine): ReportKind =
        if (column == null) ReportKind.number else combine.resultKind(column.kind)

    /**
     * The function a column's summary shows until a person picks another: a total for a number, and how many are
     * filled in for anything else.
     */
    fun defaultFor(column: TableColumn): ReportCombine = if (column.numeric) ReportCombine.sum else ReportCombine.count

    /**
     * [combine] over [column] of [rows] -- each a row's values by column name, as [readTable] gives them, or as a grid
     * holds them typed -- or null when there is nothing to combine (no filled-in cell, for anything but a count) or
     * the combine is not one the column allows ([allows]). With no [column], a count of the rows. A count of a column
     * counts its filled-in cells.
     */
    fun summarize(rows: List<Map<String, Any?>>, column: TableColumn?, combine: ReportCombine): Any? {
        if (!allows(column, combine)) return null
        if (column == null) return rows.size.toLong()
        // Several choices (issue #2011): the rows holding any.
        if (column.multiple) return rows.count { (it[column.name] as? List<*>)?.isNotEmpty() == true }.toLong()
        val values = rows.mapNotNull { row -> coerceReportValue(row[column.name], column.kind)?.takeIf { !isEmptyReportValue(it) } }
        val combined = combineReportValues(values, column.kind, combine)
        if (combined !is Double) return combined
        return when (combine) {
            ReportCombine.sum -> decimalPlacesOf(values)?.let { reportNumber(roundTo(combined, it)) } ?: combined
            ReportCombine.avg -> reportNumber(roundTo(combined, avgPlaces))
            else -> combined
        }
    }

    /**
     * How many of [rows] hold each choice of [column] (issue #2011), a column of several choices to a cell -- what its
     * footer shows, "Meals 3 · Taxi 2": a count grouped by it ([TableSummarySpec.of]), a row counted once for each of
     * its choices, in the choices' order. Null when no row holds any.
     */
    @Suppress("UNCHECKED_CAST")
    fun perChoice(rows: List<Map<String, Any?>>, column: TableColumn, columns: List<TableColumn>): Map<String, Long>? =
        TableSummarySpec(null, ReportCombine.count, columns, groupBy = column).of(rows) as? Map<String, Long>

    /** The decimal places an average is rounded to: past any amount's, short of floating point's noise. */
    const val avgPlaces = 10

    /**
     * The most decimal places among [values] as they read -- `12.5` one, `30` none -- or null when one is written with
     * an exponent, whose places are not its spelling's. Read from the shortest spelling of each number, which the JVM
     * and JS agree on for a decimal a person typed; the JVM's `12.0` counts one place, which rounds nothing away.
     */
    private fun decimalPlacesOf(values: List<Any>): Int? {
        var most = 0
        for (value in values) {
            if (value !is Double) continue
            val text = value.toString()
            if ('e' in text || 'E' in text) return null
            val dot = text.indexOf('.')
            if (dot >= 0) most = maxOf(most, text.length - dot - 1)
        }
        return most
    }

    /**
     * [value] rounded to [places] decimal places, or as it is when that many places would pass what a Double holds. Also
     * a computed cell's (issue #1952), which drops the same noise.
     */
    fun roundTo(value: Double, places: Int): Double {
        if (places > 15) return value
        val scale = 10.0.pow(places)
        val scaled = value * scale
        if (kotlin.math.abs(scaled) >= 9.0e15) return value
        return kotlin.math.round(scaled) / scale
    }
}

/**
 * A summary of a table's rows resolved against its [columns] (issues #1883, #1957): [combine] of [column] -- none for a
 * count of rows -- of the rows [where] picks, or of every row with no condition, as one value; or, with [groupBy], a map
 * from each value of that column to its group's summary ([of]).
 */
class TableSummarySpec(
    val column: TableColumn?,
    val combine: ReportCombine,
    val columns: List<TableColumn>,
    val groupBy: TableColumn? = null,
    val where: ScriptExpression? = null,
) {
    private val byName = columns.associateBy { it.name }

    /**
     * The summary of [rows] -- each row's values by column name, as a table's file reads or a grid holds them typed --
     * or null when there is nothing to store:
     *
     * - **[where]** keeps the rows its condition comes out true for, each read as a computed column reads its row
     *   ([scriptValue]: a day as its text). A row missing a value the condition reads is not picked: the condition is
     *   strict, as every expression is, and `?:` says what to read instead. A row it cannot be worked out for otherwise
     *   -- a value of the wrong kind, a division by zero, a condition that can never work -- is not picked either, and
     *   is said in [faults], when given, which a save logs.
     * - **[groupBy]** sums up each group of the picked rows, by the group column's value, into a map: a choice
     *   column's groups in its choices' order, a text column's in alphabetical order. A row with no value there is in
     *   no group, and a group whose summary has no value -- a sum of nothing -- is left out. No group at all is no
     *   value. A column of several choices to a cell (issue #2011) puts a row in the group of each of its choices.
     */
    fun of(rows: List<Map<String, Any?>>, faults: MutableList<String>? = null): Any? {
        val picked = where?.let { condition -> rows.filter { picks(condition, it, faults) } } ?: rows
        val group = groupBy ?: return TableSummary.summarize(picked, column, combine)
        val groups = LinkedHashMap<String, MutableList<Map<String, Any?>>>()
        for (row in picked) {
            val value = row[group.name]
            val keys = if (value is List<*>) value.mapNotNull { it?.toString() } else listOfNotNull(value?.toString())
            for (key in keys.filter { it.isNotBlank() }.distinct()) groups.getOrPut(key) { mutableListOf() }.add(row)
        }
        val order = group.type.options?.map { it.value }.orEmpty()
        val others = groups.keys.filter { it !in order }.sortedWith(compareBy<String> { it.lowercase() }.thenBy { it })
        val keys = order.filter { it in groups } + others
        val summed = LinkedHashMap<String, Any?>()
        for (key in keys) TableSummary.summarize(groups.getValue(key), column, combine)?.let { summed[key] = it }
        return summed.takeIf { it.isNotEmpty() }
    }

    private fun picks(condition: ScriptExpression, row: Map<String, Any?>, faults: MutableList<String>?): Boolean {
        val data = LinkedHashMap<String, Any?>()
        row.forEach { (name, value) -> byName[name]?.let { data[name] = scriptValue(value, it) } }
        return try {
            condition.evaluate(data) == true
        } catch (e: KdrException) {
            // A value missing is a row the condition does not pick; anything else is a fault in the condition, said.
            val code = e.extraData[KdrException.errorCodeKey]
            if (code != ScriptError.missingKey && code != ScriptError.nullValue) faults?.add(e.message ?: code.toString())
            false
        }
    }
}

/**
 * One `summarizeTable` usage a type's `g-onWrite` lists (issue #1956), read from its settings ([STF]): store [combine] of
 * [column] -- or, with none, a count of the rows -- of the rows of field [table] in derived field [target]; only of the
 * rows [where] picks, and, with [groupBy], per value of that column (issue #1957). What a form needs to show the stored
 * summary following the grid, before the save stores it.
 */
class TableSummaryUsage(
    val target: String,
    val table: String,
    val column: String?,
    val combine: ReportCombine,
    val groupBy: String? = null,
    val where: String? = null,
) {
    /**
     * This usage resolved against [rowType]'s columns, or null when a name is not one of them or the condition does not
     * parse -- what the server's load refuses, so a served usage reads.
     */
    fun specFor(rowType: SchType): TableSummarySpec? {
        val columns = tableColumns(rowType)
        fun named(name: String?) = name?.let { n -> columns.firstOrNull { it.name == n } }
        val summed = column?.let { named(it) ?: return null }
        val grouped = groupBy?.let { named(it) ?: return null }
        val condition = where?.let {
            try {
                ScriptExpression.parse(it)
            } catch (_: KdrException) {
                return null
            }
        }
        return TableSummarySpec(summed, combine, columns, grouped, condition)
    }
}

/**
 * This type's stored summaries ([TableSummaryUsage]): each `summarizeTable` its `g-onWrite` lists, in run order. A usage
 * whose settings do not read is left out; the server's load refuses it anyway.
 */
fun SchType.tableSummaryUsages(): List<TableSummaryUsage> = onWrite.filter { it.fn == STF.fn }.mapNotNull(::tableSummaryUsage)

/** The `summarizeTable` [usage] as its settings read, or null when they do not. */
fun tableSummaryUsage(usage: SchFunctionUsage): TableSummaryUsage? {
    val m = usage.initData
    val target = m[STF.target].toOptStr() ?: return null
    val table = m[STF.table].toOptStr() ?: return null
    val combine = TableSummary.combines.firstOrNull { it.name == m[STF.combine].toOptStr() } ?: return null
    return TableSummaryUsage(target, table, m[STF.column].toOptStr(), combine, m[STF.groupBy].toOptStr(), m[STF.where].toOptStr())
}

/**
 * A summary as its target takes it (issues #1883, #1956, #1957): [spec] of [rows] ([TableSummarySpec.of]), then coerced
 * and checked against [targetType] -- its value, or the failures that keep the target from taking it, which refuse a save
 * (issue #2176). Null when there is nothing to store at all. A `where` condition's faults, rows it could not be worked
 * out for, go in [faults] when given. The one step both a save (`SummarizeTableFn`, which reports a refusal and logs a fault)
 * and a form showing the summary before the save ([valueOf]) take, so the two cannot disagree. The failures are at [target],
 * the field's name, when it is given.
 */
fun storedSummary(
    rows: List<Map<String, Any?>>,
    spec: TableSummarySpec,
    targetType: SchType,
    faults: MutableList<String>? = null,
    target: String = "",
): SchResult? {
    val value = spec.of(rows, faults) ?: return null
    return coerceAndValidate(targetType, value, at = target)
}

/**
 * What this usage stores in its target from [rows] -- each row's values by column name, as a table's file reads or a grid
 * holds them typed -- whose columns are [rowType]'s, in a target of [targetType] ([storedSummary]). A summary the target
 * does not take is given as it came out, for a form to show what a save is refused for (issue #2176). Null when there is
 * none -- no filled-in cell, or a column the row type lacks -- where a save clears the target.
 */
fun TableSummaryUsage.valueOf(rows: List<Map<String, Any?>>, rowType: SchType, targetType: SchType): Any? {
    val spec = specFor(rowType) ?: return null
    val summary = storedSummary(rows, spec, targetType) ?: return null
    return if (summary.failures.isEmpty()) summary.value else spec.of(rows)
}
