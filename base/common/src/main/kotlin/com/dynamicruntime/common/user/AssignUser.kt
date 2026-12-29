package com.dynamicruntime.common.user

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrCxtBase
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.GedraDataService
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
import com.dynamicruntime.common.schema.declaresPath
import com.dynamicruntime.common.schema.isUser
import com.dynamicruntime.common.schema.schemaDefs
import com.dynamicruntime.common.schema.validatedFunctionSettings
import com.dynamicruntime.common.util.ScriptError
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.jsonEquals
import com.dynamicruntime.common.util.toOptStr

/** The `assignUser` function's name, its settings, and its schema names (issue #2050). */
@Suppress("ConstPropertyName")
object AUSR {
    /** The `fn` discriminator this function is declared under. */
    const val fn = "assignUser"

    /** The user field the chosen user is stored in. */
    const val target = "target"

    /** The optional condition, a script expression over the object's own data written bare: `autoAssign`. */
    const val condition = "when"

    /** The schema namespace and type name for this function's settings. */
    const val namespace = "kdr.sfnau"
    const val initDataType = "AssignUser"

    /**
     * The [KdrCxt.locals] key under which this function records each change it makes, as an [AssignUserPick], so the
     * save's user check knows the server chose it, not the caller. The check consumes the one matching each change it
     * exempts, so several forms written in one request (an import) are each matched to their own.
     */
    const val pickedLocal = "kdr.assignUser.picked"
}

/** A change [AssignUserFn] made (issue #2050): the [field] it set, and the user id it left there, or null for a clear. */
data class AssignUserPick(val field: String, val value: String?)

/**
 * The settings of an [AUSR.fn] usage, for a type's `onWrite(...)` in the schema builder (issue #2050): fill the user
 * field [target] with the least-loaded user who may be named there, while [condition] (if given) holds. The same shape
 * a stored definition writes, so a code-built and a stored usage are indistinguishable downstream.
 */
fun assignUser(target: String, condition: String? = null, priority: Int? = null): Map<String, Any?> = buildMap {
    put(SFU.fn, AUSR.fn)
    if (priority != null) put(SFU.priority, priority)
    put(AUSR.target, target)
    if (condition != null) put(AUSR.condition, condition)
}

/**
 * Names a user in a user field ([SFMT.user]) when a save leaves it without one who may be named there (issue #2050): a
 * claim's adjuster, chosen from the region's adjusters by who has the least open work. On a save of the entry:
 *
 * - **Whom it picks:** of the active users of the form's client holding every label the field requires, as resolved
 *   for this entry ([SchType.userLabels]), the one with the fewest steps assigned to them that are still waiting,
 *   counted across the client's forms from the states cache ([GedraDataService.openAssignedSteps]). Ties go to the lowest
 *   user id. When nobody qualifies, the field is left empty, and the step it assigns falls back to its pool.
 * - **When it picks:** the field names someone who no longer qualifies (the claim moved to another region), or it is
 *   empty on a new entry or on a save that changes what this reads -- the condition's fields or those the labels are
 *   worked out from: the claim routed, or routed again. A user who still qualifies is kept, and so is one the caller names
 *   on this save, whom the save's user check judges. An empty field on any other save stays empty: a step given back,
 *   or returned to the pool by a manager, stays with the pool through later edits until the claim is routed again.
 * - **When it does nothing:** the condition (`when`) does not come out `true` exactly, the labels cannot be worked out yet (a
 *   region not chosen), or the save changes nothing else a caller supplies -- a re-sent entry, or a recompute, which
 *   passes the stored data as both, even when the type's other functions now work out other values -- so stored data
 *   is never reassigned behind anyone's back.
 *
 * A change it makes is recorded in [KdrCxt.locals] ([AUSR.pickedLocal]), so the save's user check
 * ([UserFieldUsers.check]) does not refuse a caller who may not set the field: the server chose. Whom it names is still
 * held to the field's rule there.
 */
