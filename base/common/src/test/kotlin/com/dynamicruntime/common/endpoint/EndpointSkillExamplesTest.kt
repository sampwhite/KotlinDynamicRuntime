package com.dynamicruntime.common.endpoint

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.filestore.FMETA
import com.dynamicruntime.common.filestore.FPART
import com.dynamicruntime.common.filestore.FileBucketDef
import com.dynamicruntime.common.filestore.FileStoreService
import com.dynamicruntime.common.filestore.fileMetaEndpoint
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.SiteForm
import com.dynamicruntime.common.gedra.SiteForms
import com.dynamicruntime.common.gedra.clientLabel
import com.dynamicruntime.common.gedra.namableClients
import com.dynamicruntime.common.http.request.ContentData
import com.dynamicruntime.common.http.request.StreamedContent
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.user.DeclaredPrincipal
import com.dynamicruntime.common.user.ServicePrincipalDef
import com.dynamicruntime.common.user.ServicePrincipals
import com.dynamicruntime.common.util.Sha256
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * Holds `.claude/skills/kdr-endpoint-builder` to the code, by building its worked examples and checking the
 * claims it makes about them.
 *
 * A skill is read *instead of* working the API out, so a wrong one is followed rather than noticed. This one
 * had earned that: it claimed execution "is not built yet" long after it was, showed `/user/{id}` as though
 * path parameters existed, said a list endpoint's input was nested under `request` when it has been flat since
 * #40, listed an `EP.request` constant that does not exist, gave a `KdrEndpoint` constructor with a parameter
 * that does not exist, and omitted the mandatory `description` from **every** example — so not one of them
 * compiled. A signature change now breaks this instead of quietly staling the documentation.
 *
 * **What this does not do:** it cannot read the Markdown, so it cannot prove the prose is right. It pins the
 * *examples* — if you change the DSL and land here, the skill needs the same edit. Keep the code below a
 * faithful transcription of what the skill shows; do not "improve" it past that.
 *
 * The builders themselves are covered by [EndpointBuilderTest] / [EndpointCatalogTest]. This is about the
 * documentation.
 *
 * Theme: #DOCDR.
 */
