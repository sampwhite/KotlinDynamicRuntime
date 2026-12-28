# Code guide

## Overview

This file specifies how general approach of how we implement code. Some choices are not consistent with
standard practice and deliberately violate those standards as an experiment.

### Meta-Rules

These are general rules and not specific guidance.

* Kotlin is used as much as possible. For example, that means configuration files will not be YAML but instead
be Kotlin files using an appropriate config DSL. And in many cases, what would normally be a resources
file in other coding projects will instead be written as a Kotlin class. 
Non-disposable scripts will be written as Kotlin source code. We will try to avoid python and shell script tooling.

* We will minimize the use of reflection. That means that for serialization to/from realized
Kotlin objects, we will use explicit extraction and renderings from/into Map constructs. We will discuss
this in more detail later on. Reflection can be used to discover whether a class exists, such as
an override configuration class, but such classes should always implement an expected interface whose
methods do not require reflection to call.

* In the cases where we want to signal that a declaration should be thought of as 'internal' or 'private'
even though it is left with open visibility, we annotate it with `@KdrInternal` or `@KdrPrivate` (defined in
`base:kernel`, though their package is `com.dynamicruntime.common.annotation`). These are source-level markers only
and do not change actual visibility. They should be used sparingly and will tend to be applied when we need to make
an existing 'internal' or 'private' attribute/method accessible to other code in a way that has limited logical
implications. An example scenario is where only a unit test wants to access an attribute or method.

* This code base will use environment variables more than is typical to create variations in configuration on startup.
Each is **declared once in code** as an `EnvVarDef` value (grouped by area — see `DbEnv`, `NodeUtil`,
`LogSetup` and their neighbors — carrying its name, default, and documentation), and the read path takes a
declared def, so an undeclared variable cannot be read and the declaration is the reference. Resolution
consults the running instance's config *before* the real process environment, and under a boot role tries the
role-prefixed name (`KDR_EDGE_PORT`) before the plain one. Every declared variable is listed, by area, in
[the environment variables reference](../reference/environment-variables.md), made from the declarations. A running
node serves the ones it has read — each variable and the value it resolved to there — at the `operator` endpoint
`/operator/env/reference`, and its startup log lists every one that is set. A variable whose value must not be shown in
either is declared `sensitive`. A secret itself stays in the secrets file, never in a variable.

* Generally, we will choose to write our own code instead of using a library to implement a feature. We will still
use core libraries such as Jetty and libraries to interact with third parties such as AWS. If we do use libraries,
we will tend to use commonly used libraries that have been stable for years.

* We are not going to use Kotlin's async approach that requires yielding the current execution stack to others.
Instead, we will use traditional synchronous call patterns and use Java's virtual threads if we need to support
high-volume requests.

* Recursive functions that walk externally supplied or map/list-shaped data must carry a `depth` parameter and
fail fast once it exceeds a sane maximum, rather than risk a `StackOverflowError`. This guards against both bad
data (a self-referential `Map`/`List`, or pathologically deep input) and bad code (an accidental cycle in our
own logic) — we have found the check valuable on both counts. Pass the depth explicitly, defaulting the
top-level entry to 0, increment it at each recursive step, and throw a `KdrException` when it passes the limit.
Pick a limit well above any legitimate nesting (20–50 is typical). See `SchParser.parseNode` and `JsonUtil`
(its formatting/parsing nesting guards) for prior art.

* Behavior outside the runtime's own theme is not written into the core. When an application needs something the
core does not do, the core gains a place to plug it in or an option to switch it on, and the behavior itself is
supplied from outside the core code base -- by a component, a deployment's own code, or a client's configuration. We
do not try to anticipate every customization: when a variation turns up that the existing mechanisms cannot
express, the hook for it is added then (*on-demand customization hooks*), rather than the variation being inlined
beside the behavior it varies. Components and other injected code are discovered at startup through `ServiceLoader`
(`KdrProvider`), not by reflective scanning. [`docs/extending.md`](../extending.md) maps what can be extended today.

* Many different applications will be built from the same source code. Configuration and choice of components
will dictate what a particular application does.

* We intend, over time, to make parts of this code base cross-platform via Kotlin Multiplatform, cross-compiling
Kotlin to JavaScript/TypeScript so that logic can be shared with frontend code. This is only the start of a
broader cross-platform goal. When writing code, ask "would this be useful in the frontend?" — for
example, schema parsing and validation that a client could run with the same rules as the server. If the answer
is yes, write it with multiplatform awareness: keep it in pure Kotlin over plain data (Map, List, primitives),
avoid JVM-only constructs (`java.*`, reflection, `java.util.Date`, atomics, and similar) that would not
cross-compile, and isolate any platform-specific dependencies away from the shareable logic. The schema parser
and validator are an early example written this way.

### Constants

* Generally, literal strings are to be avoided and string constants used instead. However, there are cases
where raw string constants are acceptable. If the string is used only once or is defined as a requirement by
a third party API and is limited to a single file, then the literal string can be used directly.

