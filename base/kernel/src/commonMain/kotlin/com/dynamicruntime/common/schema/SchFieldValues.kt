package com.dynamicruntime.common.schema

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.util.toOptStr

/**
 * The values a value holds in the fields an `isField` test picks, found **by the type** (issues #1834, #1937): every such field,
 * however deep -- in an object's fields, a map's entries, a list's items, or the branch of a union the value selects.
 * What a form's files (`DataFileFields`) and its users (`UserFields`) are both found by, so a shape one learns to walk,
 * both do. A value that is not of its type's shape is skipped where it differs, since validation, not this, refuses it.
 *
 * Theme: #DFILE.
 */
@Suppress("ConstPropertyName")
object FieldValues {
    /** How deep a walk goes before it refuses: the depth limit the codebase holds a walk of data to. */
    const val maxDepth = 30

    /**
     * Each non-blank string [value], a value of [type], holds in a field [isField] picks: its path (`files[2].clip`),
     * the string, and the field's type, in the order met. Only a string is a field's value here: a number or a flag where
     * an id belongs is a value validation refuses, never an id. [what] names what is sought in a refusal.
     */
    fun collect(
        type: SchType,
        value: Any?,
        isField: (SchType) -> Boolean,
        what: String,
        depth: Int = 0,
    ): List<Triple<String, String, SchType>> {
        val out = mutableListOf<Triple<String, String, SchType>>()
        walk(type, value, "", isField, what, out, depth)
        return out
    }

    /** Whether [type] holds a field [isField] picks anywhere: a type that holds none need not be walked at all. */
    fun holds(
        type: SchType,
        isField: (SchType) -> Boolean,
        what: String,
        depth: Int = 0,
        seen: MutableSet<SchType> = mutableSetOf(),
    ): Boolean {
        if (depth > maxDepth) throw tooDeep(what)
        if (isField(type)) return true
        // A type may refer to itself through a `$ref`, so one already being looked at says nothing new.
        if (!seen.add(type)) return false
        return type.properties.values.any { holds(it.valueType, isField, what, depth + 1, seen) } ||
            type.itemType?.let { holds(it, isField, what, depth + 1, seen) } == true ||
            type.additionalValueType?.let { holds(it, isField, what, depth + 1, seen) } == true ||
            type.variants?.branches?.any { holds(it, isField, what, depth + 1, seen) } == true
    }

    private fun walk(
        type: SchType,
        value: Any?,
        path: String,
        isField: (SchType) -> Boolean,
        what: String,
        out: MutableList<Triple<String, String, SchType>>,
        depth: Int,
    ) {
        if (depth > maxDepth) throw tooDeep(what)
        if (value == null) return
        if (isField(type)) {
            (value as? String)?.takeIf { it.isNotBlank() }?.let { out += Triple(path, it, type) }
            return
        }
        when (value) {
            is Map<*, *> -> {
                // A union's value is described by the branch it selects, as the validator reads it.
                val variants = type.variants
                val shape = variants?.select(value[variants.discriminator].toOptStr()) ?: type
                for ((key, entry) in value) {
                    val name = key.toOptStr() ?: continue
                    val fieldType = shape.properties[name]?.valueType ?: shape.additionalValueType ?: continue
                    walk(fieldType, entry, if (path.isEmpty()) name else "$path.$name", isField, what, out, depth + 1)
                }
            }
            is List<*> -> {
                val itemType = type.itemType ?: return
                value.forEachIndexed { i, item -> walk(itemType, item, "$path[$i]", isField, what, out, depth + 1) }
            }
        }
    }

    fun tooDeep(what: String): KdrException =
        KdrException.mkConv("A value nests deeper than $maxDepth levels; its $what cannot be found.")
}