@Suppress("BlockingMethodInNonBlockingContext")
class EndpointSkillExamplesTest : StringSpec({

    val cxt = KdrCxt.mkSimpleCxt("test")

    // Transcribed from the skill's "The DSL" section.
    fun example(): SchModule = schemaModule(cxt, "users") {
        type("UserQuery") { type = SCT.kObject; property("namePrefix", "Filter by name prefix") }
        type("User") {
            type = SCT.kObject
            property("id", "User id") { type = SCT.integer }
            property("name", "Full name")
        }

        generalEndpoint(
            "/user/rename", "Rename a user.", HttpMethod.POST,
            outputRef = "User", inputRef = "UserQuery",
        ) { _, _ -> emptyMap<String, Any?>() }

        itemEndpoint(
            "/user/get", "Fetch one user by id.", HttpMethod.GET, outputRef = "User",
            inputFields = { field("id", "The user's id", required = true) { type = SCT.integer } },
        ) { _, _ -> null }

        listEndpoint(
            "/users", "List users.", outputRef = "User", inputRef = "UserQuery",
            hasMore = true,
        ) { _, _ -> emptyList<Any?>() }
    }

    // Transcribed from the skill's "Files" section.
    fun fileExample(): SchModule = schemaModule(cxt, "file") {
        type("FileInfo") { type = SCT.kObject; property("id", "Id of the stored file.") }

        fileUploadEndpoint(
            "/file/upload", "Upload a file.", outputRef = "FileInfo",
            inputFields = { field("file", "The file to upload.", required = true) { binaryContent() } },
        ) { _, request ->
            val content = request["file"] as? ContentData ?: throw KdrException.mkInput("No file supplied.")
            mapOf("id" to content.saveAsFilename)
        }

        fileDownloadEndpoint(
            "/file/download", "Download a file by id.",
            inputFields = { field("id", "Id of the file.", required = true) },
        ) { _, _ -> ContentData(byteArrayOf(1), "application/octet-stream") }
    }

    fun endpoint(module: SchModule, path: String): KdrEndpoint = module.endpoints.first { it.path == path }

    // Transcribed from the skill's ranges-and-parts example (issue #1836).
    fun streamedExample(files: FileStoreService.FileStoreView): SchModule = schemaModule(cxt, "file") {
        type("FileInfo") { type = SCT.kObject; property("id", "Id of the stored file.") }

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
    }

    "a streamed download and a chunk endpoint are what the skill says" {
        val collector = SchemaCollector()
        collector.addFileBucket(FileBucketDef("client-files", "Files a client's people upload."))
        val config = KdrInstanceConfig("endpointSkillStreamed", ENV.unit, ENV.liveSource)
        config.put(SchemaCollector.key, collector)
        val fileCxt = KdrCxt("endpointSkillStreamed", config)
        config.put(FileStoreService.serviceName, FileStoreService().apply { onCreate(fileCxt); checkInit(fileCxt) })
        val files = FileStoreService.get(fileCxt).forOwner(fileCxt, "acme")
        files.put(fileCxt, "client-files", "clients/acme/files/v1", ContentData(ByteArray(100) { it.toByte() }, "video/mp4"))
        val m = streamedExample(files)

        // "A download returns a StreamedContent ... and an open(offset, length) the response asks for the one range".
        val video = endpoint(m, "/video")
        video.kind shouldBe EndpointKind.file
        val streamed = video.handler(fileCxt, mapOf("key" to "v1")).shouldBeInstanceOf<StreamedContent>()
        streamed.size shouldBe 100
        streamed.open(10, 5).use { it.readAllBytes() }.toList() shouldBe (10..14).map { it.toByte() }

        // "the request is application/octet-stream ... its body ... is the ContentData under EP.rawBody".
        val chunk = endpoint(m, "/upload/chunk")
        chunk.kind shouldBe EndpointKind.file
        chunk.rawBodyMaxBytes shouldBe 8 * 1024 * 1024
        chunk.inputFields.orEmpty().map { it.name } shouldContain EP.rawBody
    }

    "the skill's example builds the endpoints it says it does" {
        example().endpoints.map { it.path } shouldContainExactlyInAnyOrder
            listOf("/user/rename", "/user/get", "/users")
    }

    // "The kinds (differ by where the payload sits)".
    "each kind puts its payload where the skill says" {
        val m = example()
        val rename = endpoint(m, "/user/rename")
        rename.kind shouldBe EndpointKind.general
        rename.outputSchema[SCH.properties].toJsonMapOrEmpty().keys shouldContain EP.results

        val get = endpoint(m, "/user/get")
        get.kind shouldBe EndpointKind.item
        get.outputSchema[SCH.properties].toJsonMapOrEmpty().keys shouldContain EP.item

        val list = endpoint(m, "/users")
        list.kind shouldBe EndpointKind.list
        val listProps = list.outputSchema[SCH.properties].toJsonMapOrEmpty()
        listProps.keys shouldContain EP.items
        listProps.keys shouldContain EP.numItems
        listProps.keys shouldContain EP.hasMore // the example passes hasMore = true
    }

    // "Every JSON output also carries requestUri (String) and duration (number, ms)."
    "every output carries the protocol metadata" {
        for (ep in example().endpoints) {
            val props = ep.outputSchema[SCH.properties].toJsonMapOrEmpty()
            props.keys shouldContain EP.requestUri
            props.keys shouldContain EP.duration
        }
    }

    // "Method defaults to GET" for a list; the example does not pass one.
    "a list endpoint's method defaults to GET" {
        endpoint(example(), "/users").method shouldBe HttpMethod.GET
    }

    // "Input is FLAT" -- the claim that was wrong for longest.
    "a list endpoint's limit is a flat sibling field, not a nested request object" {
        val m = example()
        val types = parseSchemaTypes(m.defs)
        val input = resolveEndpointInputType(endpoint(m, "/users"), types)!!

        // The named input type's own property, lifted to the top level...
        input.properties.keys shouldContain "namePrefix"
        // ... beside limit, as a sibling.
        input.properties.keys shouldContain EP.limit
        // And emphatically NOT wrapped in anything.
        input.properties.keys shouldNotContain "request"
    }

    "inputFields declares fields inline, flat like the rest" {
        val m = example()
        val input = resolveEndpointInputType(endpoint(m, "/user/get"), parseSchemaTypes(m.defs))!!
        input.properties.keys shouldContainExactlyInAnyOrder listOf("id")
        input.required shouldContain "id"
    }

    // "Paths are matched exactly (path:method) ... there is no path-parameter extraction".
    "an endpoint is keyed by its exact path and method" {
        endpoint(example(), "/user/rename").collationKey shouldBe "/user/rename:POST"
    }

    // --- the Files section --------------------------------------------------------------------------------

    "both file endpoints are of kind file" {
        fileExample().endpoints.forEach { it.kind shouldBe EndpointKind.file }
    }

    // "Its output schema is OpenAPI's {"type": "string", "format": "binary"}".
    "a download's output schema declares binary content, with no envelope" {
        val download = endpoint(fileExample(), "/file/download")
        // The literal values the skill quotes -- OpenAPI's, so not ours to change.
        download.outputSchema[SCH.type] shouldBe "string"
        download.outputSchema[SCH.format] shouldBe "binary"
        // No results/item/items wrapper: the response IS the file.
        download.outputSchema[SCH.properties] shouldBe null
    }

    // "Its *response* is ordinary JSON under `results` -- an upload's answer is metadata, not a file."
    "an upload answers under results, like a general endpoint" {
        val upload = endpoint(fileExample(), "/file/upload")
        upload.outputSchema[SCH.properties].toJsonMapOrEmpty().keys shouldContain EP.results
    }

    "an upload's file field is declared binary" {
        val m = fileExample()
        val input = resolveEndpointInputType(endpoint(m, "/file/upload"), parseSchemaTypes(m.defs))!!
        val file = input.properties["file"]!!.valueType
        file.jsonType shouldBe SCT.string
        file.format shouldBe SFMT.binary
    }

    // The skill's default: "a body-carrying request; POST unless the caller says otherwise", and a download
    // is a GET.
    "the file endpoints' methods default as documented" {
        endpoint(fileExample(), "/file/upload").method shouldBe HttpMethod.POST
        endpoint(fileExample(), "/file/download").method shouldBe HttpMethod.GET
    }

    // Transcribed from the skill's file-store example, in the Files section: the bucket declared as a component
    // declares it, then the calls in the order the skill shows them, over the store a unit test runs on.
    "a file is kept in the file store, in a bucket the component declared" {
        val collector = SchemaCollector()
        collector.addFileBucket(FileBucketDef("client-files", "Files a client's people upload."))
        val config = KdrInstanceConfig("endpointSkillFiles", ENV.unit, ENV.liveSource)
        config.put(SchemaCollector.key, collector)
        val cxt = KdrCxt("endpointSkillFiles", config)
        config.put(FileStoreService.serviceName, FileStoreService().apply { onCreate(cxt); checkInit(cxt) })
        val file = ContentData("PNG", "image/png", saveAsFilename = "logo.png")

        val files = FileStoreService.get(cxt).forOwner(cxt, "acme")
        val meta = files.put(cxt, "client-files", "clients/acme/logo", file, extra = mapOf("purpose" to "brand"))

        val download = files.get(cxt, "client-files", "clients/acme/logo")?.toContentData()
            ?: throw KdrException("No such file.", code = EXC.notFound)

        // "answers its FileMeta -- type, size, SHA-256, the uploaded name, who and when, your extra".
        meta.mimeType shouldBe "image/png"
        meta.size shouldBe 3
        meta.fileName shouldBe "logo.png"
        meta.extra shouldBe mapOf("purpose" to "brand")
        download.mimeType shouldBe "image/png"
        // "answer the metadata without fetching the file".
        files.meta(cxt, "client-files", "clients/acme/logo")?.hash shouldBe meta.hash
        files.list(cxt, "client-files", limit = 100).map { it.key } shouldBe listOf("clients/acme/logo")
        // "the service's own calls ... refuse a key in any client's folder".
        shouldThrow<KdrException> { FileStoreService.get(cxt).get(cxt, "client-files", "clients/acme/logo") }
        // "A bucket nobody declared is refused."
        shouldThrow<KdrException> { files.get(cxt, "undeclared-files", "x") }
        // "delete(...) says whether there was one."
        files.delete(cxt, "client-files", "clients/acme/logo") shouldBe true
        files.delete(cxt, "client-files", "clients/acme/logo") shouldBe false
    }

    // Transcribed from the skill's large-file example (issue #1835): two parts, the hash handed in, a move to the key
    // the hash names, and a range read back.
    "a large file arrives in parts, is named by its hash, and is read in ranges" {
        val collector = SchemaCollector()
        collector.addFileBucket(FileBucketDef("client-files", "Files a client's people upload."))
        val config = KdrInstanceConfig("endpointSkillLargeFiles", ENV.unit, ENV.liveSource)
        config.put(SchemaCollector.key, collector)
        val cxt = KdrCxt("endpointSkillLargeFiles", config)
        config.put(FileStoreService.serviceName, FileStoreService().apply { onCreate(cxt); checkInit(cxt) })
        val files = FileStoreService.get(cxt).forOwner(cxt, "acme")
        val upload = object { val id = "u1" }
        val firstChunk = ByteArray(FPART.minPartSize.toInt()) { (it % 13).toByte() }
        val lastChunk = ByteArray(100) { 7 }
        val runningHash = Sha256().update(firstChunk).update(lastChunk)

        val key = "clients/acme/staging/${upload.id}"
        val token = files.beginStaged(cxt, "client-files", key, "video/mp4")
        val parts = listOf(
            files.putPart(cxt, "client-files", key, token, 1, firstChunk), // at least 5 MiB: not the last
            files.putPart(cxt, "client-files", key, token, 2, lastChunk),
        )
        val stored = files.completeStaged(cxt, "client-files", key, token, parts, "video/mp4", hash = runningHash.hexDigest())
        files.move(cxt, "client-files", key, "clients/acme/files/${stored.hash}")

        val range = files.openRange(cxt, "client-files", "clients/acme/files/${stored.hash}", offset = 1_000, length = 64)?.stream?.use { it.readAllBytes() }

        range?.toList() shouldBe firstChunk.copyOfRange(1_000, 1_064).toList()
        stored.size shouldBe firstChunk.size.toLong() + 100
        // The hash handed in is the content's: a whole read, which checks it, agrees.
        files.get(cxt, "client-files", "clients/acme/files/${stored.hash}").shouldNotBeNull().meta.hash shouldBe stored.hash
    }

    // Transcribed from the skill's meta-only read, in the Files section: beside a download, by its inputs.
    fun fileMetaExample(): SchModule = schemaModule(cxt, "file") {
        fileDownloadEndpoint("/file/download", "Download a file by id.",
            inputFields = { field("id", "Id of the file.", required = true) }) { c, request ->
            FileStoreService.get(c).forOwner(c, "acme").get(c, "client-files", "clients/acme/${request["id"]}")?.toContentData()
                ?: throw KdrException("No such file.", code = EXC.notFound)
        }

        fileMetaEndpoint("/file/download/meta", "What a file is, without the file.",
            inputFields = { field("id", "Id of the file.", required = true) }) { c, request ->
            FileStoreService.get(c).forOwner(c, "acme").meta(c, "client-files", "clients/acme/${request["id"]}")
        }
    }

    // "an endpoint answering the file's FileMeta under item, at the download's path with /meta after it"; "the
    // builder declares the FileMeta type in the module".
    "the skill's meta-only read is a GET item beside its download, and brings FileMeta with it" {
        val m = fileMetaExample()
        val meta = endpoint(m, "/file/download/meta")
        meta.kind shouldBe EndpointKind.item
        meta.method shouldBe HttpMethod.GET
        m.defs.keys shouldContain "file.${FMETA.infoTypeName}"
        endpoint(m, "/file/download").kind shouldBe EndpointKind.file
    }

    // --- the Cursor paging section ------------------------------------------------------------------------

    // Transcribed from the skill's "Cursor paging" section, over a stand-in `Thing` and its sorted list.
    class Thing(val id: String) {
        fun toJsonMap(): Map<String, Any?> = mapOf("id" to id)
    }
    val sortedThings = listOf(Thing("a"), Thing("b"), Thing("c"))
    val queryId = "things"

    fun cursorExample(): SchModule = schemaModule(cxt, "thing") {
        type("Thing") { type = SCT.kObject; property("id", "The thing's id.") }

        listEndpoint("/thing/list", "Every thing, in id order.", outputRef = "Thing", cursorPaged = true) { _, request ->
            cursorPage(request, queryId, sortedThings, { it.id }, naturalOrder(), CursorKeys.string) { it.toJsonMap() }
        }
    }

    // "The framework then adds an `after` input beside `limit`, declares an optional `next` in the output, and
    // declares `hasMore`."
    "a cursor-paged listing takes after, and declares next and hasMore" {
        val m = cursorExample()
        val ep = endpoint(m, "/thing/list")
        val input = resolveEndpointInputType(ep, parseSchemaTypes(m.defs))!!
        input.properties.keys shouldContain EP.after
        input.properties.keys shouldContain EP.limit
        val out = ep.outputSchema[SCH.properties].toJsonMapOrEmpty()
        out.keys shouldContain EP.next
        out.keys shouldContain EP.hasMore
    }

    // "The caller sends each page's `next` back as `after` and stops when a page has none."
    "the skill's handler walks its list to the end by next" {
        val handler = endpoint(cursorExample(), "/thing/list").handler
        val seen = mutableListOf<Any?>()
        @Suppress("CanBeVal") var after: String? = null
        while (true) {
            val page = handler(cxt, mapOf(EP.limit to 2, EP.after to after)) as ListPage
            seen.addAll(page.items.map { it.toJsonMapOrEmpty()["id"] })
            page.hasMore shouldBe (page.next != null)
            after = page.next ?: break
        }
        seen shouldBe listOf("a", "b", "c")
    }

    // "A cursor from a different query is a 400, as is ... one whose key is not this listing's shape. Never the
    // first page".
    "the skill's handler refuses a cursor that is not its own" {
        val handler = endpoint(cursorExample(), "/thing/list").handler
        for (after in listOf(CursorToken.encode("otherQuery", listOf("a")), CursorToken.encode(queryId, listOf(5)))) {
            shouldThrow<KdrException> { handler(cxt, mapOf(EP.limit to 2, EP.after to after)) }.code shouldBe EXC.badInput
        }
    }

    // Transcribed from the skill's actsAs example (issue #2033).
    "an endpoint acting as a service principal says so, and the principal names its client" {
        val component = object : ComponentDefinition {
            override val providerName: String = "acmeComponent"

            override fun servicePrincipals(cxt: KdrCxt): List<ServicePrincipalDef> =
                listOf(ServicePrincipalDef("svc-videos", "acme", "Reads acme's released videos for anyone."))
        }
        val principals = component.servicePrincipals(cxt)
        fun releasedVideos(c: KdrCxt): List<Map<String, Any?>> = listOf(mapOf("id" to c.userProfile.client))
        val module = schemaModule(cxt, "acme") {
            type("Video") { type = SCT.kObject; property("id", "The video's form.") }
            listEndpoint("/svcp/acme/videos", "acme's released videos.", outputRef = "Video", actsAs = "svc-videos") { c, _ ->
                // c acts as svc-videos, which reads acme as an editor does: this filter is all that narrows what anyone sees.
                releasedVideos(c)
            }
        }
        endpoint(module, "/svcp/acme/videos").actsAs shouldBe principals.single().name
        principals.single().client shouldBe "acme"
        ServicePrincipals.checkDeclared(principals.map { DeclaredPrincipal(it, "acmeComponent") })
    }

    // Transcribed from the skill's SiteForms example (issue #2034).
    "an endpoint's site forms and their files are declared with SiteForms' output type and acting as the principal" {
        fun isShown(form: SiteForm): Boolean = form.isApproved("review", "accept") && form.data("acmeTalk")["public"] == true
        val module = schemaModule(cxt, "acme") {
            listEndpoint("/svcp/acme/talks", "acme's accepted talks.", outputRef = SiteForms.formType, actsAs = "svc-talks") { c, _ ->
                SiteForms.ofTypes(c, setOf("talk"), setOf("acmeTalk")).filter(::isShown)
                    .sortedBy { it.data("acmeTalk")["at"].toString() }.map { it.toMap() }
            }
            fileDownloadEndpoint(
                "/svcp/acme/talkFile", "A file one of acme's accepted talks names.", actsAs = "svc-talks",
                inputFields = { field("fileId", "The file.", required = true) },
            ) { c, request -> SiteForms.file(c, request["fileId"].toOptStr().orEmpty(), setOf("talk"), setOf("acmeTalk"), ::isShown) }
        }
        endpoint(module, "/svcp/acme/talks").outputSchema.toString() shouldContain SiteForms.formType
        endpoint(module, "/svcp/acme/talkFile").kind shouldBe EndpointKind.file
        listOf("/svcp/acme/talks", "/svcp/acme/talkFile").forEach { endpoint(module, it).actsAs shouldBe "svc-talks" }
    }

    // Transcribed from the skill's options-provider example.
    "a module carries the options providers declared in it" {
        val module = schemaModule(cxt, "clientCatalog") {
            optionsProvider(CLD.clientOptions, storedConfigMayName = true) { c, _ ->
                namableClients(c).map { SchOption(it.clientId, clientLabel(it.clientId, it.name)) }
            }
        }
        module.optionsProviders.keys shouldContain CLD.clientOptions
        module.storedConfigMayName shouldContain CLD.clientOptions
    }
})