* Constants can start with a lower-case letter, and we will tend to avoid all upper case constant names. 
We knowingly violate Kotlin style on this. Because a lowerCamelCase `const val` trips Kotlin's naming
inspection, every acronym Object that holds such constants is annotated with `@Suppress("ConstPropertyName")`
at the object level (one annotation covers all the constants inside it) — see the objects in
`ExceptionConstants.kt` (`EXC`, `SRC`, `ACT`) and `FMETA` in `FileMetaConstants.kt` for the pattern. Do not
suppress per-constant. A **top-level** `const val` needs no suppression: the inspection checks only constants
declared inside an object or class. If the constant is a string that is a key that is part of a schema, such as in
a JSON schema, the name of the string should match its value.

* Constant declarations will always be wrappered by a Kotlin Object whose name is an acronym of 
the topic to which the constants apply. If the string constants are used across more than one class, they will
typically be put into a separate Kotlin file that ends with the suffix `Constants.kt` and the Objects will
not be wrappered by another class or object. The acronym name will have about six characters at most (`CFACTS`,
`ENVGRP`) and will tend to be shorter for constants that are visible in more parts of the code. An exception is made for
constants that are essentially private to a class. Those can be wrappered by a single upper case letter.

* The acronym Object name is always upper-cased, and the constant is always referenced through it in a fully
qualified form, such as `EXC.badInput`. We do not statically or wildcard import the constants so that they
can be used bare. The upper-cased acronym prefix at the point of use is what signals that the value is a
constant, taking over the role that all upper case constant names would normally play.

### Enums

We lean away from Kotlin `enum` types for values that are part of the dynamically defined model — schema
choice values, configuration choices, and similar — because those are meant to be modifiable at runtime and
are better represented as the string constants described above. There is no hard rule, but we do reach for an
`enum` in specific cases:

* When an attribute has a strict, closed list of possible values and those values carry operational or state
meaning, an `enum` is appropriate. The compile-time enforcement is a feature there rather than a hindrance.

* We almost always use an `enum` for internally defined error or failure codes — a fixed set known up front
(for example, the data-validation failure codes). Note that `KdrException` deliberately does **not** follow
this rule: its `code`, `source`, and `activity` values are intentionally free-form and not confined to a known
list, so they remain plain values rather than an enum.

* State machines — such as job states or two-phase / transaction states — are a good fit for an `enum`. Unlike
the validation codes, these enums tend to get serialized. When an enum is serialized, treat its set of values
as part of a data contract that must be evolved and migrated carefully.

Enum entries follow the same lower-case-first naming as our constants (for example `ExpectedVal.array`,
`SchFailCode.missingRequired`, `LogLevel.debug`), rather than the Kotlin-conventional upper case. This trips
the enum-entry naming inspection, so the enum is annotated with `@Suppress("EnumEntryName")` at the enum-class
level. The one exception mirrors the schema-key rule above: when an entry name deliberately matches an external
or standard token, spell it as that token — for instance `HttpMethod.GET`/`POST`/`PUT`, which need no
suppression because they are already upper case.

### Extension Methods

Use them any place they might make sense, and if they are likely to be commonly used, then try to keep the method
names relatively short.

The counterweight — and it does not exist in Java, so it is easy to miss — is that an extension is **resolved
statically by the compiler from whatever is in scope**. It is not a method on the type and is not dispatched like
one. Three consequences follow, and none of them announce themselves:

* **A real member always wins, silently.** Add a `toJsonStr()` method to a class and every existing
`x.toJsonStr()` on that type quietly starts calling the member instead of the extension. No error, no ambiguity,
just different behavior. Usually that *is* what you would want; the problem is that it happens without telling you.

* **Scope level is checked before specificity.** An explicitly imported extension outranks one declared in the same
package, so a broad `Any.foo()` in scope beats a specific `MyType.foo()` — and because the broad one is applicable,
the specific one is never considered at all. Where the broad one does an unchecked cast, this compiles cleanly and
fails at run time.

* **They pollute IDE type-ahead everywhere.** An extension shows up in completion after every expression of a type
it applies to, whether or not it has been imported. Shadowing only bites on a collision; completion noise is paid
always, by everyone.

That last cost scales with how broad the receiver is, which inverts the usual instinct: `Any?` *feels* like the
cheapest receiver — it always applies, so it always works — and is the most expensive one to own. **The bar for
adding an extension rises with the breadth of its receiver, and `Any?` deserves the highest bar of all.**

**Name an `Any?` extension for the coercion, never for something an object does about itself.** `toOptStr`,
`toOptLong`, `toJsonMapOrEmpty` and `toJsonListOfMaps` only mean anything when the receiver is untyped, so no class
will ever want them as members. `toJsonMap`, `toJsonStr`, `fmt` and `toT` read like things an object does, and are
exactly the names a domain type may one day want for itself. They stay because they are used heavily, and renaming
them would be churn against a hypothetical — but they are the cautionary set, not the model.

**The admission test.** There is a small working set of calls so ingrained that a programmer never has to think
about them; those earn short names, and for those, convenience beats clarity. If you had to look it up, it does
not belong on `Any?`.

### Naming and Disambiguation

