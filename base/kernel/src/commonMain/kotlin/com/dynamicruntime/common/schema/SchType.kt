package com.dynamicruntime.common.schema

import com.dynamicruntime.common.filekind.FKIND
import com.dynamicruntime.common.gedra.SchUniqueKey
import com.dynamicruntime.common.filekind.FileKind
import com.dynamicruntime.common.table.DTAB

/**
 * A parsed, resolved JSON Schema type — the consumption form used for validation,
 * as opposed to the Map-backed builders. Everything the validator needs is a
 * declared attribute here, so validation never reaches into a raw schema Map.
 *
 * Only the constructs we support are modeled. A standard keyword that would imply
 * behavior we do not have -- `enum`, `allOf`, `anyOf`, `not`, `dependentSchemas` --
 * is **refused** by the parser (issue #823); any other keyword that is not modeled
 * is ignored, so a document may carry keywords of its own as documentation -- see
 * [parseSchemaTypes].
 */
class SchType(
    /** Fully qualified name for a `$defs` type; null for an anonymous/inline schema. */
    val name: String?,
    /** The JSON Schema `type` value (object/string/integer/array/...), or null if unconstrained. */
    val jsonType: String?,
    /**
     * Custom `allowCoerce` keyword (resolved): whether a value that doesn't match
     * [jsonType] may be coerced to it during validation. Defaults to true for
     * numeric and boolean types and for a date [format], false otherwise (`coercesByDefault`).
     */
    val allowCoerce: Boolean,
    /**
     * Custom `emptyIsAbsent` keyword (resolved): whether an empty value for a property means the property was
     * not supplied at all — so it is dropped from the coerced output and counts as missing for `required`.
     * Empty means **zero-length** (a blank string, an empty list, an empty map) and, wherever this is on, also
     * `null`; it never means zero-*valued*, so `0` and `false` are values like any other.
     *
     * Defaults to true for scalars (string / integer / number / boolean, including date-format strings) and
     * false for arrays, objects, and untyped fields. Arrays and objects are opt-in because an empty one is
     * often meaningful — on an update endpoint `[]` says "clear the list" where an absent field says "leave it
     * alone" — and an untyped field constrains nothing, so there is no basis for reading its emptiness.
     */
    val emptyIsAbsent: Boolean,
    /**
     * Custom `g-visibleOnly` keyword (resolved): whether every character of a string value must have a visible
     * rendering (issue #543) -- see [SCH.visibleOnly] for what that admits and why. Off unless declared, and
     * only ever true on a plain string type; the parser refuses it elsewhere.
     */
    val visibleOnly: Boolean = false,
    /**
     * Custom `g-outerWhitespace` keyword (resolved): how leading/trailing whitespace on a string value is
     * handled (issues #541, #765) -- see [SCH.outerWhitespace]. Null unless declared, and only ever set on a
     * plain string type; the parser refuses it elsewhere. Null no longer means "always keep whitespace": since
     * #765 a plain string field with no declared mode is trimmed on the **input** path by default (the
     * validator's `effectiveOuterWhitespace`), so [SchOuterWhitespace.keep] is the explicit opt-out for a field
     * that must preserve edge whitespace even on input.
     */
    val outerWhitespace: SchOuterWhitespace? = null,
    /**
     * Custom `g-longText` keyword (resolved): whether a plain string is long text (issue #1550), which a form draws as a
     * text area. See [SCH.longText]. Off unless declared, and only ever true on a plain string with no choices.
     */
    val longText: Boolean = false,
    /**
     * Custom `g-fileKinds` keyword (resolved, issue #1834): the kinds of file a [SFMT.dataFile] field may hold, in the
     * order declared. Empty on every other type; never empty on such a field, which the parser refuses without them.
     */
    val fileKinds: List<FileKind> = emptyList(),
    /**
     * Custom `g-fileMaxSize` keyword (resolved, issue #1834): the largest file a [SFMT.dataFile] field may hold, in
     * bytes, or null when each kind's own largest applies. See [fileSizeLimit].
     */
    val fileMaxSize: Long? = null,
    /**
     * Custom `g-userLabels` keyword (resolved, issue #1937): the labels a user named in a [SFMT.user] field must hold
     * every one of. Empty on every other type, and on such a field that names anyone of the client.
     */
    val userLabels: List<String> = emptyList(),
    /**
     * Custom `g-writers` keyword (resolved, issue #1937): whether this `g-derived` list of [SFMT.user] fields is filled
     * by the server with every person whose write changes the rest of the entry's data. False on every other type.
     */
    val writers: Boolean = false,
    /**
     * Custom `g-fileRows` keyword (resolved, issue #1882): the type of one row of the CSV table a table field holds,
     * whose properties are its columns. Null on every other type. Like [itemType], a `$ref` is bound in the
     * resolution pass, so it is set after construction there.
     */
    var fileRowType: SchType? = null,
    /** Custom `g-fileMaxRows` keyword (resolved, issue #1882): the most rows the table may hold, or null for the default. */
    val fileMaxRows: Int? = null,
    /**
     * Custom `g-computed` keyword (resolved, issue #1952): on a table's column, the expression its value is worked out
     * from, as written; null for a column typed into. Checked as an expression when parsed, and against the row's other
     * columns with the table ([tableRowsProblem]). See [SCH.computed].
     */
    val computed: String? = null,
    /**
     * Custom `g-counter` keyword (resolved, issue #1849): the id of the client counter that fills this plain string,
     * or null for an ordinary field. See [SCH.counter].
     */
    val counter: String? = null,
    /**
     * Custom `g-unique` keyword (resolved, issue #1851): the scope this plain string's value is unique within, or null
     * for an ordinary field. See [SCH.unique].
     */
    val unique: String? = null,
    /**
     * Custom `g-uniqueTogether` keyword (resolved, issue #2128): the key over several of this type's fields that no two
     * gedras in its scope may share, or null. See [SCH.uniqueTogether].
     */
    val uniqueTogether: SchUniqueKey? = null,
    /**
     * JSON Schema `pattern`, compiled to mean the same on the JVM and in the browser (issue #823) -- see
     * [SchPattern]. Null unless declared, and only ever set on a plain string type; the parser refuses it
     * elsewhere. Checked after edge whitespace is handled, like the other string checks.
     */
    val pattern: SchPattern? = null,
    /**
     * The JSON Schema `format` value (e.g. [SFMT.date] / [SFMT.dateTime]) for a string type, or null.
     * A recognized date format makes a string field validate as a date and default [allowCoerce] to true.
     */
    val format: String?,
    /**
     * Standard JSON Schema `title`: a short human label for this type or field, as against [description]'s
     * longer explanation (issue #408). Null when none is declared.
     *
     * Carried so a data-entry surface can label a field with words rather than its wire key -- the distinction
     * `SchemaConstants` reserves the keyword for. A surface that documents the wire (the endpoint catalog)
     * ignores it and keeps showing the key; the two read the same schema and choose differently.
     */
    val title: String?,
    @Suppress("unused")
    val description: String?,
    /** Fields, for an object type (empty otherwise). */
    val properties: Map<String, SchProperty>,
    /** Required field names, for an object type. */
    val required: Set<String>,
    /**
     * Whether undeclared properties are allowed on an object. kd2 defaults this to **false when the type
     * declares any properties** and **true when it declares none** (so a property-less generic map still
     * accepts anything). Keys prefixed with `_` or a non-keyword `$` are exempt from this check regardless
     * (see the validator). True whenever [additionalValueType] says what an undeclared property holds.
     */
    val additionalProperties: Boolean,
    /**
     * Element schema, for an array type (null otherwise). Usually set at construction, but — like
     * [SchProperty.valueType] — an array whose `items` is a `$ref` has it bound in the reference-resolution
     * pass once all types are parsed (see [parseSchemaTypes]).
     */
    var itemType: SchType?,
    /** Choice list for the custom `options` construct; null if not an options field. */
    val options: List<SchOption>?,
    /**
     * Custom `g-openOptions` keyword (resolved): whether [options] are suggestions rather than a bound
     * (issue #418). False, and meaningless, when there are no options.
     *
     * Beside [options] rather than folded into them, because it says something about the list as a whole that
     * no entry could carry -- and because the two readers that act on it, the validator and a form, ask the
     * question in that shape: *may a value outside this list be sent?*
     */
    val openOptions: Boolean,
    /**
     * JSON Schema `const`: the single value this type admits, or null when it admits any.
     *
     * Its own field rather than sugar for a one-entry [options] list, because the two say different things to
     * a reader: `options` is a choice someone makes, `const` is a fact about the shape — most often a branch of
     * a [variants] union stating which branch it is. A form offers the first and does not offer the second.
     */
    val constValue: Any?,
    /**
     * The discriminated "union" this type is, or null for an ordinary type. See [SchVariants].
     *
     * A union carries its branches here rather than in [properties]: the properties a payload must have depend
     * on which branch its discriminator selected, so there is no single property set to put there.
     */
    val variants: SchVariants?,
    /**
     * Custom `g-derived` keyword (resolved): the client does not supply this value; something else produces
     * it (issue #254).
     *
     * Surface-invariant -- a derived field is derived for everyone -- so it belongs here rather than in a
     * per-surface model. What varies is the *direction*: on the way in it is neither asked for nor accepted,
     * on the way out it is an ordinary value. That difference lives in [SchOpts], not in this flag.
     */
    val derived: Boolean,
    /**
     * The `if`/`then`/`else` rule on this type, or null when it declares none. See [SchCondition].
     *
     * Sits beside [required] rather than inside it because it says something [required] cannot: that a
     * property's necessity — or its very admissibility — depends on another property's value. At most one, for
     * the reason [SchCondition] gives.
     */
    val condition: SchCondition?,
    /**
     * The JSON Schema `default` value, or null if none. A non-null default lets a
     * missing required property pass validation and is injected (cloned) when
     * coercing. (An explicit `default: null` is treated as no default.)
     */
    val default: Any?,
    /**
     * Custom `g-errors` keyword (resolved): what a failure against this field should say, keyed by
     * [SchFailCode] name with [SCH.errorDefault] as the fallback. Empty when the schema declares none, which
     * leaves the validator's own wording in place.
     *
     * Copy, in a model that is otherwise about validity — but it is the *validator's* output, not a
     * renderer's decoration, which is the line that keeps this type honest: it carries nothing that varies by
     * surface. Two surfaces showing the same failure differently choose between this and
     * [SchFailure.message]; they do not each need their own version of this map.
     */
    val errorMessages: Map<String, String>,
    /**
     * The declared lower bound, or null. **One field for all four of JSON Schema's min/max pairs**, because a
     * type declares at most one of them: `minimum` for a number, `minLength` for a string, `minItems` for an
     * array, `minProperties` for an object. Which keyword it was read from follows from [jsonType], and what
     * it is compared against follows with it — the value itself, its length, its size.
     *
     * Held as a Double, so one field serves a fractional `minimum` and an integral `minLength` alike; there is
     * no BigDecimal in a KMP common source set, so a bound beyond 2^53 loses precision. Not a real constraint
     * on a length or a count, and a `minimum` out there is not a bound anyone is enforcing meaningfully.
     */
    val minBound: Double?,
    /** The declared upper bound, or null; the counterpart of [minBound] and read the same way. */
    val maxBound: Double?,
    /**
     * Whether [minBound] is **exclusive** -- the value must be greater than it, not merely at least it -- because
     * it was read from `exclusiveMinimum` (issue #823). Only ever true on a numeric type, the only one that keyword
     * applies to. Where a type declares both `minimum` and `exclusiveMinimum`, [minBound] is the stricter of the
     * two and this says which.
     */
    val minExclusive: Boolean = false,
    /** The upper-bound counterpart of [minExclusive], from `exclusiveMaximum`. */
    val maxExclusive: Boolean = false,
    /**
     * JSON Schema `uniqueItems`, for an array type (issue #823): no two elements may be equal, judged as JSON
     * values -- so `1` and `1.0` are equal, and objects are compared regardless of key order. False otherwise.
     */
    val uniqueItems: Boolean = false,
    /**
     * Custom `g-primaryKey` keyword (resolved): the ordered field names that identify one element of an array
     * of this type (issue #487) -- empty when the type is single-instance.
     *
     * A **type**-level keyword, alongside [required] and read the same way, because a composite key is ordered
     * (a per-property boolean could not say so) and it is how SQL states the same thing. It is what lets a
     * gedra carry several entries of one trait, told apart by this key drawn from their own data; and it is
     * surface-invariant -- a form renders a keyed type as a collection with an add-row for everyone -- so it
     * stays here rather than in a layout vocabulary. It is the only declaration of a key (issue #1521): on a
     * trait's data type it keys the trait's entries, and uniqueness across them is enforced where they are stored
     * (`checkEntryKeys`); on an array's item type, the array refuses two items with one key when it is validated.
     */
    val primaryKey: List<String> = emptyList(),
    /**
     * Custom `g-onWrite` keyword (issue #1501): the functions run on this object's data each time it is written, in
     * run order. Usages only -- what each does is registered Kotlin, resolved against the usage in `base:common` --
     * so a type parses the same with or without the kinds present. Empty for a type that declares none.
     */
    val onWrite: List<SchFunctionUsage> = emptyList(),
    /**
     * Custom `g-presentation` keyword (resolved): how a read-only surface should display this type/field
     * (issue #540) -- a [PRES] value (`status`/`table`/`identifier`), or null for ordinary rendering. Advisory
     * only: it never affects validation, and a renderer that does not recognize the value ignores it. Surfaced
     * here so the frontend reads the hint off the same parsed model it reads every other schema fact from.
     */
    val presentation: String? = null,
    /**
     * Custom `g-schemaDocument` keyword (resolved): this object's value is a JSON Schema type body, validated
     * by parsing it (issue #316). See `validateSchemaDocument`.
     */
    val schemaDocument: Boolean = false,
    /**
     * The schema of every **undeclared** property's value, for an object that is a **map** (issue #1055): free
     * keys, each holding a value of this shape. JSON Schema's `additionalProperties` given as a schema rather
     * than as true or false; null for an object that is not one. It is the third way to describe an object,
     * beside the closed record (declared keys only) and the open one (declared keys typed, any others passed
     * through): here the keys are the author's own names and it is the values that are held to something --
     * a fragment's namespaces, a schema's `properties`.
     *
     * **A map's keys are data, so none is off-contract.** The `_` and `$` prefixes that exempt a key from a
     * record's rules mark an annotation beside its fields; in a map every key is an entry, and its value is
     * validated like any other. Declared [properties] may stand beside it and are validated as themselves.
     *
     * Mutable for the reason [itemType] is: a `$ref` here is bound in the reference-resolution pass.
     */
    var additionalValueType: SchType? = null,
    /**
     * Custom `g-optionsSource` keyword: the id of the registered source a field's choices are drawn from when they are
     * rendered (issue #413), or null for none. Kept so a reader that must know a field offers choices -- a listing column
     * over it (issue #1970) -- can ask the source. It takes no part in validation, as a sourced list never does, and
     * [options] stays null for it.
     */
    val optionsSource: String? = null,
    /**
     * Custom `g-optionsBy` keyword (issue #2169): the sibling property whose value decides which of [options] are offered
     * ([choicesFor]), or null for a list that is the same for every row. Presentation only; validation reads [options].
     */
    val optionsBy: String? = null,
) {
    /** The [onWrite] functions a page may run itself (issue #2126), in run order: those the server marked ([SFU.inPage]). */
    val pageFunctions: List<SchPageFunction> by lazy { pageFunctionsOf(this) }
}

