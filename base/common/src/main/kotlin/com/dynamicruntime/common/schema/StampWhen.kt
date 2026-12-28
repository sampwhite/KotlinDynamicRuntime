package com.dynamicruntime.common.schema

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrCxtBase
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.util.ScriptError
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.toOptStr
import kotlin.time.Instant

/** The `stampWhen` function's name, its settings, and its schema names (issue #2032). Each name matches its value. */
@Suppress("ConstPropertyName")
object SWHEN {
    /** The `fn` discriminator this function is declared under. */
    const val fn = "stampWhen"

    /** The property the time is stored in: one the type declares `g-derived`, a date and time. */
    const val target = "target"

    /** The condition, a script expression over the object's own data written bare: `released`. */
    const val script = "script"

    /** The schema namespace and type name for this function's settings. */
    const val namespace = "kdr.sfnsw"
    const val initDataType = "StampWhen"
}

/**
 * The settings of a [SWHEN.fn] usage, for a type's `onWrite(...)` in the schema builder (issue #2032): store in [target]
 * the time [script] came out true. The same shape a stored definition writes, so a code-built and a stored usage are
 * indistinguishable downstream.
 */
fun stampWhen(target: String, script: String, priority: Int? = null): Map<String, Any?> = buildMap {
    put(SFU.fn, SWHEN.fn)
    if (priority != null) put(SFU.priority, priority)
    put(SWHEN.target, target)
    put(SWHEN.script, script)
}

/**
 * Records **when** a condition became true (issue #2032): the time a video was released, say, with `released` as the
 * condition. A computed value cannot say it, since expressions have no current time, and `computeValue` works its value
 * out again on every write, so it would move with each save. On each write:
 *
 * - **The write makes the condition true**, for an entry it creates or one where it was not true before: the target is set to
 *   now, by the context's clock (`KdrCxt.now`), so a test's time travel moves it.
 * - **The condition is true, and the entry held a time:** the target keeps it.
 * - **The condition was true already, and the entry held no time** (issue #2177): the target stays empty. The entry is older
 *   than the stamp, say, and nobody recorded when the condition came to be true. The time of a later edit would look like
 *   any other stamp, and nobody could correct it. Turning the condition off and on again gives it a time.
 * - **The condition is false**, or cannot be worked out (a value not filled in yet): the target is cleared, so turning
 *   the condition back on later stamps the new time.
 *
 * "Held" and "already" are about the entry as stored before this write ([SchWriteFunction.onWrite]'s `stored`), never the
 * data the caller sent: a form or a program cannot set the time, or keep one, by sending it. A new entry, a create's or an
 * import's, held nothing, so a true condition there is stamped with the time of the create or the import. Whether the
 * condition was true already is judged with the entry's computed values as they come out now ([SchStoredData.computedNow]),
 * so a corrected formula that makes it true is not an event either, whichever comes first, the recompute or an edit. A
 * recompute passes the stored data as both, so it keeps or clears a stamp, and never sets one.
 *
 * The condition is true only when it comes out `true` exactly, as a summary's `where` is: a text or a number is not a
 * yes.
 */
