package com.dynamicruntime.common.schema

// String constants for the standard JSON Schema (draft 2020-12) keywords and the
// `type` keyword's values. Per the code guide: lowerCamelCase const vals in
// upper-cased acronym objects, referenced qualified, with the const-naming
// inspection suppressed at the object level. Each plain keyword's NAME matches
// its VALUE. Three variant rules:
//   * a leading `$` becomes a `d` prefix with the next letter capitalized
//     (`$ref` -> dRef) (issue #2);
//   * a name colliding with a Kotlin hard keyword takes a `k` prefix with the
//     next letter capitalized (`if` -> kIf; `then` included for consistency)
//     (issue #2);
//   * a kd2-specific keyword's VALUE carries a `g-` prefix that its NAME does
//     not (allowCoerce -> "g-allowCoerce"), so call sites read unchanged. See
//     SCH.gPrefix for why the prefix exists (issue #194).

/** JSON Schema keywords (the object keys). */
@Suppress("ConstPropertyName", "unused")
object SCH {
    // Core / identifier ($-keywords -> d prefix).
    const val dSchema = $$"$schema"
    const val dId = $$"$id"
    const val dRef = $$"$ref"
    const val dDefs = $$"$defs"
    const val dAnchor = $$"$anchor"
    const val dDynamicRef = $$"$dynamicRef"
    const val dDynamicAnchor = $$"$dynamicAnchor"
    const val dVocabulary = $$"$vocabulary"
    const val dComment = $$"$comment"

    // Annotations / metadata.
    /**
     * Standard JSON Schema `title`: a human label for a field, as against [description]'s longer explanation.
     *
     * Parsed into [SchType.title] (issue #408), and the substitution is **per surface, not global**. A form
     * asking a person to fill something in wants the title. A surface that documents the wire wants the *key*:
     * the endpoint catalog, where the key is the payload's real field name and what you need to write a call
     * or read an error path like `input.contacts[1].handle`; and an editor for a stored definition, where the
     * field names are themselves the contract being authored. Substituting titles there would make those
     * surfaces worse at their job, so each surface chooses deliberately: the friendly form labels with the title,
     * the endpoint catalog keeps the key.
     */
    const val title = "title"
    const val description = "description"
    const val default = "default"
    const val examples = "examples"
    const val deprecated = "deprecated"
    const val readOnly = "readOnly"
    const val writeOnly = "writeOnly"

    // Generic validation.
    const val type = "type"
    const val enum = "enum"
    const val const = "const"

    // Objects.
    const val properties = "properties"
    const val patternProperties = "patternProperties"
    const val additionalProperties = "additionalProperties"
    const val unevaluatedProperties = "unevaluatedProperties"
    const val required = "required"
    const val propertyNames = "propertyNames"
    const val minProperties = "minProperties"
    const val maxProperties = "maxProperties"
    const val dependentRequired = "dependentRequired"
    const val dependentSchemas = "dependentSchemas"

    // Arrays.
    const val prefixItems = "prefixItems"
    const val items = "items"
    const val unevaluatedItems = "unevaluatedItems"
    const val contains = "contains"
    const val minContains = "minContains"
    const val maxContains = "maxContains"
    const val minItems = "minItems"
    const val maxItems = "maxItems"
    const val uniqueItems = "uniqueItems"

    // Strings.
    const val minLength = "minLength"
    const val maxLength = "maxLength"
    const val pattern = "pattern"
    const val format = "format"

    // Numbers.
    const val minimum = "minimum"
    const val maximum = "maximum"
    const val exclusiveMinimum = "exclusiveMinimum"
    const val exclusiveMaximum = "exclusiveMaximum"
    const val multipleOf = "multipleOf"

    // Combinators / conditionals (if/then/else collide with Kotlin keywords -> k prefix).
    const val allOf = "allOf"
    const val anyOf = "anyOf"
    const val oneOf = "oneOf"
    const val not = "not"
    const val kIf = "if"
    const val kThen = "then"
    const val kElse = "else"

    /**
     * OpenAPI's `discriminator`, sitting beside [oneOf] and naming the property that selects the branch
     * (issue #252). Spelled **bare**, and it is the one keyword of ours that is -- the exception to [gPrefix]'s
     * rule, because it is *borrowed from OpenAPI, used compatibly*: the prefix guards against a future JSON
     * Schema draft colliding with a name we took, JSON Schema's answer here is `propertyDependencies`, and a
     * collision with OpenAPI is the outcome we want.
     *
     * The reduced form only — [propertyName] and [defaultMapping]. OpenAPI's remaining machinery serves
     * deserialization into a class hierarchy rather than validation, and its own maintainers have an open
     * proposal to replace or remove the object; `mapping` in particular duplicates what the branches' [const]
     * values already say, so it is synthesized at the export boundary rather than authored here.
     */
    const val discriminator = "discriminator"