/**
 * Whether this is an object with fields of its own to walk into: declared ones, or a map's entries (issue #1055).
 * The one answer the walkers that judge a value field by field share -- a form's requirements, a field's gate on a
 * write -- so that a shape one of them learns to walk is one they all do.
 */
fun SchType.holdsFields(): Boolean = properties.isNotEmpty() || additionalValueType != null

/** Whether this is a file in a form's data ([SFMT.dataFile]): a string naming a data file record. */
fun SchType.isDataFile(): Boolean = isDataFileFormat(format)

/** Whether this names a user of the form's client ([SFMT.user], issue #1937): a string holding the user's id. */
fun SchType.isUser(): Boolean = isUserFormat(format)

/**
 * The largest file of [kind] this [SFMT.dataFile] field may hold (issue #1834): the smaller of its own
 * [SchType.fileMaxSize] and the kind's. Null when the field does not take [kind] at all.
 *
 * Theme: #DFILE.
 */
fun SchType.fileSizeLimit(kind: FileKind): Long? {
    if (fileKinds.none { it.id == kind.id }) return null
    return fileMaxSize?.let { minOf(it, kind.maxSize) } ?: kind.maxSize
}

/**
 * Whether this is a **table field** (issue #1882): a [SFMT.dataFile] field holding a CSV table, whose rows are
 * [SchType.fileRowType]. Read from its kinds, which the parser holds to exactly `csv` on such a field, so it is known
 * before a `$ref` row type is bound.
 *
 * Theme: #DTABL.
 */
