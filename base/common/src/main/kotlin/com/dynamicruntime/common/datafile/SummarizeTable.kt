package com.dynamicruntime.common.datafile

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrCxtBase
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.gedra.report.ReportKind
import com.dynamicruntime.common.schema.LogSchema
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SFU
import com.dynamicruntime.common.schema.SchEventType
import com.dynamicruntime.common.schema.SchFunction
import com.dynamicruntime.common.schema.SchFunctionCreation
import com.dynamicruntime.common.schema.SchFunctionUsage
import com.dynamicruntime.common.schema.SchInitTypeCache
import com.dynamicruntime.common.schema.SchStoredData
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.SchWriteFault
import com.dynamicruntime.common.schema.SchWriteFunction
import com.dynamicruntime.common.schema.derivedTargetProblem
import com.dynamicruntime.common.schema.gridListRowType
import com.dynamicruntime.common.schema.isDataTable
import com.dynamicruntime.common.schema.resultFaults
import com.dynamicruntime.common.schema.schemaDefs
import com.dynamicruntime.common.schema.validatedFunctionSettings
import com.dynamicruntime.common.table.TableColumn
import com.dynamicruntime.common.table.TableSummary
import com.dynamicruntime.common.table.TableSummarySpec
import com.dynamicruntime.common.table.storedSummary
import com.dynamicruntime.common.table.tableColumns
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * The settings of a [STF.fn] usage, for a type's `onWrite(...)` in the schema builder (issue #1883): store [combine] of
 * [column] of table field [table]'s table -- or, with no column, how many rows it has -- in [target]; only of the rows
 * [where] picks, and, with [groupBy], per value of that column, in a target holding a map (issue #1957). The same shape a
 * stored definition writes.
 */
fun summarizeTable(
    target: String,
    table: String,
    combine: ReportCombine,
    column: String? = null,
    priority: Int? = null,
    groupBy: String? = null,
    where: String? = null,
): Map<String, Any?> =
    buildMap {
        put(SFU.fn, STF.fn)
        if (priority != null) put(SFU.priority, priority)
        put(STF.target, target)
        put(STF.table, table)
        if (column != null) put(STF.column, column)
        put(STF.combine, combine.name)
        if (groupBy != null) put(STF.groupBy, groupBy)
        if (where != null) put(STF.where, where)
    }

/**
 * A table's summary stored in its trait's data (issue #1883): on each write, read the table a table field names -- or
 * the rows of a list of objects (issue #1953), which are the data's own -- and store one value summing up a column -- a
 * count, a total, an average, the least, or the greatest ([TableSummary.summarize], the code a grid's footer runs too)
 * -- in a `g-derived` property, so listings, reports, and workflows can use it as any field.
 *
 * **A summary the target does not take refuses the save** (issue #2176), as a computed value does ([SchWriteFault]).
 *
 * **It clears the target rather than failing the write** when there is no value: no table named yet, a table that does
 * not fit its columns -- whose save the link hook then refuses anyway, rolling this back with it, since the write
 * functions run first in the same transaction -- or one whose bytes cannot be read, or one it may not read
 * ([DataTables.summaryRead]: a file some live form links, or, for a person, one their read scope admits).
 *
 * Theme: #DTABL.
 */
class SummarizeTableFn(
    override val priority: Int,
    private val target: String,
    private val table: String,
    private val field: SchType,
    private val spec: TableSummarySpec,
    private val targetType: SchType,
) : SchWriteFunction {
    override val fn: String = STF.fn
    override val writes: Set<String> = setOf(target)
    override val reads: Set<String> = setOf(table)
    override val readsEnv: Boolean get() = spec.where?.readsEnv == true || spec.columns.any { it.computed?.readsEnv == true }

    override fun onWrite(
        cxt: KdrCxt,
        data: Map<String, Any?>,
        stored: SchStoredData?,
        faults: MutableList<SchWriteFault>,
    ): Map<String, Any?> {
        if (!field.isDataTable()) return store(cxt, data, data[table].toJsonListOrEmpty().map { it.toJsonMapOrEmpty() }, faults)
        val fileId = data[table].toOptStr()?.trim()?.takeIf { it.isNotEmpty() } ?: return data - target
        val read = DataTables.summaryRead(cxt, fileId, field) ?: return data - target
        if (!read.ok) return data - target
        return store(cxt, data, read.rows, faults)
    }

    /**
     * [data] with the summary of [rows] in [target], or without [target] when there is none or it does not fit: the
     * kernel's [storedSummary], which a form showing the summary before the save (issue #1956) takes too.
     */
    private fun store(
        cxt: KdrCxt,
        data: Map<String, Any?>,
        rows: List<Map<String, Any?>>,
        faults: MutableList<SchWriteFault>,
    ): Map<String, Any?> {
        val unpicked = mutableListOf<String>()
        val coerced = storedSummary(rows, spec, targetType, unpicked, target)
        if (unpicked.isNotEmpty()) {
            LogSchema.warn(cxt) {
                "'${STF.fn}' of '$target': its condition '${spec.where?.text}' could not be worked out for ${unpicked.size} " +
                    "row(s), which it left out: ${unpicked.first()}"
            }
        }
        if (coerced == null) return data - target
        if (coerced.failures.isNotEmpty()) {
            faults.addAll(resultFaults(target, reads, spec.of(rows), coerced.failures))
            return data - target
        }
        return data + (target to coerced.value)
    }
}

/**
 * Builds a [SummarizeTableFn] from a usage (issue #1883), holding it to the type it runs on: the table must be a table
 * field the type declares, or a list of objects edited as a grid ([gridListRowType], issue #1953); the column, when
 * given, one of its row type's columns; the combine one of [TableSummary.combines] that the column allows, and a count
 * when no column is named; and the target a property the type declares `g-derived`, not gated by `g-visibleWhen`, whose
 * type holds what the combine gives -- a number for a count, a sum, or an average (a whole number only for a count, or a
 * sum of whole numbers), and the column's own kind for the least or the greatest. Registered in `CommonComponent` through `SchemaCollector.addSchemaFunction`.
 *
 * Theme: #DTABL.
 */
object SummarizeTableCreation : SchFunctionCreation {
    override val fn: String = STF.fn
    override val event: SchEventType = SchEventType.write
    override val runsInPage: Boolean = true
    override val initDataTypeName: String = "${STF.namespace}.${STF.initDataType}"

    override fun initDataDefs(cxt: KdrCxtBase): Map<String, Any?> = schemaDefs(cxt, STF.namespace) {
        type(STF.initDataType) {
            type = SCT.kObject
            description = "Store a summary of a column of a table field's table, or of a list of objects -- how many " +
                "rows, a total, an average, the least, or the greatest -- in one of the object's derived properties."
            property(SFU.fn, "The function's kind; always '${STF.fn}' here.", required = true) { const = STF.fn }
            property(SFU.priority, "Run order among the type's write functions, lower first.") { type = SCT.integer }
            property(
                STF.target,
                "The property the summary is stored in, one the type declares '${SCH.derived}'. A summary it does not take " +
                    "refuses the save, saying what it came to.",
                required = true,
            )
            property(
                STF.table,
                "The field whose rows are summed up, a property of the same type: a table field, or a list of objects with " +
                    "plain fields.",
                required = true,
            )
            property(STF.column, "The column summed up, a property of the table's row type. Absent, the rows are counted.")
            property(STF.combine, "How the column is summed up.", required = true) {
                TableSummary.combines.forEach { option(it.name) }
            }
            property(
                STF.groupBy,
                "A text or choice column of the table to group the rows by: the summary is then a map from each of its " +
                    "values to that group's summary, stored in a derived property holding a map. A row with no value " +
                    "there is in no group.",
            )
            property(
                STF.where,
                "Which rows are summed up: a condition on the row's columns in the expression language, such as " +
                    "'receipt' or 'amount > 100'. A row counts only when it comes out true; one missing a value the " +
                    "condition reads is left out.",
            )
        }
    }

    override fun create(cxt: KdrCxt, usage: SchFunctionUsage, dataType: SchType): SchFunction {
        val m = validatedFunctionSettings(initType.get(cxt), usage, STF.fn)
        val target = m[STF.target].toOptStr().orEmpty()
        val table = m[STF.table].toOptStr().orEmpty()
        val columnName = m[STF.column].toOptStr()
        val combine = ReportCombine.entries.first { it.name == m[STF.combine].toOptStr() }
        fun refuse(problem: String): Nothing = throw KdrException.mkConv("'${STF.fn}' of '$target': $problem")
        val field = dataType.properties[table]?.valueType?.takeIf { it.isDataTable() || it.gridListRowType() != null }
            ?: refuse(
                "the type declares no table field '$table' (a '${SFMT.dataFile}' field holding a CSV table, or a list of " +
                    "objects with plain fields).",
            )
        val rowType = field.fileRowType ?: field.gridListRowType() ?: refuse("the table field '$table' has no row type.")
        val column = columnName?.let { name ->
            tableColumns(rowType).firstOrNull { it.name == name }
                ?: refuse("the table in '$table' has no column '$name'. Its columns are: ${tableColumns(rowType).joinToString(", ")}.")
        }
        if (!TableSummary.allows(column, combine)) {
            refuse(
                if (column == null) "a '${combine.name}' needs a column to sum up; only a count counts the rows."
                else "a '${combine.name}' does not sum up the ${column.kind.name} column '${column.name}'.",
            )
        }
        val columns = tableColumns(rowType)
        val groupBy = m[STF.groupBy].toOptStr()?.let { name ->
            val grouped = columns.firstOrNull { it.name == name }
                ?: refuse("the table in '$table' has no column '$name' to group by. Its columns are: ${columns.joinToString(", ")}.")
            if (grouped.kind != ReportKind.string) {
                refuse("'${STF.groupBy}' names the ${grouped.kind.name} column '$name'; rows are grouped by a text or choice column.")
            }
            grouped
        }
        val where = m[STF.where].toOptStr()?.let { whereProblemOrExpression(it, columns, ::refuse) }
        derivedTargetProblem(dataType, target, "summary")?.let { refuse(it) }
        val prop = dataType.properties.getValue(target)
        if (groupBy != null) {
            val map = prop.valueType
            val values = map.additionalValueType?.takeIf { map.jsonType == SCT.kObject && map.properties.isEmpty() }
                ?: refuse("'$target' is not a map, which a summary grouped by '${groupBy.name}' is stored in: declare it with mapOfValues.")
            targetProblem(values, column, combine)?.let { refuse("the values of '$target' $it") }
        } else {
            targetProblem(prop.valueType, column, combine)?.let { refuse("'$target' $it") }
        }
        val spec = TableSummarySpec(column, combine, columns, groupBy, where)
        return SummarizeTableFn(usage.priority, target, table, field, spec, prop.valueType)
    }

    /**
     * [text], a `where` condition (issue #1957), parsed -- or refused: not an expression, pulling copy with `@t` (there
     * is no copy where a save runs), or reading a name that is not one of the table's [columns].
     */
    private fun whereProblemOrExpression(text: String, columns: List<TableColumn>, refuse: (String) -> Nothing): ScriptExpression {
        val expression = try {
            ScriptExpression.parse(text)
        } catch (e: KdrException) {
            refuse("'${STF.where}' is '$text', which is not an expression: ${e.message}")
        }
        if (expression.pullsFragments) refuse("'${STF.where}' is '$text', which pulls copy with '@t'; a condition reads only its row.")
        val names = columns.map { it.name }.toSet()
        val unknown = (expression.paths.required + expression.paths.optional).map { it.substringBefore('.').substringBefore('[') }
            .filter { it !in names }.distinct()
        if (unknown.isNotEmpty()) {
            refuse(
                "'${STF.where}' is '$text', which reads ${unknown.joinToString(", ") { "'$it'" }}, not a column of the table. " +
                    "Its columns are: ${columns.joinToString(", ")}.",
            )
        }
        return expression
    }

    /** What keeps [type] from holding [combine] of [column], or null when it holds it. */
    private fun targetProblem(type: SchType, column: TableColumn?, combine: ReportCombine): String? {
        val kind = TableSummary.resultKind(column, combine)
        val whole = combine == ReportCombine.count || (column?.whole == true && combine != ReportCombine.avg)
        val fits = when (kind) {
            ReportKind.number -> type.jsonType == SCT.number || (type.jsonType == SCT.integer && whole)
            // A moment's least or greatest (issue #1958) is a moment, which a day field would cut short.
            ReportKind.date -> type.jsonType == SCT.string && type.format == (if (column?.moment == true) SFMT.dateTime else SFMT.date)
            ReportKind.string -> type.jsonType == SCT.string && type.format == null
            ReportKind.boolean -> type.jsonType == SCT.boolean
        }
        if (fits) return null
        val needs = when (kind) {
            ReportKind.number -> if (whole) "a number or an integer" else "a number (an average or a sum of decimals has a fraction)"
            ReportKind.date -> if (column?.moment == true) "a date and time ('${SFMT.dateTime}')" else "a day ('${SFMT.date}')"
            ReportKind.string -> "a plain string"
            ReportKind.boolean -> "a boolean"
        }
        return "cannot hold a '${combine.name}'${column?.let { " of '${it.name}'" }.orEmpty()}, which needs $needs."
    }

    private val initType = SchInitTypeCache(this)
}