    /** Inside [discriminator]: the name of the property whose value selects the branch. */
    const val propertyName = "propertyName"

    /**
     * Inside [discriminator]: where a value naming no branch goes (OpenAPI 3.2). A `$ref` to the branch that
     * accepts what this reader does not recognize; absent means an unrecognized value is a failure.
     */
    const val defaultMapping = "defaultMapping"

    // Content.
    const val contentEncoding = "contentEncoding"
    const val contentMediaType = "contentMediaType"
    const val contentSchema = "contentSchema"

    // Custom (kd2) keywords — not part of standard JSON Schema. Their VALUES carry the `g-` prefix; their
    // Kotlin names do not (see the file header).
    /**
     * The prefix marking a keyword as **kd2's own**, for Gedra/Gyassa. Our keywords sit in the same namespace
     * JSON Schema uses for its own, so the prefix is what stops a later draft that adopts a name we already took
     * from colliding with us -- `options` is not implausible for a future draft.
     *
     * Chosen over OpenAPI's `x-`, which is normative only for OpenAPI's *own* objects (`info`, `operation`)
     * and has no standing in JSON Schema, where unknown keywords are ignored and `$vocabulary` is the formal
     * extension mechanism. RFC 6648 deprecated `x-` for application protocols, and the `x-` families that are
     * genuinely load-bearing (`x-amazon-*`, `x-ms-*`, `x-google-*`) are all vendor-segmented anyway -- so the
     * vendor segment is the part doing the work. Revisit only if we emit OpenAPI **3.0** rather than 3.1,
     * whose Schema Object follows JSON Schema 2020-12 and so already ignores what it does not know.
     *
     * **The export rule this encodes, for whoever writes the exporter.** When schema is emitted for
     * third-party tooling, `g-`-prefixed keys are stripped by default, with a small transformer table for the
     * few carrying a standard equivalent: [options] becomes `enum`; [emptyIsAbsent] becomes `minLength: 1`
     * but *only* on a required property (we read `""` as absent, while `required` is about key presence, and
     * an optional property accepts `""` -- so an unconditional `minLength` would reject what we allow);
     * [allowCoerce] is dropped, since JSON Schema cannot say "a string is also accepted here"; [visibleOnly]
     * is dropped too, because its nearest spelling (`pattern` over `\p{C}` and `\p{Z}` classes) is honored by
     * some regex engines and not others, so it would be stricter for one consumer and meaningless for the
     * next. [outerWhitespace] exports its `"trim"` and `"reject"` modes as `pattern: "^\S(?:[\s\S]*\S)?$"` --
     * exactly what `"reject"` accepts, and stricter than `"trim"` (which would accept the whitespace and clean
     * it), so it honors the stricter-than-us rule; its `\s` is the regex Unicode-ish class, a near-match for our
     * `<= ' '`. `"keep"`, and the input-path trim *default* (issue #765, which is validation behavior rather
     * than a declared keyword and cannot be said input-only in a single shared `$defs` bag anyway -- see
     * `g-derived`'s note in EndpointBuilder), export as nothing.
     * Stripping by default is exhaustive by construction: a keyword nobody remembered to consider never
     * escapes. And where
     * a conversion cannot be exact, the export must be **stricter than us, never looser** -- a stricter export
     * means clients send a subset of what we accept, while a looser one manufactures rejections at the
     * boundary, with the client's own tooling calling a payload valid and us returning a 400.
     *
     * The standard keywords we read (`pattern`, the bounds, `uniqueItems`) export as the schema declared them:
     * `pattern`'s translation to a portable dialect ([SchPattern]) is internal, and what it accepts is what
     * ECMA-262 -- JSON Schema's dialect -- says the declared pattern accepts.
     *
     * Nothing consumes an export today, so none of that is built (issue #194).
     */
    const val gPrefix = "g-"

    /** Whether a value may be coerced to the property's type during validation. */
    const val allowCoerce = "g-allowCoerce"

    /** Whether an empty (or null) value for a property means the property was not supplied at all. */
    const val emptyIsAbsent = "g-emptyIsAbsent"

