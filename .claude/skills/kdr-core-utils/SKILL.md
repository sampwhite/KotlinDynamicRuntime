---
name: kdr-core-utils
description: Use KotlinDynamicRuntime's own from-scratch JSON parser/formatter (JsonUtil), JSON value comparison (jsonEquals), Instant-based date utilities (DateUtil), and value coercion helpers (ConvertUtil/StrUtil) instead of reaching for a third-party library. Use when parsing/formatting JSON, deciding whether two JSON values or maps are the same, handling dates/timestamps, or coercing values in this codebase.
---

# Core utilities (JSON, dates, conversion)

Package `com.dynamicruntime.common.util`, in module **`base/kernel`** (`commonMain`) — so the Kotlin/JS
frontend uses the same parser, formatter and coercion as the backend, and the two cannot disagree about a
value. The house style is to use these, not a library (see the code guide).

| Where | What | Why |
|---|---|---|
| `base/kernel/src/commonMain/.../util/` | `JsonUtil`, `JsonEquals`, `DateUtil`, `ConvertUtil`, `StrUtil`, `CollectionUtil`, `ScriptUtil`, `MarkdownFragmentUtil`, `MarkdownRenderUtil` | Multiplatform: shared with `webapp` |
| `base/common/src/main/.../util/` | `EncodeUtil`, `RandomUtil` | JVM-only (`java.security`, JDK codecs) |

Most tests live in **`base/common/src/test/.../util/`**, even for the kernel's code — the JVM test module exercises
it. A rule the JVM and Kotlin/JS could get differently, numbers above all, is tested in the kernel's own
**`base/kernel/src/commonTest/.../util/`**, which runs on both, as `JsonEqualsTest` is.

Adding a utility: put it in the kernel unless it needs the JVM. Kernel code is plain Kotlin over
`Map`/`List`/primitives — no `java.*`, no reflection, and `kotlin.time.Instant` as the one date type.

## JSON — `JsonUtil.kt`

A hand-written parser/formatter with precise error reporting.

```kotlin
val s   = anyValue.toJsonStr(compact = false, preserveNulls = false) // format
val map = """{"a":1}""".jsonMap()   // MutableMap<String,Any?>? (null if blank input)
val arr = "[1,2,3]".jsonArray()     // MutableList<Any?>?
val any = someJson.json()           // Any? (object or array)
```

- Numbers parse to **`Long`** (integers) or **`Double`** (decimals). Objects/arrays
  are `LinkedHashMap`/`ArrayList` (insertion order preserved).
- Parse errors throw **`KdrException`** whose `extraData` carries `offset` / `line` /
  `lineCol`. Trailing non-whitespace after the root value is rejected (opt out with
  `PState.forgiveTrailingContent`). Nesting is capped at 50 (both parse and format).
- Formatting: a `LinkedHashMap` keeps insertion order; other maps sort keys (scalars
  before containers). `Instant` values serialize as ISO strings (via `fmt()`).
- Non-ASCII is escaped (`\uXXXX`). Fine on the wire; worth knowing if you are building a
  string a human will read back out of a JSON preview.

### Are two JSON values the same? -- `JsonEquals.kt` (issue #2060)

```kotlin
jsonEquals(stored, incoming)                                   // any two JSON values
jsonEquals(stored, incoming, ignoreKeys = setOf("updatedAt"))  // left out at the top level only
jsonEquals(stored, incoming, nullIsAbsent = false)             // a null says something: configuration
jsonEqualsInAnyOrder(storedEntries, newEntries)                // two lists, whatever order they are in
entryDataUnchanged(existingEntry, newData)                     // a stored gedra entry against new data
```

Use it, never `==` or a compare of `toJsonStr()`, when one side may be coerced and the other read back from JSON. Maps
compare in any key order and lists in order; whole numbers exactly, others within 1e-8 or when they are written alike;
a `LocalDate` or `Instant` against text by parsing the text; anything else by its JSON form. A value always equals its
own stored form.

- **A null is the same as no key, unless `nullIsAbsent = false`.** Configuration needs it off: there a null removes
  what an overlay or an extended type would inherit, and a write adding only a removal would otherwise be dropped as no
  change.
- **Do not group or hash by it.** With a tolerance it is not transitive, so match values in pairs, as
  `jsonEqualsInAnyOrder` does.

## Dates — `DateUtil.kt`

The one date type is the stdlib **`kotlin.time.Instant`** (never `java.util.Date`). Multiplatform, via
`kotlinx-datetime`.

```kotlin
val t: Instant = "2021-06-01T08:00:00.250Z".parseDate()  // also accepts date-only + missing Z
t.formatDate()        // "2021-06-01T08:00:00.250Z" (UTC, millis)
t.formatDayPart()     // "2021-06-01" in serverTimeZone
t.formatCookieDate()  // "Tue, 01 Jun 2021 08:00:00 GMT"
t.toStartOfDay(); t.addDays(1); t.addHours(-6); t.truncateToMs()
```

- `parseDate` throws `KdrException` on bad input; a 10-char `yyyy-MM-dd` is start-of-day
  in `serverTimeZone` (a hardcoded `UTC-08:00`).
