package com.dynamicruntime.common.filekind

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.schema.FieldValues
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.isDataFile
import com.dynamicruntime.common.util.toOptStr

/**
 * One file a value names (issue #1834): where in the value ([path], `files[2].clip` style), the id of the data file
 * record it names, and the field's own rule -- the kinds it takes and its largest size, read from [field].
 */
class DataFileUse(val path: String, val fileId: String, val field: SchType) {
    override fun toString(): String = "$path=$fileId"
}

/**
 * Finds the files a value names, by its type (issue #1834): every [SchType.isDataFile] field the value holds, however
 * deep -- in an object's fields, a map's entries, a list's items, or the branch of a union the value selects. What the
 * link between a form and its files is made from when the form is saved, and what a save is checked against.
 *
 * Read **by the type, never by the value's look**: a string that happens to look like a file id is not one unless its
 * field says so, and a field that names a file is found wherever the type puts it. A value that is not of its type's
 * shape is skipped where it differs, since validation, not this, is what refuses it.
 *
 * Theme: #DFILE.
 */
@Suppress("ConstPropertyName")
object DataFileFields {
    /** How deep [collect] goes before it refuses: the depth limit the codebase holds a walk of data to. */
    const val maxDepth = FieldValues.maxDepth

    /** The files [value], a value of [type], names, in the order they are met. Empty when it names none. */
    fun collect(type: SchType, value: Any?, depth: Int = 0): List<DataFileUse> =
        FieldValues.collect(type, value, { it.isDataFile() }, "files", depth).map { (path, id, field) -> DataFileUse(path, id, field) }

    /** Whether [type] holds a file field anywhere: a type that holds none need not be walked at all. */
    fun holdsFiles(type: SchType, depth: Int = 0): Boolean = FieldValues.holds(type, { it.isDataFile() }, "files", depth)

    /**
     * [value], a value of [type], with every file field it holds taken out (issue #1838): an object's or a map's file
     * field dropped, a list's file items left out. What an import keeps of a form's data, since the files its fields
     * named are another deployment's, or another client's, and do not travel with it. A value naming no file comes back
     * as it was.
     */
    fun strip(type: SchType, value: Any?, depth: Int = 0): Any? {
        if (depth > maxDepth) throw tooDeep()
        return when (value) {
            is Map<*, *> -> {
                val variants = type.variants
                val shape = variants?.select(value[variants.discriminator].toOptStr()) ?: type
                val out = LinkedHashMap<String, Any?>()
                for ((key, entry) in value) {
                    val name = key.toOptStr() ?: continue
                    val fieldType = shape.properties[name]?.valueType ?: shape.additionalValueType
                    when {
                        fieldType == null -> out[name] = entry
                        fieldType.isDataFile() -> {}
                        else -> out[name] = strip(fieldType, entry, depth + 1)
                    }
                }
                out
            }
            is List<*> -> {
                val itemType = type.itemType ?: return value
                if (itemType.isDataFile()) emptyList<Any?>() else value.map { strip(itemType, it, depth + 1) }
            }
            else -> value
        }
    }

    private fun tooDeep(): KdrException = FieldValues.tooDeep("files")
}