    /**
     * Whether a string may hold only characters with a clearly visible rendering (issue #543): the ordinary
     * space, or anything outside Unicode's `C` (control, format, surrogate, private-use, unassigned) and `Z`
     * (space, line and paragraph separator) categories. Off unless declared; only a plain string type may
     * declare it.
     *
     * The worry it answers is a value that renders as one thing and *is* another: a bidi override that makes
     * text read backwards, a zero-width space splitting a word, a no-break space that looks like a space and
     * compares unequal, a tab in a name. The ordinary space is the single exception because it is the only
     * whitespace a user types on purpose; the rest arrive by paste or autocorrect. Not addressed, on purpose:
     * a Cyrillic letter standing in for a Latin one. Both are visible, and telling them apart is script-mixing
     * detection (UTS #39), a different and larger job.
     *
     * A known cost, accepted for now: Persian and several Indic scripts spell some words with the zero-width
     * non-joiner (U+200C) or joiner (U+200D), and both are format characters this refuses. Carve out U+200C
     * alone if a user in those scripts ever hits it -- the joiner is also the classic glue of a homoglyph
     * attack, so it stays out.
     */
    const val visibleOnly = "g-visibleOnly"

    /**
     * How leading/trailing whitespace on a string value is handled (issues #541, #765). A closed string
     * vocabulary ([SOWS]) on a plain string property: `"trim"` strips it, `"reject"` fails a value that carries
     * any, `"keep"` leaves it alone. Only a plain string type may declare it -- the parser refuses it elsewhere.
     *
     * **The default is not "keep" -- it is input-sensitive (issue #765).** A plain string field with no
     * declared mode is trimmed on the **endpoint-input** path (so `minLength` / `pattern` / `options` and the
     * handler all see the trimmed value, closing the advertise-vs-enforce gap where `"  ab  "` slipped past a
     * `minLength: 3` the handler then stored as `"ab"`), and left untouched on the output/stored path. `"keep"`
     * is the explicit opt-out for the rare input field whose edge whitespace is content rather than a paste
     * artifact (a password); `"reject"` is for a code/identifier where silent trimming would hide a paste error;
     * `"trim"` forces the strip on every path, not only input.
     *
     * One keyword for every mode because they are the same rule read different ways; separate booleans would
     * need a precedence rule for the conflicting-set case. "Whitespace" here is the kernel's `<= ' '` test (see
     * the validator's whitespace helper), not Kotlin's Unicode [trim]; the two disagree on a no-break space, and
     * the rest of the kernel uses `<= ' '`.
     */
    const val outerWhitespace = "g-outerWhitespace"

    /**
     * Marks a plain string as **long text** (issue #1550): free text that may run over several lines, such as an
     * abstract or a note. A fact about the data, as Cedar's `largestring` was, so every surface can know it: a form
     * draws the field as a text area -- the endpoint catalog too, which reads the compiled schema and not layouts --
     * and later a listing or report cell, a search, or storage may read it. It takes no part in validation. Only a
     * plain string with no choices may declare it; the parser refuses it elsewhere. How tall a form's box starts is the
     * layout's to say (`lines` on a field entry). Exports as nothing: JSON Schema has no word for it.
     */
    const val longText = "g-longText"

    /**
     * On a [SFMT.dataFile] field, the kinds of file it may hold (issue #1834): ids of the kernel's file kinds
     * (`FileKinds`), such as `["mp4", "webm"]`. Required on such a field, and refused anywhere else. A file is told its
     * kind by its bytes, so a field naming `png` holds only files whose bytes are a PNG.
     */
    const val fileKinds = "g-fileKinds"

    /**
     * On a [SFMT.dataFile] field, the largest file it may hold, in bytes (issue #1834). Optional: unset, each kind's own
     * largest applies. A file is held to the smaller of this and its kind's own, so the value may not exceed the
     * largest of its kinds' -- it would constrain nothing there. Refused anywhere but such a field.
     */
    const val fileMaxSize = "g-fileMaxSize"

    /**
     * On a [SFMT.dataFile] field holding a CSV table, the type of one of its rows (issue #1882): a schema object, a
     * `$ref` to a named type or inline, whose properties are the table's columns -- each a scalar -- and whose
     * `required`, choices, bounds, and `g-primaryKey` (unique across the rows) a table is checked against when a form
     * naming it is saved. A field with it holds only the `csv` kind, and one holding `csv` must have it.
     */
    const val fileRows = "g-fileRows"