fun SchType.isDataTable(): Boolean = isDataFile() && fileKinds.size == 1 && fileKinds[0].id == FKIND.csv

/** The most rows this table field's table may hold: its own [SchType.fileMaxRows], else [DTAB.defaultMaxRows]. */
fun SchType.tableRowLimit(): Int = fileMaxRows ?: DTAB.defaultMaxRows

/**
 * The item type of this list when it can be edited as a grid (issue #1953), or null: a list ([SCT.array]) whose items
 * are objects a table's row type could be ([gridListProblem]) -- declared scalar fields only, each one a column. Its rows
 * are the form's own data rather than a file's. A form draws such a list as a grid only when its layout asks
 * (`listAs: grid`, [SLLA.grid]); otherwise, and always for a list with a nested object, a list, a file, or a gated
 * field, it keeps its sections.
 *
 * Theme: #DTABL.
 */
fun SchType.gridListRowType(): SchType? = itemType?.takeIf { gridListProblem() == null }

/**
 * What keeps this type from being a list a form can edit as a grid ([gridListRowType]), in a sentence, or null when it
 * is one: the reason a layout's `listAs: grid` is refused on it.
 *
 * Theme: #DTABL.
 */
fun SchType.gridListProblem(): String? {
    if (jsonType != SCT.array) return "It is not a list."
    val item = itemType ?: return "Its entries have no declared type."
    return rowTypeProblem(item, "Its entry type")
}

