package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.SchTypeBuilder
import com.dynamicruntime.common.schema.holdsFields
import com.dynamicruntime.common.util.deepClone
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/** The fields an *edit* carries that a stored entry does not (issue #337). */
@Suppress("ConstPropertyName")
object GED {
    /**
     * What is being asked of the entry — the verb, and the reason a patch is not an update.
     *
     * It sits beside `traitId` rather than inside the entry, because an action is not a property of an entry.
     * An entry is a value; "delete this entry" is a different thing said *about* one. See "Changing a gedra: the
     * patch" in `docs/design/gedra/entry.md`.
     */
    const val action = "action"
}

/**
 * What a patch may ask of one entry (issue #337).
 *
 * Each name says what happens when the entry is **not** already there, which is the half a caller most often
 * gets wrong and the half a bare `delete` / `merge` / `replace` would leave unsaid. None of the three is an
 * error against an absent entry; they simply differ in what they then do.
 *
 * An enum rather than string constants because the code exhausts it in a `when`, and because
 * `SchTypeBuilder.options` builds the schema's choice list straight from the entries — so the validator, the
 * form's dropdown and the `when` cannot come to disagree about what the verbs are.
 */
@Suppress("EnumEntryName")
enum class GedraEditAction {
    /** Remove the entry if it is there; do nothing if it is not. Never an error. */
    deleteOrNoOp,

    /** Merge the supplied keys into the stored entry or create it when there is none. */
    addOrMerge,

    /** Replace the stored entry wholesale or create it when there is none. */
    addOrReplace,
}

/**
 * What one edit does to the entry it addresses (issue #909, phase D): the shared core of a data patch
 * (`GedraDataService.applyEdit`) and a config patch (`applyConfigSlotEdits`), which apply the same three actions
 * by the same addressing rule. Each side keeps its own concerns around it -- the data side its `entryId` staleness
 * check, its `g-visibleWhen` gate, unchanged-is-no-op, and stamps; the config side its slots.
 */
sealed interface KeyedEdit {
    /** A delete of an entry that is not there: nothing to do, and not an error. */
    data object NoOp : KeyedEdit

    /** Remove the entry. */
    data object Remove : KeyedEdit

    /** Store [data] as the entry's data, creating it when there was none. */
    class Put(val data: Map<String, Any?>) : KeyedEdit
}

/**
 * This action applied to the entry an edit addresses: [existing] is that entry's **data** (null when there is
 * none), [supplied] the edit's. A merge folds the supplied keys over what is stored -- keys, not a deep merge,
 * since a page owns the answers it shows and says nothing about the rest; a replace takes the supplied data
 * whole; a delete removes what is there.
 *
 * [owned], for a merge (issue #1071), are the keys the edit **speaks for**: a form that shows exactly those fields
 * owns their answers, so one it does not supply was left empty and is cleared, while every other key stays as stored.
 * A dotted one names a part of an object ([mergePaths]). Null -- the ordinary merge -- speaks only for the keys supplied.
 */
fun GedraEditAction.applyTo(existing: Map<String, Any?>?, supplied: Map<String, Any?>, owned: Set<String>? = null): KeyedEdit =
    when (this) {
        GedraEditAction.deleteOrNoOp -> if (existing == null) KeyedEdit.NoOp else KeyedEdit.Remove
        GedraEditAction.addOrReplace -> KeyedEdit.Put(supplied)
        GedraEditAction.addOrMerge -> KeyedEdit.Put(mergePaths(existing.orEmpty(), supplied, owned.orEmpty()))
    }

/**
 * [supplied] over [existing], for an edit that speaks for the fields [owned] (issues #1071, #2140): an owned field not
 * supplied is cleared, every other one left out stays as stored, and one supplied is written whether owned or not.
 *
 * **A dotted path owns a part of an object**: `address.city` writes or clears the city and leaves the rest of the address
 * as stored, whatever else of the address is supplied. An object left with nothing in it is removed. A path never reaches
 * into a list, whose rows have nothing to match them by: a list is owned whole, under its own name.
 */