    /**
     * On a table field ([fileRows]), the most rows its table may hold (issue #1882): 1 to 5,000, and 1,000 when unset.
     */
    const val fileMaxRows = "g-fileMaxRows"

    /**
     * On a [SFMT.user] field, the labels a user must hold every one of to be named in it (issue #1937), such as
     * `["adjuster"]`. A test of the person named, not of whoever names them. Optional: unset, any enabled user of the
     * form's client may be named. Refused anywhere but such a field.
     */
    const val userLabels = "g-userLabels"

    /**
     * On a `g-derived` list of [SFMT.user] fields, `true`: the server adds each person whose write changes the rest of
     * the entry's data, and never removes one (issue #1937) -- everyone who has assessed a claim, say, so that none of
     * them approves it. A write by the system, or one that changes nothing else, leaves the list as it is. Refused
     * anywhere but such a list.
     */
    const val writers = "g-writers"

    /**
     * On a column of a table's row type ([fileRows]), the expression its value is **computed** from (issue #1952), in
     * the script language, written bare and naming the row's other columns: `quantity * unitPrice`. A computed column
     * is never typed into: a grid works it out as a row's cells change, and every read of a table -- a save, its
     * summaries, the read-only table -- works it out again rather than trusting what a file says. Its value is the
     * expression's, read as the column's type. It takes effect on a table's column only.
     */
    const val computed = "g-computed"

    /**
     * Marks a property the client does not supply -- something else produces it (issue #254).
     *
     * Two forms, both accepted from the start so that widening later is not a migration of stored documents:
     * `true` says only *that* the value is produced elsewhere, and an object will one day say *how*. Only the
     * first is interpreted today; a code-backed pre-processor is the everyday case and will keep using it
     * indefinitely, since the object form is for derivations somebody authors.
     */
    const val derived = "g-derived"

    /**
     * The counter that fills a plain string field (issue #1849): the id of one of its client's counters, each a
     * prefix and a zero-padded count (`R20261117-0042`) issued one at a time. A form asks for an id before the form
     * exists and shows it, read-only; the write that brings it back must also bring the token it was issued with, so
     * a value never issued to the caller, or one already used, is refused. Once stored, it does not change.
     *
     * Not [derived]: the caller does supply the value, if only one it was issued, and a derived field could not be
     * part of a [primaryKey]. Refused on anything but a plain string, with [derived], and with choices.
     */
    const val counter = "g-counter"

    /**
     * That no two gedras in a scope may share the values of several fields of a trait's data together (issue #2128): a
     * type-level object, `{"fields": [...], "scope": "owner"}`, beside [required]. Each field is compared as `g-unique`
     * compares a string -- without regard to case or punctuation -- a number or a yes-or-no by its value, and a list of
     * strings as a set, so order and repeats make no difference. A field left empty is part of the key as empty; a key
     * whose every field is empty claims nothing. Held where `g-unique` is: at a create, an edit, and an import, in the
     * same claims. Refused on a type with [primaryKey], on a nested type, and on a field that is derived, a counter's,
     * constant, or sensitive. See `SchUniqueKey`.
     */
    const val uniqueTogether = "g-uniqueTogether"

    /**
     * That a plain string field's value is one no two gedras in a scope may share (issue #1851), compared after
     * normalizing, so a change of case or punctuation is no difference. `owner` is the one scope: the forms of one
     * owner. A rule about stored data that spans rows, so the write that stores a value is what holds it; validating
     * one value says only that it has a letter or digit to be compared by.
     *
     * On a field of a single-entry trait's data. Refused on anything but a plain string, on a type with a [primaryKey],
     * and with [derived], [counter], or [sensitive].
     */
    const val unique = "g-unique"

    /**
     * The functions run on an object's data each time it is written (issue #1501): a list of function usages, each
     * a `{fn, ...}` object naming a registered kind and carrying that kind's settings (see [SchFunctionUsage]). The
     * first of the data's life-cycle events a schema may attach functions to ([SchEventType]); on a trait's data
     * type, they run after an edit is merged, before what is stored is judged. Always a list, even of one.
     */
    const val onWrite = "g-onWrite"

