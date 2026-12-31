package com.dynamicruntime.common.schema

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.context.KdrCxtBase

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
 * The script reads only the object's own data, so the value follows from what is stored beside it and nothing else. An answer
 * not given yet leaves the property empty, and what cannot be worked out refuses the save that caused it. How the value is
 * worked out is the kernel's ([SchComputedValue]), which a form showing it before the save runs too (issue #2126).
 */
class ComputeValueFn(
    override val priority: Int,
    private val target: String,
    private val expression: ScriptExpression,
    targetType: SchType,
) : SchWriteFunction {
    private val computed = SchComputedValue(target, expression, targetType)

    override val fn: String = CVF.fn
    override val writes: Set<String> = setOf(target)
    override val reads: Set<String> = computed.reads
    override val readsEnv: Boolean get() = expression.readsEnv

    override fun onWrite(
        cxt: KdrCxt,
        data: Map<String, Any?>,
        stored: SchStoredData?,
        faults: MutableList<SchWriteFault>,
    ): Map<String, Any?> {
        val worked = computed.of(data)
        faults.addAll(worked.faults)
        return if (worked.value == null) data - target else data + (target to worked.value)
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
    override val runsInPage: Boolean = true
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
