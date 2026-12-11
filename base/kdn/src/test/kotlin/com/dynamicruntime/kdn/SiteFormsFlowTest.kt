package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.datafile.DFILE
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.filekind.FKIND
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.SFORM
import com.dynamicruntime.common.gedra.SiteForm
import com.dynamicruntime.common.gedra.SiteForms
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.user.ReadScopeRules
import com.dynamicruntime.common.user.ServicePrincipalDef
import com.dynamicruntime.common.user.ServicePrincipals
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The helpers for an endpoint answering a site's anonymous visitors (issue #2034), over real HTTP: a fixture client
 * defined in code whose talks a service principal lists for anyone -- those accepted and marked public, in order -- and
 * whose slides it serves. A memo, another ftype of the same client, never appears, though it is accepted and public too;
 * a file is served only when a listed talk names it in the talk's own trait, and every other file is the 404 a file that
 * does not exist is.
 */
class SiteFormsFlowTest : StringSpec({
    // Its own instance (issue #1075): SiteFormsFixtureComponent, a fixture component no shared entry has.
    val cxt = Startup.mkTestBootCxt("siteForms", "siteFormsTest", emptyMap(), listOf(SiteFormsFixtureComponent()))
    val client = SiteFormsFixtureComponent.client
    val admin = TestUser.create(cxt, "chief@$client.test", level = ROLE.admin, userClient = client)

    fun png(seed: Int): ByteArray =
        byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A) +
            ByteArray(292) { (it + seed).toByte() }

    fun upload(name: String, bytes: ByteArray): String {
        val sent = admin.client.sendRawBodyRequest(DFILE.uploadPath, mapOf(DFILE.name to name, DFILE.mimeType to "image/png"), bytes)
            .rptResponseData?.jsonMap().shouldNotBeNull()
        return sent[EP.results].toJsonMapOrEmpty()[DFILE.fileId].toOptStr().shouldNotBeNull()
    }

    /** A form of [ftype] with a talk, and a backstage note when [notes] names a file; accepted in review when [accepted]. */
    fun form(
        ftype: String, title: String, public: Boolean, at: String, slides: String?, notes: String? = null, accepted: Boolean = true,
        sheet: String? = null,
    ): String {
        val talk = buildMap {
            put("title", title)
            put("public", public)
            put("at", at)
            slides?.let { put("slides", it) }
        }
        val entries = listOfNotNull(
            mapOf(GE.traitId to GT.ftype, GE.data to mapOf(GT.ftypeField to ftype)),
            mapOf(GE.traitId to SiteFormsFixtureComponent.talk, GE.data to talk),
            notes?.let { mapOf(GE.traitId to SiteFormsFixtureComponent.backstage, GE.data to mapOf("notes" to it)) },
            sheet?.let { mapOf(GE.traitId to SiteFormsFixtureComponent.rating, GE.data to mapOf("stars" to 4, "sheet" to it)) },
        )
        val gid = admin.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries))[GDF.gedraId].toOptStr().shouldNotBeNull()
        admin.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to SiteFormsFixtureComponent.review))
        if (accepted) {
            admin.postData(
                GEP.workflowApprove,
                mapOf(
                    GDF.gedraId to gid, GDF.workflowId to SiteFormsFixtureComponent.review,
                    GDF.taskId to SiteFormsFixtureComponent.accept,
                ),
            )
        }
        return gid
    }

    val slides1 = upload("one.png", png(1))
    val notes1 = upload("notes.png", png(2))
    val slides2 = upload("two.png", png(3))
    val hiddenSlides = upload("hidden.png", png(4))
    val memoSlides = upload("memo.png", png(5))
    val sheet = upload("sheet.png", png(6))

    val later = form("talk", "Later", public = true, at = "2027-03-02T10:00:00Z", slides = slides1, notes = notes1, sheet = sheet)
    val earlier = form("talk", "Earlier", public = true, at = "2027-03-01T10:00:00Z", slides = slides2)
    form("talk", "Private", public = false, at = "2027-03-03T10:00:00Z", slides = hiddenSlides)
    form("talk", "Pending", public = true, at = "2027-03-04T10:00:00Z", slides = null, accepted = false)
    val memo = form("memo", "A memo", public = true, at = "2027-02-01T10:00:00Z", slides = memoSlides)

    // A talk of another client, which defines a `talk` type too.
    val otherClient = SiteFormsFixtureComponent.otherClient
    val otherAdmin = TestUser.create(cxt, "chief@$otherClient.test", level = ROLE.admin, userClient = otherClient)
    val otherTalk = otherAdmin.postItem(
        GEP.formDocCreate,
        mapOf(
            GDF.entries to listOf(
                mapOf(GE.traitId to GT.ftype, GE.data to mapOf(GT.ftypeField to "talk")),
                mapOf(GE.traitId to SiteFormsFixtureComponent.otherTalk, GE.data to mapOf("title" to "Elsewhere")),
            ),
        ),
    )[GDF.gedraId].toOptStr().shouldNotBeNull()

    val anonymous = TestHttpClient(cxt.instanceConfig)

    fun file(fileId: String, range: String? = null) = try {
        range?.let { anonymous.setHeader("Range", it) }
        anonymous.sendGetRequest(SiteFormsFixtureComponent.file, mapOf(DFILE.fileId to fileId))
    } finally {
        anonymous.curHeaders.remove("range")
    }

    "the talks listed are only the talk ftype's, accepted and public, in order, with the named trait and their approvals" {
        val items = anonymous.sendJsonGetRequest(SiteFormsFixtureComponent.talks)[EP.items].toJsonListOfMaps()
        items.map { it[SFORM.id] } shouldBe listOf(earlier, later)
        items.none { it[SFORM.id] == memo } shouldBe true
        val first = items.first()
        // Only the trait the endpoint named: not the backstage notes, and not the form's type.
        first[SFORM.traits].toJsonMapOrEmpty().keys shouldBe setOf(SiteFormsFixtureComponent.talk)
        first[SFORM.traits].toJsonMapOrEmpty()[SiteFormsFixtureComponent.talk].toJsonMapOrEmpty()["title"] shouldBe "Earlier"
        items[1][SFORM.traits].toJsonMapOrEmpty().keys shouldBe setOf(SiteFormsFixtureComponent.talk)
        val approval = first[SFORM.approvals].toJsonListOfMaps().single()
        approval[SFORM.workflow] shouldBe SiteFormsFixtureComponent.review
        approval[SFORM.task] shouldBe SiteFormsFixtureComponent.accept
        approval[SFORM.approvedAt].shouldNotBeNull()
        first[SFORM.createdAt].shouldNotBeNull()
        first[SFORM.updatedAt].shouldNotBeNull()
    }

    "a listed talk's slides are served a range at a time, to anyone" {
        val whole = file(slides1)
        whole.rptStatusCode shouldBe EXC.ok
        whole.rptResponseBytes!!.toList() shouldBe png(1).toList()
        whole.rptResponseMimeType shouldBe "image/png"
        whole.rptResponseHeaders["etag"].shouldNotBeNull()
        whole.rptResponseHeaders["cache-control"]?.single() shouldBe "private, no-cache"
        val part = file(slides1, "bytes=10-19")
        part.rptStatusCode shouldBe 206
        part.rptResponseBytes!!.toList() shouldBe png(1).copyOfRange(10, 20).toList()
    }

    "every other file is a 404, as one that does not exist is" {
        val missing = file("$client:dataFile:nosuch").rptResponseData?.jsonMap().shouldNotBeNull()
        missing[EP.status] shouldBe EXC.notFound
        // In another trait of a listed talk, named by a talk the filter leaves out, and named only by a memo.
        for (fileId in listOf(notes1, hiddenSlides, memoSlides)) {
            val answer = file(fileId).rptResponseData?.jsonMap().shouldNotBeNull()
            answer[EP.status] shouldBe EXC.notFound
            answer[EP.errorMessage] shouldBe missing[EP.errorMessage]
        }
    }

    "a file is served to a filter that reads another trait, and never for a file named only there (issue #2080)" {
        val asPrincipal = cxt.mkSubContext("siteForms", client).also { ServicePrincipals.bind(it, SiteFormsFixtureComponent.principal) }
        val talk = setOf(SiteFormsFixtureComponent.talk)
        val backstage = setOf(SiteFormsFixtureComponent.backstage)
        // Shown when the organizers left notes: only the later talk has them.
        fun hasNotes(form: SiteForm) = form.data(SiteFormsFixtureComponent.backstage)["notes"] != null
        fun serve(fileId: String, filterTraits: Set<String>) = try {
            SiteForms.file(asPrincipal, fileId, setOf("talk"), talk, ::hasNotes, filterTraits).saveAsFilename
        } catch (e: KdrException) {
            e.code
        }
        serve(slides1, backstage) shouldBe "one.png"
        // Without them, the filter sees no notes, as before; the earlier talk has none; and notes1 is named only in backstage.
        serve(slides1, emptySet()) shouldBe EXC.notFound
        serve(slides2, backstage) shouldBe EXC.notFound
        serve(notes1, backstage) shouldBe EXC.notFound
    }

    "a trait a read rule hides from the caller is in no form, and a file it alone names is not served (issue #2078)" {
        val asPrincipal = cxt.mkSubContext("siteForms", client).also { ServicePrincipals.bind(it, SiteFormsFixtureComponent.principal) }
        val talk = SiteFormsFixtureComponent.talk
        val rating = SiteFormsFixtureComponent.rating
        val talks = SiteForms.ofTypes(asPrincipal, setOf("talk"), setOf(talk, rating))
        talks.single { it.id == later }.traits.keys shouldBe setOf(talk)
        // Served through neither the trait that hides it, nor a filter reading that trait.
        fun serve(traits: Set<String>, filterTraits: Set<String> = emptySet()) = try {
            SiteForms.file(asPrincipal, sheet, setOf("talk"), traits, { true }, filterTraits).saveAsFilename
        } catch (e: KdrException) {
            e.code
        }
        serve(setOf(rating)) shouldBe EXC.notFound
        serve(setOf(talk), setOf(rating)) shouldBe EXC.notFound
        // The client's administrator is given it, and the file.
        val profile = UserService.get(cxt).queryByUserId(cxt, admin.userId).shouldNotBeNull().toUserProfile()
        val asAdmin = cxt.mkSubContext("siteForms", client).also { it.bindToUserProfile(profile) }
        val theirs = SiteForms.ofTypes(asAdmin, setOf("talk"), setOf(talk, rating)).single { it.id == later }
        theirs.data(rating)["stars"] shouldBe 4L
        SiteForms.file(asAdmin, sheet, setOf("talk"), setOf(rating), { true }).saveAsFilename shouldBe "sheet.png"
    }

    "a caller who may read every client reads only the one it acts in" {
        val deploymentAdmin = TestUser.create(
            cxt, "deploy@$client.test", level = ROLE.admin, capabilities = listOf(ROLE.allClients), userClient = client,
        )
        val profile = UserService.get(cxt).queryByUserId(cxt, deploymentAdmin.userId).shouldNotBeNull().toUserProfile()
        val asClient = cxt.mkSubContext("siteForms", client).also { it.bindToUserProfile(profile) }
        ReadScopeRules.forCaller(asClient).isUnrestricted shouldBe true
        val ids = SiteForms.ofTypes(asClient, setOf("talk"), setOf(SiteFormsFixtureComponent.talk)).map { it.id }
        ids.contains(later) shouldBe true
        ids.contains(otherTalk) shouldBe false
    }

    "an ftype that does not say who may set it or the client does not define, and a trait it has none of or keys, are refused" {
        val asClient = cxt.mkSubContext("siteForms", client)
        val talk = setOf(SiteFormsFixtureComponent.talk)
        fun refusal(ftypes: Set<String>, traits: Set<String>): String =
            shouldThrow<KdrException> { SiteForms.ofTypes(asClient, ftypes, traits) }.message.orEmpty()
        refusal(setOf("talk", "open"), talk) shouldContain "does not say who may set it"
        refusal(setOf("nosuch"), talk) shouldContain "has no form type 'nosuch'"
        refusal(setOf("talk"), setOf("${client}Talks")) shouldContain "have no trait '${client}Talks'"
        refusal(setOf("talk"), setOf(SiteFormsFixtureComponent.yearly)) shouldContain "has a primary key"
        // The file helper refuses the same, before it reads anything.
        val fileRefusal = shouldThrow<KdrException> { SiteForms.file(asClient, slides1, setOf("open"), talk, shown = { true }) }
        fileRefusal.message.orEmpty() shouldContain "does not say who may set it"
    }
})