* We namespace with Kotlin packages, not with a prefix on every type. This is a deliberate break from the
prior-art `Dn`-everything convention. A type name should be as short and plain as it can be without becoming
ambiguous.

* Add a disambiguating prefix or suffix only when the bare name is a common, collision-prone word — one that
appears widely across the code and would clash with the standard library, third-party libraries, or the problem
domain. `Context`/`Cxt`, `Exception`, `Request`, `Response`, `Session`, `Type`, `Field`, and `Config` are the
usual offenders. Compound or specific names — `UserProfile`, `SchemaStore`, `InstanceConfig` — carry no "which
one?" ambiguity, so a prefix on them is just noise; leave them bare. Done right, the prefix or suffix shows up
precisely where ambiguity would otherwise arise, which makes it self-justifying rather than ceremonial.

* When a type does need disambiguating, prefer whatever reads best. A distinctive suffix can carry the load on
its own: `RequestCxt` needs no prefix because `Cxt` already sets it apart. A subsystem may use its own short
prefix for the family of types it owns — the schema layer uses `Sch` (`SchType`, `SchProperty`).

* The `Kdr` prefix is the always-available fallback. Use it for the core, cross-cutting runtime types when
nothing more specific fits — `KdrCxt`, `KdrException`, `KdrRequest`, `KdrResponse`. If you cannot find a better
disambiguator and the bare name would be ambiguous, `Kdr` is there.

### KDoc

* A name in square brackets is a **Dokka link**, not emphasis, and it must resolve. Dokka runs with
`failOnWarning` in all three convention plugins, and `./gradlew check` runs it, so a dangling `[x]` fails the gate
as a failing test does.

* Write a local variable, a parameter of another function, a placeholder, or any other name that is not a
resolvable declaration in backticks (`` `name` ``), never in brackets. For a placeholder inside a code span, write
`<name>` rather than keeping the brackets.

* KDoc in `base:kernel` must not link to a `base:common` symbol. Kernel's Dokka cannot see common, so the link
dangles; name the common class in backticks or plain text instead.

* Keep brackets that are not links out of KDoc altogether, even inside a code span. Dokka passes a code span, but
IntelliJ still reads `` `[x]` `` as a link it cannot resolve, and so does a reader; it reads the brackets in
`` between `[` and `]` `` as a link named "and". Say "in square brackets", or describe the syntax in words.

* **Kotlin block comments nest**, unlike Java's. A `/*` inside a KDoc opens a comment of its own that needs its own
`*/`, so the KDoc swallows the code after it, and the compiler reports an unclosed comment far below, with a cascade
of unresolved references. It turns up in Markdown (`a/**bold**`) and in paths (`src/*.kt`): never write `/`
directly before `*` in a comment.

### Prose in comments and documents

* **US spelling**, in comments, KDoc, and Markdown alike: *color*, *behavior*, *neighbor* (not *-our*); *initialize*,
*recognize* (not *-ise*); *traveling*, *canceled*, *labeled* (no doubled *l*); *afterward*, *toward* (no *s*); *gray*.
A word list does not prevent the slip, because it is a class of spelling rather than a set of words; search the
diff for the endings before committing.

* **The serial comma** in a list of three or more: "declares, changes, or removes", not "declares, changes or
removes".

* When a file is open for a change anyway, fix an old instance of either in it too.

### Linking a generated document

A document a running server generates (the schema dialect, the client configuration reference) has a file in the
repository at its source path, under `docs/reference/`. **Link the file, by its relative path**, never the server's
address. On GitHub the link opens the file, and in the app the same link opens the generated document. The file holds
a copy of the document between two marker lines, and below them, by hand, where the document comes from, where it is
in the app, and its address on the public reference site, `dynamicruntime.org`, so that address is written once per
document, in its file.