    /**
     * A property whose value is itself a **JSON Schema type body** (issue #316), validated by parsing it with
     * the same parser the schema store uses. The precedent is a date field, which validates by parsing rather than
     * by describing ISO 8601. What the parser does not understand, the check does not claim to have checked.
     * Declared with `schemaDocument()`.
     *
     * **Its shape is checked first, against the schema for schema** (issue #1056, [SchMetaSchema]): every keyword
     * whose value is not of its shape, at once, each at its own path -- where the parser stops at the first. This
     * layer once declined a schema for schema, because a hand-kept one "would be a large `$defs` pile to keep in
     * step with every keyword, and subtly wrong the first time somebody forgot". That objection stands, and is why
     * the one there is now is **generated** from the keyword tables the parser itself reads: it has nothing to
     * keep in step. The parser stays the authority on everything a shape does not decide.
     */
    const val schemaDocument = "g-schemaDocument"

    /** A labeled choice list on a property (array of `{label, value}` entries). */
    const val options = "g-options"

    /**
     * Whether this property's [options] are **suggestions rather than a bound** -- the value may be one of
     * them or anything else the field's other constraints admit (issue #418).
     *
     * A fact about the **list**, not about where it came from, which is why it is its own keyword rather than
     * something [optionsSource] implies. A written-down list can be open, and a sourced one could in
     * principle be closed; they arrive together in practice because a list assembled per caller reflects what
     * *this* caller has seen rather than the universe of legal values.
     *
     * Two readers act on it, and they are the whole of its meaning. The validator stops reporting
     * `invalidOption`, so an off-list value is accepted. A data-entry surface draws a combobox rather than a
     * closed dropdown, so an off-list value can be entered at all -- a control that refuses what the server
     * accepts is the same advertise-versus-serve drift as one that offers what the server refuses.
     *
     * **Under a client alteration it is asymmetric**, unlike [optionsSource]. Turning it *off* -- closing an
     * open list -- narrows the type: an open list accepts anything, so bounding it accepts a subset, which is
     * narrowing rule 2 wearing this keyword, and a client may do it. Turning it *on* -- opening a list the base
     * closes -- widens, and `SchNarrowing` refuses that direction. (Adding an open list to a field the base
     * left optionless is not opening anything: it accepts what the base did, so it is allowed too.)
     *
     * Theme: #NARRW.
     */
    const val openOptions = "g-openOptions"

    /**
     * The ordered field names that identify one element of an array of this type (issue #487) -- a primary key.
     * A type-level keyword like [required] and beside it, because a composite key is ordered and it is how SQL
     * states the same thing. Absent means single-instance. Surfaced on `SchType.primaryKey`, and the only way a key
     * is declared (issue #1521): on a trait's data type it keys the trait's entries, held unique where they are stored
     * (a gedra's `checkEntryKeys`), and on an array's item type the array refuses two items with one key. Each field
     * it names must be declared, required, a scalar, and not derived; the parse refuses one that is not.
     */
    const val primaryKey = "g-primaryKey"

    /**
     * Marks an object-valued **property** whose value is a *fragment* (issue #487): validate it against its
     * type -- field types, options, nested shape -- but do **not** enforce its **completeness**, meaning
     * neither that type's [required] nor its conditional (`if`/`then`/`else`) requiredness, and inject
     * no missing field's `default` (issue #2087), since what the fragment folds into may hold a value for it. A field sent
     * empty is kept as null rather than dropped (issue #2113), for a merge to clear. It relaxes only the immediate object,
     * not objects nested inside it.
     *
     * On the property rather than the type, because a `$ref` field's target type is shared: a gedra edit and a
     * gedra entry both point at the same trait data type, and only the edit's copy is a fragment. It is what
     * lets a keyed trait be deleted by sending its key alone, and a page merge send the fields it owns and no
     * others, without the type having to drop a `required` that a complete record genuinely has. Completeness
     * is then checked where the fragment is assembled into a whole (a gedra's `checkStoredEntries`), not on the
     * way in. Surfaced on `SchProperty.optionalContents`; there is no standard JSON Schema equivalent, so an
     * export drops it (a stricter reader that keeps `required` refuses a subset of what we accept -- see
     * [gPrefix]).
     */
    const val optionalContents = "g-optionalContents"

