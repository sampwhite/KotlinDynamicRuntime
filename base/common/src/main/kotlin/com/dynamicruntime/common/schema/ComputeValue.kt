package com.dynamicruntime.common.schema

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.table.TableSummary
import com.dynamicruntime.common.util.ScriptError
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.scriptErrorPlace
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.context.KdrCxtBase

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
 * The settings of a [CVF.fn] usage, for a type's `onWrite(...)` in the schema builder (issue #1501): store the value
 * of [script], computed over the object's own data, in [target]. The same shape a stored definition writes, so a
 * code-built and a stored usage are indistinguishable downstream.
 */
fun computeValue(target: String, script: String, priority: Int? = null): Map<String, Any?> = buildMap {
    put(SFU.fn, CVF.fn)
    if (priority != null) put(SFU.priority, priority)
    put(CVF.target, target)
    put(CVF.script, script)
}

/**
 * The first schema function (issue #1501): on each write, evaluate a script over the object's own data and store the
 * value in a `g-derived` property, coerced to that property's type by its `allowCoerce` rules. An expense report's
 * total, `perItemAmount * itemCount`, is the example it was built for.
 *
 * The script reads only the object's own data, so the value follows from what is stored beside it and nothing else.
 * An input not filled in yet, which is the normal case on a form part-way through, leaves the property empty. Anything else
 * that keeps it from having a value -- a fault such as a division by zero, or a result its type does not take -- is a
 * [SchWriteFault], which refuses the save that caused it (issue #2176), as a data table reports it on the cell.
 *
 * A fraction is rounded to [TableSummary.avgPlaces] places before it is checked, as a data table's computed cell is: past
 * those are binary floating point's leftovers and not an amount's digits, so `0.1 + 0.2` is `0.3`, and within a limit of it.
 */
class ComputeValueFn(
    override val priority: Int,
    private val target: String,
    private val expression: ScriptExpression,
    private val targetType: SchType,
) : SchWriteFunction {
    override val fn: String = CVF.fn
    override val writes: Set<String> = setOf(target)
    override val reads: Set<String> = (expression.paths.required + expression.paths.optional).map { it.substringBefore('.') }.toSet()

    override fun onWrite(
        cxt: KdrCxt,
        data: Map<String, Any?>,
        stored: SchStoredData?,
        faults: MutableList<SchWriteFault>,
    ): Map<String, Any?> {
        val value = try {
            withoutNoise(expression.evaluate(data))
        } catch (e: KdrException) {
            val code = e.extraData[KdrException.errorCodeKey]
            if (!isWaiting(code, data)) {
                val why = if (code == ScriptError.divideByZero) "It would be a division by zero." else {
                    // Where in the script is for its author, and not for the person saving.
                    e.message.orEmpty().substringBefore(scriptErrorPlace)
                }
                val failure = targetType.failure(target, SchFailCode.notComputed, "Cannot be worked out from these answers. $why")
                faults.add(SchWriteFault(failure, reads))
            }
            return data - target
        }
        if (value == null) return data - target
        val coerced = coerceAndValidate(targetType, wholeAsInteger(value), at = target)
        if (coerced.failures.isNotEmpty()) {
            faults.addAll(resultFaults(target, reads, value, coerced.failures))
            return data - target
        }
        return data + (target to coerced.value)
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
        if (targetType.jsonType == SCT.integer && value is Double && value % 1.0 == 0.0 && kotlin.math.abs(value) < 9.0e15) {
            value.toLong()
        } else {
            value
        }
}

/**
 * Builds a [ComputeValueFn] from a usage (issue #1501), holding it to the type it runs on: the target must be a
 * property the type declares `g-derived` (so no caller supplies it), not in its key, and does not gate with `g-visibleWhen` (whose
 * question is who may change it, while this changes it for everyone); the script must parse, pull no fragment copy,
 * and read only properties the type declares. Registered in `CommonComponent` through
 * `SchemaCollector.addSchemaFunction`.
 */
object ComputeValueCreation : SchFunctionCreation {
    override val fn: String = CVF.fn
    override val event: SchEventType = SchEventType.write
    override val initDataTypeName: String = "${CVF.namespace}.${CVF.initDataType}"

    override fun initDataDefs(cxt: KdrCxtBase): Map<String, Any?> = schemaDefs(cxt, CVF.namespace) {
        type(CVF.initDataType) {
            type = SCT.kObject
            description = "Store the value of a script, computed over the object's own data, in one of its derived properties."
            property(SFU.fn, "The function's kind; always '${CVF.fn}' here.", required = true) { const = CVF.fn }
            property(SFU.priority, "Run order among the type's write functions, lower first.") { type = SCT.integer }
            property(CVF.target, "The property the value is stored in, one the type declares '${SCH.derived}'.", required = true)
            property(
                CVF.script,
                "A script expression over the object's own properties, written bare (perItemAmount * itemCount). A " +
                    "null result, or an answer it reads that is not given yet, leaves the target empty. A result the " +
                    "target does not take, or one that cannot be worked out, refuses the save, saying what it came to.",
                required = true,
            )
        }
    }

    override fun create(cxt: KdrCxt, usage: SchFunctionUsage, dataType: SchType): SchFunction {
        val m = validatedFunctionSettings(initType.get(cxt), usage, CVF.fn)
        val target = m[CVF.target].toOptStr().orEmpty()
        val script = m[CVF.script].toOptStr().orEmpty()
        fun refuse(problem: String): Nothing = throw KdrException.mkConv("'${CVF.fn}' of '$target': $problem")
        derivedTargetProblem(dataType, target, "value")?.let { refuse(it) }
        val prop = dataType.properties.getValue(target)
        val expression = try {
            ScriptExpression.parse(script)
        } catch (e: KdrException) {
            refuse("the script '$script' does not parse: ${e.message}")
        }
        if (expression.pullsFragments) {
            refuse("the script '$script' pulls copy with '@t', which there is none of where data is written.")
        }
        // Reading its own target, or another function's not yet computed, is refused where the type's functions are
        // resolved together (`resolveWriteFunctions`), which knows what each of them writes.
        val read = expression.paths.required + expression.paths.optional
        read.firstOrNull { !declaresPath(dataType, it) }?.let {
            refuse("the script reads '$it', which the type does not declare.")
        }
        return ComputeValueFn(usage.priority, target, expression, prop.valueType)
    }

    private val initType = SchInitTypeCache(this)
}