- Clock reads carry sub-ms precision; the wire format is millisecond. `now()`/
  `creationDate` on `KdrCxt` keep full precision — use a "close enough" comparison
  (or `truncateToMs()`) if a format→parse round-trip needs exact equality in a test.

## Value conversion — `ConvertUtil.kt` / `StrUtil.kt`

```kotlin
fun <T> Any?.toT(): T                // the ONE place unchecked casts live; use instead of `as`. REFUSES null
                                     // (a conversion error) -- a value that may be absent goes through:
fun <T> Any?.toOptT(): T?            // null stays null; otherwise the same coercion
Any.toJsonMap(): Map<String,Any?>    // receiver is non-null
Any?.toJsonMapOrEmpty(): Map<String,Any?>   // null/not-a-map -> emptyMap
Any?.toJsonListOrEmpty(): List<Any?>        // null/not-a-list -> emptyList
Any?.toJsonListOfMaps(): List<Map<String,Any?>>
Any?.toOptStr(): String?        // toString only if CharSequence, else null
Any?.fmt(): String              // human-friendly: doubles/floats trimmed, Instant -> ISO, null -> "null"
Double.fmtD(); Float.fmtF()     // KMP-safe, thread-safe fixed-precision (NOT DecimalFormat)
String.toOptBool(): Boolean?    // loose: first non-ws char y/t/1 -> true, n/f/0 -> false, else/blank -> null
String.splitComma(): List<String>   // trims; blank -> emptyList
String?.trimToNull(): String?       // trim; blank/empty -> null (the shared trim-and-blank normalizer)
String.isPlainName(extra, letterFirst = false, asciiOnly = false): Boolean  // non-empty letters/digits + extra
Char.isAsciiLetter(); Char.isAsciiLetterOrDigit()   // a-z/A-Z(/0-9) only, unlike isLetter's any alphabet
String.kdocRefsAsCode(): String     // KDoc prose for Markdown: `[Symbol]` -> a code span, `[text](url)` kept
StringBuilder.appendLiteral(text) / String.encodeLiteral()  // JSON string escaping
Map<String,Any?>.getReqStr(key) / getOptStr(key)                 // required (throws) / optional string at a key
Map<String,Any?>.getReqNonBlankStr(key) / getOptNonBlankStr(key) // same, but trimmed and a blank value reads as absent
```