/**
 * The most rows a list edited as a grid takes (issue #1953): its own `maxItems`, which the validator holds it to too, else
 * [DTAB.defaultMaxRows], the most a grid is built to draw -- a bound of the grid's, not one the list's schema sets.
 */
fun SchType.listRowLimit(): Int = maxBound?.takeIf { it >= 1 }?.toInt() ?: DTAB.defaultMaxRows

/**
 * The modes of the `g-outerWhitespace` keyword (issues #541, #765), resolved from its [SOWS] wire values. An
 * enum rather than a string because it is a genuinely closed operational set the validator switches on -- the
 * kind of use enums are kept for here. Entries are lower-case-first to match the wire spelling ([SOWS.trim] /
 * [SOWS.reject] / [SOWS.keep]).
 *
 * Absent (null [SchType.outerWhitespace]) is **not** the same as [keep] since #765: a plain string field with
 * no declared mode defaults to trimming *on the input path* (see the validator's `effectiveOuterWhitespace`),
 * so absent means "trim endpoint input, leave everything else alone", while [keep] is the explicit opt-out that
 * turns even the input default off. On the output/stored path absent and [keep] behave identically (both leave
 * whitespace untouched); the distinction only bites for endpoint input.
 */
@Suppress("EnumEntryName")
enum class SchOuterWhitespace {
    /** Strip leading/trailing whitespace in coerce mode; validate-only checks the trimmed form. */
    trim,

    /** Fail a value carrying leading/trailing whitespace with `badValue`; alter nothing. */
    reject,

    /**
     * Leave edge whitespace untouched, opting a field out of the input-path trim default (issue #765). The rare
     * field whose leading/trailing whitespace is content -- a free-text block, a value round-tripped verbatim --
     * rather than a paste artifact. On output/stored validation this is what absent already did.
     */
    keep,
}