class AssignUserFn(
    override val priority: Int,
    private val target: String,
    private val field: SchType,
    private val expression: ScriptExpression?,
    /** The type's `g-derived` properties, which the server fills: a change to one alone is not a caller's save. */
    private val derived: Set<String>,
) : SchWriteFunction {
    override val fn: String = AUSR.fn
    override val writes: Set<String> = setOf(target)
    override val reads: Set<String> = buildSet {
        expression?.let { e -> (e.paths.required + e.paths.optional).forEach { add(it.substringBefore('.')) } }
        UserFieldLabels.paths(field.userLabels).forEach { add(it.substringBefore('.')) }
    }

    override fun onWrite(
        cxt: KdrCxt,
        data: Map<String, Any?>,
        stored: SchStoredData?,
        faults: MutableList<SchWriteFault>,
    ): Map<String, Any?> {
        // A save changing nothing a caller supplies -- a re-sent entry, or a recompute, even one whose other functions'
        // values move -- names nobody, so stored data is never reassigned behind anyone's back. Compared as JSON values
        // (issue #2060), so a value that is only written another way is no change.
        val before = stored?.data
        val ignored = derived + target
        if (before != null && jsonEquals(before, data, ignoreKeys = ignored)) return data
        if (expression != null && !holds(cxt, expression, data)) return data
        val labels = UserFieldLabels.resolve(field.userLabels, data) ?: return data
        val current = data[target].toOptStr()?.trim()?.ifEmpty { null }
        val held = before?.get(target).toOptStr()?.trim()?.ifEmpty { null }
        // Named by the caller: theirs, which the save's user check judges.
        if (current != null && current != held) return data
        // Empty on a save that leaves what this reads as it was -- a step given back, a note added -- stays empty: only
        // routing the entry, or routing it again, asks for a user. A form clears the field as the region changes, so a move
        // with the field cleared is a routing like any other.
        if (current == null && before != null && reads.all { jsonEquals(before[it], data[it]) }) return data
        val client = cxt.client
        val users = UserService.get(cxt)
        if (current != null) {
            val user = current.toLongOrNull()?.let { users.activeUserById(cxt, it) }
            if (user != null && UserFieldUsers.mayBeNamed(user, client, labels)) return data
        }
        val load = GedraDataService.get(cxt).openAssignedSteps(cxt, client)
        val pick = users.activeUsersOfClient(cxt, client)
            .filter { UserFieldUsers.mayBeNamed(it, client, labels) }
            .minWithOrNull(compareBy({ load[it.userId] ?: 0 }, { it.userId }))
        val value = pick?.userId?.toString()
        if (value == current) return data
        @Suppress("UNCHECKED_CAST")
        val picked = cxt.locals.getOrPut(AUSR.pickedLocal) { ArrayList<AssignUserPick>() } as MutableList<AssignUserPick>
        picked.add(AssignUserPick(target, value))
        return if (value == null) data - target else data + (target to value)
    }

    private fun holds(cxt: KdrCxt, expression: ScriptExpression, data: Map<String, Any?>): Boolean = try {
        expression.evaluate(data) == true
    } catch (e: KdrException) {
        val code = e.extraData[KdrException.errorCodeKey]
        if (code != ScriptError.missingKey && code != ScriptError.nullValue) {
            LogSchema.warn(cxt) { "'${AUSR.fn}' could not judge '${expression.text}' for '$target'; assigning nobody: ${e.message}" }
        }
        false
    }
}

/**
 * Builds an [AssignUserFn] from a usage (issue #2050), holding it to the type it runs on: the target must be a user
 * field ([SFMT.user]) the type declares, a single one rather than a list, not filled by the server with who wrote the
 * entry (`g-writers`), not part of the type's key (`g-primaryKey`), and not gated by `g-visibleWhen`, whose question is who
 * may change it while this changes it for everyone. Unlike `computeValue`'s, the target is not `g-derived`: a manager
 * may still name someone by hand. The condition must parse, pull no fragment copy, and read only properties the type
 * declares. Registered in `CommonComponent` through `SchemaCollector.addSchemaFunction`.
 */
object AssignUserCreation : SchFunctionCreation {
    override val fn: String = AUSR.fn
    override val event: SchEventType = SchEventType.write
    override val initDataTypeName: String = "${AUSR.namespace}.${AUSR.initDataType}"

    override fun initDataDefs(cxt: KdrCxtBase): Map<String, Any?> = schemaDefs(cxt, AUSR.namespace) {
        type(AUSR.initDataType) {
            type = SCT.kObject
            description = "Name, in one of the object's user fields, the least-loaded user who may be named there, when it has none."
            property(SFU.fn, "The function's kind; always '${AUSR.fn}' here.", required = true) { const = AUSR.fn }
            property(SFU.priority, "Run order among the type's write functions, lower first.") { type = SCT.integer }
            property(
                AUSR.target,
                "The user field ('${SCH.format}: ${SFMT.user}') to fill: with the qualifying user who has the fewest open " +
                    "steps assigned, when it is empty or names someone who no longer qualifies.",
                required = true,
            )
            property(
                AUSR.condition,
                "A script expression over the object's own properties, written bare (autoAssign). When given, a user is " +
                    "named only while it comes out true.",
            )
        }
    }

    override fun create(cxt: KdrCxt, usage: SchFunctionUsage, dataType: SchType): SchFunction {
        val m = validatedFunctionSettings(initType.get(cxt), usage, AUSR.fn)
        val target = m[AUSR.target].toOptStr().orEmpty()
        val condition = m[AUSR.condition].toOptStr()
        fun refuse(problem: String): Nothing = throw KdrException.mkConv("'${AUSR.fn}' of '$target': $problem")
        val prop = dataType.properties[target] ?: refuse("the type declares no property '$target' to name a user in.")
        // A value the server changes must never move an entry to another key, as for every kind's target.
        if (target in dataType.primaryKey) refuse("'$target' is part of the type's key ('${SCH.primaryKey}'), which this would change.")
        val field = prop.valueType
        if (!field.isUser()) refuse("'$target' is not a user field ('${SCH.format}: ${SFMT.user}').")
        if (prop.visibleWhen != null) {
            refuse("'$target' is gated by '${SCH.visibleWhen}', which decides who may change it; this changes it for everyone.")
        }
        val expression = condition?.let { script ->
            val parsed = try {
                ScriptExpression.parse(script)
            } catch (e: KdrException) {
                refuse("the condition '$script' does not parse: ${e.message}")
            }
            if (parsed.pullsFragments) refuse("the condition '$script' pulls copy with '@t', which there is none of where data is written.")
            (parsed.paths.required + parsed.paths.optional).firstOrNull { !declaresPath(dataType, it) }?.let {
                refuse("the condition reads '$it', which the type does not declare.")
            }
            parsed
        }
        val derived = dataType.properties.filterValues { it.valueType.derived }.keys
        return AssignUserFn(usage.priority, target, field, expression, derived)
    }

    private val initType = SchInitTypeCache(this)
}
