package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.annotation.KdrPrivate
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.isNonTextFormat
import kotlin.math.abs
import kotlin.math.floor

/**
 * The names a unique field is made of (issue #1851): the scopes `g-unique` takes, and the fields of the endpoint that
 * says whether a value is taken. In the kernel so a form asks by the names the backend reads. Each name matches its
 * value.
 */
@Suppress("ConstPropertyName")
object UNQ {
    /** The scope a value is unique within: the forms of one owner. The only one for now. */
    const val owner = "owner"

    /** Every scope `g-unique` takes, in the order a refusal lists them. */
    val scopes: List<String> = listOf(owner)

    // --- asking whether a value is taken ---

    /** The trait whose field is asked about. */
    const val traitId = "traitId"

    /** The field of the trait's data. */
    const val field = "field"

    /** The value, as it was typed. */
    const val value = "value"

    /** The answer: whether another of the owner's forms holds the value. */
    const val taken = "taken"

    /** The answer, when taken: the value as the other form holds it. */
    const val heldAs = "heldAs"

    /** The answer, when taken: that it is, in words for the person who typed it. */
    const val message = "message"

    // --- a key over several fields (issue #2128) ---

    /** A key's fields, in the order its claim names them. */
    const val fields = "fields"

    /** A key's scope, one of [scopes]. */
    const val scope = "scope"

    /** Asking whether a key is taken: the values of the trait's data as typed, a JSON object, beside [field]. */
    const val values = "values"

    /** What joins a key's fields in the name its claims are kept under: `title+kind+year`. */
    const val keySep = "+"
}

/**
 * A uniqueness key over several fields of a trait's data (issue #2128), as `g-uniqueTogether` declares it: no two gedras
 * in [scope] may hold the same values of [fields] together. Its claims are kept under [name], as a unique field's are
 * under its field's name.
 */
data class SchUniqueKey(val fields: List<String>, val scope: String) {
    val name: String = fields.joinToString(UNQ.keySep)
}

/** The key over several fields [type] declares, or null (issue #2128). A trait's own data type only, as a unique field. */
fun uniqueKeyOf(type: SchType): SchUniqueKey? = type.uniqueTogether

/**
 * [data]'s values of [key]'s fields as a key compares them (issue #2128), in the key's order: a string through [normalize]
 * (on the JVM, composed first), a number by its value, a yes-or-no as `true` or `false`, a list of strings as its distinct
 * normalized items, sorted and joined by a separator no value holds, and anything empty as empty. Null when every part is
 * empty, which claims nothing. Pure.
 */
fun uniqueKeyParts(key: SchUniqueKey, data: Map<String, Any?>, normalize: (String) -> String = ::normalizeUnique): List<String>? {
    fun part(value: Any?): String = when (value) {
        null -> ""
        is String -> normalize(value)
        is Boolean -> value.toString()
        is Number -> keyNumberText(value)
        is List<*> -> value.map { part(it) }.filter { it.isNotEmpty() }.distinct().sorted().joinToString(listSeparator)
        else -> normalize(value.toString())
    }
    return key.fields.map { part(data[it]) }.takeIf { parts -> parts.any { it.isNotEmpty() } }
}

/** A number as a key holds it, so `2026`, `2026.0`, and `2026L` are one value. */
@KdrPrivate
fun keyNumberText(value: Number): String =
    value.toDouble().let { d -> if (d == floor(d) && abs(d) < 1e15) d.toLong().toString() else d.toString() }

/** What joins a list's items in a key's part: a character no normalized value holds. */
@KdrPrivate
const val listSeparator = "\u001e"

/**
 * [data]'s values of [key]'s fields as a person reads them (issue #2128), for a message: each as it was written, a list's
 * items joined by commas, an empty one as a dash, the fields joined by a middle dot -- `Paper Lighthouse · series · 2026`.
 * Null when every field is empty. Pure: the page and the server word it alike.
 */
fun uniqueKeyText(key: SchUniqueKey, data: Map<String, Any?>): String? {
    fun text(value: Any?): String = when (value) {
        null -> ""
        is List<*> -> value.mapNotNull { it?.toString()?.trim()?.ifEmpty { null } }.joinToString(", ")
        is Number -> keyNumberText(value)
        else -> value.toString().trim()
    }
    val parts = key.fields.map { text(data[it]) }
    return if (parts.all { it.isEmpty() }) null else parts.joinToString(" · ") { it.ifEmpty { "—" } }
}

