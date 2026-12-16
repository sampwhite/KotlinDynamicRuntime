package com.dynamicruntime.common.schema

import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * Whether [data] leaves [name] out, a property of type [valueType]: it has no such key, or a value that reads as none
 * ([isAbsentValue]). What [SchCondition.holds] and [withDefaults] ask before they read a `default` in its place.
 */
internal fun isLeftOut(valueType: SchType, name: String, data: Map<*, *>): Boolean =
    !data.containsKey(name) || isAbsentValue(valueType, data[name])

/**
 * [data], an object of [type], without the fields a merge has cleared (issue #2113): those that are null, where the type reads
 * that as no value ([isAbsentValue]). Everything else is as given.
 */
fun withoutCleared(type: SchType, data: Map<String, Any?>): Map<String, Any?> =
    data.filterNot { (name, value) -> value == null && type.properties[name]?.let { isAbsentValue(it.valueType, null) } == true }

/**
 * [data], an object of [type], with the `default` of each property it must have and leaves out (issue #2087): the ones
 * coercing it would inject, those the type requires and those its `if`/`then`/`else` does for this data, in it and in the
 * objects it holds. Everything else is as given, and a value with nothing to fill is the one passed in.
 *
 * For data that is not as it was when it was coerced against its own type -- one a gate changed, or one assembled from a
 * fragment ([SCH.optionalContents]) -- so that it is stored as the same data coerced would be.
 *
 * A derived property and a counter's are left out still: the server makes their values, as on a request. A condition on a
 * derived one fills nothing in (issue #2111) unless the data is [written], with that value in it.
 */
fun withDefaults(type: SchType, data: Map<String, Any?>, written: Boolean = false): Map<String, Any?> {
    val out = LinkedHashMap(data)
    for ((name, value) in data) {
        val valueType = type.properties[name]?.valueType ?: type.additionalValueType ?: continue
        out[name] = defaultsInside(valueType, value, written)
    }
    val required = type.required + type.condition?.requiredOf(type, data, written).orEmpty()
    for (name in required) {
        val valueType = type.properties[name]?.valueType ?: continue
        if (valueType.derived || valueType.counter != null) continue
        val default = valueType.default ?: continue
        if (isLeftOut(valueType, name, data)) out[name] = cloneForInjection(default)
    }
    return if (out == data) data else out
}

/**
 * Whether data of [type] has a condition that can be read only once the data is written ([SchCondition.awaitsWrite]): its
 * own, or that of an object it holds, so that its defaults are to be filled in again then ([withDefaults]).
 */
fun awaitsWriteWithin(type: SchType): Boolean = awaitsWriteWithin(type, mutableListOf())

/** [awaitsWriteWithin], past the types already [seen], since a type may hold itself. */
private fun awaitsWriteWithin(type: SchType, seen: MutableList<SchType>): Boolean {
    if (seen.any { it === type }) return false
    seen.add(type)
    if (type.condition?.awaitsWrite(type) == true) return true
    val inside = buildList {
        type.properties.values.mapTo(this) { it.valueType }
        addAll(listOfNotNull(type.itemType, type.additionalValueType))
        addAll(type.variants?.branches.orEmpty())
    }
    return inside.any { awaitsWriteWithin(it, seen) }
}

/** [value] of [type] with the defaults filled in of the object it is, or of the objects it lists ([withDefaults]). */
private fun defaultsInside(type: SchType, value: Any?, written: Boolean): Any? = when (value) {
    is Map<*, *> -> {
        val fields = value.toJsonMapOrEmpty()
        // A union's object is one of its branches; one naming none is of no type to read a default from.
        val variants = type.variants
        val objectType = if (variants == null) type else variants.select(fields[variants.discriminator].toOptStr())
        if (objectType == null) value else withDefaults(objectType, fields, written)
    }
    is List<*> -> type.itemType?.let { itemType -> value.map { defaultsInside(itemType, it, written) } } ?: value
    else -> value
}