The copy is rewritten by `./gradlew :launch:refDocsDump`, which touches only a file whose copy changed, and
`check` fails while one is behind its generator (issue #1603). So a change to what a generator reads -- a keyword, a
fact, a slot -- is committed with the rewritten copy, and its effect on the reference shows in the diff. The copy is
there to be read and searched without a server; edit the generator, never the copy.

The reference site is still part of the documentation: each file links to the document there, as the app shows it. A
change that adds a generated document is therefore followed by a deploy to the reference site (see
[the deploy guide](../deploy/lightweight-node.md)), or the file's link reaches nothing, and one that changes a document
leaves the site behind the repository until the next deploy.

### Strings with a literal `$`

A string that holds a literal `${...}` -- common in tests of the template evaluator -- is written as a multi-dollar
literal, `$$"Your code is ${verifyCode}."`, not with every dollar escaped (`"\${verifyCode}"`). Use the prefix only
where the string holds such text: a `$` that is not followed by `{` or a name needs nothing. To keep a literal `$$`,
use a `$$$` prefix.

### Regular expressions that run in the browser

A `Regex` in `base:kernel` or `webapp` also runs in JavaScript, where Kotlin/JS compiles it in Unicode mode. That
mode refuses a bare `]` outside a character class, and reads `[^]` as "any character", so **escape every `]`**:
`\[[^\]]+\]`, not `\[[^]]+]`. The JVM accepts both, so IntelliJ calls the escapes redundant and offers to remove
them; decline. Only a test run under JS (`jsNodeTest`) catches the mistake.

### IntelliJ inspections we keep, and file size

* **"Unused" warnings stay.** They show which parts of the application are not used yet, and that signal is worth
more than a clean gutter. Do not suppress one, and do not write a test only to make something used. If an unused
declaration needs explaining, say so in its KDoc.

* **A local that names a value already in reach can be deliberate.** `val instanceConfig = cxt.instanceConfig` before
using it calls the value out. Such locals carry `@Suppress("VariableInitializerIsRedundant2")` -- the trailing `2`
is intended: it silences the inspection without IntelliJ then calling the suppression redundant. Do not inline these
in a cleanup.

* **Split a source file at about 2000 lines**, not before. The comments here are long, so a lower limit would split
files on prose rather than complexity.

### Line length

* **Wrap code, comments, KDoc, and Markdown at 140 columns.** Much older prose wraps at 120; that is within the
limit and needs no rewrapping. When wrapping a code line would distort it, leave it long.

* **Repair long lines only where a change is being made anyway.** In a method a commit changes, wrap that method's
lines over 140; in a comment block it changes, rewrap that block. Leave every other long line alone, and never make a
commit that only rewraps: the noise in the history hides where code came from, because blame then names the rewrap.

### Endpoints that are not the application: `fixture` and `demo`
<!-- Theme: #ENVAT -->

Some endpoints exist so a capability can be *exercised* or *shown*, not used. They get one of two section
roots, chosen by **purpose** — the question is who the endpoint is for, not how it is gated:

* **`fixture`** — it exists so something can be **exercised**: by an automated test, or by a developer driving
it by hand. `/fixture/becomeUser`, `/fixture/clock`, `/fixture/schema/complex`. A fixture is never shown to a
client, so every one is gated — `forTestingOnly`, or a module that loads only in developer environments. A
`forTestingOnly` one exists only on a test instance, and there only for a caller with env auth (issue #1149): a
caller without it takes no advantage of the node being a test instance.

* **`demo`** — it exists so a **person** can see the capability work, and it may be deliberately enabled for a
client as a showcase. `/demo/file/upload`, `/demo/schema/sample`. That possibility is the whole reason the two
are separate, and it sets a bar: a demo is groomed. Honest verbs, real descriptions, coherent schema — the
things you would want a client to read.

Three rules follow, and each of them was learned by getting it wrong first:

* **The verb must be true.** `/gedra/entries/save` saved nothing (#255). A reader takes the verb on trust, and
in a demo a client does too. Name what it actually does: `fillOut`, `echo`.

* **Never take a name the real thing will want.** `gedra` is going to be a real entity and `file` is an
obvious section for real file endpoints, so a fixture holding either is a collision waiting for the day
somebody has to move one under time pressure. The root prefix removes the whole class of problem: a fixture
lives at `/fixture/gedra/...`, leaving `gedra` free.

* **The root is not the gate, and must not be relied on as one.** Keeping a fixture out of production is
`forTestingOnly` and `isLoaded`; the root only keeps it out of a reader's head as a real endpoint. Nothing
should ever be absent from production *because* of its name — that is what the earlier `test` root implied,
and it described the gate rather than the purpose, which is why `/test/simulatedEmails` (a developer
affordance the shipped frontend reads) ended up filed as a test.

### Schema

We will be defining JSON schema for anything where such a choice might make sense. Not only will we define
schema for endpoints, we will define schema for all configuration files as well. And these configuration files
may be fairly complex defining clients or data processing rules. Note, in some cases, we will
write functions in Kotlin to dynamically generate schema and configuration from patterns. When this
is fully mature, we should have two levels of schema and configuration in some places. The higher level
will be more conceptual and simpler, the schema it derives will be more detailed and allow for complete specifity.

Schema will be used to completely define endpoints, including the HTTP method and relative context path. It
will also dictate general security rules for access. The root context path for the endpoints will be 
dictated by environment variable configuration.

We will create Kotlin configuration builders for both the JSON schema and for the configuration data that
is written against the schemas. The builders will tend not to be complete, allowing some adhoc extra options
that are put into a free form Map instead of defined as a variable in a Kotlin class.

One of the early projects for this code is to create a JSON schema parser from scratch. This parser will be followed,
in some cases, by a linking and augmentation step where additional JSON schema is generated and linkage
between schemas is validated. This second phase execution will be an evaluation of all the relevantly defined 
JSON schema as a whole. The same will be true for complex application configuration data.

Besides using "$ref" constructs to do linkage, we also allow overrides. For configuration such as a UiBlock these
are recursive map merges, with arrays merged by a declared key. A schema overlay is shallower, and how each part of
it merges is **declared** rather than inferred (the general merger in `OverlayMerge.kt`, issue #985; a schema type's
rules are `schemaTypeMergeSpec`): a key of the type it names replaces the base's; `properties` is the set the overlay
names, an empty property body inheriting the base's -- unless the overlay asks to merge them with `g-merge`; and the
field layout, `g-layout`, is a resource of its own, merged with the base's by field. Nothing reaches further into a
type than that, so an interior structure a client may want to change is pulled out as a named type and referenced
by `$ref`, which lets it be overlaid directly.

A schema says what data *is*; how a form presents it belongs in a **field layout** (`g-layout`), kept beside the
schema rather than inside it. A change that does not alter a schema's API semantics -- field order, copy --
belongs in the field layout, though reordering properties in a schema overlay still works (property order is the
payload order and the default presentation order). Field layouts have a `mode` because two kinds of author use
them: a form author who lives with the schema's defaults and tweaks copy or order (`overlay`), and an application
builder who treats the layout as the source of truth for every GUI decision (`authoritative`). For the second,
repeating what the schema already says, such as listing every field in the schema's own order, is intended, not
redundancy to remove; the boot's completeness check keeps it safe as the schema changes. Always say *field*
layout or *task* layout: the task layout (`WfLayout`, the order of traits within a workflow task) is a different
thing, and a placeholder until how a task arranges its traits is designed. Selectors, which already choose a
task's display, are to come down to field layouts too, choosing which one applies; today a type has at most one.

### Adding a schema keyword or a configuration slot
<!-- Theme: #SLTKW -->

A `g-` keyword is declared in `SchGKeywords`, and a configuration slot in the core config traits (`coreConfigTraits`)
and in the kernel's `CCT.slotRules`, one line saying what an entry is called, its key field, and how one stands over
another, which the code layer, a stored override, and a sandbox's report read. Several places must then be told of it, and tests fail until each is (issue #1854),
each naming the keyword or slot and the place:

- **What the assistant is taught** (`AssistantTaughtTest`): named in its prompt or a row of the Making changes guide,
  written by one of its tools, or not taught, with why.
- **The traits editor** (`TraitDesignTest`, a keyword): it maps the field to a kind or refuses it (`fieldKindOf`), keeps
  it as written through a save, or is never on a field the editor designs.
- **The bundle editor** (`BundleEditorTest`, a slot): placed in `editorSlotOrder` and named by `editorSlotLabel`.
- **The slot plumbing and the overview** (`ConfigSlotGuardsTest`, a slot): stood over by key (`ConfigKeys`, its cut,
  `CodeOverrides`, the code layer's replacements) or listed as not, copied whole into a sandbox, named by kind when a
  sandbox overlay repeats it, and named on the what-a-client-is page.

The generated references follow by themselves: `check` fails until `./gradlew :launch:refDocsDump` rewrites them.

### Relaxed validation and coercion is the default
<!-- Theme: #CFGFG -->

When a schema processes an incoming value, we lean toward **accepting and cleaning it** rather than refusing it
on a technicality. Concretely, this shows up as several defaults that all point the same way: numeric, boolean
and date-format fields coerce from strings unless told not to (`g-allowCoerce`); a blank or whitespace-only
value reads as *absent* rather than as a validation error (`g-emptyIsAbsent`), so an empty query parameter or
an empty spreadsheet cell is "not supplied" rather than a `400`; and a plain string input field trims its edge
whitespace by default before its own length/pattern/option checks see it (`g-outerWhitespace`, issue #765).
None of this is blanket leniency -- strings, arrays and objects that already have a faithful spelling on a
transport stay strict, and where an exact value is the point (a password, a code) a field opts out. But the
resting posture is forgiving.

There are several reasons we choose this, and they compound:

* **Some transports carry only text.** A query string and a form encoding have no way to spell `5` or `true`
  as anything but a string, so without coercion those parameters could not be supplied at all. The rule for
  what coerces is "could this value only ever arrive as text?"
* **Spreadsheet and CSV ingestion is a planned direction.** CSV data is almost entirely raw, untyped strings,
  often with stray whitespace and empty cells standing in for "no value". A little coercion and trimming in the
  schema turns a wall of strings into typed, usable values with far less special-casing in the endpoints and
  handlers that consume them -- the cleaning happens once, at the edge, instead of being repeated everywhere
  the data is read.
* **Script evaluation feeds the same engine.** Values produced by our in-string script evaluations flow into
  the schema conversion and validation engine as their outcomes. Building a little forgiveness into how those
  outputs are processed keeps a script from having to produce byte-perfect typed values for the schema to
  accept them, which is a poor fit for a small expression language whose natural output is often text.
* **It keeps friction off the common case.** Trimming ordinary free-text input and treating blanks as absent
  removes a class of "your form is fine but the whitespace isn't" rejections that help no one, and lets the
  handler receive a value it does not have to re-clean.

One deliberate asymmetry is worth stating, because it is easy to mistake for inconsistency: we are relaxed
about **the values flowing through** a schema, but **strict about our own schema-authoring keywords**. The `g-`
keywords are ours, so their list is closed (`SchGKeywords`, issue #822): a `g-` key that is not one of them is
refused by name, and so is one of ours whose value has the wrong shape. The standard keywords this layer reads are
held to their shape in the same way (`SchStdKeywords`, issue #1053), a few that would imply behavior we do not have
are refused rather than ignored, and `pattern` is restricted to the syntax the JVM and the browser read alike
(`SchPattern`), because the same validator runs in both. Any other key is the document's own, and left alone.
That kind of mistake is otherwise *silent*: the schema looks like it says something and quietly does not. Where the
refusal lands follows the configuration rule: in source code it fails the boot (outside production); in a client's
stored schema it is refused at write, and at load the one keyword is dropped and reported. Leniency is for the data;
fail-fast is for the schema author. The `kdr-schema-builder` skill lists what is refused, and the pattern dialect.

If schema is ever exported for third-party tooling, our constructs would be emitted as their JSON Schema equivalents
(`g-options` as `enum`), per `SCH.gPrefix`. Nothing consumes an export today, so none of that is built; see
[When schema is exported for third-party tooling](deferred-work.md#when-schema-is-exported-for-third-party-tooling).

**The accepted downside.** Relaxed coercion and validation will sometimes let data into the system that
tighter, stricter rules would have caught and rejected -- a value that was malformed in a way we chose to
clean past rather than refuse. We accept that risk knowingly. The cost of the occasional too-forgiving
acceptance is judged smaller than the cost of a system that is brittle to paste artifacts, empty cells, and
the untyped reality of the spreadsheet and script inputs we intend to feed it. Where a particular field cannot
afford that trade -- a credential, an identifier, anything where a wrong-but-plausible value is dangerous --
that field tightens itself explicitly (`g-outerWhitespace: "reject"` / `"keep"`, an explicit `g-allowCoerce:
false`, a `pattern` or a bounded option list), and the relaxed default steps aside for it.

### Whether to put logic in the frontend or backend

In many cases when designing an SDUI-style implementation, you need to decide whether the logic for how the UI
is shown belongs in the backend or the frontend. The choice is case-by-case, so here are some considerations to
help make it.

* Frontend is usually better, but only if the logic is somewhat generic and data-driven. So rules to drive
  conditional display and template-string evaluation should generally be done on the frontend if possible --
  especially when the logic reuses kernel code the backend also runs (the schema validator, the cfact
  predicate, template evaluation), so the two cannot disagree by construction. Frontend logic also lets debug
  functionality modify the inputs and immediately see the outcome, which is relevant once we start previewing
  potential changes to client configuration or workflow UIs.
* Backend should be used if it dramatically reduces the number of things the frontend needs to work with. For
  example, if the frontend needs to refer to some schema to drive its UI, the backend should filter the schema
  down to what it actually needs.
* Backend should do it if the logic is somewhat involved. For example, the backend should do workflow schema
  overlays, not the frontend.
* Backend should do it if it is something it already must do. Client schema overlays would be an example of
  this.
* Backend should do it if the rendering state is computed fresh on each call and can greatly vary based on data
  or state. This means tables with a greatly varying number of columns dictated by configuration should usually
  have their column state calculated by the backend. But if the table presentation has only a column or two
  that vary, then frontend logic can be used to control the variance.
* Security splits the decision, and the split matters: frontend logic must never *be* the security boundary. If
  the concern is **disclosure** -- data the caller should not receive at all -- the backend must resolve it so
  the excluded data never reaches the frontend (an anonymous user watching network calls must not be sent the
  full menu an admin would see, even though the frontend would hide it). If the concern is only **decluttering**
  data the caller may already have, the frontend may hide it, but the backend still enforces the real rule
  regardless of what the client draws (an admin-only input field can be hidden on the frontend while the handler
  still rejects it from anyone who forges it). For the same reason, prefer backend string substitutions for
  client-specific strings you do not want to make generally available.

### Rendering a value: two questions before reaching for `toString`

`toString` is Kotlin's answer to "make this readable". It is rarely ours, and the two are easy to confuse
because the wrong one usually looks right. Before writing it, ask:

**1. Does it behave the same on the JVM and under Kotlin/JS?** For a `Double` it does not. `1.0` prints as
`"1.0"` on the JVM and `"1"` under Kotlin/JS; `1.0E10` as `"1.0E10"` against `"10000000000"`. Both measured.
Anything in `base/kernel` runs on both sides, and that module exists so the frontend and backend agree by
construction — a comparison or a rendering built on a function that disagrees with itself across the wire
gives that away silently.

`fmt()` (in `ConvertUtil`) is the answer: it routes a `Double` through `fmtD`, a `Float` through `fmtF`, an
`Instant` through `formatDate` and a `LocalDate` through `formatDay`, and falls through to `toString` for
everything else. **`toString` is Kotlin's, `fmt` is ours, and anything crossing the wire wants ours.**

**2. Can the serialization engine already handle it?** Usually yes, and then the value should stay *typed*
rather than being rendered early. `JsonUtil` writes every scalar through `fmt`, so putting an `Instant` (or a
`LocalDate`) straight into a response map produces the system format without the calling code deciding
anything.

The second question matters more than it looks, because formatting early can be *correct and still wrong*.
Calling `formatDate()` in a handler yields exactly the right string — and puts the choice of wire format in
every handler that ever stamps a row. One of them then differs, and nothing catches it, because each of them
was individually right. Leaving the value typed means there is nothing to choose.

The cost is that a response map holds objects a debugger shows as objects rather than as data. That is a real
cost, and it is bounded on purpose: `fmt` knows a **closed, small** set, all of them things JSON has no native
form for. `JsonMappable` lets a class render itself, but the serializer never *discovers* it — a caller asks,
explicitly, where the map is built. An open version of that (any class opting into serialization) makes a
response shape something you have to check rather than know, which is the trade this deliberately does not
take.

Neither question is about correctness in the small; each of these produced code that passed its tests.

### Boilerplate: point-specific control, centralized definitions

This code base is deliberately heavy on boilerplate, and we accept that. It is a consequence of the other
decisions above rather than an accident. We want *point-specific customization* — the ability to adapt a
schema, a log line, an error message, or the exact way a value is serialized, right at the point where it
applies, with explicit code rather than reflection or framework magic (see the reflection and Kotlin-everywhere
rules). We also intend to aggressively capture redundancies in both definitions and behavior, and eventually to
write code that generates whole suites of endpoints and schema from higher-level rules of what is wanted.
Explicit, uniform boilerplate is exactly what such generators emit and manipulate, so we treat the verbosity as
a feature to be managed, not a smell to be hidden behind cleverness.

Since we are embracing this style, we pay down its main cost — scattering — by **centralizing the boilerplate
for a given type onto (or beside) the class that owns the data**. A type's schema-type definition, its
serialization, and the string constants for its field names all live together in one file, rather than being
spread across every place that consumes the type. The payoff is concrete: when you add or rename an attribute,
you edit one file, and any misalignment between the schema, the serialization, and the constants is visible in
that same file instead of drifting silently across the code base. We learned this the hard way on the prior
(dynamic runtime) project, where the definition, the serialization map, and the field keys for one concept were
scattered across many files and steadily fell out of sync; co-locating them removed most of that pain.

Concretely, a data class hosts its own serialization — implementing a small shared interface (e.g.
`JsonMappable` with `toJsonMap()`) so response handling can be written generically — and a companion method that
defines its schema type and owns that type's name, with its field-name constants declared right beside it.
Consumers call `x.toJsonMap()` and `TheType.defineSchema(builder)` rather than re-implementing the mapping or
re-declaring the fields elsewhere. `FileMeta` (with its `toJsonMap`, `fromJsonMap`, and `defineInfoType`, and
the `FMETA` field constants, kept in the kernel so the webapp reads the same keys) is the reference example.

**A data class also for `copy()`, wherever a caller rebuilds an instance to change one field.** Writing the
other fields out by hand at a call site is the same failure as scattering the serialization: it compiles, it
runs, and it silently drops whatever it does not mention. `UserProfile` was reconstructed that way to swap a
role set and lost a field twice — `org` when organizations arrived, then the entity fields — each time serving
a profile that looked correct and was missing something (issue #282). Note that a hand-written `withX(...)`
helper does **not** fix this: it still lists every field, one level further in. Only `copy()` carries a field
nobody has thought of yet.

### Disable rather than delete

Wherever we can, we turn a thing off rather than delete it. A disabled item keeps every reference to it intact: a
history record, a report, or an audit of the current state of data or configuration still points at the item it names,
not at nothing. The simplest case is a history record that refers to a user, a workflow, or a setting that was later
disabled. Read later, the record still says what it was about.

Deleting comes later, and in bulk. Content that has been disabled a long time is removed in a periodic cleanup, probably
no more than yearly, or when a client asks for it.

**Which things get a switch.** Top-level configuration whose absence would break no other configuration is the kind
that earns an `enabled` switch (default on), added when somebody needs it. A workflow is the first: turned off, it is
as if not configured, its stored data kept, and turning it on again brings it all back (the `enabled` workflow
parameter, issue #1635). Most configuration a client might want gone becomes harmless once the workflow that uses it is
off, so removing it is rarely needed. Reports are the next likely case (see
[`deferred-work.md`](deferred-work.md#when-a-client-wants-a-report-from-code-withdrawn)).

**What this rules out.** A design that needs "remove" should first ask whether turning something off would do. A stored
change that deletes something code declares is the clearest case: the overlay design (#1634) has no tombstone for that
reason, because the code entry stays and a client turns off what it does not want.

### Universal Exception

We will use a richly defined Exception class named "KdrException" which will have an attribute to
specify the HTTP code that should be sent back to a REST call. It defaults to `500`. Generally, we will
see exceptions in the lens of the HTTP codes they are likely to generate. The exception class will
also have a `source` attribute indicating in generic terms where the issue showed up. The backend and kernel
code will **not** define any other exception classes.

In general, we will groom our error handling so that if you look at the full stack or errors, you should
get a good sense of where the error occurred and precisely the source of the issue. In some cases, errors
will be caught, wrappered, and rethrown just so additional information can be injected in the error stack.

#### When not to throw

An exception is for the **unexpected**. A failure the caller expects and forgives on the spot -- a value that
is not a date, a string that is not JSON, an id that does not parse -- comes back as a **result** instead
(issue #909). Calling something that throws, catching it at once and treating the exception as a return value
(`runCatching { … }.getOrNull()`, a catch that turns `e.message` into a problem string) hides bugs: it catches
everything, so a real fault inside the parser reads as "not a date" and is swallowed.

- **A simple value** offers an `…OrNull` form (`parseDateOrNull`, `jsonMapOrNull`, `toOptLongOrNull`,
  `GedraId.parseOrNull`) beside its throwing one, and a `…Result` form returning a `Parsed` -- `Ok` with the
  value, or `Failed` with the `Problem`s -- for a caller that reports what was wrong.
- **A structured input** (a template, an expression, a schema document, a Markdown page) returns a **report**
  of located, enum-coded `Problem`s, and the caller decides what each becomes: an exception, an issue, a
  warning, or a dropped keyword.
- **The throwing form is built on the non-throwing one**, never the reverse, so a non-throwing call creates
  and discards no exception inside. Whatever is still thrown is a fault, and is handled as one.

An operation with many internal failure points that catches **once, at its boundary** -- loading a stored
config row, running a job task, handling a request -- is not this pattern; that boundary catch is what
exceptions are for.

### Universal Context

We will define a context object whose class is named `KdrCxt`. We will use this as an alternative to scoped
variables to pass context down a call stack. From this object you can retrieve current application configuration,
information about the endpoint that initiated the activity, if such occurred, user information about any user
that has been authenticated on the current executing thread, and so on. The `KdrCxt` will have map objects
where a caller can do free form association to provide additional context to an implementer further
down the call stack. All contexts will be named and have a context parent path. Sub context objects
can be created and will incorporate the parent context paths into its parent path. This path is used in logging
and debug. A context cannot be directly handed off to another thread, instead a sub context is generated
and given to the thread, and the sub-context will clone data from the parent context to avoid cross-thread context
pollution.

At a certain point, a `KdrCxt` may get bound to a particular client. If that potentially disagrees with
the client associated with the acting user, then a sub-context should be generated and the desired
client explicitly assigned. This is relevant for users with admin rights to edit data across clients.
It is also relevant to background jobs that also can have cross-client scope. Once a client is assigned
to a `KdrCxt` cached data specific to the client can be added to the context. For example, there may be
complex rule sets particular to a client, and those can now be made conveniently available from the context.

### Command-line tasks in Kotlin, not shell or python

The glue work that usually lands in shell or python — installers, environment setup, code generation, one-off
maintenance jobs — we prefer to write in Kotlin, so it gets the same types, testing, and IDE support as the
rest of the code. The division of labor is **clever Kotlin, dumb shell**: a thin wrapper in `bin/` does only
what genuinely must be shell (sniffing the environment, the minimal bootstrap, an `exec`) and hands off to
Kotlin for anything with real logic. The two call each other freely — a shell script launches Kotlin, and
Kotlin shells out (via `ProcessBuilder`) when a subprocess really is the right tool — but the intelligence
lives in Kotlin.

The mechanism: `launch`'s `pathingJar` task builds a tiny manifest-only "pathing" jar whose `Class-Path` points
at every runtime jar at its build location (the jars stay separate — no resource collisions to reconcile), and
`bin/kdr-run` launches any `main` against it with a fast, plain-`java` start (rebuilding only when sources
actually changed — it consults a source-directory manifest to decide).

We call one of these a **kdr command**: a thin `bin/kdr-*` shell entry point typically backed by a Kotlin `main`
in the `config` module's `com.dynamicruntime.script` package and launched via `kdr-run`. "Command" avoids collision with
Kotlin's own `.kts` scripting; `kdr-run` itself is the shell-only launcher the others run through.

Two conventions go with this:
- **`@desc:`** — every `bin/kdr-*` script carries a groomed one-line summary as a tagged comment (`# @desc: …`),
  by convention on the second line, blank line, then the fuller header. `kdr-help` lists the commands by grepping
  that tag (position-independent, but the convention keeps it up top so a human reads a crisp topic sentence
  first); a script missing the tag is flagged in the listing.
- **Switchers are sourced functions, not commands.** A tool that must change the *current* shell's environment —
  `kdr-use`, which re-points `PATH` at a chosen checkout — cannot be a `bin/` executable, because a child
  process cannot mutate its parent shell's `PATH`. It ships as a sourced shell function (`bin/kdr-use.sh`, which
  `kdr-install` offers to add to your rc) and appears under a separate "shell functions" heading in `kdr-help`.

`kdr-install` is the worked example. Its shell half (`bin/kdr-install`) does the irreducible bootstrap — check
that a JDK is present, copy a minimal `settings.gradle.kts` so Gradle can run at all — then hands off to the
clever half, `com.dynamicruntime.script.Install`, which idempotently brings the deployment's per-machine
configuration up to date (heap settings, project inclusions, PATH), prompting only for changes a user might
not want. `com.dynamicruntime.script.CurrentSourceDirectories` is a second example: it drives `gradlew` with a
throwaway init script to compute the very manifest `kdr-run` relies on. As this work grows — installing
databases, search, and the like — that logic stays in Kotlin.