/**
 * What is wrong with [type]'s `g-uniqueTogether`, or null (issue #2128): two fields or more, none twice, each one of the
 * type's own, of a kind a key compares -- a plain string, a number, a yes-or-no, or a list of strings -- and not derived,
 * a counter's, constant, or sensitive; a scope [UNQ.scopes] has; and no `g-primaryKey` beside it, since a keyed trait may
 * hold its values twice on one form. [where] names the type.
 */
fun uniqueKeyProblem(type: SchType, where: String): String? {
    val key = type.uniqueTogether ?: return null
    val kw = SCH.uniqueTogether
    if (key.scope !in UNQ.scopes) return "$where sets '$kw' with the scope '${key.scope}'; it must be one of ${UNQ.scopes.joinToString { "'$it'" }}."
    if (key.fields.size < 2) return "$where names ${key.fields.size} field in its '$kw'. A key over one field is that field's '${SCH.unique}'."
    if (key.fields.toSet().size != key.fields.size) return "$where lists a field twice in its '$kw'."
    if (type.primaryKey.isNotEmpty()) {
        return "$where has both '${SCH.primaryKey}' and '$kw'. A key is one of a trait with a single " +
            "entry on each form; a keyed one could hold its values twice on one form."
    }
    for (field in key.fields) {
        val prop = type.properties[field] ?: return "$where names '$field' in its '$kw', but declares no such field."
        val t = prop.valueType
        val kind = t.jsonType
        val comparable = when (kind) {
            SCT.string -> !isNonTextFormat(t.format)
            SCT.number, SCT.integer,
            SCT.boolean -> true
            SCT.array -> t.itemType?.jsonType == SCT.string
            else -> false
        }
        if (!comparable) {
            return "$where names '$field' in its '$kw', which is '${kind ?: "untyped"}'. A key compares plain strings, numbers, " +
                "yes-or-no values, and lists of strings."
        }
        if (t.derived || t.counter != null || t.constValue != null || prop.sensitive) {
            return "$where names '$field' in its '$kw', which is derived, a counter's, constant, or sensitive. A key is made " +
                "of what a person chooses, which is named to them when it is taken."
        }
    }
    return null
}

/**
 * [value] as a unique field compares it (issue #1851), so `Q3 Budget` and `q3-budget ` are one value: lowercase, each run
 * of characters that are not letters or digits one space, and trimmed. Letters and digits are Unicode's, so `Café` keeps
 * its é, and a mark on a letter -- a vowel sign of Hindi or Thai, a combining accent -- is part of it. A character outside
 * the basic plane counts as a letter, whichever it is: Kotlin has no category for one in common code, and most are letters
 * of some script. Format characters, which do not show, are dropped. Empty for a value with no letter or digit (`!!!`),
 * which a unique field refuses ([lacksUniqueText]).
 */
fun normalizeUnique(value: String): String {
    val out = StringBuilder()
    for (c in value.lowercase()) {
        when {
            c.isLetterOrDigit() || c.isSurrogate() -> out.append(c)
            c.category == CharCategory.FORMAT || c in variationSelectors -> {}
            c.category in markCategories && out.isNotEmpty() && out.last() != ' ' -> out.append(c)
            out.isNotEmpty() && out.last() != ' ' -> out.append(' ')
        }
    }
    return out.toString().trim()
}

/** Marks written on the letter before them. */
private val markCategories: Set<CharCategory> =
    setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK)

/** Marks that choose how the character before them is drawn, and show nothing themselves. */
private val variationSelectors: CharRange = '\uFE00'..'\uFE0F'

/**
 * Whether [value] is text a unique field cannot hold (issue #1851): something was entered, and it has no letter or digit to
 * be compared by, so any number of forms could share it. Blank text is no answer, which is `required`'s to judge.
 */
fun lacksUniqueText(value: String): Boolean = value.isNotBlank() && normalizeUnique(value).isEmpty()

/**
 * The fields of [type] whose value must be unique, by field name to scope (issue #1851): its own properties declaring
 * `g-unique`. Only a type's own fields: one named in a nested object or an array's items is not held to it.
 */
fun uniqueFieldsOf(type: SchType): Map<String, String> =
    type.properties.mapNotNull { (name, prop) -> prop.valueType.unique?.let { name to it } }.toMap()
