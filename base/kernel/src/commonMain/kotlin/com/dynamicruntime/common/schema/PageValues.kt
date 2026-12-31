package com.dynamicruntime.common.schema

import com.dynamicruntime.common.datafile.STF
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.table.storedSummary
import com.dynamicruntime.common.table.tableSummaryUsage
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.fmtD
import com.dynamicruntime.common.util.toExactLongOrNull
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/*
 * What a page works out for itself (issue #2126): the values a save would store in an object's derived fields, from what is
 * typed so far, by the code the save runs. A condition on such a value then decides the form's fields as any other does.
 * The save stays the judge: nothing worked out here is sent.
 */

/**
 * The rows of a table field's table as a page has them, each its values by column name; [rows] null when the field names no
 * table, which a save stores no summary of.
 */
class SchPageRows(val rows: List<Map<String, Any?>>?)

/** A `g-onWrite` function a page may run (issue #2126): the property it writes, those it reads, and what it works out. */
class SchPageFunction(
    val target: String,
    val reads: Set<String>,
    /** The table field whose rows it reads, which are not in the object's data. */
    val tableField: String?,
    /** The value over an object's data and its table field's rows, whose `rows` is null when there is no table. */
    val work: (data: Map<String, Any?>, table: SchPageRows?) -> SchWorkedOut,
)

/**
 * The functions of [type] the server marked for a page ([SFU.inPage]), in run order. One whose kind or settings this page does
 * not know, being older than the server, say, is left out, and so its value is not known here.
 */
internal fun pageFunctionsOf(type: SchType): List<SchPageFunction> = type.onWrite.filter { it.inPage }.mapNotNull { usage ->
    when (usage.fn) {
        CVF.fn -> computedValueFunction(type, usage)
        STF.fn -> summaryFunction(type, usage)
        else -> null
    }
}

private fun computedValueFunction(type: SchType, usage: SchFunctionUsage): SchPageFunction? {
    val target = usage.initData[CVF.target].toOptStr() ?: return null
    val targetType = type.properties[target]?.valueType ?: return null
    val expression = try {
        ScriptExpression.parse(usage.initData[CVF.script].toOptStr() ?: return null)
    } catch (_: KdrException) {
        return null
    }
    val computed = SchComputedValue(target, expression, targetType)
    return SchPageFunction(target, computed.reads, tableField = null) { data, _ -> computed.of(data) }
}

private fun summaryFunction(type: SchType, usage: SchFunctionUsage): SchPageFunction? {
    val summary = tableSummaryUsage(usage) ?: return null
    val targetType = type.properties[summary.target]?.valueType ?: return null
    val field = type.properties[summary.table]?.valueType ?: return null
    val spec = (field.fileRowType ?: field.gridListRowType())?.let(summary::specFor) ?: return null
    val reads = setOf(summary.table)
    return SchPageFunction(summary.target, reads, summary.table.takeIf { field.isDataTable() }) { data, table ->
        val rows = if (table != null) table.rows else data[summary.table].toJsonListOrEmpty().map { it.toJsonMapOrEmpty() }
        val stored = rows?.let { storedSummary(it, spec, targetType, target = summary.target) }
        when {
            stored == null -> SchWorkedOut(null)
            stored.failures.isEmpty() -> SchWorkedOut(stored.value)
            else -> SchWorkedOut(null, resultFaults(summary.target, reads, spec.of(rows), stored.failures))
        }
    }
}

/**
 * What a page worked out for an object ([pageValues]). [values] is what a save would store in each derived property, null where
 * it would store none. [faulted] are the ones a save would be refused over, or that read such a one, each with what it came to,
 * if anything. A property in neither is not known here. [holds] is whether the object's condition holds when it is on a
 * computed value the page knows, and null otherwise ([SchCondition.verdict]).
 */
class SchPageValues(val values: Map<String, Any?>, val faulted: Map<String, Any?>, val holds: Boolean?) {
    /** Whether the page has something to say of [property]: its value, that it has none, or that it cannot have one. */
    fun covers(property: String): Boolean = property in values || property in faulted

    /** What a form shows for [property]: its value, or what a save would refuse, or null. */
    fun shown(property: String): Any? = if (property in values) values[property] else faulted[property]
}

/**
 * The derived values of an object of [type] whose form holds [entered] (issue #2126), as a save of it would work them out:
 *
 * - **What is typed is converted first**, as a request is: an amount is text while it is typed. Text that does not convert is
 *   no answer yet. One that converts and breaks a rule of its field, such as a maximum, is the answer the person gave. A
 *   number is then the one the save reads ([numbersAsSent]).
 * - **Each function the server marked** ([SchType.pageFunctions]) runs in order over that and the values before it. One
 *   that reads a property the page has not got is not known: [onPage] says whether the form has it for this viewer, and
 *   [tableRows] gives a table field's rows, or null while they are not known.
 * - **The condition is read** when it is on a value known by then. What it rules out is left out, what it requires takes its
 *   default, and the functions run once more over the result, as a save does ([withDefaults]).
 *
 * A condition whose own value depends on a property it decides has no answer here: taking that property off the form could
 * bring it back.
 */
