package com.dynamicruntime.common.schema

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.report.reportNumber
import com.dynamicruntime.common.table.TableSummary
import com.dynamicruntime.common.util.ScriptError
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.fmt
import com.dynamicruntime.common.util.scriptErrorPlace
import kotlinx.datetime.LocalDate
import kotlin.math.abs
import kotlin.time.Instant

/** The `computeValue` function's name, its settings, and its schema names (issue #1501). Each name matches its value. */
@Suppress("ConstPropertyName")
object CVF {
    /** The `fn` discriminator this function is declared under. */
    const val fn = "computeValue"

    /** The property the computed value is stored in -- one the type declares `g-derived`. */
    const val target = "target"

    /** The script expression computing the value from the object's own data, written bare: `perItemAmount * itemCount`. */
    const val script = "script"

    /** The schema namespace and type name for this function's settings. */
    const val namespace = "kdr.sfncv"
    const val initDataType = "ComputeValue"
}

/**
 * Why a write function could not give a field its value (issue #2176): the [failure], its path from the data the function
 * runs on, and the [value] it came to, when it came to one. [reads] is what the function reads: when one of those answers is
 * itself refused, that is what a person has to put right, and this only follows from it.
 */
class SchWriteFault(val failure: SchFailure, val reads: Set<String>, val value: Any? = null)

/**
 * The faults of [value], worked out for the field [target] from what the function [reads] and refused by its type with
 * [failures], whose paths start at [target] ([coerceAndValidate]'s `at`): each failure says first what the value came to, in
 * the platform's own message. An author's message says what the author wrote, with the value as its `value` parameter.
 */
fun resultFaults(target: String, reads: Set<String>, value: Any?, failures: List<SchFailure>): List<SchWriteFault> = failures.map { f ->
    // Within a map, such as a summary for each group, what the entry at fault came to.
    val at = valuesAtPath(mapOf(target to value), f.path).firstOrNull() ?: value
    val shown = if (at is Double) reportNumber(TableSummary.roundTo(at, TableSummary.avgPlaces)) ?: at else at
    val text = shown.fmt().let { if (it.length > shownResultLength) it.take(shownResultLength) + "..." else it }
    SchWriteFault(f.copy(message = "Works out to $text. ${f.message}"), reads, shown)
}

/** How much of a result a message shows: a number or a day whole, and enough of a long text to know it by. */
private const val shownResultLength = 60

/** [data] with each day and moment in it, at any depth, as the text the JSON writer stores it as; [data] itself when it has none. */
fun datesAsStored(data: Map<String, Any?>): Map<String, Any?> {
    fun hasDate(value: Any?): Boolean = when (value) {
        is Instant, is LocalDate -> true
        is Map<*, *> -> value.values.any(::hasDate)
        is Collection<*> -> value.any(::hasDate)
        else -> false
    }
    fun asStored(value: Any?): Any? = when (value) {
        is Instant, is LocalDate -> value.fmt()
        is Map<*, *> -> value.mapValues { asStored(it.value) }
        is Collection<*> -> value.map(::asStored)
        else -> value
    }
    return if (hasDate(data)) data.mapValues { asStored(it.value) } else data
}

/** What a field's value was worked out as: the [value] its type takes, null when there is none to store, or the [faults] that kept it from one. */
class SchWorkedOut(val value: Any?, val faults: List<SchWriteFault> = emptyList())

/**
 * The value `computeValue` stores in a field ([CVF]): [expression] over an object's own data, as the field [target] of
 * [targetType] takes it. In the kernel, so that a page showing the value (issue #2126) and the save storing it run one piece of
 * code.
 */
class SchComputedValue(private val target: String, private val expression: ScriptExpression, private val targetType: SchType) {
    /** The top-level properties the expression reads. */
    val reads: Set<String> = (expression.paths.required + expression.paths.optional).map { it.substringBefore('.') }.toSet()

    /**
     * The value over [data], whose days and moments are text ([datesAsStored]). An input not filled in yet, which is the normal
     * case on a form part-way through, gives none. Anything else that keeps it from having a value -- a fault such as a
     * division by zero, or a result its type does not take -- is a [SchWriteFault] (issue #2176).
     *
     * A fraction is rounded to [TableSummary.avgPlaces] places before it is checked, as a data table's computed cell is: past
     * those are binary floating point's leftovers and not an amount's digits, so `0.1 + 0.2` is `0.3`, and within a limit of it.
     */
    fun of(data: Map<String, Any?>): SchWorkedOut {
        val value = try {
            withoutNoise(expression.evaluate(data))
        } catch (e: KdrException) {
            val code = e.extraData[KdrException.errorCodeKey]
            if (isWaiting(code, data)) return SchWorkedOut(null)
            val why = if (code == ScriptError.divideByZero) "It would be a division by zero." else {
                // Where in the script is for its author, and not for the person saving.
                e.message.orEmpty().substringBefore(scriptErrorPlace)
            }
            val failure = targetType.failure(target, SchFailCode.notComputed, "Cannot be worked out from these answers. $why")
            return SchWorkedOut(null, listOf(SchWriteFault(failure, reads)))
        }
        if (value == null) return SchWorkedOut(null)
        val coerced = coerceAndValidate(targetType, wholeAsInteger(value), at = target)
        return if (coerced.failures.isEmpty()) SchWorkedOut(coerced.value)
        else SchWorkedOut(null, resultFaults(target, reads, value, coerced.failures))
    }

    /**
     * Whether the script failed over [data], with [code], only for want of an answer. The code says so where the script reads
     * the answer bare. A condition reads one not given as null, though, so that `count > 0 ? amount / count : null` fails
     * with no count as a comparison with null. What fails when everything made from a missing answer is null too fails for a
     * reason of its own, such as a division by a zero somebody gave.
     */
    private fun isWaiting(code: Any?, data: Map<String, Any?>): Boolean {
        if (code == ScriptError.missingKey || code == ScriptError.nullValue) return true
        return try {
            expression.evaluate(data, absentIsNull = true)
            true
        } catch (_: KdrException) {
            false
        }
    }

    /** [value], a fraction rounded to the places an amount has ([TableSummary.avgPlaces]), and anything else as it is. */
    private fun withoutNoise(value: Any?): Any? =
        if (value is Double) TableSummary.roundTo(value, TableSummary.avgPlaces) else value

    /**
     * [value] as a whole number when the target is an integer and the script computed one as a fraction-free double --
     * `a + b` over two amounts entered as decimals, say. A script's arithmetic keeps a double a double, and an integer
     * type takes no double, so without this every such total would be refused. A fraction that is left once the noise is
     * rounded away is the script's to round, with `round(...)`, rather than this one's to guess at.
     */
    private fun wholeAsInteger(value: Any): Any =
        if (targetType.jsonType == SCT.integer && value is Double && value % 1.0 == 0.0 && abs(value) < 9.0e15) value.toLong()
        else value
}