class StampWhenFn(
    override val priority: Int,
    private val target: String,
    private val expression: ScriptExpression,
    private val targetType: SchType,
) : SchWriteFunction {
    override val fn: String = SWHEN.fn
    override val writes: Set<String> = setOf(target)
    override val reads: Set<String> = (expression.paths.required + expression.paths.optional).map { it.substringBefore('.') }.toSet()

    override fun onWrite(
        cxt: KdrCxt,
        data: Map<String, Any?>,
        stored: SchStoredData?,
        faults: MutableList<SchWriteFault>,
    ): Map<String, Any?> {
        if (!holds(cxt, data)) return data - target
        if (stored != null) {
            stored.data[target]?.let { held -> return data + (target to held) }
            // True before this write too, so nobody recorded when it came to be, and this write is not when.
            if (holds(cxt, stored.computedNow)) return data - target
        }
        // To the millisecond, as every time the data stores is, so the value reads back as it was written.
        val now = Instant.fromEpochMilliseconds(cxt.now().toEpochMilliseconds())
        val coerced = coerceAndValidate(targetType, now)
        if (coerced.failures.isNotEmpty()) {
            LogSchema.warn(cxt) {
                "'${SWHEN.fn}' could not store the time in '$target'; clearing it: " + coerced.failures.joinToString("; ") { it.message }
            }
            return data - target
        }
        return data + (target to coerced.value)
    }

    /** Whether the condition comes out `true` over [data]; one that cannot be worked out does not. */
    private fun holds(cxt: KdrCxt, data: Map<String, Any?>): Boolean = try {
        expression.evaluate(data) == true
    } catch (e: KdrException) {
        val code = e.extraData[KdrException.errorCodeKey]
        if (code != ScriptError.missingKey && code != ScriptError.nullValue) {
            LogSchema.warn(cxt) { "'${SWHEN.fn}' could not judge '${expression.text}' for '$target', so it is not true: ${e.message}" }
        }
        false
    }
}

/**
 * Builds a [StampWhenFn] from a usage (issue #2032), holding it to the type it runs on: the target must be a property
 * the type declares `g-derived` and does not gate with `g-visibleWhen` ([derivedTargetProblem], as `computeValue`'s), and
 * a date and time (`format: date-time`); the script must parse, pull no fragment copy, and read only properties the type
 * declares, none of them a `g-writers` list: a write adds to that after its functions have run, so a condition on it would
 * be true already the first time it is seen, and never stamped (issue #2177). Registered in `CommonComponent` through
 * `SchemaCollector.addSchemaFunction`.
 */
object StampWhenCreation : SchFunctionCreation {
    override val fn: String = SWHEN.fn
    override val event: SchEventType = SchEventType.write
    override val initDataTypeName: String = "${SWHEN.namespace}.${SWHEN.initDataType}"

    override fun initDataDefs(cxt: KdrCxtBase): Map<String, Any?> = schemaDefs(cxt, SWHEN.namespace) {
        type(SWHEN.initDataType) {
            type = SCT.kObject
            description = "Store, in one of the object's derived properties, the time a condition over its own data became true."
            property(SFU.fn, "The function's kind; always '${SWHEN.fn}' here.", required = true) { const = SWHEN.fn }
            property(SFU.priority, "Run order among the type's write functions, lower first.") { type = SCT.integer }
            property(
                SWHEN.target,
                "The property the time is stored in, a date and time the type declares '${SCH.derived}'.",
                required = true,
            )
            property(
                SWHEN.script,
                "A script expression over the object's own properties, written bare (released). The save that makes it true " +
                    "sets the target, which is kept while it stays true and cleared when it does not. Where it was true " +
                    "already and there is no time, as on an entry older than the function, the target stays empty.",
                required = true,
            )
        }
    }

    override fun create(cxt: KdrCxt, usage: SchFunctionUsage, dataType: SchType): SchFunction {
        val m = validatedFunctionSettings(initType.get(cxt), usage, SWHEN.fn)
        val target = m[SWHEN.target].toOptStr().orEmpty()
        val script = m[SWHEN.script].toOptStr().orEmpty()
        fun refuse(problem: String): Nothing = throw KdrException.mkConv("'${SWHEN.fn}' of '$target': $problem")
        derivedTargetProblem(dataType, target, "time")?.let { refuse(it) }
        val targetType = dataType.properties.getValue(target).valueType
        if (targetType.jsonType != SCT.string || targetType.format != SFMT.dateTime) {
            refuse("'$target' is not a date and time ('${SCH.format}: ${SFMT.dateTime}'), which a time is stored as.")
        }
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
        read.map { it.substringBefore('.') }.firstOrNull { dataType.properties[it]?.valueType?.writers == true }?.let {
            refuse("the script reads '$it' ('${SCH.writers}'), which is filled in only after the functions have run.")
        }
        return StampWhenFn(usage.priority, target, expression, targetType)
    }

    private val initType = SchInitTypeCache(this)
}