fun mergePaths(existing: Map<String, Any?>, supplied: Map<String, Any?>, owned: Set<String>): Map<String, Any?> {
    val parts = owned.filter { '.' in it && it.substringBefore('.') !in owned }
        .groupBy({ it.substringBefore('.') }, { it.substringAfter('.') })
    val out = LinkedHashMap(existing - owned + (supplied - parts.keys))
    for ((name, paths) in parts) {
        val given = supplied[name]
        if (given != null && given !is Map<*, *>) {
            // Not the object the type asks for: kept as it was sent, for the check that refuses it.
            out[name] = given
            continue
        }
        val held = (existing[name] as? Map<*, *>)?.toJsonMapOrEmpty().orEmpty()
        val within = paths.toSet()
        val inside = mergePaths(held, keepPaths(given.toJsonMapOrEmpty(), within), within)
        if (inside.isNotEmpty()) out[name] = inside else if (held.isNotEmpty()) out.remove(name)
    }
    return out
}

/**
 * The part of [data] that [paths] name (issue #2140): a property by its name, or a part of an object by a dotted path
 * (`address.city`), as [mergePaths] reads them. An object none of whose named parts is there is left out.
 */
fun keepPaths(data: Map<String, Any?>, paths: Set<String>): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    for ((name, value) in data) {
        if (name in paths) {
            out[name] = value
            continue
        }
        val within = pathsWithin(paths, name)
        if (within.isEmpty()) continue
        val part = if (value is Map<*, *>) keepPaths(value.toJsonMapOrEmpty(), within) else value
        if (part != emptyMap<String, Any?>()) out[name] = part
    }
    return out
}

/**
 * [data], what an edit that speaks for the fields [owned] leaves ([mergePaths]), an object of [type], without the fields it
 * kept that the edit's own answers **rule out** (issue #2140): one the type's condition does not allow now, or that the
 * branch now chosen does not have. A page that asks whether there is a problem, and has no control for what the problem is,
 * may then answer no: the explanation means nothing any more, and whoever answers has no control to clear it with.
 *
 * Only where the answer that decides is the edit's, and only a field the edit says nothing for. One it does supply stays,
 * for the check that refuses it at its own control. A condition on a computed value decides once the data is [written], with
 * that value in it; before that it rules out nothing.
 */
fun withoutRuledOut(type: SchType, data: Map<String, Any?>, owned: Set<String>, written: Boolean = false): Map<String, Any?> {
    val variants = type.variants
    val objectType = if (variants == null) type else variants.select(data[variants.discriminator].toOptStr()) ?: return data
    fun supplied(name: String) = !holdsNothing(keepPaths(mapOf(name to data[name]), owned))
    val out = LinkedHashMap(data)
    objectType.condition?.let { condition ->
        if (condition.property in owned || written && condition.awaitsWrite(objectType)) {
            val forbidden = condition.forbiddenOf(objectType, data, written)
            out.keys.removeAll { it in forbidden && !supplied(it) }
        }
    }
    if (variants != null && variants.discriminator in owned && !objectType.additionalProperties) {
        // A name starting so is nobody's field, and any object may hold it.
        out.keys.removeAll { it !in objectType.properties && !it.startsWith("_") && !it.startsWith("$") && !supplied(it) }
    }
    for ((name, value) in out.toMap()) {
        val within = pathsWithin(owned, name)
        val valueType = objectType.properties[name]?.valueType
        if (value is Map<*, *> && within.isNotEmpty() && valueType != null) {
            out[name] = withoutRuledOut(valueType, value.toJsonMapOrEmpty(), within, written)
        }
    }
    return out
}

/** Whether [value] is no answer: nothing, an empty text, or an object of no more. */
private fun holdsNothing(value: Any?): Boolean =
    value == null || value == "" || value is Map<*, *> && value.values.all { holdsNothing(it) }

/** The [paths] that lead into the object [name], as paths within it. */
private fun pathsWithin(paths: Set<String>, name: String): Set<String> =
    paths.filter { it.startsWith("$name.") }.mapTo(HashSet()) { it.substring(name.length + 1) }

/**
 * Whether [path] names a field of an object of [type] as [mergePaths] reads one (issue #2140): a property, or a part of an
 * object by a dotted path, never of a list. A type whose fields depend on a value (a union) is taken to have whatever is
 * asked of it, and one open to undeclared properties has any.
 */