/**
 * A fixture component (issue #2034): a client defined in code whose talks and memos share a trait, a second client with
 * a `talk` type of its own, a service principal of the first, and two endpoints in the `svcp` section acting as it --
 * the accepted, public talks in order, and a file one of them names in its talk.
 */
class SiteFormsFixtureComponent : ComponentDefinition {
    override val providerName: String = "siteFormsFixture"
    override val ownerRoot: String = namespace

    override fun gedraConfigs(cxt: KdrCxt): List<GedraConfig> = listOf(
        gedraConfig(cxt, "main", clientNamespace(otherClient), otherClient) {
            defineClient(
                ClientDef(
                    clientId = otherClient, name = otherClient, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            trait("TalkEntry", otherTalk, setOf(GedraDataType.formDoc), "A talk.") { property("title", "Its title.") }
            ftype("talk", "Talk", setWhen = CFACTS.hasAdminLevel) { trait(otherTalk) }
        },
        gedraConfig(cxt, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    userLabels = listOf("organizer"),
                ),
            )
            cfact("accepted", "Review", "The talk was accepted.", scope = CScope.engagement)
            cfact("isOrganizer", "People", "True when the caller holds the organizer label.", userLabel = "organizer", scope = CScope.caller)
            trait("TalkEntry", talk, setOf(GedraDataType.formDoc), "A talk.") {
                property("title", "Its title.")
                property("public", "Whether the site may show it.") { type = SCT.boolean }
                property("at", "When it is given.") { dateTime() }
                property("slides", "Its slides.") { dataFile(FKIND.png) }
            }
            trait("BackstageEntry", backstage, setOf(GedraDataType.formDoc), "What only the organizers see.") {
                property("notes", "The organizers' notes.") { dataFile(FKIND.png) }
            }
            // Read only by an organizer (issue #2078): a site's principal holds no label, so is never given it.
            trait("RatingEntry", rating, setOf(GedraDataType.formDoc), "The organizers' rating.", readWhen = "isOrganizer") {
                property("stars", "How many stars.") { type = SCT.integer }
                property("sheet", "The rating sheet.") { dataFile(FKIND.png) }
            }
            trait("YearlyEntry", yearly, setOf(GedraDataType.formDoc), "One record a year.") {
                primaryKey("year")
                property("year", "The year.", required = true) { type = SCT.integer }
            }
            ftype("talk", "Talk", setWhen = CFACTS.hasAdminLevel) { trait(talk) }
            ftype("memo", "Memo", setWhen = CFACTS.hasAdminLevel) { trait(talk) }
            ftype("open", "Open")
            workflow(review, WfEntry.normal) {
                task(accept, "Accept the talk") {
                    approval("accepted", prompt = "Accept the talk.", button = "Accept", approveWhen = CFACTS.hasAdminLevel)
                }
            }
        },
    )

