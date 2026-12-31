---
name: kdr-schema-builder
description: Author, review, or apply JSON Schema in KotlinDynamicRuntime using the Sch* layer — the builder DSL (schemaDefs/type/property, SCH/SCT/SFMT constants, required-on-the-side, $ref, reusable clone-and-mutate properties), plus parsing (parseSchemaTypes) and validate/coerceAndValidate with the allowCoerce coercion rules. Use when writing schema definitions or validating/coercing data against them.
---

# Authoring schema definitions (Sch* builders)

The schema layer lives in module **`base/kernel`** (`commonMain`), package
`com.dynamicruntime.common.schema`. It builds JSON Schema (draft 2020-12) as
insertion-ordered `Map<String, Any?>` values via a Kotlin DSL.

It is in the kernel so the **frontend runs the same code**: the webapp's display engine parses an endpoint's
schema with `parseSchemaTypes` and checks input with `coerceAndValidate` — the very functions the backend
runs — so the two cannot disagree about what a schema means. Keep it plain Kotlin over
`Map`/`List`/primitives: no `java.*`, no reflection. (Its tests are on the JVM, in
`base/common/src/test/.../schema/`.)

**What exists is in the generated references; this skill is how to author with it, and why.** Every keyword this
layer reads, with the shape its value must take, where it may be written, and a line on what it means, and every
standard keyword it refuses, with what to write instead, is in the
[schema dialect reference](../../../docs/reference/schema-dialect.md). Every code a refused value is reported with,
the keywords that raise it, and the parameters its message may use are in
[validation messages](../../../docs/reference/validation-messages.md). Both are made from the parser's and the
validator's own tables and committed (issue #1603), so they are current where this skill may lag; read them before
asking whether a keyword exists or what it is called.

## The DSL

```kotlin
val defs = schemaDefs(cxt, "abc.people") {           // namespace named ONCE
    // Reusable properties (declared in the scope's namespace):
    val name = property("name", "A name")            // description MANDATORY for fields
    val active = property("active", "Active flag") { type = SCT.boolean }

    type("Count") { type = SCT.integer; description = "A counting integer" }

    type("Person") {
        type = SCT.kObject
        property(name, required = true)              // reuse (deep-cloned per use)
        property(active) { description = "Currently active" } // clone + mutate
        property("age", "Age in years") { type = SCT.integer }
        property("nickname", "Informal name")        // defaults to type=string
        property("count", "How many") { ref("Count") } // $ref -> #/$defs/abc.people.Count
    }
}
```

`schemaDefs(...)` returns the **`$defs` contents** keyed by fully-qualified
`namespace.Name` (here `abc.people.Count`, `abc.people.Person`). Wrap with
`mapOf(SCH.dDefs to defs)` for a standalone document.

## Conventions (important)

- **Required is on the side.** `property(..., required = true)` records the name
  in the type's `required` array; there is no per-field required flag.
- **Field descriptions are MANDATORY** (`property(name, description, ...)`); a
  type's `description` is optional.
- **Fields default to `string`** unless the build block sets a `type` or a `$ref`.
- **Namespace once.** `schemaDefs(cxt, "abc.people")` defaults the namespace for both
  `type(...)` and `property(...)`. Override per entity: `property(..., namespace = "ext")`,
  or a dotted name like `type("other.Foo")` / `ref("other.Foo")`.