    /**
     * Names a registered callback that produces this property's [options] when the schema is rendered, in
     * place of a list written into the document (issue #413).
     *
     * **It never reaches a reader.** The rendering pass consumes it: the resolved choices are written into
     * [options] on a copy of the node and this key is dropped, so a frontend sees an ordinary choice list and
     * neither knows nor cares that it was assembled per caller. That is what keeps every schema consumer --
     * the form engine, the outline, a future export -- free of a second way to have options.
     *
     * **It takes no part in validation**, which is the property that makes a per-caller list safe at all. The
     * callback's answer is never parsed into a [SchType], so there is no code path by which one caller's list
     * can reject another caller's value; a field that must actually be bounded is enforced by its handler,
     * which can say why. The design notes' own test for this puts it on the presentation side of the line:
     * two use-sites may legitimately disagree about the list, and the server does not care which they see.
     *
     * Mutually exclusive with a declared [options] list -- both together would need a merge rule and an
     * answer to whether the declared half is binding, and neither has a use yet. Refused at boot, along with
     * an id no callback was registered under.
     */
    const val optionsSource = "g-optionsSource"

    /**
     * Names a **sibling property** -- another property of the same object, or another column of the same row -- whose
     * value decides which of this property's [options] are offered (issue #2169): a chapter's choices by the row's
     * section, an episode's by its season. Each choice says the sibling's value it belongs to ([optionOf]); one that says
     * none belongs to every row.
     *
     * **Presentation, like [optionsSource]**: wherever choices are offered or a value is shown by its label -- a grid's
     * cell editors, its cells, its quick filter, a form's choice field and its read-only value -- only the choices for the
     * row's value of the sibling count. A row whose sibling is empty is offered only those that belong to every row: a
     * chapter 3 picked with no section would be stored as 3 alone, and named as another section's. It does not narrow
     * validation: a closed list is checked against all its choices, and a sourced one takes no part, as ever. A value
     * belonging to another row's sibling is not refused by the server.
     *
     * Needs choices ([options] or [optionsSource]), and names a property of the same object other than its own, one that
     * holds a single value rather than a list or an object. That one's choices may follow a third's, though never in a
     * circle. The parse refuses the rest.
     */
    const val optionsBy = "g-optionsBy"

    /**
     * A **cfact expression** (`CFactRegistry` syntax) deciding whether this property is shown to a given caller
     * (issues #545, #564). Unlike [optionsSource], it is **evaluated on the frontend**: the served schema keeps
     * the keyword unresolved -- so the document is identical for every caller and can double as published
     * documentation -- and the client hides the field when the caller's delivered cfacts fail the expression.
     * The catalog response carries those cfacts (`cfacts`), holding only the ones a `CFactDef` marks
     * `toFrontend`; a boot check refuses a `g-visibleWhen` that names a cfact not so marked, since it would hide
     * the field from everyone.
     *
     * **Hiding is not defending.** Request validation runs against the compiled schema, which still carries the field,
     * so the keyword is the advertise half of an advertise-and-enforce pair. On **trait data** the enforce half is
     * built in (issue #830): every write -- create, patch (and so the core details workflow's and a workflow's saves),
     * import -- keeps a gated field's stored value for a caller whose cfacts fail the gate, and refuses a change to it,
     * including removing it by deleting the entry, list element, or object holding it. On an **endpoint input** the
     * handler enforces it, the same relationship [optionsSource] has with a handler that bounds its own input. Reads
     * are not gated: anyone who may read the data sees the field. It takes no part in validation and has no export row:
     * it neither tightens nor loosens what a consumer may send.
     */
    const val visibleWhen = "g-visibleWhen"

    /**
     * Whether a **property's value is a secret** -- a password, a code, a token -- that must never be written down
     * (issue #1168). The request log redacts it, keeping the field's name so the line still says it was sent; a name
     * list stands behind it for input nobody declared. On the property, like [visibleWhen], since it describes this
     * use of the value. Takes no part in validation, and exports as nothing.
     */
    const val sensitive = "g-sensitive"

    /**
     * Per-field error copy: a map from an error key to the message to show when that failure is reported against
     * this field. The keys are [SchFailCode] names plus [errorDefault]; anything else fails at boot.
     *
     * The first keyword here that cannot change what is *accepted* -- it only changes what a rejection says.
     * That makes it the simple case for the export rule on [gPrefix]: stripped, with no transformer-table row
     * needed, because dropping something that has no bearing on validity can make an exported schema neither
     * stricter nor looser.
     */
    const val errors = "g-errors"

    /** The [errors] key used when no message is declared for the specific failure code. Not a failure code,
     *  and cannot collide with one -- no [SchFailCode] entry is named "default". */
    const val errorDefault = "default"

