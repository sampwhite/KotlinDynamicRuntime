---
name: kdr-endpoint-builder
description: Author HTTP endpoints in KotlinDynamicRuntime using the endpoint builders — generalEndpoint/itemEndpoint/listEndpoint/fileUploadEndpoint/fileDownloadEndpoint inside schemaModule, the results/item/items response envelopes, protocol fields, and the handler lambda. Use when adding or reviewing endpoints in this codebase.
---

# Authoring endpoints (endpoint builders)

The builders live in `base/common`, package `com.dynamicruntime.common.endpoint`; the wire vocabulary they use
(`EI`, `EP`, `HttpMethod`, `EndpointKind`) is in **`base/kernel`**, under that same package name, so the
frontend shares it. Endpoints are built **immediately** (the full output schema is realized when the builder
runs), and the code to run is a **plain trailing lambda** (no MVC-style indirection). Builds on the schema
layer — see the `kdr-schema-builder` skill.

Every endpoint the repository declares is listed, by section and with who may call it, in the generated
[endpoint index](../../../docs/reference/endpoints.md) (issue #1608) -- look there before adding one that may already
exist. A new endpoint, or a changed path, description, or section, changes the index, so rewrite it with
`./gradlew :launch:refDocsDump` (`check` fails until you do).

## The DSL

Declare types and endpoints together for a namespace with `schemaModule`. In a component, the namespace sits
under the component's owner root -- core's modules are `kdr.<area>` (`kdr.home`, `kdr.job`) -- and a module
extending another owner's root names it: `schemaModule(cxt, "kdr.extra", contributesTo = OWNR.kdrRoot) { ... }`
(issue #950). A type name is declared once across every component; a second declaration fails the boot. The
example below uses a bare `users` for brevity:

```kotlin
val module = schemaModule(cxt, "users") {
    type("UserQuery") { type = SCT.kObject; property("namePrefix", "Filter by name prefix") }
    type("User") { type = SCT.kObject; property("id", "User id") { type = SCT.integer }
                   property("name", "Full name") }

    // General endpoint -> data under `results` (always a map object). Often POST.
    generalEndpoint("/user/rename", "Rename a user.", HttpMethod.POST,
        outputRef = "User", inputRef = "UserQuery") { cxt, request ->
        // return the results map
    }

    // GET one resource -> data under `item`.
    itemEndpoint("/user/get", "Fetch one user by id.", HttpMethod.GET, outputRef = "User",
        inputFields = { field("id", "The user's id", required = true) { type = SCT.integer } }) { cxt, request ->
        // return the item (or null)
    }

    // List -> payload under `items`; a `limit` input field is appended.
    listEndpoint("/users", "List users.", outputRef = "User", inputRef = "UserQuery",
        hasMore = true) { cxt, request ->
        // return the items list
    }
}
// module.defs      -> the $defs types keyed by qualified name
// module.endpoints -> List<KdrEndpoint>
```

`schemaModule(cxt, ns) { … }` returns `SchModule(defs, endpoints)`.
`SchModuleBuilder` extends `SchTypesBuilder`, so all the `type(...)`/`property(...)`
DSL is available alongside the endpoint methods.

**A `description` is mandatory and positional** — second, right after the path. Endpoints are the documented
API, so there is no unlabelled endpoint.

**Paths are matched exactly** (`path:method`, `KdrEndpoint.collationKey`). There is **no path-parameter
extraction**: `/user/{id}` would be a literal path, not a template. An id travels in the query string or the
body, as in the `/user/get` example above.

A module may also register an **options provider** — the callback behind a property's `optionsSource(id)`,
which produces a choice list per caller when the catalog is rendered (issue #413):

```kotlin
optionsProvider(CLD.clientOptions, storedConfigMayName = true) { c, _ ->
    namableClients(c).map { SchOption(it.clientId, clientLabel(it.clientId, it.name)) }
}
```

A list that depends on **the form being edited** is a `formOptionsProvider(id) { c, name, form -> … }` instead
(issue #2169): `form` is the form a page draws -- its `client` and its stored `entries`, none yet on a creation page --
or null where there is no form (the catalog, a forms-list column, a report). The workflow view hands it; every other
reader asks it with none. The form's type list is one. Registered under the same ids, named by `optionsSource` the same
way, and it may give each choice the sibling value it belongs to (`SchOption.of`, below in `kdr-schema-builder`).

Declared in the same block as the schema that names the id, so a rename that misses one end fails the boot
rather than emptying a dropdown. It is `optionsProvider` here and `optionsSource` inside a property block
because one *registers* an id and the other *consumes* one. See `kdr-schema-builder` for what a sourced list
means for validation.

**`storedConfigMayName`** (issue #1193) says whether a client's *stored* schema may name the source as well. Ids
are global, so without it a client's administrator could put any source on a field of their own, and the catalog
would resolve it for everyone shown that client's forms. It is **off by default**: leave it off unless the
callback answers **per caller**, as `clientOptions` does (it lists only the clients this caller may name). A
source scoped by its own endpoint's gate -- the customer list, the job types -- stays off. Source-declared
schema may name any source either way.

## The kinds (differ by where the payload sits)

Every JSON output also carries `requestUri` (String) and `duration` (number, ms).

- **`generalEndpoint`** → result under **`results`** (a map object).
- **`itemEndpoint`** → single resource under **`item`**; also takes `clientShaped`.
- **`listEndpoint`** → payload list under **`items`**, with `numItems`; options `hasMore`,
  `hasNumAvailable`, `noLimit`, `clientShaped`, `cursorPaged`. Method **defaults to `GET`**, and note the parameter order
  differs: `(path, description, outputRef, method = GET, …)` against general/item's
  `(path, description, method, outputRef, …)`. See *List paging* below for `numAvailable` (on by default when
  there is a `limit`) and how a handler reports the total.
- **`fileUploadEndpoint`** / **`fileDownloadEndpoint`** → see *Files* below.

## Input is FLAT
<!-- Theme: #CLCPY -->

An endpoint's input is a flat set of top-level fields, so the flat HTTP input — query params and/or the body —
validates directly with no re-grouping. Declared one of two mutually exclusive ways, or neither for a
no-parameter endpoint:

- **`inputRef`** — a named type whose top-level properties become the fields.
- **`inputFields`** — declared inline. `field(name, description, required = false) { … }` mirrors
  `property(...)`: description mandatory, type defaults to string unless the block sets a `type`/`$ref`.

`clientShaped = true` gives the endpoint a **per-client copy** at a path naming the client —
`/clientOperator/cfacts` alongside `/clientOperator/<client>/cfacts` — for every client that varies what the
endpoint answers with. Set it when the *answer* differs per client and the endpoint is outside the `gedra`
section,
whose endpoints are copied without asking. The handler is the same object on both surfaces and reads
`cxt.client`, which is the caller's own on the shared path and the path's on a copy.

A list endpoint appends a **`limit`** field (default 100) as a plain sibling, unless `noLimit`. The resolved
input type is always closed to undeclared properties (`additionalProperties = false`); off-contract keys stay
exempt -- a `_` key, and a `$` key JSON Schema does not reserve. A reserved one (`$comment`, `$ref`) is an
ordinary key, refused like any other.

## Catalog metadata: `publicApi` and `tags` (issues #433, #489)

Every builder takes two optional catalog attributes. Both are **advertisement, not access** — they change
what `/schema/endpoints` *lists* and grant nothing; the section gate is still the only thing that decides who
may call an endpoint.

- **`publicApi = true`** marks the endpoint as part of the documented, supported API. The catalog is
  filterable by it, and a caller **without env auth** (an ordinary production user) is served *only* the
  `publicApi` set (plus, for a client's administrator, the endpoints generated for that client -- see below) — so a client-facing endpoint should carry it and an internal one must not. A published mark
  is only allowed in the user-facing sections (`user`/`profile`/`gedra`/`auth`) and the client-scoped
  `clientAdmin` (issue #1483); `RequestService` refuses to boot if one sits in a deployment-wide or internal
  section (`admin`/`operator`/`node`/`clientOperator`/…), since that would publish the very surface the audit
  exists to hide.
- **What to publish in `clientAdmin`** is decided endpoint by endpoint: what an AI configuring **one client and its
  users** needs, and no more. Publishing a draft is left to the client's own people, and a shortcut a page uses is
  left unpublished when a bundle write or patch already does the same (the per-kind editors, `config/editor`,
  `config/reload`). Users and file refs' bytes have no bundle form, so their calls are published. Web assets are
  not: a sandbox may not change them, and a change reaches everyone in the client at once, as a publish does. A
  page that names an endpoint is a prompt to decide, not the decision. `SchemaEndpointsTest` pins the
  published set whole, so a change to it is made there too.
- **`tags = setOf(ETAG.internal)`** attaches free-form tags, filterable in the catalog by **any-of** (OR). The
  shared vocabulary is the `ETAG` object (`base/kernel`, `endpoint/EndpointConstants.kt`): `internal`
  (ops/introspection — health, system info, cache state) and `frontend` (consumed by a UI widget-group — the
  UI-config endpoints). The set is open; a client or a later endpoint may coin its own. `publicApi` is
  **not** a tag — it is its own boolean axis, the one the env-auth restriction keys on.

A `clientShaped` per-client copy **inherits** both, so a published client-dynamic endpoint stays published on
its `/gedra/<client>/…` copies.

**Query-verb gotcha.** On a GET or DELETE the input arrives as query-string *text*, and the schema layer only
coerces numeric, boolean and date-format types by default (`allowCoerce`, see `kdr-schema-builder`). So any
other typed field on such an endpoint — an `array`, an `object` — needs `allowCoerce = true` set on it, or
`?ids=a,b` fails validation as a `wrongType`. It fails **safe** (a refused call, and a unit test through
`TestHttpClient` catches it, since that stringifies args too), but it fails. Set it on the field:

```kotlin
field("ids", "…") { type = SCT.array; allowCoerce = true; items { type = SCT.string } }   // GET/DELETE only
```

Whether the *builder* should default this on by verb, or coercion should instead happen at the dispatch
boundary (which already knows a query param is a string) — rather than being hand-set per field — is an open
design question (issue #335 review), deliberately left until the pattern or the frontend-shares-the-schema
constraint forces the call. Until then it is per-field, above.

## Files

An upload's request is `multipart/form-data`; a download's response **is** the file, with no envelope. Both are
`EndpointKind.file` — `kind` tells a client how to deal with an endpoint, and the answer for both is "this one
speaks files, not JSON".

```kotlin
fileUploadEndpoint("/file/upload", "Upload a file.", outputRef = "FileInfo",
    inputFields = { field("file", "The file to upload.", required = true) { binaryContent() } }) { cxt, request ->
    val content = request["file"] as? ContentData ?: throw KdrException.mkInput("No file supplied.")
    // ... store it; return metadata, which travels under `results` like a general endpoint's
}

fileDownloadEndpoint("/file/download", "Download a file by id.",
    inputFields = { field("id", "Id of the file.", required = true) }) { cxt, request ->
    contentData   // returning a ContentData makes the executor send it AS the response body
}
```

- A `binaryContent()` field's value is a **`ContentData`**, not a string (see `kdr-schema-builder`).
- A download's handler returns a `ContentData`; the executor sends it instead of building an envelope. Its
  output schema is OpenAPI's `{"type": "string", "format": "binary"}`, so the catalog says "this returns a
  file" and the display engine offers a download rather than parsing bytes as JSON.
- **Never let an uploaded filename choose where a file is kept** — it is attacker-supplied. Compose the key
  yourself, from ids you already hold, and keep the name as metadata (the file store does that for you).
- **Keep the file in the file store**, `FileStoreService` (`com.dynamicruntime.common.filestore`), which runs on a
  directory, S3 or memory by configuration (`KDR_FILE_STORE_TYPE`), so your code never knows which:
  - **A client's file goes through `forOwner(cxt, owner)`** (issue #1282): a view with the same calls, which takes
    keys under the client's folder, `clients/<owner>/` (`FNAME.clientKeyPrefix(owner)`), and no others. The
    service's own calls refuse a key in any client's folder, so what is a client's is said, and checked, wherever
    it is stored or read. A file that is no client's (the sample's uploads) uses the service's calls directly. An
    operator sees every file of every bucket on the **File store** page (issue #1297, `/operator/fileStore/…`),
    which reads the provider past that rule.
  - Your component **declares the bucket** it keeps files in, once, in `addSchema`:
    `collector.addFileBucket(FileBucketDef("client-files", "What is kept there."))`. A bucket is the store's own
    unit of addressing on every provider (lowercase letters, digits, hyphens), and the boot checks each declared
    one can be served. A bucket nobody declared is refused, and so is a name declared twice: `web-assets` is the
    runtime's own (a client's favicon and brand mark, and the files its configuration names), so pick another.
  - `FileStoreService.get(cxt).put(cxt, bucket, key, content, extra)` stores a `ContentData` and answers its
    `FileMeta` — type, size, SHA-256, the uploaded name, who and when, your `extra` — which is also written
    **beside the file** (`<key>.meta.json`). A key is slash-separated segments of letters, digits, `.`, `_`, `-`.
  - `get(cxt, bucket, key)` answers a `StoredFile` (bytes and `FileMeta`; `toContentData()` is what a download
    handler returns) or null. `meta(...)` and `list(cxt, bucket, keyPrefix, limit)` answer the metadata **without
    fetching the file**. `delete(...)` says whether there was one.
  - A listing is for **one folder of files**: it answers at most `limit` (1000 unless you say) and is *refused*
    when the prefix takes in more, rather than handing back the first few as though they were all.
  - **Storing at a key again replaces the file without taking it away**: a reader gets the old file or the new
    one, never neither, and a replace that fails leaves the old one. `extra` comes back as its JSON form.
  - The store decides nothing about **who** may read a file: the endpoint that composes the key is the one that
    has checked the caller. And nothing secret goes in `extra`, which is readable by whoever may read the file.
  - `FileMeta.client` is the client your context is **bound to** (`cxt.client`), as a row's owner is: a job
    storing a file for a client does it in a context bound to that client.

```kotlin
// In your component's addSchema: the bucket, declared once.
collector.addFileBucket(FileBucketDef("client-files", "Files a client's people upload."))

// In an upload handler -- `file` is the upload's ContentData; acme's files, in acme's folder.
val files = FileStoreService.get(cxt).forOwner(cxt, "acme")
val meta = files.put(cxt, "client-files", "clients/acme/logo", file, extra = mapOf("purpose" to "brand"))

// In a download handler: the file as the response, or a 404.
files.get(cxt, "client-files", "clients/acme/logo")?.toContentData()
    ?: throw KdrException("No such file.", code = EXC.notFound)

// What a file is, without fetching it: one file's, or a folder's -- acme's whole folder, with no prefix.
files.meta(cxt, "client-files", "clients/acme/logo")
files.list(cxt, "client-files", limit = 100)
files.delete(cxt, "client-files", "clients/acme/logo")
```

**A large file -- a video -- never sits whole in memory** (issue #1835). It arrives **in parts** and is read **in
ranges**, on every store alike:

- `beginStaged(cxt, bucket, key, mimeType)` answers a token; `putPart(cxt, bucket, key, token, number, bytes)` stores
  one part (any order, and a part sent again replaces the one before) and answers a `StagedPart` you hand back;
  `completeStaged(cxt, bucket, key, token, parts, mimeType, hash)` puts them together as the file at `key`, with its
  metadata. `abortStaged(...)` drops the parts.
- **The plan is S3's on every store** (`FPART`): every part but the last at least 5 MiB, numbers rising from 1, at most
  64 MiB a part. A plan the memory store would take and S3 would not is refused before any store is asked.
- **You hand in the hash**, the SHA-256 of the whole content, worked out from the bytes as they arrived (the kernel's
  resumable `Sha256`), since the store is never made to read a 2 GB file back to hash it. So name the file **by its
  hash**: complete it under a key of its own and `move(cxt, bucket, from, to)` it to one built from the hash. A key that
  names its content is never rewritten, which is what lets it be read in ranges unchecked.
- `openRange(cxt, bucket, key, offset, length)` answers a `RangedRead` -- the file's `FileMeta` and a stream of the
  range, which you close -- or null. The range must lie within the file. **No hash check**, unlike `get`: for a file
  whose key names its content only. A file that may be replaced in place is read whole, by `get`.
- An upload neither completed nor aborted holds its parts (on S3, an incomplete multipart upload, which S3 charges
  for): the operator's `CheckFileStore` finds it, and its repair aborts it once it is older than the cutoff.

```kotlin
// A video in two parts, named by its hash once whole.
val key = "clients/acme/staging/${upload.id}"
val token = files.beginStaged(cxt, "client-files", key, "video/mp4")
val parts = listOf(
    files.putPart(cxt, "client-files", key, token, 1, firstChunk), // at least 5 MiB: not the last
    files.putPart(cxt, "client-files", key, token, 2, lastChunk),
)
val stored = files.completeStaged(cxt, "client-files", key, token, parts, "video/mp4", hash = runningHash.hexDigest())
files.move(cxt, "client-files", key, "clients/acme/files/${stored.hash}")

// A range of it, as a player seeks.
files.openRange(cxt, "client-files", "clients/acme/files/${stored.hash}", offset = 1_000, length = 64)?.stream?.use { it.readAllBytes() }
```

**Over HTTP, a large file is served in ranges and received in parts** (issue #1836):

- **A download returns a `StreamedContent`** in place of a `ContentData`: its type, size, hash, name and
  inline-or-download, and an `open(offset, length)` the response asks for the one range it sends. The response honors
  `Range` (one range, a suffix, an open end; several ranges, another unit, or a range it cannot read get the whole
  file), answers `If-None-Match` with a 304 and a range past the end with a 416, and always says `Accept-Ranges: bytes`.
  The hash is the strong `ETag`, checked by `If-Range`. It is cached `private, no-cache`, never sniffed, and sandboxed
  (`Content-Security-Policy: sandbox`) unless it is media a browser plays or draws. The bytes go out 64 KB at a time,
  each write waited on, so a slow reader holds back the reading. A `ContentData` with a `hash` gets the `ETag` and the
  304 too.
- **A part arrives as a raw body**, through `fileChunkEndpoint(path, description, outputRef, maxBodyBytes, inputFields)`:
  the request is `application/octet-stream` (a page elsewhere cannot send that without asking first, so nothing else is
  read), its body -- at most `maxBodyBytes`, a 413 past it -- is the `ContentData` under `EP.rawBody`, and its other
  input rides in the query string.
- **A file in the file store** is `files.streamed(cxt, bucket, key, inLine, saveAsFilename)`: a `StreamedContent` from
  one read of its metadata, each range then read straight from the store -- one S3 request a range.
- **A call made in this process** (a test, the configuration assistant) holds what it is sent, so a range over 32 MiB is
  refused there, never read. Request handlers run on virtual threads (`HttpServer.requestThreads`), so a response
  waiting on a slow reader holds no pool thread. A raw body takes one of the node's `KDR_RAW_BODY_PERMITS` (8) while it
  is read and handled, and waits up to 10 seconds for one before a 429.
- **No HEAD.** A request is matched by method, and a player seeks with ranged GETs.

```kotlin
// A video, a range at a time: the file store's own StreamedContent, its metadata read once.
fileDownloadEndpoint("/video", "A video.", inputFields = { field("key", "Which one.", required = true) }) { c, request ->
    files.streamed(c, "client-files", "clients/acme/files/${request["key"]}")
        ?: throw KdrException("No such video.", code = EXC.notFound)
}

// One part of an upload, its bytes the raw body.
fileChunkEndpoint("/upload/chunk", "Store one part.", outputRef = "FileInfo", maxBodyBytes = 8 * 1024 * 1024,
    inputFields = { field("number", "Which part.", required = true) }) { _, request ->
    val part = request[EP.rawBody] as ContentData
    mapOf("id" to "${part.contentBytes().size}")
}
```

**Beside a download, offer its meta-only read** (issue #1131): `fileMetaEndpoint`, from
`com.dynamicruntime.common.filestore`, at the download's path with `/meta` after it, with the same inputs and in the
same section -- who may read what a file is, is who may download it. It answers the file's `FileMeta` under
`item` (a GET, `EndpointKind.item`), turns a handler's null into a 404, and declares the `FileMeta` type in the
module itself, so the answer is never described by nothing (a module may declare it as well; it is one type).
There is deliberately no endpoint reading metadata by bucket and key: the store has no access rules, so the
handler composes the key from what it has checked, as the download's does. **Answer what the download would
find**: read the record now, and refuse it where the download would refuse the file, so the two never disagree
about whether there is one.

```kotlin
fileDownloadEndpoint("/file/download", "Download a file by id.",
    inputFields = { field("id", "Id of the file.", required = true) }) { c, request ->
    FileStoreService.get(c).forOwner(c, "acme").get(c, "client-files", "clients/acme/${request["id"]}")?.toContentData()
        ?: throw KdrException("No such file.", code = EXC.notFound)
}

fileMetaEndpoint("/file/download/meta", "What a file is, without the file.",
    inputFields = { field("id", "Id of the file.", required = true) }) { c, request ->
    FileStoreService.get(c).forOwner(c, "acme").meta(c, "client-files", "clients/acme/${request["id"]}")  // null: a 404
}
```

A handler that can say *why* there is no file throws its own 404 instead, as the download beside it does. Both
client surfaces have one: `UADEP.clientWebDownloadMeta` and `UADEP.clientFilesDownloadMeta`.

**The worked example** is a client's web assets (`webasset/ClientWebEndpoints.kt`, issue #1130): an upload
that checks the file is what it says it is before storing it (`WebAssetCheck` -- an upload's content type is the
uploader's claim), a listing that answers the store's metadata and no content, and a download that sets its own
response headers through `c.request?.webRequest`. The same images are served to browsers by a `ContentServer`
under the static root (`ClientWebAssetService.serve`), which is where a file goes out when it is content rather
than an API answer. **How long an answer may be kept is `ContentResources`' to say**, not the endpoint's:
`cacheHeaderFor(matched)` for an address anyone may fetch, `privateCacheHeaderFor(matched)` with `Vary: Cookie`
for one behind a sign-in, and `noStore` on every miss. **Serving a stored file by its content is
`HashedFileServing`'s** (`addressOf`, `send`, `downloadHeaders`): a client's file refs (`fileref/FileRefService.kt`,
issue #1153) are the second server on it, and the images components ship (`content/ComponentImages.kt`, issue #1339)
the third -- whose rooted names hold a separator of their own, which `addressOf`'s `nameSeps` says -- and a fourth
should be too rather than answer those questions again.

## Acting as a service principal: `actsAs` (issue #2033)

An endpoint anyone may call, signed in or not, that reads a client's forms -- a list of released videos for a public
page -- has to answer as *someone*: the read scope, the gates on fields, and a workflow hook all ask who is acting. So it
acts as a **service principal**: a user declared by name in the code that defines its client, and bound for the request
whoever calls.

```kotlin
// In the component that defines the client "acme" in code (its gedraConfigs):
override fun servicePrincipals(cxt: KdrCxt): List<ServicePrincipalDef> =
    listOf(ServicePrincipalDef("svc-videos", "acme", "Reads acme's released videos for anyone."))

// In the same component's schema module:
listEndpoint("/svcp/acme/videos", "acme's released videos.", outputRef = "Video", actsAs = "svc-videos") { c, _ ->
    // c acts as svc-videos, which reads acme as an editor does: this filter is all that narrows what anyone sees.
    releasedVideos(c)
}
```

- **It answers the same to everyone.** The dispatcher binds the principal before the section gate, in place of the
  caller, and drops env auth, so an anonymous caller, a signed-in one, and one with a key get one answer. The real caller
  is on `cxt.actsAsCall`, and the request log names both (`as principal 'svc-videos' for user 12`).
- **It reads forms and writes none.** It is bound as a read-only key with no row, so the endpoint is a GET, and
  anything its handler calls that would create, change, or delete a form is refused (`ServicePrincipals.refuseWrite`).
  Nothing else is guarded: a handler that writes anything else (configuration, a user, a file) does so, so an `actsAs`
  handler should only read. No cookie is set or renewed for the caller on that request.
- **It reads the whole client**, as an editor: every form and user. **The handler's filter is the only fence**, so keep
  it fixed in code and do not let the caller's input widen it.
- **The boot refuses** a principal whose name is not lower-case letters, digits, and hyphens, or is declared twice; one
  in `public`, `hub`, a sandbox, or a client not defined in code; and an `actsAs` naming no declared principal, on a
  method other than GET, on an endpoint copied per client (every one in the `gedra` section, and a client-shaped one),
  or in a section the principal cannot pass (an editor of its client). Only `listEndpoint` and `fileDownloadEndpoint`
  take it.
- **Put it in the `svcp` section** (issue #2080, short for "service principal"): what a public website reads, open to
  anyone, where every endpoint must act as a principal (the boot refuses one that does not). A component cannot declare
  a section of its own: the boot refuses a section with no access rules.
- **The boot makes its user**: at `<name>@principal.invalid`, which no mail reaches, an editor of its client. An
  administrator may disable it, and its endpoints then refuse (403) until it is enabled again.
- **Behind the env gate it is still refused** unless its path is on the gate's allow list (`EGATE.allowList`), which
  the deployment's flavor adds. The operator's record of the anonymous surface names the principal beside the path.

### Forms of some ftypes, and a file one of them names: `SiteForms` (issue #2034)

What such an endpoint lists is nearly always the same: some of the client's forms, picked by their ftype, and the files
those forms name. The two parts every one of them needs are written once, in `SiteForms`. They read as whoever the
`KdrCxt` holds, so under `actsAs` they read as the principal. What stays in the endpoint is its filter, in code.

```kotlin
// The filter both endpoints share: an accepted talk marked public.
fun isShown(form: SiteForm): Boolean = form.isApproved("review", "accept") && form.data("acmeTalk")["public"] == true

listEndpoint("/svcp/acme/talks", "acme's accepted talks.", outputRef = SiteForms.formType, actsAs = "svc-talks") { c, _ ->
    SiteForms.ofTypes(c, setOf("talk"), setOf("acmeTalk")).filter(::isShown)
        .sortedBy { it.data("acmeTalk")["at"].toString() }.map { it.toMap() }
}
fileDownloadEndpoint(
    "/svcp/acme/talkFile", "A file one of acme's accepted talks names.", actsAs = "svc-talks",
    inputFields = { field("fileId", "The file.", required = true) },
) { c, request -> SiteForms.file(c, request["fileId"].toOptStr().orEmpty(), setOf("talk"), setOf("acmeTalk"), ::isShown) }
```

- **`ofTypes(cxt, ftypes, traits)`** reads the live forms of those ftypes on the forms listing's own path, so the
  read scope applies as for any reader, within the client the context acts in (a caller who may read every client
  reads only that one). Each comes back as a `SiteForm`:
  - its `row`;
  - the data of the named traits it holds (`data(traitId)`), and no others, not even its ftype;
  - the approvals that count (`approvals`, `isApproved(workflow, task)`), only those of its current time in each
    workflow.

  `toMap()` is the shape the embed script gives a visitor's own forms (the kernel's `SFORM` keys:
  `id`, `createdAt`, `updatedAt`, `traits`, `approvals`), and `SiteForms.formType` is its schema type, for
  `outputRef`. Every form of the types is read, so filter and order them in code.
- **Both refuse, as a fault of the endpoint's code:**
  - an ftype the client does not define, or one that does not say who may set it (`setWhen`), since a type anyone may
    set lets anyone who writes a form make theirs one the endpoint shows to everyone;
  - a trait the client's forms do not have, which would otherwise read as data nobody filled in;
  - a trait with a primary key, which a form may hold several entries of, where a `SiteForm` has one per trait.
- **`file(cxt, fileId, ftypes, traits, shown)`** serves the file when a form of those ftypes that `shown` keeps names
  it in one of `traits` (the check `/files/usedBy` makes, narrowed). Pass the listing's own filter as `shown`, so a
  form the listing leaves out opens none of its files. Only the forms that link the file are read and judged, since a
  player asks for a video a range at a time. It sends ranges, the file's type, its `ETag`, and `private, no-cache`, as
  `/files/content` does. **Anything else is a 404**, worded as for a file that does not exist, so a file's existence
  leaks nothing.
- **The forms `shown` judges hold only `traits`**, unless it names more in `filterTraits` (issue #2080): a filter that
  reads whether a video is released, when its file is in a clip trait, passes `filterTraits = setOf("release")`, or it
  sees no release and every file is a 404. A file named only in one of `filterTraits` is still not served.

## Signatures

- `HttpMethod` — enum `GET` / `POST` / `PUT` (kernel).
- `EndpointKind` — enum `general` / `item` / `list` / `file` (kernel).
- `KdrEndpointHandler = (cxt: KdrCxt, request: Map<String, Any?>) -> Any?` — returns the core payload
  (the `results` map / the `item` / the `items` list / a `ContentData`). Captured verbatim; no name-based
  indirection.
- `KdrEndpoint(path, method, kind, namespace, description, inputFields, inputTypeRef, includeLimit,
  outputSchema, handler, …, validateOutput)` — the output schema is a built JSON-schema **map** with `$ref`s into
  the module's `$defs`. The *input* is not realized here (a type ref cannot be flattened until its target is
  bound); it is resolved on demand by `resolveEndpointInputType` against the compiled types.
- **Output validation.** A response is checked against `outputSchema` when the `validateResponseSchema` config
  flag is on -- which it is in tests (`mkTestBootCxt`) and nowhere else -- or, in every environment, when the
  endpoint itself sets `validateOutput = true`. A mismatch is a 500 naming the endpoint and each failure's path
  and message. Only a JSON envelope is checked; a file download has none. The
  opt-in is for an endpoint whose schema is generated from data and so *is* the contract; it is not a builder
  parameter, and is set only where a `KdrEndpoint` is constructed directly.
- **Endpoints made from data, after boot.** An endpoint that does not exist until configuration says so is
  constructed directly and handed, with the types it uses, to `SchemaService.publishGenerated` as a client's
  `GeneratedSurface`. `gedra/report/ReportTypedEndpoints.kt` is the worked example: one endpoint pair per client and
  report, its output type generated from the report, `validateOutput` on. A generated endpoint is the one thing
  the catalog shows a caller **without env auth** beyond the `publicApi` set (issue #1128): it is listed to a
  caller who oversees its client (`AdminRules.oversees`, the rule its handler refuses by through
  `overseenClient`), since its catalog entry is where its contract lives and its section may not be published.
  Nothing an endpoint declares opts it in. The publication refuses what the boot would have refused of a
  declared endpoint (a section with no rules, an address already taken) and a few things
  only a generator can do: types that refer outside their own surface, and the keywords the boot judges
  (`g-visibleWhen`, `g-layout`, `g-errors`, `g-optionsSource`). A generator fed by client configuration asks
  `SchemaService.trialGenerated` in the configuration's trial, so a write whose surface would be refused is
  refused as a write; and it publishes before it swaps its own state, so a refusal leaves the two agreeing.
- Protocol keys are constants in `object EP` (kernel): `EP.results`, `EP.item`, `EP.items`, `EP.limit`,
  `EP.numItems`, `EP.hasMore`, `EP.numAvailable`, `EP.requestUri`, `EP.duration`; the error keys `EP.status`,
  `EP.errorCode`, `EP.errorMessage`, `EP.extraData` (see *How one runs*); and the off-contract `EP.debug`
  (`_debug`) / `EP.meta` (`_meta`). `defaultListLimit = 100`.

## How one runs

Built endpoints are collected by `SchemaCollector` (each component's `addSchema`), compiled by
`SchemaService` into a `KdrSchemaStore` keyed by `collationKey`, and dispatched by `RequestService`:
input is coerced+validated against the resolved input type (a failure is a 400), the handler runs, and its
return is wrapped in the envelope and sent — unless it already sent a response, or returned a `ContentData`.

A handler faults with `KdrException`, whose HTTP `code` carries (`EXC.notFound` → 404, `mkInput` → 400). The
non-2xx body is a standardized envelope (issue #103), built by `RequestHandler.errorEnvelope`:

- **`status`** — the HTTP code (the exception's `code`); a number, *not* `errorCode`. This is the field that
  named the HTTP code before #103.
- **`errorCode`** — the *logical* code a client branches on (e.g. a parser's `MarkdownError`), promoted to the
  top level from the exception's `extraData` under `KdrException.errorCodeKey`. **Absent** when there is none —
  most errors have no logical code.
- **`errorMessage`** — the message: rendered from fragment copy when the exception carries a `KdrMsg`
  (`KdrException.mkMsg`, issue #108), otherwise the raw `fullMessage()` (the cause chain). A `sensitive` error
  is replaced by a generic sentence where the deployment obfuscates (`KDR_OBFUSCATE_ERRORS`, on in prod); other
  5xx bodies are not yet redacted on the wire (`docs/development/deferred-work.md`).
- **`errorFromFragment`** — whether `errorMessage` is fragment copy rather than a raw message. Always present.
- **`requestUri`** — as on a success response.
- **`extraData`** — whatever remains of the exception's bag (e.g. `offset` / `line` / `lineCol`), **nested**
  under its own key so it can never shadow a protocol field. Absent when empty.

### Input that edits stored data (issue #2139)

An endpoint that edits what is stored may pass `failuresToRefuse` to `generalEndpoint` or `listEndpoint`: given the input's
failures, it returns those to refuse the request for. Sending back a stored value that a since-tightened rule refuses is
not the request's mistake, so the patch and the workflow save leave those out (`GedraDataService.failuresOfEdits`). It is
called only when there are failures, and only when it leaves none does the handler run, with the input as sent. Excuse nothing
the handler does not check again, and read what is stored as the caller may, or the refusal tells what it holds.

### Request body size (issue #1446)

A JSON or form body is refused with **413** over `BODY.defaultMaxBytes` (16,000 bytes, a little under what a web
application firewall commonly inspects), measured in bytes and checked before the body is read in full. An endpoint
whose input may be a whole configuration -- the bundle write, the patch, and the import -- passes `largeBody = true`
to `generalEndpoint`, and its body is held to the large-body maximum instead (`BODY.largeMaxBytesKey` in instance
config, default 128 KB). The request service collects these at boot from the **static** endpoints only, so a client's
own copy of an endpoint never widens the list, and it is read before the endpoint is resolved. A firewall in front of
the deployment has to let the same endpoints through: `GET /operator/request/largeBodies` lists them with their full
paths, the API context root included. Mark an endpoint only when its input genuinely is that large.

## Request context

`cxt.request` (`KdrRequest?`) gives code deep in the stack the endpoint being applied and the web request itself
(`webRequest`: headers, query, body); the validated input is the handler's parameter, passed on as needed
(issue #1879). `cxt.userProfile` carries identity + `roles`. `cxt.request.responseMeta` is a mutable map a handler can
add to; if non-empty it travels on the response under the off-contract `_meta` key.

## List paging: `numAvailable` and `ListPage` (issue #499)

A list endpoint reports **`numAvailable`** — the total across the whole scoped set, of which the returned page
is a trimmed part — **by default whenever it has a `limit`** (`hasNumAvailable` resolves to `!noLimit`). A
handler that pages a source it cannot count passes `hasNumAvailable = false`; a `noLimit` endpoint reports
nothing extra, since there is nothing to trim by.

Two ways a handler supplies it, and **usually you write neither**:

- **Return the whole scoped set as a plain `List`.** The executor trims it to `limit`, and fills `numItems`
  from the page, `numAvailable` from the untrimmed size, and `hasMore` (when declared) from whether it
  trimmed. This is the common case and needs no handler code — the list you return is the total.
- **Return a `ListPage(items, numAvailable, hasMore)`** when the handler paged *itself* (e.g. a `LIMIT`/`OFFSET`
  SQL query, or the table cache): the page's own values are authoritative and the executor passes them through
  verbatim. Reach for this when materializing the whole set to count it is the wrong cost; otherwise prefer the
  plain list.

## Cursor paging: `after` in, `next` out (issue #976)

A listing somebody walks to the end -- a report, an export, anything a script pages through -- declares
`cursorPaged = true`. The framework then adds an **`after`** input beside `limit`, declares an optional **`next`**
in the output, and declares `hasMore`. The caller sends each page's `next` back as `after` and stops when a page
has none.

```kotlin
listEndpoint("/thing/list", "Every thing, in id order.", outputRef = "Thing", cursorPaged = true) { _, request ->
    cursorPage(request, queryId, sortedThings, { it.id }, naturalOrder(), CursorKeys.string) { it.toJsonMap() }
}
```

- **Return `cursorPage(request, queryId, sorted, keyOf, cmp, codec) { item }`.** It reads `after` and `limit` from
  the request, cuts the page, builds the `next`, and renders only the page's items -- so a listing that is cheap
  to order and costly to render pays for one page. A plain `List` from a cursor-paged handler is a fault: the
  executor can trim a list but cannot say where the next page starts.
- **`cursorPageOf(...) { page -> items }`** is the same with the page rendered **together** -- for a listing whose
  rendering is a batch read (a page of ids, then their rows, states and owners in one read each; the report run,
  issue #981). It may answer fewer items than the page, leaving out one gone since the ordering; `next` is the
  page's last key either way.
- **`queryId`** is whatever makes the query the same query -- the listing, and any input that changes the set or
  its order. A cursor from a different query is a **400**, as is a malformed one, or one whose key is not this
  listing's shape. Never the first page: that would restart a caller's walk without telling them.
- **`codec`** says how the sort key travels in the token: `CursorKeys.string` for an id, or a
  `CursorKeyCodec(toValues, fromValues)` of your own. The key travels as JSON, which does not keep every type -- a
  whole-number `Double` comes back a `Long`, a date as text -- so `fromValues` puts the types back, and answers
  null for values that are not a key of this listing.
- **A page starts after the cursor's key, not after an item** (`cursorSlice`, kernel): the first `limit` items
  whose key is *greater*. So a walk resumes correctly even when the item the last page ended on is gone. A `limit`
  below 1 is a 400, and a key is never null.
- **The order must be total and its key must never change for an item.** An id qualifies. A last-updated date or a
  count does not: an edit moves the item across the cursor, and the walk skips it or returns it twice. That is the
  whole reason to page by cursor, so an endpoint ordered by something mutable should stay on `offset`.
- `cursorPaged` cannot be combined with `noLimit`, and the endpoint must not declare an `after` field of its own --
  inline or in its named input type; either fails the boot.
  A listing whose input names come from configuration (the forms listing's trait search) has to reserve `after`
  before turning cursor-paged.

## List summary: facts about the whole set (issue #791)

Some pages need a fact about **everything** the query could return, not just the page on screen -- the forms
listing's workflow column is drawn only when *some* visible form has a workflow, and every row needs labels its
own data only names by id. A list endpoint declares such a fact with `summaryRef`, the type of an object
delivered under **`summary`**, beside `items`:

```kotlin
listEndpoint(GEP.formDocs, "…", outputRef = docType, hasMore = true, summaryRef = GEP.formDocsSummary) { c, req ->
    ListPage(items, numAvailable, hasMore, summary = if (wanted) computeSummary(c) else null)
}
```

- The summary is **optional** in the envelope: it can cost a pass over the whole scoped set, so a handler
  computes it only when the request asks (the forms listing: with `withStates`). A `null` summary is simply
  not sent.
- Returning a summary from an endpoint that declared none is a handler fault, not an off-contract extra.
- The content hash covers the summary with the items, since it can change while the page does not.
- A per-client copy of the endpoint keeps the declaration, as it keeps the paging flags.

## Source

`base/common/.../endpoint/EndpointBuilder.kt`; kernel constants in
`base/kernel/src/commonMain/.../endpoint/EndpointConstants.kt`; execution in
`base/common/.../http/request/RequestService.kt`. Tests: `base/common/src/test/.../endpoint/`
(`EndpointBuilderTest.kt`, `EndpointCatalogTest.kt`); worked examples in `sample` (`SampleFileService`, for
the file kinds) and `SchemaService`'s `/demo/schema/sample` and `/fixture/schema/complex` (for rich input schema: choices,
dates, numbers, booleans, deep `$ref`s and recursion).