fun namesField(type: SchType, path: String): Boolean {
    var at = type
    for (name in path.split('.')) {
        if (at.variants != null) return true
        if (at.jsonType != SCT.kObject && !at.holdsFields()) return false
        at = at.properties[name]?.valueType ?: at.additionalValueType ?: return name.isNotEmpty() && at.additionalProperties
    }
    return true
}

/**
 * The fields of the key [pkFields] that an edit's [data] does not supply. The entry an edit names is its
 * primary-key values, carried in its own data -- so an edit missing any of them names no entry, and must be
 * refused rather than silently no-op a delete or add a keyless entry. Empty for an unkeyed trait or slot.
 */
fun missingKeyFields(pkFields: List<String>, data: Map<String, Any?>?): List<String> =
    pkFields.filter { data?.get(it) == null }

/**
 * Whether [entryData] is the entry an edit carrying [data] addresses: every field of [pkFields] equal, compared
 * as [canonicalKey] does, so a year keyed as `2024` is the one an edit naming `2024.0` means. An empty key -- a
 * single-instance trait or slot -- addresses the one entry there is.
 */
fun addressesEntry(pkFields: List<String>, entryData: Map<String, Any?>, data: Map<String, Any?>): Boolean =
    pkFields.all { canonicalKey(entryData[it]) == canonicalKey(data[it]) }

/**
 * The fields every edit carries whatever its trait: the verb, and which entry is meant.
 *
 * Declared once so a manufactured branch cannot end up with a different envelope from its siblings — the same
 * reason `storedEntryFields` exists for the stored shape.
 *
 * Neither `entryId` nor `data` is required, and both absences are meaningful rather than lax:
 *
 * - **`entryId` absent** means "the entry this trait (and key) names, or a new one". A gedra holds at most one
 *   entry per trait -- or per primary-key value, for a trait with a `g-primaryKey` (issue #487) -- so the entry
 *   an edit names is `(traitId, data[<primaryKey>])`, which the edit's own data carries. `entryId`, when sent,
 *   stays a staleness check: it has to match the entry that address resolves to.
 * - **`data` absent** is what a [GedraEditAction.deleteOrNoOp] sends. One branch cannot say "required unless
 *   the action is a delete", so the schema permits it, and the service refuses data-less adds — which is also
 *   where a merge's completeness is settled, for the same reason.
 */
fun SchTypeBuilder.editEnvelopeFields() {
    property(GED.action, "What to do with this entry.", required = true) {
        options(GedraEditAction.entries)
    }
    // `GE.entryId` rather than a name of its own: an edit names the same field a stored entry carries, and
    // spelling it twice is how the two would come to differ.
    property(GE.entryId, "Which entry is meant; absent means the one this trait names, or a new one.")
}

/**
 * The `data` an edit carries — typed by the trait when the trait is known, and an open object when it is not.
 *
 * A known trait's [schema] is copied rather than referenced, and deep-cloned on the way in, so a branch cannot
 * be mutated through the trait it was built from. Where that schema is itself a `$ref`, the ref travels, and
 * both the entry type and this one resolve to the same target — one definition, two users, nothing to drift.
 *
 * It is a **fragment** ([SCH.optionalContents], issue #487): the validator checks its fields but not its
 * `required`. An edit sends only what it means to change -- a delete carries its key alone, a merge the fields
 * its page owns -- so demanding a complete object on the way in is what stopped a keyed trait with any other
 * required field from being deleted at all. Completeness is settled instead where the edit is folded into the
 * stored entry (`GedraDataService.checkStoredEntries`), which validates the assembled whole with `required`
 * on. This marks only the edit union's copy; the entry union (a create) still requires a complete object,
 * because the shared target type keeps its `required` and only this property waives it.
 */
fun SchTypeBuilder.editDataProperty(schema: Map<String, Any?>?) {
    property(GE.data, "The data this edit supplies; absent for a delete.") {
        if (schema != null) data.putAll(schema.deepClone()) else type = SCT.kObject
        data[SCH.optionalContents] = true
    }
}