    override fun servicePrincipals(cxt: KdrCxt): List<ServicePrincipalDef> =
        listOf(ServicePrincipalDef(principal, client, "Reads the fixture client's talks for anyone."))

    override fun addSchema(cxt: KdrCxt, collector: SchemaCollector) {
        collector.addModule(
            schemaModule(cxt, namespace) {
                listEndpoint(
                    talks, "The accepted, public talks, earliest first.", outputRef = SiteForms.formType, actsAs = principal,
                ) { c, _ ->
                    talksOf(c).map { it.toMap() }
                }
                fileDownloadEndpoint(
                    file, "A file a listed talk names in its talk.", actsAs = principal,
                    inputFields = { field(DFILE.fileId, "The file.", required = true) },
                ) { c, request ->
                    SiteForms.file(c, request[DFILE.fileId].toOptStr().orEmpty(), setOf("talk"), setOf(talk), ::isShown)
                }
            },
        )
    }

    /** The endpoints' filter: a talk accepted in review and marked public. */
    private fun isShown(form: SiteForm): Boolean = form.isApproved(review, accept) && form.data(talk)["public"] == true

    private fun talksOf(cxt: KdrCxt): List<SiteForm> =
        SiteForms.ofTypes(cxt, setOf("talk"), setOf(talk)).filter(::isShown).sortedBy { it.data(talk)["at"].toString() }

    @Suppress("ConstPropertyName")
    companion object {
        const val namespace = "sitefixture"
        const val client = "site2034"
        const val talk = "${client}Talk"
        const val backstage = "${client}Backstage"
        const val yearly = "${client}Yearly"
        const val rating = "${client}Rating"
        const val otherClient = "site2034b"
        const val otherTalk = "${otherClient}Talk"
        const val review = "review"
        const val accept = "accept"
        const val principal = "svc-site"
        // In the svcp section (issue #2080), where every endpoint acts as a principal.
        const val talks = "/svcp/fixture/talks"
        const val file = "/svcp/fixture/file"
    }
}