**A name of letters and digits plus a few marks is checked with `isPlainName`** (issue #1275), never a regex or a
hand-written `all { … }`: state the marks, `letterFirst`, and `asciiOnly`, and keep a length or structure rule beside
the call. Letters are Unicode unless `asciiOnly` -- ask for it where a lookalike matters (a command line, a URL
segment, an id people compare). A scanner that finds where a name *ends* inside larger text is a different job.

Never write `as` / `@Suppress("UNCHECKED_CAST")` — route through `toT()`/`toOptT()`/`toJsonMap()`. Like `getReqStr`
beside `getOptStr`, `toT` is the *required* half: a null there is a broken invariant, not a value. Reach for the
`…OrEmpty` variants when reading a wire value that may be absent, rather than a cast plus an elvis.

## When a failure is expected: `…OrNull` and `…Result` (issue #909)

Don't wrap a parse in `runCatching { … }.getOrNull()` or a catch-to-null: that catches *everything*, so a bug in
the parser reads as "malformed input" and is swallowed. Each simple-value parser has a non-throwing form, and its
throwing form is built on it:

```kotlin
"2026-10-01".parseDateOrNull()        // Instant?  (also parseDayOrNull)
s.jsonMapOrNull(); s.jsonArrayOrNull(); s.jsonOrNull()
value.toOptLongOrNull()               // null when absent OR malformed (toOptLong throws on malformed)
value.toOptDoubleOrNull(); value.toOptInstantOrNull(); value.toOptLocalDateOrNull()
GedraId.parseOrNull(id); WfRef.parseOrNull(text)

// When the caller reports what was wrong, the …Result form returns a Parsed:
when (val r = s.jsonMapResult()) {    // also parseDateResult, parseDayResult, toOptLongResult, GedraId.parseResult, ...
    is Parsed.Ok -> r.value
    is Parsed.Failed -> r.problems.first()   // a Problem: code (ConvProblem), message, location (JSON: offset/line/col)
}
r.valueOrNull(); r.orThrow()          // orThrow takes the exception factory (default KdrException.mkConv)
```

`Problem` / `ProblemCode` / `ProblemLocation` / `Parsed` (`util/Problem.kt`) are the shared shapes; a structured
input's richer report (templates, expressions, schema, Markdown) builds on them in later phases of #909. See the
code guide's "When not to throw".

## Also in the kernel's util package

- `ScriptUtil` / `ScriptExpr` / `ScriptEval` / `ScriptFunc` — `String.evalTemplate(data)`, resolving `${...}`
  against a nested map. The interior is a small expression language: dotted paths, string/number literals,
  `+ - * / %`, `~` (text join), `== != < > <= >=`, `&& || !`, `cond ? a : b`, `a ?: b` for a default, and calls
  to the built-ins `upper lower trim contains count abs formatDate formatDay formatNumber currency` (a fixed table; unknown names and wrong
  arity are refused while parsing, so the fragment check catches them without data). The date functions read a
  `ScriptEnv` -- a zone and now -- passed as `evalTemplate(data, env = …)` (issue #1321): `formatDay(x)` is the day
  in its zone, and `formatDate(x, style)` takes `"relative"` (`12m ago`), `"moment"` (`Oct 17, 2026, 5:00 PM CT`)
  or `"day"`, a literal style that is not one refused while parsing. The backend's env for a client is
  `ClientService.scriptEnvOf(cxt, client)`, the webapp's `DisplayZone.scriptEnv()`; none reads the deployment's zone.
  Numbers (issue #1322): `formatNumber(x, decimals?)` groups and fixes decimals (`1,234.50`; rounded half away from
  zero on the decimal value), and `currency(x, "USD")` writes `$1,234.50` from the kernel's `currencyStyles`, a code
  not there written after the amount (`1,234.50 CHF`). `round(x, decimals?)` (issue #1501) is the number itself rounded
  the same way -- a whole one, a `Long`, by default -- for a value computed to be stored rather than shown.
  `contains(text, part)` (issue #1430) says whether the first text holds the second, as written: `contains(approvedByName,
  "@") ? "a reviewer" : approvedByName` keeps an email off a page.
  A number is a number: a numeric string is a type mismatch. `+` concatenates when either side
  is a string and adds when neither is; `- * / %` read a numeric string; a bare missing/null value still
  throws (`?:` and a ternary condition are the only places absence is tolerated). Errors carry a `ScriptError`
  code plus the block's offset/line/column.
- `ScriptCheck` / `ScriptTemplate` — one parse of a template serves both checking and evaluating (issue #909).
  `analyzeTemplate()` checks without evaluating; `analyzeTemplate(evaluateWith = data, resolver = …)` also
  renders, returning the text in `.value` -- or null, with **every** problem at its block in `.issues` -- and
  never throws for a fault in the template or its data. Reach for it, not a `try { evalTemplate(…) }`, wherever a
  template that fails should degrade (show the copy as written, blank a cell); `evalTemplate` is the throwing form
  over the same parse and raises the first problem in document order. `analyzeTemplate()` returns both the problems
  (`TemplateIssue`, with `ScriptError` code and position; `.problems` gives them as the shared `Problem`) and what
  the template asks of its data:
  `paths.required` versus `paths.optional`, the latter being reads the template already guards with `?:`, a
  ternary condition or a `== null` test. `paths.missingFrom(data)` answers which required paths a map fails to
  supply — the missing-key half of a render failure, with no evaluation. Reported per fragment entry by
  `GET /operator/fragments/check`, which also takes an optional `data` JSON object.
- `MarkdownFragmentUtil` — parses a Markdown **fragment file** into `namespace -> key -> value`.
- `MarkdownRenderUtil` — `String.renderMarkdown()`, escaping all HTML; `renderMarkdownText()` for plain text; Pandoc-style `[x]{.role}` spans and `![a](s){width=…}` images (issue #795), with `MarkdownHooks` for link resolution, role rendering, and where an image naming a client's file ref, `![a](ref:logo)`, is drawn from (`refAddress`, issue #1186 -- unresolved, it is its alt text; `String.imageRefIds()` lists the refs copy names), and one
a component ships, `![a](img:sample:diagram)` (`imageAddress`, issue #1339; `String.componentImageNames()`). Frontend and backend render the same. It
  takes an optional `resolveUrl: ((String) -> String)?` applied to each link target before the URL safety check
  (null = use links as written); a served **document** passes one so its repo-relative interior links resolve
  from inside the app. A URL may hold parentheses in pairs, `[t](https://example.com/a_(b))`; one with an unpaired `(`
  makes no link, so write it `%28`. A target the safety check refuses (`javascript:`, `data:`) leaves no link: the text
  alone, or an image's alt text (issue #2091). `String.analyzeMarkdown(hooks)` renders the same HTML and reports the
  document's structure (headings with slugs, links and images with how they resolved, fenced code blocks) and what it
  delivered degraded, each a `MarkdownIssue` warning at its line: raw HTML, a setext heading, an indented list item, a
  reference link, a refused or unresolved link, a broken `#anchor`, a ragged table row (issue #909).
- `DocLinkUtil` — `resolveDocLink(...)`, that resolver for a document (issue #492): a repo-relative link becomes
  an in-app document link or a source-repo link, per the doc registry and configured repo base.
- `CollectionUtil` — `Map.deepClone()` (depth-capped).

Both Markdown utilities belong to the static-content story; see `webapp/CLAUDE.md`.

## Source

`base/kernel/src/commonMain/kotlin/com/dynamicruntime/common/util/`; tests in
`base/common/src/test/kotlin/com/dynamicruntime/common/util/`, and in
`base/kernel/src/commonTest/kotlin/com/dynamicruntime/common/util/` for what must hold on both platforms.