    /**
     * Display label of an [options] entry. Bare rather than `g-`-prefixed: it is a field *inside* the value of
     * one of our keywords, not a keyword in the schema keyword namespace, so it has nothing to collide with.
     */
    const val label = "label"

    /** Stored value of an [options] entry; bare for the same reason as [label]. */
    const val value = "value"

    /**
     * A choice's `{value, label, of}` key (issue #2169): the value of the sibling its property's [optionsBy] names that
     * the choice belongs to. Absent for a choice of every row.
     */
    const val optionOf = "of"

    /**
     * A **presentation hint** for a read-only surface: how a value of this type/field should be *displayed*,
     * with no effect on validation (issue #540). Carries a value from [PRES] -- `status` (color by verdict),
     * `table` (render an array of the type as rows/columns), `identifier` (monospace). Purely advisory: a
     * renderer that does not recognize the hint falls back to its ordinary rendering, and validation ignores it
     * entirely, so an endpoint declaring one still validates exactly as before.
     *
     * The point is that an endpoint declares *how it wants to be read* beside its schema, so a diagnostic page
     * is not a hand-coded per-endpoint view that drifts when a field is renamed -- the display follows the
     * schema the same way the catalog's outline already does. Surfaced on `SchType.presentation`.
     */
    const val presentation = "g-presentation"

    /**
     * The **layout** for a type: how a friendly form renders its fields (issue #584). Unlike the other
     * keywords here, it is **never read into `SchType`** -- it varies by surface, so it is extracted by its own
     * function ([collectLayouts]) into a `SchLayout` held beside the compiled types, stripped from the served
     * and exported schema ([withoutLayouts]), and delivered out-of-band. See `SchLayout` and `SL`.
     */
    const val layout = "g-layout"

    /**
     * On a client's **alteration** of a type (issue #985): how parts of it merge with the type it alters, where the
     * default is not wanted -- `{ "properties": "merge" }` merges the properties entry by entry (a `null` entry
     * removing one) instead of restating the set. The choices each part offers are declared by
     * `schemaTypeMergeSpec`. A directive, not schema: the merge reads it and leaves it out of the result, so it
     * never reaches `SchType` or a served schema. Anywhere else -- a global type, a client's own type, a nested
     * part -- it would do nothing, and is refused (`SchGKeywords.misplacedMerge`).
     */
    const val merge = "g-merge"

    /**
     * On a named type -- a top-level `$defs` entry -- the qualified name of the type it **extends** (issue #990): the
     * type is that base plus its own body, merged before the document is parsed, so it is served and validated as
     * one resolved type. Consumed by the resolution; anywhere else it is refused. A client's extension extends the
     * base as that client has it; a global one is resolved once, so it does not follow a client's alteration of its
     * base (see `SchemaService`).
     */
    const val extends = "g-extends"

    /**
     * The gedra kinds a trait's entry type applies to -- a gedra concept the schema carries without reading (see
     * `GE.appliesTo`, which names it). Declared here so the schema layer's list of its own keywords is whole
     * ([SchGKeywords], issue #822).
     */
    const val appliesTo = "g-appliesTo"
}

/** Values of the JSON Schema `type` keyword (object/null collide with Kotlin
 *  hard keywords -> k prefix). */
@Suppress("ConstPropertyName", "unused")
object SCT {
    const val string = "string"
    const val number = "number"
    const val integer = "integer"
    const val boolean = "boolean"
    const val array = "array"
    const val kObject = "object"
    const val kNull = "null"
}

/** Values of the JSON Schema `format` keyword that we act on. The `dateTime` name does not match its
 *  hyphenated value, which is the standard JSON Schema spelling. */
@Suppress("ConstPropertyName", "unused")
object SFMT {
    /** A day-only date, e.g. `2021-06-01`. */
    const val date = "date"

    /** A full timestamp, e.g. `2021-06-01T08:00:00.000Z`. */
    const val dateTime = "date-time"

    /**
     * File content: `{"type": "string", "format": "binary"}`. This is OpenAPI's own way of saying "this field
     * is a file" — the same spelling an OpenAPI 3.0 document uses for an upload part or a downloaded body — so
     * a schema declaring one reads as a standard document rather than a house invention.
     *
     * It is a *string* type carrying a format for the same reason OpenAPI does it: JSON Schema has no binary
     * type, and a file is only ever a string in the sense that the wire is bytes. Nothing decodes it as text —
     * the value at runtime is a `ContentData`, and [isBinaryFormat] is what tells the validator to leave it
     * alone rather than coerce it (see the validator's note).
     *
     * OpenAPI 3.1 instead layers `contentMediaType`/`contentEncoding` onto JSON Schema proper. We use the 3.0
     * spelling because it is the one still universally understood by tooling, and because a `format` is
     * something this schema layer already models.
     */
    const val binary = "binary"

