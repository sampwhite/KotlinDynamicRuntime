package com.dynamicruntime.common.schema

import com.dynamicruntime.common.gedra.report.plainNumberOrNull
import com.dynamicruntime.common.util.toOptStr

/**
 * A single choice in a property's `options` list: a [value] (the stored data) and
 * a display [label] (which defaults to the value when redundant). Part of the
 * custom `options` construct that lets a frontend render labeled choice lists —
 * pure data, so it cross-compiles to other platforms.
 *
 * On a number field (issue #2169) [value] is the number's text, as [choiceText] spells it. [of] is the value of the
 * sibling field its property's `g-optionsBy` names that this choice belongs to, as [choiceText] spells it; null for a
 * choice of every row ([choicesFor]).
 */
data class SchOption(val value: String, val label: String, val of: String? = null) {
    /** This choice as a schema's `g-options` entry writes it. */
    fun toSchemaMap(): Map<String, Any?> = linkedMapOf<String, Any?>(SCH.label to label, SCH.value to value).also { map ->
        of?.let { map[SCH.optionOf] = it }
    }
}

/**
 * [value] as a choice holds it, to compare with a [SchOption.value] or [SchOption.of] (issue #2169): text as it is, a
 * number spelled the same on every platform (`3` for 3 and 3.0), a boolean as `true` or `false`; null for anything else.
 */
fun choiceText(value: Any?): String? = value.toOptStr()

/**
 * The choices of this type for an object or a row whose field [SchType.optionsBy] names holds [siblingValue] (issue #2169):
 * those that belong to that value and those that belong to every row ([SchOption.of] null) -- the second alone while the
 * sibling is empty, since a value two siblings share would be stored without which was meant, and then named as the
 * other's. All of them when the field names no sibling; null when the field has no choices.
 */
fun SchType.choicesFor(siblingValue: Any?): List<SchOption>? {
    val all = options ?: return null
    if (optionsBy == null) return all
    val key = choiceText(siblingValue)?.trim().orEmpty()
    return all.filter { it.of == null || it.of == key }
}

/** The choices of this type for the object or row [data], whose sibling field it names holds the value they follow (issue #2169). */
fun SchType.choicesIn(data: Map<String, Any?>): List<SchOption>? = choicesFor(optionsBy?.let { data[it] })

/**
 * [values], an object of [type]'s as its form holds them, for a field whose choices follow another (issue #2169): a number
 * typed in a box is held as its text until it is saved, and is read here as the number, so `2.0` is section 2.
 */
fun siblingValues(type: SchType, values: Map<String, Any?>): Map<String, Any?> {
    if (type.properties.values.none { followedBy(it.valueType) != null }) return values
    return values.mapValues { (name, value) ->
        val jsonType = type.properties[name]?.valueType?.jsonType
        val number = if (jsonType == SCT.integer || jsonType == SCT.number) (value as? String)?.let { plainNumberOrNull(it.trim()) } else null
        number ?: value
    }
}

/**
 * The choices a field of an object holding [siblings] offers, when they follow another of its fields (issue #2169): its own,
 * or a list's items'. Null when they follow none, so the field's own list stands.
 */
fun siblingChoices(vt: SchType, siblings: Map<String, Any?>): List<SchOption>? = when {
    vt.optionsBy != null -> vt.choicesIn(siblings)
    vt.jsonType == SCT.array && vt.itemType?.optionsBy != null -> vt.itemType?.choicesIn(siblings)
    else -> null
}

/** The label of [value] among [choices], or null when it is none of them: a number's by its text ([choiceText]). */
fun choiceLabelOf(value: Any?, choices: List<SchOption>?): String? {
    val text = choiceText(value) ?: return null
    return choices?.firstOrNull { it.value == text }?.label
}