- **Which namespace** (issues #949, #950). A component's types live under the **owner root** it declares
  (`ComponentDefinition.ownerRoot`): core's are `kdr.<area>` (`kdr.core`, `kdr.gedra`), another owner's
  `<root>.<area>` -- the `abc` above. A client's live under `client.<clientId>`. The boot refuses a component
  namespace off its owner's root unless the module or config opts in by name (`contributesTo = "kdr"`), a type
  declared outside its contribution's root, and a type name declared twice. A plain `schemaDefs` is not judged --
  it is a document, not a contribution -- so a test may use any namespace it likes.
- **`$ref` / `$defs`** are flat, dotted, and JSON-Pointer based:
  `ref("Count")` → `{"$ref": "#/$defs/abc.people.Count"}`; a dotted name passes through.
- **Reusable properties** (`schemaProperty` / the scope's `property(...)`) are
  deep-cloned (depth-capped `Map.deepClone()`) on each use, so the template is
  never mutated.

## Keyword constants

Use constants, never string literals, from `SchemaConstants.kt`:
- `SCH` — JSON Schema keywords. Naming: a plain keyword's name matches its value;
  a leading `$` → `d` prefix (`$ref` = `SCH.dRef`); a Kotlin hard-keyword
  collision → `k` prefix (`SCH.kIf`/`kThen`/`kElse`); and a **KDR-specific**
  keyword's *value* carries a `g-` prefix its name does not — `SCH.allowCoerce`
  is `"g-allowCoerce"` — so a document says which keywords are ours while call
  sites read unchanged (see `SCH.gPrefix`). Standard keywords stay bare.
- **The `g-` keywords are a closed list** (`SchGKeywords`, issue #822): a `g-` key that is not one of ours, or one
  of ours whose value has the wrong shape (`g-allowCoerce: "yes"`, a `g-presentation` outside `PRES`), fails the
  parse by name. A key of your own without the prefix is left alone.
- `SCT` — `type` values (`SCT.string`, `SCT.integer`, `SCT.kObject`, `SCT.kNull`, …).
- `SFMT` — `format` values (`SFMT.date`, `SFMT.dateTime`, `SFMT.binary`, `SFMT.dataFile`, `SFMT.user`).

## Formats: dates and files

A string field's `format` is how this layer says "this is not merely text". Each case is declared with a
builder helper rather than by setting `type`/`format` by hand, and asked about with a kernel predicate
(`isDateFormat` / `isBinaryFormat` / `isDataFileFormat` / `isUserFormat`, and `isNonTextFormat` for "any of them") that
the parser,
the validator **and the frontend** all consult. Adding a
format means adding a helper and a predicate — not special-casing at each call site.

- **Dates** — `dayOnlyDate()` (`format = SFMT.date`, `yyyy-MM-dd`) or `dateTime()`
  (`format = SFMT.dateTime`). A date format makes the field validate **by parsing** and defaults
  `allowCoerce` to true.

- **Files** — `binaryContent()` → `{"type": "string", "format": "binary"}`. This is **OpenAPI's** spelling for
  a file: a string with a format, because JSON Schema has no binary type. At runtime the value is a
  `ContentData` carrying bytes, **not** text, so the validator passes it straight through — the string checks
  would reject it, coercion would mean `toString()` on a file, and there is nothing to check anyway (the
  content's shape is the MIME type's business, not JSON Schema's). See `kdr-endpoint-builder` for the file
  endpoints built on it.

- **Files in a form's data** — `dataFile(FKIND.mp4, FKIND.webm, maxSize = …)` →
  `{"type": "string", "format": "gedra-file", "g-fileKinds": ["mp4", "webm"], "g-fileMaxSize": …}` (issue #1834).
  The value is a **data file record's id**, never the bytes: the file is uploaded apart from the form, and a trait
  field holds only its id. `g-fileKinds` is required and names ids of the kernel's data kinds (`FileKinds.kinds`:
  png, jpeg, webp, gif, mp4, webm, pdf, csv -- never SVG, HTML, or script); `g-fileMaxSize` is optional, and a file is held
  to the smaller of it and its kind's own largest (`fileSizeLimit(kind)`). A file's kind is told by its **bytes**
  (`FileKindSniff`), never by its declared type or name. The parser refuses the field without kinds, an unknown or
  repeated kind, a size above every kind's own, either keyword off such a field, and the free-text keywords
  (`pattern`, `options`, `const`, `g-longText`, …) on it. A client's alteration may take fewer kinds or smaller
  files, never more, judged per kind by the limit in force: narrowing `[png, mp4]` at 100 MB to `[png]` needs no size,
  since a PNG's own 20 MB is lower. `DataFileFields.collect(type, value)` finds every file a value names, by its type,
  however deep; only a string names a file.
  <!-- Theme: #DFILE -->

- **A user of the client in a form's data** — `user("adjuster")` → `{"type": "string", "format": "gedra-user",
  "g-userLabels": ["adjuster"]}` (issue #1937). The value is a **user's id**, never an email or a name, which are looked
  up when the form is shown (a read is told them under `users`, as the reader may see them: a member of a client whose
  definition leaves `membersSeeEmails` off is never sent an address). A list of them names several:
  `type = SCT.array; items { user() }`. `g-userLabels` is optional: whoever is named must hold every one. A save judges
  only what it changed (`UserFieldUsers.check`, a write hook), a field compared as the set of users it names: a change
  needs an editor or an administrator, and a user newly named must be an active user of the form's client holding the
  labels; a value only carried along is forgiven, wherever in its list it has moved, so a user since disabled never
  refuses an unrelated edit. A client's alteration may require more labels, never fewer. A label may be a **template**
  reading the trait entry's data (`user("adjuster", $$"region-${region}")`, dotted paths, `UserFieldLabels.resolve`):
  the parser refuses one that does not parse, a form whose template cannot be worked out (the field it reads is empty)
  may name nobody, and the boot (`checkUserFieldLabels`) expands it over a closed-choice field's options and reports
  any label the client does not suggest (`userLabels`), or a path the trait has no field at. A user carried along whose
  labels now resolve differently (the region changed) is judged again, as if named anew, without the caller needing to
  set the field.
  **Who wrote the entry** -- `writers()` → `{"type": "array", "items": {"type": "string", "format": "gedra-user"},
  "g-derived": true, "g-writers": true}` (issue #1937), on a field of the trait's own: the write path
  (`GedraEntryRules.writersOf`), not a `g-onWrite`, keeps the list as stored and adds the caller when their save changed
  the rest of the entry -- on create, the creator; a re-send changing nothing, a system write, or a recompute adds
  nobody; a supplied value is ignored; nobody is ever removed, so a `replace` keeps it. The parser refuses it off a
  derived list of users; the boot refuses one inside another field (`nestedWritersOf`), which nothing fills; a save's
  user check (`UserFieldUsers.check`) skips it, since whoever it names wrote the entry -- an `allClients` operator from
  another client included. A workflow reads it with `userInField` (see the `kdr-test-clients` skill), as the claims
  demo's approval says `~isAssessor`.
  `UserFields.collect(type, value)` finds every user a value names, by its type, as `DataFileFields` finds files -- both
  through `FieldValues`. The picker reads `/gedra/formDoc/userCandidates` (an editor's or administrator's only), by id
  and name, of the caller's client or, for an administrator of every client, the one `client` names.

- **A CSV table in a form's data** — `dataTable("ExpenseLine", maxRows = 500)` →
  `{"type": "string", "format": "gedra-file", "g-fileKinds": ["csv"], "g-fileRows": {"$ref": "#/$defs/ns.ExpenseLine"},
  "g-fileMaxRows": 500}` (issue #1882). A file field whose file is a table: **the row type's properties are its
  columns**, and the CSV's header names them, in any order. `g-fileRows` takes a `$ref` (the builder qualifies a bare
  name) or an inline object, bound like `items`; `g-fileMaxRows` is 1 to 5,000, and 1,000 unset
  (`tableRowLimit()`); `isDataTable()` says which file fields are tables. The parser holds the two together -- `csv`
  only alone and only with `g-fileRows`, either table keyword only on such a field -- and, once refs are bound, the row
  type to 1 to 100 declared **scalar** columns: a string (choices allowed -- closed, `openOptions()`, or
  `optionsSource(...)`, issue #1965, which the served schema fills in for a column as for a field), an integer, a
  number, a boolean, a day
  (`dayOnlyDate()`), or a date and time (`format = SFMT.dateTime`, issue #1958: stored in UTC with `Z`, a cell read only
  when it says its zone, shown and entered in the client's zone) -- and one non-scalar, a list of text choices (issue
  #2011: `type = SCT.array; items { type = SCT.string; option(...) }`), several to a cell, written `meals;taxi`, whose
  choices' values may not hold a `;` and which is not computed. A file, a derived, counted, secret, or
  `g-visibleWhen` column is refused, as is a name with spaces around it. The column's own `required`, bounds, choices,
  and `pattern`, and the row type's `g-primaryKey` (unique across rows), are what a table is checked against when the
  form naming it is saved (`readTable` in the kernel's `common.table`: "Row 4, Amount: 'abc' is not a number."). A
  client's alteration may lower `g-fileMaxRows` and narrow an inline row type by the usual rules; a `$ref` row type
  stays the same.
- **A computed column** — `computed = "quantity * unitPrice"` on a row type's property → `"g-computed": "quantity *
  unitPrice"` (issue #1952). Its value is worked out from the row's other columns by a script expression (the template
  language, written bare), never typed: a grid shows it read-only as cells change, and every read of a table works it
  out again (`computeRow`), ignoring what a file says in it. The parser holds the expression to one that parses, pulls
  no `@t` copy, and sits on a cell's kind of value, not beside `g-derived`, `g-counter`, `g-unique`, or `const`; and,
  with the table, to naming only the row's other columns, no cycle among computed ones, and a column no row is
  required to have; and, at boot or a reload, to sitting on a table's row type at all (`misplacedComputedProblems`: on
  a form's own field use `computeValue`). A number column's value reaches the expression as a decimal, so `total /
  quantity` is not whole-number division. An input not filled in leaves the cell empty; a result its column refuses
  ("works out to 0.75, which is not a whole number") is the cell's problem. It sums, sorts, and is summarized as any
  column of its kind.
  <!-- Theme: #DTABL -->

## Character rules: `visibleOnly`

A string field can refuse characters that have no clearly visible rendering with `visibleOnly = true` (the
custom `g-visibleOnly` keyword, issue #543). The rule is one test on the Unicode General Category: the
ordinary space is allowed, and any other character in a `C` (control, format, private-use, unassigned, lone
surrogate) or `Z` (other spaces, line and paragraph separators) category fails as `badValue`, with a message
naming the code point and its position. That catches a tab or newline, a zero-width space, a bidi override,
and a no-break space that looks like a space and compares unequal. It does **not** catch a look-alike letter
from another script; that is a different problem. Off unless set, and only a plain string may set it -- the
parser refuses it on any other type, and on a date or binary format, where it would constrain nothing.

A string field can also **strip or refuse leading/trailing whitespace** with `g-outerWhitespace` (issues #541,
#765), whose modes are the [SOWS] values: `trimmed()` sets `"trim"` (strip the edges on *every* path),
`noOuterWhitespace()` sets `"reject"` (fail a value that carries any, as `badValue`; alter nothing),
`preserveWhitespace()` sets `"keep"` (leave it alone). The cleaning happens **before** `minLength`/`maxLength`,
`const` and `options` are checked, so `" a "` fails a `minLength: 3` rather than sneaking past on its padding;
in validate-only mode `"trim"` checks the trimmed form and passes, the same way `allowCoerce` validates against
the coerced value without emitting it. "Whitespace" here is the kernel's `<= ' '` test (so a no-break space is
*not* outer whitespace -- that is `visibleOnly`'s job), and like `visibleOnly` it is string-only and refused at
parse time elsewhere.

**A plain string with no declared mode trims on the input path by default (issue #765)** -- so endpoint input
reaches the handler trimmed and its bounds/options measure the trimmed value, while the output/stored path
(validated with `forInput = false`) leaves whitespace untouched. This is why you rarely set anything here: the
common case (ordinary free text) is already covered. Reach for `preserveWhitespace()` (`"keep"`) on the rare
input field whose edge whitespace is content -- a **password** is the canonical case, so its exact bytes are
stored and matched; `noOuterWhitespace()` (`"reject"`) on a code or identifier where surfacing a paste error
beats silently cleaning it; `trimmed()` (`"trim"`) only to force the strip on output/stored values too, since
input already trims. A form's entry is input whichever write takes it, a client's trait on the shared endpoints and an
import included (issue #2113): `GedraDataService` coerces each one by its trait's type, `forInput`, before anything
reads it. This default is part of the codebase's relaxed-coercion posture (see `docs/development/code-guide.md`).

## Standard constraints: `pattern`, exclusive bounds, `uniqueItems` (issue #823)

```kotlin
type("Order") {
    type = SCT.kObject
    property("postcode", "A five-digit postal code.") {
        pattern = "^[0-9]{5}$"                               // anchor it: a pattern matches anywhere
        errors { patternMismatch("A postal code is five digits.") }
    }
    property("price", "Price, above zero.") { type = SCT.number; exclusiveMinimum = 0 }
    property("tags", "Distinct tags.") { type = SCT.array; uniqueItems = true; items { type = SCT.string } }
}
```

What each of these accepts, and where it may sit -- with `const`, `default`, `if`/`then`/`else`, and `discriminator`,
the other standard keywords read more closely than a shape -- is in the schema dialect reference's
[table of them](../../../docs/reference/schema-dialect.md#standard-keywords-read-more-closely). What it leaves to you:

- **`pattern`** fails as `patternMismatch`, after edge whitespace is handled, like the other string checks. Anchor it
  with `^…$`, since a pattern matches anywhere. There are no flags; write `[Aa]`. The default message quotes the
  pattern, so say what it is *for* in `g-errors`. `SchPattern` translates it for the JVM and the browser alike, and
  its KDoc lists each construct refused and why.
- **`exclusiveMinimum` / `exclusiveMaximum`** share `belowMinimum` / `aboveMaximum` with the inclusive pair ("Value
  must be more than 0.").
- **`uniqueItems`** fails as `duplicateItem` ("Item 3 repeats item 1…"), comparing elements as validated values, so
  `"5"` coerced to an integer equals `5`.

**Held to its shape** (`SchStdKeywords`, issue #1053). Every standard keyword this layer reads must have a value
of the shape the reference lists for it, or the parse fails naming the keyword and the type or property (a bound may
also be text that spells a number, as it always read). Before #1053 most were read as though absent when wrong --
`type: "strng"` constrained nothing. A keyword the layer does **not** read is still the document's own, whatever its
value. Some refusals are of legal JSON Schema this layer does not read (a tuple of `items`, `true`/`false` as a
schema), and their messages say so.

**Refused by name** at parse -- on a type, a property, or beside a `$ref`: the keywords the reference lists as
refused (`not` stays legal inside a `then`/`else` clause), and, as before, `oneOf` without a `discriminator`.
A **denylist**: any other keyword this layer does not read stays allowed, so a document may carry its own. A client's
alteration of a type may not change any of these (they take part in validation); it extends instead.

## Keys: `g-primaryKey` (issues #487, #1521)

```kotlin
type("BudgetData") {
    type = SCT.kObject
    primaryKey("year")                                   // ordered; a composite key lists several
    property("year", "The year.", required = true) { type = SCT.integer }
    property("amount", "The amount.") { type = SCT.number }
}
trait("BudgetEntry", "budget", setOf(GedraDataType.formDoc), "BudgetData", "A budget a year.")
```

- **The only way to declare a key.** On a trait's data type it keys the trait's entries -- one entry per key value,
  a repeated one refused (`checkEntryKeys`) -- whether the data is written inline or is a `$ref` to the type holding
  it. A trait declaration has no `primaryKey` argument of its own, and a stored `traitDef` carries the key inside its
  `dataSchema`. Keying reads it off the compiled type (`traitKeyOf`, `traitKeyIn`).
- **Checked at parse** (`primaryKeyProblem`): every field it names is declared, `required`, a scalar, and not
  `g-derived`, and none is named twice -- so a stored `dataSchema` or a client's type is held to it as the DSL is.
- **On an array's item type**, the array refuses two items with one key, as `duplicateItem` ("Item 3 has the key of
  item 1 (year 2024)…"), compared as validated. An edit still replaces the whole list; matching items by key is
  deferred.
- **A client's alteration may only restate it** (`MergeRule.Fixed`): changing, adding, or removing a key is refused
  as a widening is, since it would change how stored values are told apart. An extension, a type of its own, may.

## Maps: free keys, typed values (issue #1055)

An object is one of three things, and the third is declared with `mapOfValues`:

| shape | meaning | how |
|---|---|---|
| closed record | only the declared keys | the default once a type declares properties |
| open record | declared keys typed, any others passed through | `additionalProperties = true` |
| **map** | free keys, each value of a declared shape | `mapOfValues { … }` |

```kotlin
val defs = schemaDefs(cxt, "abc.shop") {
    type("Line") {
        type = SCT.kObject
        property("item", "What was bought.", required = true)
        property("count", "How many.") { type = SCT.integer }
    }
    type("Order") {
        type = SCT.kObject
        property("labels", "Free labels, each some text.") { mapOfValues { type = SCT.string } }
        property("lines", "The lines, by a key the buyer chose.") { mapOfValues { ref("Line") } }
        property("copy", "Wording, by namespace and then by key.") { mapOfValues { mapOfValues { type = SCT.string } } }
    }
}
```

It writes JSON Schema's own `additionalProperties` given as a schema -- no `g-` keyword, nothing to transform on
export -- and is to an object's undeclared properties what `items` is to an array's elements: each value is validated
and coerced against it, and a failure is reported under the entry's key (`lines.gift.count`). Three things follow
from the keys being **data** rather than part of a contract:

- **No key is off-contract.** `_` and `$` exempt a key from a *record's* rules; in a map every key is an entry.
- **An entry is validated as it stands**, as an array's element is: an empty text is a value, not an absence.
- **A client may not change a map's value type**, as it may not change `items`: it takes part in validation, so an
  alteration that touches it is refused (`changesKeyword`), and the client extends the type instead.

A type may declare properties *and* `mapOfValues`: the declared ones are validated as themselves, every other key
against the value type. `SchType.additionalValueType` is what the parser makes of it (null for an object that is
not a map), and `SchType.holdsFields()` is the one answer to "does this object have fields to walk into" -- declared
ones or a map's entries -- that the walkers below share. One type says `mapOfValues` **or** `additionalProperties`
true/false, since both write the one keyword: declaring both is refused rather than the later quietly winning. A
fault in a value schema is named as being there (`Type 'abc.shop.Order' (in its value schema) sets …`), as one in
an item schema is.

Field gates (`visibleWhen`) and a form's requirements are enforced inside a map's entries as they are inside a
list's elements. A form draws a map as it draws any object with no declared fields -- a JSON editor -- which has no
box per field to leave undrawn, so the editor is handed the value **without** the fields a gate hides from the
caller (`hideGatedFields`, in the kernel; a write keeps a gated field that is left out as it was stored). A failure
inside an entry shows under the field, led by the entry's key (`FieldErrors.messagesWithin`), and the read-only
outline names a map for its values ("map of integer") and expands a structured value type beneath it.

## Long text: `longText`

`longText = true` on a plain string (the custom `g-longText` keyword, issue #1550) says it is free text that may run
over several lines: an abstract, a note. It is a fact about the data, as Cedar's `largestring` was, so it is in the
schema rather than a layout, and every surface can read it off `SchType.longText`: every form draws the field as a text
area, the endpoint catalog included (it reads the compiled schema, never layouts), and later a listing or report cell,
a search, or storage may. It takes no part in validation and exports as nothing. The parser refuses it on any other
type, a date or binary format, or a field with choices. A layout says only how tall the box starts (`lines`, above).

```kotlin
property("summary", "The abstract the program will print.") { longText = true }
```

## Secrets: `sensitive`

`sensitive = true` on a field (the custom `g-sensitive` keyword, issue #1168) says its value is a secret -- a password,
a verification code, a token -- that must never be written down. The request log (`RequestArgsLog`, through
`RequestHandler.logRequestSummary`) shows the field's name and redacts its value. A name list stands behind it for
input nobody declared (`password`, `verifyCode`, `formAuthToken`, names ending in `token`, `secret`, `credential`, ...),
so declare a secret whose name the list would not catch. It takes no part in validation, and exports as nothing.

## Ids from a counter: `counter` (issue #1849)

`counter = "receipt"` on a plain string field (the custom `g-counter` keyword) says the client's counter `receipt`
fills it: a prefix, a template over the day, then a zero-padded count, such as `R20261117-0042`. The counter is a
`kdr:counterDef` entry of the client's configuration (`counter(...)` in the `gedraConfig` DSL), with its prefix, its
digits (2 to 8), and whether it starts again each day. A page asks `/gedra/counter/issue` for an id as it opens a form,
or once an answer asks for the field (issue #2112), and shows it read-only; the write that stores it sends the token it
was issued with, in `counterTokens`.

- **A create may leave the field out** (issue #1852): `/gedra/formDoc/create`, a creation workflow's save, and
  `/admin/formDocForUser` give it the counter's next id, issued once nothing before the write can refuse the create, and
  answer with it. A field `required`, outright or by an `if`/`then` rule, is not required of a request for that reason
  (`SchOpts.forInput`), nor by a creation workflow's layout. Not filled: a field the rule forbids for these answers, one
  whose `g-visibleWhen` the caller fails, and one whose counter is disabled or missing. `g-onWrite` functions see the id; a
  save-time function (`GedraPrepForSaveFn`) sees only one the caller sent. A patch or an edit save that adds the field
  still sends an issued id with its token.
- **When ids are issued** is the counter's `issue`: `onOpen` (the default) as above, or `onSave`, when no page asks for
  one or shows the field on a create and the server gives it at save, so a form opened and left uses none up. The
  catalog and the workflow view say each named counter's `issue` under `counters`, out of band.

- **Not validation.** Any text passes the schema. The write is what holds a field to an id: a value not issued to the
  writer, a token used twice, and a change to a stored id are refused by `CounterClaimHook`, inside the write's
  transaction. An import leaves the field out, since its id belongs to the form it was copied from.
- **Not `derived`.** The caller supplies the value, if only one it was issued, so the field can be part of a
  `g-primaryKey`. The parser refuses `counter` beside `derived`, choices, or a `const`, and on anything but a plain
  string.
- **Where.** A field of a trait's own data. One named inside a nested object or a list, or naming a counter the client
  does not have, is reported when the configuration loads, and refused when it is written.

## A value unique for each owner: `unique` (issue #1851)

`unique = UNQ.owner` on a plain string field (the custom `g-unique` keyword) says no two forms of one owner may share its
value, compared after `normalizeUnique`: lowercase, each run of characters that are not letters or digits one space, and
trimmed, so "Q3 Budget" and "q3-budget " are one value. A mark is part of its letter, and a character outside the basic
plane (an emoji, a rare letter) counts as one.

- **A value needs a letter or digit.** "!!!" has nothing to be compared by, so the schema refuses it (`noLetterOrDigit`),
  and a choice or default like it is refused when the type is parsed. Blank text is no answer, as anywhere.
- **The rest is not validation.** Whether another form holds a value spans rows. The write holds it (`UniqueClaims`,
  through `UniqueClaimHook`): a create, a patch, or an import storing a value another of the owner's forms holds is
  refused (400), naming that form in `extraData`. Changing the value, or deleting the form, frees it.
- **Where.** A field of a trait's own data, on a trait with one entry a form. The parser refuses it in a nested object or a
  list, beside a `g-primaryKey` on the type, and with `derived`, `counter`, `const`, or `sensitive`. One a trait's data
  reaches through a `$ref` is reported when the configuration loads, and refused when it is written.
- **A client may add it to a platform type**, since that narrows, and may not remove one the platform declares. A client made
  with the starter workflows starts with its form's name unique (`kdr:name`), stored as the traits editor's own narrowing,
  which drops it. One built on a base that adapts the name trait keeps the base's instead. The platform's name type does not
  declare it.
- **Turning it on over forms that share a value** keeps them as they are, reports them in the impact report
  (`ImpactKind.valuesShared`), and refuses a new use until the last of them lets the value go. The reload that makes a field
  unique claims what forms already hold, and a nightly job (`uniqueClaims`) claims what it missed -- a field a component's
  code makes unique, which no reload reports, waits for it.
- **Asking:** `GET /gedra/unique/check` says whether a value is taken, for the caller, a form's owner, or a user named.

## Several values unique together: `uniqueTogether` (issue #2128)

`uniqueTogether(...)` on a trait's data type (the custom `g-uniqueTogether` keyword) says no two forms of one owner may
hold the same values of several fields together:

```kotlin
val config = gedraConfig(cxt, "titles", "abc.watch") {
    type("EntryData") {
        type = SCT.kObject
        property("title", "Its title.")
        property("kind", "Movie or series.") { option("movie"); option("series") }
        property("year", "The year it came out.") { type = SCT.integer }
        uniqueTogether("title", "kind", "year")              // scope = UNQ.owner unless given
    }
    trait("EntryEntry", "entry", setOf(GedraDataType.formDoc), "EntryData", "A title watched for.")
}
```

- **How values compare:** a string as `unique` compares one, a number or a yes-or-no by its value (`2026` and `2026.0`
  are one), and a list of strings as a set, so order and repeats make no difference. An empty field is part of the key as
  empty -- "Lighthouse" with no year and "Lighthouse" from 1988 differ -- and a key whose fields are all empty claims
  nothing (`uniqueKeyParts`).
- **Held as `unique` is**, in the same claims (`UniqueClaims`, kind `unique:<trait>.<field>+<field>`): refused at a create,
  an edit, and an import, shown under the key's first field, saying "The values '…' are already used together…" with the
  values as a person reads them (`uniqueKeyText`); forms sharing a key before it was declared are kept, and the reload and
  the nightly `uniqueClaims` job claim them; an import whose own documents clash stores none.
- **Where.** Two fields or more of the type's own: plain strings, numbers, yes-or-no values, or lists of strings, none
  derived, a counter's, constant, or sensitive. Refused on a type with a `g-primaryKey`, and on a nested type
  (`uniqueKeyProblem`, `parseUniqueTogether`). One key a type.
- **Asking:** the same endpoint, with `values` -- the trait's data as typed, a JSON object -- asks about the key a field is
  one of. A form asks as any of the key's fields is left (`uniqueAskOf`).

## Choice lists: written down, or sourced at render time
<!-- Theme: #NARRW -->

`option(value, label)` writes the choices into the document, and they then **bind**: the validator rejects
anything else with `invalidOption`. In a raw document each entry is a `{"value", "label"}` object or a bare value
(labeled by itself), mixed as you like; an entry that is neither fails the parse (issue #816). A list belongs on a plain string, an
untyped field (which the list makes text), or -- since issue #2169 -- an `integer` or `number`, whose choices are numbers
(`option(3L, "3 · Return")`), kept as their text and compared as numbers; the parser refuses one on any other declared
type, on a choice that is not a number of a number field's kind, or on a date, binary, or file format (issue #815). A value coerced to the field's type -- `7` sent to a coercing string field -- is held to the list
exactly as one that arrived as a string, and likewise to a `const`.

`optionsSource(id)` instead names a callback registered at startup, which is handed the request context and
the property's name and answers with the choices *this caller* should see (issue #413):

```kotlin
property(EI.client, "Which client to look at.") { optionsSource(CLD.clientOptions) }
```

Two things follow, and both are deliberate:

- **The id never leaves the server.** The catalog resolves it as it renders, writing the answer into
  `g-options` and dropping `g-optionsSource`, so every schema consumer — the form engine, the read-only
  outline, a future export — sees an ordinary choice list and needs no second way to have options. The workflow view
  resolves the lists of the traits it draws the same way (issue #1902), and may answer one of them for the form it
  draws: a form's type offers the types the caller may set and the form's own. A callback's context is bound to the
  client whose schema is served (`c.client`); who is asking is `c.userProfile`.
- **A sourced list takes no part in validation.** The callback's answer is never parsed into a `SchType`, so
  there is no path by which one caller's list rejects another caller's value. That is what makes a per-caller
  list safe; a field that must actually be bounded is enforced by its handler, which can say *why*. The parsed type
  keeps only the source's id (`SchType.optionsSource`, issue #1970), for a reader that must know the field offers
  choices -- a forms-list column over it, which asks the source as the client when the listing is read.

**Choices that follow another field** (issue #2169): `optionsBy(sibling)` names another property of the same object --
or column of the same row -- and each choice says the value of it that it belongs to (`{"value", "label", "of"}`,
`SchOption.of`); one that says none belongs to every row. Wherever choices are offered or a value is named by its
label -- a grid's editors, cells, and quick filter, a form's field and read-only value, a control of a website's own form
marked `data-kdr-choices` (`embed.js`, issue #2198) -- only the row's or object's choices count (`SchType.choicesFor` /
`choicesIn`, a form's by `fieldChoices`, `TableColumn.choicesInRow`), and while the sibling is empty
only the choices of every row are offered. It is presentation, as a sourced list is: a closed list is checked against all its choices. The parser refuses it
on a field with no choices, naming no other property of the same object, naming one that holds a list or an object, or
leading back to itself (a chain is fine: chapter by section, section by volume).

Declaring both an `option` and an `optionsSource` fails the boot, as does an id no component registered. Both
checks run in `SchemaService.checkInit`, which is the one moment holding the compiled document and the full
registry together. In a **client's own** definitions (its config's types) the fault is dropped instead of
refused, under that config's check mode — see *A client's own definitions* below. Register the callback with `optionsProvider(id) { … }` — see `kdr-endpoint-builder`.

**A client's stored schema names only some sources** (issue #1193): the ones registered with
`storedConfigMayName`, which answer per caller. Any other is refused when the config is written and dropped, with
an issue, when it is loaded, as an unregistered id is. A stored alteration or extension may still restate a
source its base type names **on the same field**, since that list already reaches the same callers.

**Open lists.** `openOptions()` beside the choices says they are *suggestions rather than a bound*: the
validator stops reporting `invalidOption`, and a data-entry surface draws a combobox instead of a closed
dropdown. Reach for it whenever the list cannot claim to be complete — one drawn from a table, or assembled
per caller. A client may **close** an open list — an open list accepts anything, so bounding it accepts a subset, which is
narrowing rule 2 in a different keyword — but may not **open** a closed one, which widens. While the base is
open a client may also change the *contents* freely, and need not stay within the base's choices: nothing they
put there could accept more than "anything" already did.

**Sharing an attribute across surfaces.** Where several endpoints ask for the same thing, put the shared part
in an extension on the builder, beside the Kotlin class that owns the concept — `clientAttribute()` lives with
`ClientDef` and is called from every field naming a client. The *name* and the *description* stay at each
site: those objects are the key sets of different surfaces, and the descriptions genuinely differ.

A **scoped** endpoint's optional `client` field -- the caller's own client unless they may name another -- goes
one step further: declare it with `overseenClientField(name, description)` (issue #1000), beside `overseenClient`,
the rule that enforces it. It applies `clientAttribute()` and `visibleWhen = CFACTS.isDeploymentAdmin`, so only a
caller who may name another client (an `allClients` administrator) is shown it.

## Per-caller field visibility: `visibleWhen`

A property can be shown to some callers and hidden from others with `visibleWhen = "<cfact expression>"` (the
custom `g-visibleWhen` keyword, issues #545, #564). Unlike `optionsSource`, it is **evaluated on the frontend**:
the served schema keeps the keyword unresolved — identical for every caller, so the catalog document can double
as published documentation — and the client hides the field when the caller's delivered cfacts fail the
expression. The catalog response carries those cfacts (its `cfacts` field), holding only the ones a `CFactDef`
marks `toFrontend`.

```kotlin
field(EI.user, "Confine the search to one user — a userId or an email.") {
    emptyIsAbsent = true
    visibleWhen = CFACTS.hasAdminLevel        // shown only to a caller ranking at admin
}
```

**Hiding is not defending.** Request validation runs against the compiled schema, which still carries the field, so
`visibleWhen` is the advertise half of an advertise-and-enforce pair. On **trait data** the enforce half is built in
(issue #830): every write — create, patch, the core details workflow and workflow saves, import — keeps a gated field's
stored value for a caller who fails the gate (left out, sent back unchanged, or sent as null or blank) and refuses a
change to it with a 403 — including removing it by deleting the entry, list element or object that holds it. The field's
own `default` is no one's value there (issue #2122): sent, it counts as left out, so a stored value stands and a new entry
gets the default if the field is required; stored, it does not stop the entry being deleted. On an
**endpoint input** a handler that accepts the field must enforce the same condition itself, the same relationship
`optionsSource` has with a handler that bounds its own input. Reads are not gated: anyone who may read the data sees the
field.

**Optional fields only.** The boot fails on a `visibleWhen` that: is a malformed expression; names a cfact whose
`CFactDef` is not marked `toFrontend` (that fact never reaches the client, so the gate would hide the field from
everyone); or sits on a **required** property (the field is hidden client-side but the schema still requires it,
so a caller it hides could never submit). In a client's own definitions the keyword is dropped instead — see
*A client's own definitions* below.

## Functions on write: `g-onWrite` (issue #1501)

A type may list functions run on its data **each time it is written** -- the custom `g-onWrite` keyword, written with
`onWrite(...)`. Each is a usage `{fn, priority?, ...}` naming a kind a component registered
(`SchemaCollector.addSchemaFunction`); the first kind, `computeValue`, stores a script's value in a `g-derived`
property, coerced to that property's type:

```kotlin
type("ExpenseData") {
    type = SCT.kObject
    property("perItemAmount", "Amount per item.") { type = SCT.number }
    property("itemCount", "How many items.") { type = SCT.integer }
    property("totalAmount", "Computed, not supplied.") {
        type = SCT.number
        derived = true
    }
    onWrite(computeValue("totalAmount", "perItemAmount * itemCount"))
}
```

- **Always a list, even of one.** A lone object is refused by the keyword's shape (`SchGKeywords`), not read.
- **They run on a trait's data type, where it is written**: a create, a patch (after the merge, under the lock, before
  the unchanged check), and an import. On any other type they do nothing, and the load says so.
- **The script reads only the object's own data**, written bare -- the template grammar without `${}`
  (`ScriptExpression`). An input not given yet **leaves the target empty**, in a condition too
  (`count > 0 ? amount / count : null` with no count). A fraction is rounded to ten places before it is checked and stored,
  as a data table's computed cell is, so `0.1 + 0.2` is `0.3`. An integer target takes a result that is then whole; any
  other should say how to round it (`round(a * b)`).
- **A value that cannot be stored refuses the save** (issue #2176): a result the target's type does not take (a total
  over its `maximum`), or one that cannot be worked out (a division by zero, code `notComputed`). The failure is at the
  target and says what it came to ("Works out to 60. Value must be at most 50."); a `g-errors` message of the field's
  own can say it with `${value}`. Where an answer the function reads is itself refused, only that is reported. **Only
  for what the write changes**: where nothing the function reads changed, as at every recompute, the target is left as
  stored. A function kind reports one by adding a `SchWriteFault` to `onWrite`'s `faults` (`resultFaults` words a
  refused result), and `runWriteFunctions` decides. A formula for which 0 is an ordinary answer should allow for it
  (`count > 0 ? amount / count : null`), or its trait cannot be saved.
- **Checked when the type is loaded**: the kind is registered, its settings validate, the target is declared, derived,
  not in the key (`g-primaryKey`), and not gated by `g-visibleWhen`, the script parses, pulls no `@t` copy, and reads
  only declared properties, and no two functions write one property. A script may read what an earlier function
  computed, but never its own target or a later function's, so one pass settles every value. A usage that fails is
  reported and skipped; the type's others run. Stored configuration is held to this when written (the trial reload).
- **A condition may be on a computed field** (issue #2111): `presentWhen("why", on = "large", value = true)`, with `large`
  worked out on write. The value is not known until then (`SchCondition.awaitsWrite`), so a request is neither refused nor
  given a default by it, and a value the caller sends or the form stored before is not read: what will be stored is
  checked with the new one, after which the defaults it asks for are filled in, and the functions run once more over the
  data that has them (issue #2177). What a
  workflow's layout requires of such a field is asked then too (`WorkflowFormRules.requireMetAsWritten`). An edit that
  rules out an id the form already stores cannot be saved, under this condition or any other: a stored id does not change.
- **A form works the value out as it is filled in, where it can** (issue #2126), and then the condition decides its fields
  as any other does: `why` comes and goes, marked required, as the amount is typed. What is typed in a field that goes is
  kept while the form is open and left out of what is saved. A counter's field that comes is given its id by the page, on
  an edit too. The value is shown and never sent: the save works it out again. It can where:
  - the function's kind says a page may run it (`SchFunctionCreation.runsInPage`): `computeValue` and `summarizeTable`
    do, `stampWhen` (the server's clock) and `assignUser` (other users) do not, and a kind that says nothing does not.
    A new kind a page may run also needs its code in the kernel (`pageFunctionsOf`);
  - its script reads neither the zone nor the clock, as `formatDate` and `formatDay` do;
  - everything it reads is entered, or is itself such a value: not a counter's id, nor another derived field;
  - this form draws what it reads for this viewer, and holds the entry whole (an edit that merges does not).

  The server marks the first three in the schema it serves (`inPage` on the usage, which a definition may not say), and
  the page checks the last (`pageValues`, `WorkedOut.kt`). Only a trait's own top level has such values. **Where it cannot**,
  the form always offers the field, unmarked, and the save says if it was wanted or not; word its description to say when. A
  counter's field is then given its id by the server on a create, and an edit that brings it about cannot be saved.
- **A client's alteration only adds to them** (`MergeRule.Append`): its functions follow the type's own, which it can
  neither change nor remove. An alteration that leaves `g-onWrite` out keeps the type's functions; one that mentions it
  and drops or changes any (`null`, or a list not starting with them) is refused as a whole, like a widening -- any merge
  problem outside `g-layout` fails the alteration (`isLayoutProblem`), and one inside drops only the client's layout.
- **Stored values follow a changed script** through the derived-state recompute (nightly, or Recalculate form states),
  and the publish impact report counts the forms a change would recompute (`ImpactKind.valuesRecomputed`).
- **A table's summary: `summarizeTable`** (issue #1883, `datafile/SummarizeTable.kt`) is the second kind. It stores a
  column of a table field's CSV table -- or of a list of objects with plain fields (issue #1953), read from the data
  itself -- summed up -- `count`, `sum`, `avg`, `min`, or `max` (`TableSummary.combines`), a
  count with no column counting the rows -- in a `g-derived` property, computed by the kernel's
  `TableSummary.summarize`, which a grid's footer runs too:

  ```kotlin
  onWrite(
      summarizeTable("lineCount", "lines", ReportCombine.count),
      summarizeTable("totalAmount", "lines", ReportCombine.sum, "amount"),
      summarizeTable("lastSpentOn", "lines", ReportCombine.max, "day"),
  )
  ```

  Checked when loaded: `table` is a table field of the type (or such a list), `column` one of its row type's columns, the combine one
  the column's kind allows, and the target derived, ungated, and of a type that holds the result -- a number for a
  sum or an average (an integer only for a count, or a sum or the least or greatest of whole numbers), a day for a
  day's least or greatest, a plain string for text's. No table, a table that does not fit its columns, or bytes it
  cannot read clear the target; it reads only a file the writer may (`DataTables.summaryRead`: a linked one for the
  system), in the form's client. A total of decimals is rounded to its cells' places. The target checks are shared
  with `computeValue` (`derivedTargetProblem`). **Grouped, or of some rows** (issue #1957): `summarizeTable(target, table,
  combine, column, groupBy = "category")` stores a map from each value of a text or choice column to its group's summary
  in a derived `mapOfValues { ... }` field; `where = "receipt && amount > 10"` sums up only the rows a condition in the
  expression language comes out true for (checked at load to read only the table's columns). Both: `TableSummarySpec`
  in the kernel. A form being edited shows each target read-only following the grid
  (issue #1956): the usages read in the browser from the served schema (`tableSummaryUsages`, its setting names `STF`
  now in the kernel) and worked out by the code a save runs (`TableSummaryUsage.valueOf`); shown, never sent.
  <!-- Theme: #DTABL -->
- **When a condition became true: `stampWhen`** (issue #2032, `schema/StampWhen.kt`) is the third kind. It stores the
  time a condition over the data turned true in a derived date-time (`dateTime()`), keeps it while the condition stays
  true, and clears it when it does not, so turning it on again stamps the new time:

  ```kotlin
  property("released", "Whether it is released.") { type = SCT.boolean }
  property("releasedAt", "When it was last released; stamped, not supplied.") {
      dateTime()
      derived = true
  }
  onWrite(stampWhen("releasedAt", "released"))
  ```

  The condition is true only when it comes out `true` exactly. The time is the context's (`KdrCxt.now`), to the
  millisecond. "Kept" means the entry's **stored** value before the write, which every write function is handed
  (`SchWriteFunction.onWrite`'s `stored`, null for a create or an import): never what the caller sent, so a form that
  leaves the stamp out, or a program that sends another, changes nothing. Only the write that **makes** the condition true
  sets the time (issue #2177): where the entry was true already with no time stored, as on one older than the stamp, an
  edit leaves it blank, and a recompute, which passes the stored data as both, never sets one. "Already" is judged on
  `stored.computedNow`, the stored data with the functions before this one run over it, so a corrected formula is no
  event. Checked when loaded as `computeValue` is; the target must be a date-time, and the condition may not read a
  `g-writers` list, which a write adds to only after its functions have run.
- **A user named by the server: `assignUser`** (issue #2050, `user/AssignUser.kt`) is the fourth kind. It fills a user
  field (`gedra-user`) with, of the active users of the form's client holding the field's resolved `g-userLabels`, the one
  with the fewest steps still waiting on them across the client's forms (`GedraDataService.openAssignedSteps`, a count
  over the states cache), ties to the lowest user id, while an optional condition (`when`) comes out `true` exactly:

  ```kotlin
  property("region", "The region that handles it.", required = true) { option("northwest"); option("southwest") }
  property("adjuster", "Who adjusts it.") { user("adjuster", $$"region-${region}") }
  property("autoAssign", "Whether the region's least-loaded adjuster is named.") { type = SCT.boolean }
  onWrite(assignUser("adjuster", condition = "autoAssign"))
  ```

  It picks when the field names someone who no longer qualifies (the region changed), or is empty on a new entry or on
  a save changing what it reads (the condition's fields, the labels' template fields): the entry routed, or routed again.
  Nobody qualifying leaves it empty. It keeps a user who still qualifies and one the caller names on that save (the save's
  user check judges them), leaves an empty field empty on any other save (a step given back stays with the pool), and
  does nothing on a save that changes no field a caller supplies (`g-derived` ones aside), so a recompute never
  reassigns. The target is **not** `g-derived`, since a manager may still name someone by hand: it must be a single
  user field, ungated by `g-visibleWhen`, and not in the type's `g-primaryKey`. Each change it makes is recorded in
  `KdrCxt.locals` (`AUSR.pickedLocal`, consumed by the change it matches), so `UserFieldUsers.check` does not refuse a
  member's save for the server's choice, while whom it names is still held to the field's rule. Nothing reassigns a
  user disabled, or stripped of a label, until the form is saved again, and forms routed in a quick burst may all go
  to one user, since the count is the states cache's.
- **Published typed**: each kind's settings type and the `kdr.fn.WriteFunction` union over them are in the catalog, and
  the meta-schema types `g-onWrite`'s items with it; workflow function lists are typed the same way
  (`kdr.fn.WorkflowFunction`, `kdr.fn.WorkflowTaskFunction`).

## Presentation hints (read-only display)

A type or field may declare **how a read-only surface should display it** (issue #540) — advisory only, with
**no effect on validation**. Set it with `presentation = <a PRES value>` in the build block, and read it back
off `SchType.presentation`:

- `PRES.status` — a verdict field, coloured by its `PSTAT` value (`ok`/`info`/`warning`/`error`).
- `PRES.table` — a **type** whose array is rendered as a table (its properties the columns, one row per element).
- `PRES.identifier` — a value shown monospaced (an id, hash, path, env-var name).
- `PRES.detail` — on a **property** that is an array of objects, inside a `table`-rendered row: render that
  array as its own labelled sub-table on a full-width row *beneath* the main row (master-detail), rather than
  as an inline cell. For a heavy nested array (a database table's `columns`) that would otherwise force the row
  very wide. Ignored on a property that is not a structured array.

```kotlin
type("BootCheckInfo") {
    type = SCT.kObject
    presentation = PRES.table                                    // a list of these renders as a table
    property("name", "The check's name.", required = true) { presentation = PRES.identifier }
    property("status", "The verdict.", required = true) { presentation = PRES.status }
}
```

The point is that an endpoint declares how it wants to be read *beside its schema*, so a diagnostic page
follows the schema (the frontend's `SchemaForm` read-only path and its operator pages honor these) rather than
being hand-coded per endpoint and drifting when a field is renamed. A renderer that does not recognize a value
falls back to ordinary rendering, and the validator never consults it — an endpoint declaring a hint still
validates exactly as before.

## Layouts: `g-layout` (issues #584, #585)
<!-- Themes: #NARRW, #TPLPS -->

A type may carry a **field layout** — how a friendly form renders its fields — under the custom `g-layout`
keyword. (Always qualify it: the *task* layout, `WfLayout` on a workflow task, orders the traits within a task and
is a placeholder until how a task arranges its traits is designed. Today a type has at most one field layout;
selectors — which already choose a task's display (#788) — are to come down here too, choosing among several.)
It is the one KDR keyword that is **never read into `SchType`**: a layout varies by surface, not by validity,
so it is read out by its own kernel function into a `SchLayout` held **beside** the compiled types
(`KdrSchemaStore.layouts`, keyed by qualified type name), stripped from the served schema
(`KdrSchemaStore.servedDefs`, what the catalog and the workflow view hand out), and delivered out-of-band. The
wire schema stays documentation-grade; the parser ignores the key.

Declare it with the `layout { }` builder inside a `type("X") { ... }` block or a trait's data block:

```kotlin
type("Questionnaire") {
    type = SCT.kObject
    property("topic", "What this is about.")
    property("hasIssue", "Whether a problem was flagged.") { type = SCT.boolean }
    layout(fragmentFileId = "acme") {
        field("topic", label = "Topic", description = "Pick the subject.")
        field("hasIssue", label = "Has issue?")
        // Form-level copy, overridable per client (issue #641). Keys are the LAYSTR vocabulary.
        string(LAYSTR.formErrorHint, "Fix the highlighted fields and try again.")
    }
}
```

which writes the block the parser reads (`SchLayoutBuilder`; the raw-map form `data[SCH.layout] = mapOf(...)`
is equivalent):

```json
"g-layout": {
  "fragmentFileId": "acme",
  "schemaFields": [
    { "field": "topic",    "label": "Topic", "description": "Pick the subject." },
    { "field": "hasIssue", "label": "Has issue?" }
  ],
  "strings": { "formErrorHint": "Fix the highlighted fields and try again." }
}
```

- **What a layout may hold is in the generated [form layouts reference](../../../docs/reference/form-layouts.md)**
  (issue #1609): every key of the block, a field entry, and a choice; the modes; the `defaultMode` options; the form
  strings and their default wording; the two template passes; how a client's layout merges; and every code the load
  refuses one with. It is made from `SL` (`blockMeanings`, `fieldMeanings`, `choiceMeanings`), `SLM`, `SLDM`, `LAYSTR`,
  and `LayoutError`, and `SchLayoutReferenceTest` fails on a key added without a meaning. What follows is what the
  reference does not say: why, and where the code is. The parser is **strict** -- a layout must never parse clean and
  render nothing -- and a block with no field list says something only with a name, an introduction, or `strings`
  (issues #1070, #1534), so a type with no field copy can still be given a heading.
- **The block's `label` is its type's name, and its `description` the introduction under it** (issues #1520, #1534) --
  the same pair a field entry has. The `label` is **one line** (a line break is refused at boot, pointing at
  `description`); a workflow form shows it as the section's heading and the `description`, Markdown, under it. For a
  trait's data type the `label` -- inline Markdown taken off, backend pulls resolved -- is the trait's name wherever
  one is shown to a person: the forms listing's Contains column, a form's trait choice and entry headers, a lock's
  refusal, Design View. With none the data type's `title` names it, then its id humanized -- a rooted id's local part
  (`traitNameOf`, `traitDisplayName`, `branchDisplayName` in `base:kernel`). A `label` still holding a template block --
  a frontend `${…}`, or a backend pull that did not resolve -- names nothing, so the title does. An entry type's own
  title is never read for a name. A blank `label`, or heading marks alone, is no heading either: a workflow form's
  section then shows the trait's name (issue #1541). Declare both with
  `layout(label = "Site visit", description = "Tell us what you saw.") { … }`.
- **Field order and membership** (`mode`, issue #777): set via `layout(mode = SchLayoutMode.…) { … }`. The kernel
  decides the order in `orderedFieldNames(type, layout)` (`SchFormPlan.kt`) -- the render loop calls it and applies its
  gates on top, so the same rule is JVM-testable and browser-run -- and `authoritativeLayoutProblems` holds an
  authoritative list to every required, non-derived property.
  **Why a mode (issue #834):** two kinds of author. A *form author* lives with the schema's defaults and tweaks
  copy or order (`overlay`/`reorder`); an *application builder* treats the field layout as the source of truth
  for every GUI decision (`authoritative`). For the latter, repeating the schema — listing every field, even in
  the schema's own order — is **intended**, not redundancy to remove. Guidance, not a rule: a change that does
  not alter the schema's API semantics (order, copy) belongs in the field layout rather than a schema overlay.
- **Default handling** (`defaultMode`, issue #709): `field(..., defaultMode = SLDM.offer)`. It is about the *field*,
  not where the value came from, so it never names `prefill`: a `prefillData` default is the first source, not the
  only one.
- **What a list's entries are called** (`entryLabel`, issue #1714): `field(name, entryLabel = $$"Co-speaker ${n}")`. A
  user-facing form heads each entry by its key when it is keyed, else by its branch's name when it is an element of a
  union (the edit form's sections, by trait), else by this, else by the home copy's `formEntries.label` ("Entry
  ${n}", `HFRAG.defaultEntryLabel`) -- never `[0]`, which only the endpoint catalog shows, since it names failures by
  path (`elementRowHeader`, `entryHeading` in the webapp). It is the
  layout's, not the schema's, because what an entry is called varies by form. It is checked at load to say only
  `${n}`, and to be on a list of entries (`entryLabelProblems`), not a list of choices, which a form draws as one control.
- **A list drawn as a grid** (`listAs`, issue #1953): `field(name, listAs = SLLA.grid)`. A user-facing form edits the
  list as the data grid, a row per entry, its rows the form's own data, and reads it as a table with a summary footer;
  unset (or `SLLA.entries`), it draws an entry per section. Opt-in, so a list never changes look because it qualifies.
  Checked at load (`listAsProblems`): `grid` only on a list whose items a table's row type could be
  (`gridListProblem`: declared plain fields, no nested object, list, file, or gated field), and not beside an
  `entryLabel`. See `docs/design/data-tables.md`.
- **A description for reading** (`readDescription`, issue #1876): `field(name, readDescription = "Their best guess.")`.
  Where a form is read rather than filled in (an approval's traits, a form's info page), the webapp shows it in place of
  the `description`, which is entry help; unset, a field being read shows no description unless nobody enters it
  (`describesValue`: `g-derived` or `g-counter`). Copy like the rest (`SL.fieldCopyKeys`): a template checked at load,
  and a `%{@t(...)}` pull resolved at delivery.
- **Form requirements** (`required`, `choices`, issue #1022): what *this form* asks for beyond the schema --
  `field(name, required = true)`, and `field(name, choices = listOf(SchLayoutChoice("park", "Outdoors"), …))`, a
  **restated** list of the schema's choices (which, in what order, with the form's labels). They never change what
  data is valid: they are checked by one kernel rule, `formRequirementFailures` (`SchFormRules.kt`), on a
  workflow's save, in its task status and on the page, and never by a general data edit. **A workflow does not
  alter schema** -- this is how a workflow asks for a field or offers fewer choices, through its `types`
  alteration's `g-layout`. They apply on top of the schema's conditionals: `required` is ignored while the
  schema's `if`/`then`/`else` withdraws the field, and the form offers only the choices the schema currently offers
  (`offeredChoices`, the one place the two lists meet). `required` only adds (`false` is refused); `choices` must
  name values the schema offers, on a field with a closed list; and a field nobody could always fill in (derived,
  or gated by `g-visibleWhen`) may not be required -- all checked at load. A workflow entry replaces the shared
  entry for that field whole, so restate its copy beside a requirement.
- **Form-level strings** (`strings`, issue #641): declared with `string(LAYSTR.key, "...")`. The default wording is
  `LAYSTR`'s own constants (`defaultSaveHint`, ...), which the webapp's pages read (issue #1609), so a layout carries
  only overrides and the reference prints the defaults the pages show.
- Only a **named type's own top-level** `g-layout` is collected. One nested on an inline sub-object is
  **refused** at boot (pull the sub-object out as a named type), not ignored.
- **Boot check** (`checkLayouts`): a layout naming a field its type does not declare, or sitting on a union or
  array type, refuses the boot. A client that narrows a type inherits the base layout by reference and has it
  **pruned** to the properties it kept — a sanctioned narrowing never fails the boot.
- A client may overlay a type's `g-layout` freely: it is in the narrowing allowlist as a presentation key, and the
  alteration merges with the inherited layout by field (issue #985), as the reference describes. The rule is
  `layoutMergeSpec`, applied by the general declared merger in `common/overlay/OverlayMerge.kt`;
  `schemaTypeMergeSpec` is the whole of how an alteration applies. A layout a client writes that would fail the boot
  check, or whose merge refuses an entry, is dropped instead -- see *A client's own definitions* below.
- **`properties` in an alteration** is the restated set by default (`{}` keeps a property, an unmentioned one is
  dropped). An alteration may say `"g-merge": { "properties": "merge" }` to merge instead: it names only the
  properties it changes (`{}` keeps one, `null` removes one) and inherits the rest, including any the base gains
  later. `g-merge` is a directive read by the merge, never part of the type; a choice a part does not offer refuses
  the alteration, and a `g-merge` anywhere but the top of a client's alteration of a global type — a global type,
  a client's own type, a nested part — does nothing and is refused like any misplaced keyword. Either way the
  narrowing check judges the merged result.

**Substitution -- two passes, by prefix (issues #586, #587, #605)**, as the reference describes: the backend
`%{@t("…")}` pull is resolved at delivery by `MarkdownFragmentService.backendPass` (the mechanism task labels use), and
the frontend `${…}` at render. The boot checks are `layoutTemplateProblems` and `SchemaService.checkLayouts`; whether a
literal pull resolves is `SchemaService.checkLayoutPulls`, run from `LayoutCheckService`, which holds the fragment
registry the schema service cannot reach (issue #620). A field-data `${…}` is not boot-checked (it is dynamic): an
unresolvable one renders as written with a `[kdr]` console warning, and a computed pull left to delivery degrades to
the copy as written with a `[schema]` warning.

**Delivery (issues #585, #835).** Both friendly surfaces carry a `fieldLayouts` map beside their `$defs` —
the endpoint catalog under `EI.fieldLayouts`, the workflow view under `WVF.fieldLayouts` — built by one call,
`KdrSchemaStore.layoutsFor(closure)`: `{ typeName → g-layout block }` for exactly the types the served
closure carries that declare one (a type with none has **no entry**), each re-serialized from the store's model
(`SchLayout.toJsonMap()`), so a narrowed client's page receives the pruned form. The frontend reads it with the
kernel's `parseDeliveredLayouts` (the same strict parser the boot ran) into `Catalog.fieldLayouts` and
`WorkflowView.fieldLayouts`, joined to a type by its qualified name; a workflow trait carries its own under
`WfTraitView.fieldLayout`, and a form takes the map as `FormOpts.fieldLayouts` / `SchemaFormProps.fieldLayouts`.
Outside the schema package the delivered form is always named `fieldLayout(s)`, so a search finds exactly it —
not the task layout (`WfTask.layout`), a page layout, or prose.

## Extensions: a named type as another plus a delta (`g-extends`, issue #990)
<!-- Theme: #NARRW -->

A **new** named type may be declared as an extension of another, instead of being written out in full or composed
by a `$ref` property: `type("Wide") { extends("kdr.B"); property("extra", "…") }`, which writes
`"g-extends": "kdr.B"` at the top of the `$defs` entry (a bare name resolves in the builder's namespace).

- **Resolved before parsing** (`resolveExtensions`, `SchExtends.kt`), by #985's merger with `extensionMergeSpec`:
  **`properties` merges by default** -- a named property is added or replaces the base's whole, `{}` keeps it, `null`
  removes it, and an unnamed one is the base's, including any the base gains later; `"g-merge": { "properties":
  "restate" }` states the whole set instead. `g-layout` merges by field, as an alteration's does; every other key
  replaces (so a `required` the extension writes replaces the base's).
- **A new name, so no narrowing check**: nothing that refers to the base sees the extension, and it may widen. It is
  checked as an ordinary type once resolved, and a trait uses it like any named type (`dataType = "client.acme.Wide"`).
- **A client's view of the base**: a client's extension resolves on the client's composed document, after its
  alterations, so it extends the base as this client has it. A component's (global) extension resolves on the global
  document, before the global repair and parse -- **once**, so it does not follow a client's alteration of its base:
  a client that narrows `kdr.B` leaves a global `kdr.A` extending it accepting what was narrowed away, unless the
  client alters `kdr.A` too.
- **Design View's shared editor refuses an extension** (`DesignRefusal.extendsType`): its stored entry is only the
  delta, so the fields it inherits are not there to edit. It is changed through its configuration, where writing
  the delta's own `g-layout` merges with the base's by field.
- **The served schema carries the resolved type**; `g-extends` and `g-merge` never reach `SchType` or a reader.
- **Refused**: an unknown base, a base that is itself an extension (no chains), a base that is not an object type, a
  merge choice the spec does not offer, `g-extends` anywhere but the top of a new named type (an alteration keeps the
  name it alters, so it cannot extend), and an extension of a type its **own** configuration also alters (another of
  the client's configurations altering it is fine). Strict outside production for source config and in unit tests
  for stored config; otherwise the extension is dropped and reported, as any client definition fault is.

**A `$ref` takes its type whole.** A schema key beside a `$ref` -- `properties`, `type`, `maxLength` -- used to parse
clean and do nothing; it is now refused at all three sites (a property, an array's `items`, a union branch), naming
the key and pointing to `g-extends`. What may stand beside a `$ref` is what the site reads about its own use: a
`description` and `title` anywhere, and on a property `g-optionalContents`, `g-presentation` and `g-visibleWhen`
(plus `$comment`, and off-contract `_`/`$` annotations).

## The schema for schema (issue #1056)

Each keyword this layer reads has one statement of its shape: its entry in `SchStdKeywords` (the standard keywords
we interpret) or `SchGKeywords` (our own), as **data** -- a `SchShapeForm`: a flag, text, one of some values, a
number, a list of something, a schema node, a map of nodes, either of two. Three things read it:

- **the parser**, which refuses a value that is not of its keyword's shape, and the repair of a client's stored
  definitions, which drops it;
- **the walk**, `SchMetaSchema.structureFailures(body)`, which reports *every* fault of shape in a schema body at
  once, each at the path of the keyword at fault -- where the parser stops at the first. A write of client
  configuration is held to it, and so is any `schemaDocument()` field, before the body is parsed;
- **the document**, `SchMetaSchema.defs` / `.nodeType`: the same shapes written in our own dialect as one open type,
  `kdr.meta.SchemaNode`, served at `GET /schema/metaSchema` -- for a reader, a test, or an editor's form.
- **the reference**, `schemaDialectMarkdown()`: the same tables written for a person -- each keyword's shape and
  its one-line meaning (`SchStdKeywords.meanings`, `SchGKeywords.meanings`) -- served to anyone as the "Schema
  dialect" document and committed as [`docs/reference/schema-dialect.md`](../../../docs/reference/schema-dialect.md).
  A keyword added to a table needs a meaning too; `SchMetaSchemaTest` fails without one. A changed table or meaning
  changes the committed copy, so rewrite it with `./gradlew :launch:refDocsDump` (`check` fails until you do).

```kotlin
val body = mapOf(
    SCH.type to SCT.kObject,
    SCH.properties to mapOf("cost" to mapOf(SCH.type to "strng")),
    SCH.required to "cost",
)
val faults = SchMetaSchema.structureFailures(body).map { it.path }   // [properties.cost.type, required]
val byDocument = validate(SchMetaSchema.nodeType, body).map { it.path } // the same two, from the document
```

**Adding a keyword is adding it to its table** -- the walk, the document and the endpoint follow, and
`SchMetaSchemaTest` holds them to the parser (each fault fixture is refused by all three) while
`SampleInvariantsTest` (sample module) holds them to the repository (every type any component or sample client
declares passes).

What our dialect cannot say about a schema node, the document does not state; `SchMetaSchema.notStated` lists it,
generated from the same tables, and the walk enforces it. Neither is validity: what a body may still get wrong once
every shape is right stays the parser's and the load's (`SchMetaSchema.notChecked`). The reference prints both lists
(*Rules the shapes do not state*, *What a shape does not decide*).

## A client's own definitions: dropped, not refused (issue #841)
<!-- Theme: #CFGFG -->

The boot checks above refuse the boot for a fault in a **component's** schema -- outside production; in production
the same repair runs on the global document and the fault is dropped, as every source-config check degrades there
(`KDR_GEDRA_CONFIG_CHECK`). A document that will not *compile* still refuses everywhere. A fault in a **client's** own
definitions — the types its config declares or alters, which may be stored in the database — costs only itself:
as the client's variant is built (at boot and on a reload alike), the smallest faulty piece is dropped, logged,
and recorded on the client (`ClientConfigIssues`). Whether that forgives or refuses is the holding config's check
mode: stored config is forgiven everywhere but `unit` (`KDR_STORED_CONFIG_CHECK`), source config refuses outside
`prod` (`KDR_GEDRA_CONFIG_CHECK`).

| fault | what is dropped |
|---|---|
| unregistered `g-optionsSource`, or one beside `options` | the keyword (the field takes free input, or keeps its options) |
| bad `g-visibleWhen`, or one on a required property | the keyword (the field shows for everyone) |
| a `g-errors` message that cannot render, or an unknown code | that message |
| a standard keyword of the wrong shape (`type: "strng"`, `required: "name"`, issue #1053) | the keyword -- or only the part at fault: a property whose schema is not an object, a `oneOf` branch that is not one, a `required` entry that is not a name. For most that is how it was already read, so the definition validates as it did; a bound that is not a number, a non-text `$ref`, or a non-type beside `g-options` used to stop the whole type compiling and now costs only the keyword |
| a client-written `g-layout` that fails the layout check | that layout |
| a type that will not compile (an unresolvable `$ref`) | that type change -- and a trait whose type it was, which then leaves the client's supported set |
| a client cfact redeclaring a global one, or declared twice | that declaration |

The repair runs on the **raw** definitions (`repairTypeDef`, `ClientSchemaRepair.kt`) with the boot checks' own
helpers, so the later whole-document checks find nothing left in the client's variant.

## Comments: `$comment` (issue #1135)

`$comment` is JSON Schema's note for maintainers, and here it is **kept wherever it is accepted**. It is a reserved
keyword, not an off-contract annotation like `$note`, which a request drops and stored input refuses (see
`reservedSchemaKeys`). It is accepted:

- on any schema node: the parser reads past it, and a stored schema keeps it;
- on a `g-layout` block and a `schemaFields` entry -- `layout(comment = ...) { field(..., comment = ...) }` -- kept
  in the authored block and never read into `SchLayout`, so it is stored but never delivered to a page;
- on an object type that declares it with `commentProperty()`: today a workflow, a task, an eligibility test and a
  report (`WfDefBuilder.comment`, `WfTaskBuilder.comment`, `eligibility(..., comment = ...)`,
  `ReportBuilder.comment`), whose models carry it so that it survives being stored.

Anywhere else it is an additional property, refused with `commentRefusedMessage`, which says where a comment goes.
Declare it only on an object an author would want to explain that has no author-facing text of its own -- a
cfact's or a client's `description` already is that note.

## Validation & coercion

Parse the built `$defs` map into resolved types, then validate/coerce data:

```kotlin
val types = parseSchemaTypes(defs, existingTypes = emptyMap()) // resolves $refs; unknown -> KdrException
val type  = types["abc.people.Person"]!!
val failures: List<SchFailure> = validate(type, data)          // collects ALL failures, no transform
val result: SchResult          = coerceAndValidate(type, data) // .value (coerced) + .failures; input never mutated
```

Where a malformed document is expected, not a fault -- a client's own definitions, an editor -- read it as a report
rather than catching the throw (issue #909): `analyzeSchemaTypes(defs, existingTypes)` returns `.types`, or null
with `.problems` holding the first fault, coded (`SchemaError`) and located at its place in the document
(`acme.Q.properties.topic.items`; a `pattern` fault adds its offset). The message is the throwing form's, word for
word. `SchGKeywords.problem` and `refusedKeywordProblem` return the same `Problem`.

Layouts and narrowing report the same way: `parseSchLayoutResult` / `parseTypeLayout` collect every problem with a
`g-layout` block, and the boot checks (`layoutFieldProblems`, `layoutTemplateProblems`, `layoutPullProblems`,
`layoutBackendBlockProblems`, `narrowingProblems`) return `Problem`s coded by `LayoutError` / `NarrowingError`,
located within the block (`schemaFields[2].hint`, plus the template offset) or the type
(`acme.Q.properties.kind.g-options`). Their messages are unchanged; a caller joining them reads `.message`.

`allowCoerce` (a KDR keyword, so `g-allowCoerce` on the wire; default **true** for numeric,
**boolean** and date-format types, **false** otherwise — see `coercesByDefault`) governs coercion
of a mismatched value — and changes
validation even when no output is requested:

- number/integer strings → `Long`/`Double`; string ← any non-null (`toString`).
- boolean ← string via `parseExactBool`: a **closed** set of spellings — `true/false`, `t/f`, `yes/no`,
  `y/n`, `1/0`, `on/off`, case-insensitive — blank → null, anything else a `badValue`. Deliberately not
  `toOptBool`, which reads only the first character (so `null` and `nil` would become `false`) and exists
  for CSV.
- date-format string → `Instant`; array/object ← JSON string (`[`→`jsonArray`, else comma-split;
  `jsonMap`), then re-validated element/property-wise.
- Missing required properties with a `default` are injected (deep-cloned), not failed, those an `if`/`then`/`else`
  requires included. A **fragment** (`g-optionalContents`, an edit's data) is given none, since what it is folded into
  may hold a value. A condition reads any missing property as its `default`, required or not
  (`SchCondition.holds(type, data)`), and `withDefaults(type, data)` fills them in data that has changed since it was
  coerced, such as an entry an edit was merged into; every entry write does (issue #2087).
- A blank value that reads as absent is dropped from a whole object, and kept as null in a fragment (issue #2113): a merge
  that sends a field empty clears it, and one that leaves it out keeps the stored value.
- A `binary`-format field is exempt from all of it (see above), though `required` still applies.

A failure's code is a `SchFailCode`; the codes, what raises each, and the parameters a message for it may use are in
[validation messages](../../../docs/reference/validation-messages.md). A platform message names no field (issue #1918); an
authored one may give `${label}`, what a person calls the field (`fieldLabelOf`: the layout's label, the field's own title,
its name in words). The validator fills it with the title, or with `SchOpts.labelOf` when the caller has a form; a page
words the failure again with its own heading (`SchFailure.called`). A parse-driven `badValue` carries the parser
exception in `SchFailure.cause`.

## Casts

Don't write `as`/`@Suppress("UNCHECKED_CAST")`. Use `com.dynamicruntime.common.util`:
`toT()` (coerce to a type param; refuses null) / `toOptT()` (its nullable counterpart), `toJsonMap()` (coerce to `Map<String,Any?>`), and the null-tolerant
`toJsonMapOrEmpty()` / `toJsonListOrEmpty()` for wire values that may be absent.

## Source files

- `base/kernel/src/commonMain/.../schema/`: `SchemaConstants.kt` (SCH/SCT/SFMT), `SchTypeBuilder.kt`,
  `SchTypesBuilder.kt`, `SchParser.kt`, `SchValidator.kt`, `SchType.kt`, `SchProperty.kt`, `SchOption.kt`,
  `SchPattern.kt` (the portable `pattern` dialect), `SchGKeywords.kt` (the closed `g-` keyword list),
  `SchLayout.kt` (the `g-layout` model, its `SL` vocabulary, collect/strip/prune and the boot check)
- `base/kernel/src/commonMain/.../util/`: `CollectionUtil.kt` (`deepClone`), `ConvertUtil.kt`
  (`toT`/`toJsonMap`/`toOptStr`)
- Tests: `base/common/src/test/.../schema/SchStructureTest.kt` (the type builder and the parser among them),
  `SchValidatorTest.kt`, `SchKeywordsTest.kt`

For building HTTP endpoints on top of this layer, see the `kdr-endpoint-builder` skill.