    /**
     * A **file in a form's data** (issue #1834): a string naming a data file record by its id. The file itself is
     * uploaded apart from the form and held by its record; the form holds only the id, so nothing about the file is
     * copied into the data to go stale. Declared with the kinds it may hold ([SCH.fileKinds]) and optionally a largest
     * size ([SCH.fileMaxSize]), which are checked when a form naming the file is saved. Not OpenAPI's: a house format,
     * prefixed as our keywords are.
     */
    const val dataFile = "gedra-file"

    /**
     * A **user of the form's client** (issue #1937): a string holding a user's id, never an email or a name, which are
     * looked up when the form is shown, so nothing about the person is copied into the data to go stale. A list of them
     * names several. Who may be named is narrowed by [SCH.userLabels]; who may set one is the caller's role (an editor or
     * an administrator, who sees the client's users). Useful by itself -- a form naming who handles a matter in another
     * system -- and what a workflow step may wait on. A house format, prefixed as our keywords are.
     */
    const val user = "gedra-user"
}

/**
 * Values of the [SCH.outerWhitespace] keyword (issues #541, #765): the modes for edge whitespace on a string.
 * A closed set -- an unrecognized value fails the parse -- resolved onto [SchType.outerWhitespace].
 */
@Suppress("ConstPropertyName", "unused")
object SOWS {
    /** Strip leading/trailing whitespace (coerce mode); validate-only checks the trimmed form. */
    const val trim = "trim"

    /** Fail a value carrying leading/trailing whitespace with `badValue`; alter nothing. */
    const val reject = "reject"

    /**
     * Leave edge whitespace untouched -- the explicit opt-out from the input-path trim default (issue #765).
     * On the output/stored path this is what an absent keyword already did; it earns its own value only because
     * absent now means "trim on input" for a plain string.
     */
    const val keep = "keep"
}

/**
 * Values of the [SCH.presentation] hint (issue #540): how a read-only surface should display a value. Advisory
 * only -- a renderer that does not know a value renders ordinarily, and validation never consults these.
 */
@Suppress("ConstPropertyName", "unused")
object PRES {
    /** A verdict field, colored by its [PSTAT] value (green/blue/amber/red) rather than shown as plain text. */
    const val status = "status"

    /** A type whose array is rendered as a table -- one row per element, its properties the columns. */
    const val table = "table"

    /** A value shown monospaced: an id, a hash, a path, an env-var name -- something scanned character by character. */
    const val identifier = "identifier"

    /** On a **property** whose value is an array of objects, inside a [table]-rendered row: render that array as
     *  its own labeled sub-table on a full-width row *beneath* the main row, rather than as an inline cell.
     *  Master-detail -- for a heavy nested array (a database table's `columns`) that would otherwise force the
     *  row very wide. Ignored on a property that is not a structured array. */
    const val detail = "detail"

    /** Every value, for the parser's check that a `g-presentation` names one (issue #822). */
    val all: Set<String> = setOf(status, table, identifier, detail)
}

/**
 * Values a [PRES.status] field may carry, in increasing severity, each with a conventional color a renderer
 * maps (issue #540). A shared vocabulary so the server states the verdict and the frontend colors it the same
 * way, rather than each side inventing its own strings.
 */
@Suppress("ConstPropertyName", "unused")
object PSTAT {
    /** Nothing wrong: green. */
    const val ok = "ok"

    /** Worth noting, not a problem: blue/neutral. */
    const val info = "info"

    /** Attention: amber. */
    const val warning = "warning"

    /** A failure: red. */
    const val error = "error"

    /** Every status, ordered by increasing severity -- the one place the vocabulary and its order live, so the
     *  schema (an `options` list), the chip colors, and any severity test read the same set rather than a copy. */
    val all: List<String> = listOf(ok, info, warning, error)

    /** Whether a status calls for attention: at or above [warning] in [all]. Anything the list does not know
     *  is treated as not-attention (it is shown, but not counted against the "all clear" verdict). */
    fun needsAttention(status: String): Boolean {
        val i = all.indexOf(status)
        return i >= all.indexOf(warning)
    }
}