fun pageValues(
    type: SchType,
    entered: Map<String, Any?>,
    tableRows: (property: String) -> SchPageRows? = { null },
    onPage: (property: String) -> Boolean = { true },
): SchPageValues {
    val functions = type.pageFunctions
    if (functions.isEmpty()) return SchPageValues(emptyMap(), emptyMap(), null)
    val converted = coerceAndValidate(type, entered, SchOpts(forInput = true))
    val given = converted.failures.filter { it.code == SchFailCode.wrongType || it.code == SchFailCode.badValue }
        .fold(converted.value.toJsonMapOrEmpty()) { data, failure -> withoutPath(data, failure.path) }
    val present = HashMap<String, Boolean>()
    val rows = HashMap<String, SchPageRows?>()
    val run = PageRun(
        functions,
        onPage = { present.getOrPut(it) { onPage(it) } },
        tableRows = { rows.getOrPut(it) { tableRows(it) } },
    )
    val first = run.over(numbersAsSent(given).toJsonMapOrEmpty())
    val condition = type.condition ?: return first.answer(null)
    if (condition.property !in first.values || dependencies(functions, condition.property).any { it in condition.decided }) {
        return first.answer(null)
    }
    val holds = condition.holds(type, first.data)
    val settled = withDefaults(type, first.data - condition.forbiddenWhen(holds), written = true)
    return (if (settled == first.data) first else run.over(settled)).answer(holds)
}

/** One pass of the functions: the object's [data] with the values in it, and which of them are known. */
private class PageRunResult(val data: Map<String, Any?>, val values: Map<String, Any?>, val faulted: Map<String, Any?>) {
    fun answer(holds: Boolean?) = SchPageValues(values, faulted, holds)
}

private class PageRun(
    private val functions: List<SchPageFunction>,
    private val onPage: (String) -> Boolean,
    private val tableRows: (String) -> SchPageRows?,
) {
    private val targets = functions.map { it.target }.toSet()

    fun over(start: Map<String, Any?>): PageRunResult {
        var data = start
        val values = LinkedHashMap<String, Any?>()
        val faulted = LinkedHashMap<String, Any?>()
        for (function in functions) {
            data = data - function.target
            if (function.reads.any { it in faulted }) {
                faulted[function.target] = null
                continue
            }
            if (function.reads.any { if (it in targets) it !in values else !onPage(it) }) continue
            val table = function.tableField?.let { tableRows(it) ?: continue }
            val worked = function.work(datesAsStored(data), table)
            if (worked.faults.isNotEmpty()) {
                faulted[function.target] = worked.faults.first().value
                continue
            }
            values[function.target] = worked.value
            if (worked.value != null) data = data + (function.target to worked.value)
        }
        return PageRunResult(data, values, faulted)
    }
}

/** Every property the value of [target] follows from, through the [functions] that work out what its own function reads. */
private fun dependencies(functions: List<SchPageFunction>, target: String): Set<String> {
    val out = LinkedHashSet<String>()
    val next = ArrayDeque(listOf(target))
    while (next.isNotEmpty()) {
        val at = next.removeFirst()
        functions.firstOrNull { it.target == at }?.reads?.forEach { if (out.add(it)) next.add(it) }
    }
    return out
}

/**
 * The table fields of this type whose rows another of its page values, or its condition, follows from (issue #2126): a form
 * is drawn again when those rows change, where a summary that is only shown is drawn again by itself.
 */
fun SchType.tablesDeciding(): Set<String> {
    val tables = pageFunctions.mapNotNull { it.tableField }.toSet()
    if (tables.isEmpty()) return emptySet()
    val read = LinkedHashSet<String>()
    pageFunctions.filter { it.tableField == null }.forEach { read.addAll(dependencies(pageFunctions, it.target)) }
    condition?.let { read.addAll(dependencies(pageFunctions, it.property)) }
    return tables intersect read
}

/**
 * [value] with each number in it, at any depth, as a save reads it from the JSON the page sends: a whole one as a whole number,
 * and a fraction to the digits that are written. Text typed in a `number` field converts to a decimal even when it is whole, and
 * a script divides two whole numbers as whole numbers: 5 over 2 would be 2.5 here and 2 in what is stored.
 */
private fun numbersAsSent(value: Any?): Any? = when (value) {
    is Map<*, *> -> value.mapValues { numbersAsSent(it.value) }
    is Collection<*> -> value.map(::numbersAsSent)
    is Long -> value
    // Any other number, not only a Double: in JS a whole one is of every number type.
    is Number -> value.toDouble().takeIf { it.isFinite() }?.fmtD()?.toDouble()?.let { it.toExactLongOrNull() ?: it }
    else -> value
}

/** [data] without what is at [path]: a property, or one of an object it holds. What is in a list stays, for a summary to pass over. */
private fun withoutPath(data: Map<String, Any?>, path: String): Map<String, Any?> {
    if ('[' in path) return data
    val name = path.substringBefore('.')
    val held = data[name] as? Map<*, *>
    if (held == null || '.' !in path) return data - name
    return data + (name to withoutPath(held.toJsonMapOrEmpty(), path.substringAfter('.')))
}
