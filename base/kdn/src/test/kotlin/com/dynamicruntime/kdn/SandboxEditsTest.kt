package com.dynamicruntime.kdn

import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrTimer
import com.dynamicruntime.common.context.SPAN
import com.dynamicruntime.common.context.UPF
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.CFEP
import com.dynamicruntime.common.gedra.COV
import com.dynamicruntime.common.gedra.CPY
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.EDM
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraConfigType
import com.dynamicruntime.common.gedra.GedraId
import com.dynamicruntime.common.gedra.MNU
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.sandboxOf
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.gedra.CIT
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.TraitDesign
import com.dynamicruntime.common.gedra.TraitFieldDesign
import com.dynamicruntime.common.gedra.TraitFieldKind
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.matchers.collections.shouldContain
import com.dynamicruntime.common.gedra.CWF
import com.dynamicruntime.common.gedra.workflow.WFT
import com.dynamicruntime.common.gedra.workflow.WfTaskSlot
import com.dynamicruntime.common.gedra.workflow.WfTemplateSlots
import com.dynamicruntime.common.gedra.workflow.WfTraitRef
import com.dynamicruntime.common.http.request.RequestHandler
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/**
 * Configuration edits made from inside a Shadow Sandbox act on its parent, as drafts (issue #930). A sandbox runs its
 * parent's **latest** configuration, so an edit there writes the parent's editable revision and reloads: the sandbox
 * shows it at once, a published-only parent keeps running what it published, and publishing makes it live. A client
 * with a sandbox is changed there alone (issue #1824): the editors (copy, #918; menu, #919) and the bundle endpoints
 * refuse a change made from the client itself, and the editors save drafts from the sandbox, publishing at once for a
 * client without one, as before. One booted instance; a parent client per case.
 */
class SandboxEditsTest : StringSpec({
    val cxt = TestInstances.default("sandboxEdits930")
    val svc = GedraConfigService.get(cxt)

    /** Defines [parent] -- with a sandbox unless [sandbox] is false -- publishes it, and makes it published-only when asked. */
    fun defineParent(parent: String, sandbox: Boolean = true, publishedOnly: Boolean = false) {
        val setup = cxt.mkSubContext("setup", parent).also { it.userId = 9301L }
        val config = gedraConfig(cxt, "main", clientNamespace(parent), parent) {
            defineClient(
                ClientDef(
                    clientId = parent, name = "Client $parent", usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local), sandbox = sandbox,
                ),
            )
        }
        svc.writeConfig(setup, config)
        svc.publish(setup, listOf(GedraId.of(GedraConfigType.configDoc, parent, "main")))
        if (publishedOnly) svc.setPublishedOnly(setup, parent, true)
        GedraConfigReload.reloadClient(cxt, parent)
    }

    /** What [client]'s people read for the home brand. */
    fun brand(client: String): String? =
        MarkdownFragmentService.get(cxt).effectiveFragmentsFor(cxt, HFRAG.home, client)?.content?.get("home")?.get("brand")

    fun setBrand(user: TestUser, value: String, client: String? = null): Map<String, Any?> = user.postData(
        CPY.setPath,
        buildMap {
            client?.let { put(COV.client, it) }
            put(COV.fileId, HFRAG.home); put(COV.namespaceField, "home"); put(COV.key, "brand"); put(COV.value, value)
        },
    )

    fun copyPublished(client: String): Boolean? =
        svc.readLatest(cxt.mkSubContext("check", client), GedraId.of(GedraConfigType.configDoc, client, CPY.copyConfigName))?.isPublished

    fun cfacts(client: String): Set<String> = SchemaService.get(cxt).cfactsFor(client).names

    "a copy edit for a client with a sandbox stays a draft the sandbox shows, until it is published" {
        val parent = "sbxdraft"
        defineParent(parent, publishedOnly = true)
        val shipped = brand(parent)
        val admin = TestUser.create(cxt, "chief@$parent.test", level = ROLE.admin, userClient = parent)
        // The change, its publish, and the reload are made in the sandbox, where a client with one is changed.
        admin.postData(AEP.openSandbox, emptyMap())

        val saved = setBrand(admin, "Draft Brand")
        saved[CPY.mode] shouldBe EDM.draft
        saved[COV.value] shouldBe "Draft Brand"
        brand(sandboxOf(parent)) shouldBe "Draft Brand"
        brand(parent) shouldBe shipped
        copyPublished(parent) shouldBe false

        admin.postData(CFEP.bundlePublish, mapOf(CFEP.names to listOf(CPY.copyConfigName)))
        admin.postData(CFEP.reload, emptyMap())
        brand(parent) shouldBe "Draft Brand"
    }

    "a copy edit for a client without a sandbox still publishes at once" {
        val parent = "sbxnolive"
        defineParent(parent, sandbox = false, publishedOnly = true)
        val admin = TestUser.create(cxt, "chief@$parent.test", level = ROLE.admin, userClient = parent)
        val saved = setBrand(admin, "Live Brand")
        saved[CPY.mode] shouldBe EDM.live
        brand(parent) shouldBe "Live Brand"
        copyPublished(parent) shouldBe true
    }

    // A draft made from the client itself would be a change nobody there sees: the sandbox is where it is previewed and
    // published, so it is the one way in (issue #1824). Whether the client runs published configuration only is the
    // client's own setting, not its configuration, and is still set from the client.
    "a client with a sandbox is changed from the sandbox alone, while its tier is still set from the client (issue #1824)" {
        val parent = "sbxonly"
        defineParent(parent)
        val sandbox = sandboxOf(parent)
        val shipped = brand(parent)
        val admin = TestUser.create(cxt, "chief@$parent.test", level = ROLE.admin, userClient = parent)
        val refusal = "Client '$parent' has a sandbox, so its configuration is changed in the sandbox, '$sandbox', where a " +
            "change is previewed and published. Nothing was changed."
        val fact = "${parent}Ready"
        val write = mapOf(
            CFEP.name to "extra", CFEP.namespaceField to clientNamespace(parent),
            CFEP.slots to mapOf(
                CCT.cfactDef to listOf(mapOf(CCT.name to fact, CCT.group to "grp", CCT.description to "Ready.", CCT.toFrontend to false,
                    CCT.scope to "form")),
            ),
        )
        fun latest(name: String) = svc.readLatest(cxt.mkSubContext("check", parent), GedraId.of(GedraConfigType.configDoc, parent, name))

        // From the client itself, an editor's save and a bundle write are both refused, and nothing is stored.
        val copySet = mapOf(COV.fileId to HFRAG.home, COV.namespaceField to "home", COV.key to "brand", COV.value to "Refused")
        // A 409 the page re-reads on (`notAsExpected`), as for a page that read the client before its sandbox came.
        admin.expectError(EXC.conflict, CPY.setPath, copySet).let {
            it[EP.errorMessage] shouldBe refusal
            it[EP.errorCode] shouldBe EDM.notAsExpected
        }
        admin.expectError(EXC.conflict, CFEP.bundleWrite, write)[EP.errorMessage] shouldBe refusal
        latest(CPY.copyConfigName) shouldBe null
        latest("extra") shouldBe null
        brand(sandbox) shouldBe shipped
        (fact in cfacts(sandbox)) shouldBe false

        // The tier is the client's own, so its toggle answers from the client -- published-only, as a sandbox makes it.
        admin.postData(CFEP.publishedOnly, mapOf(CFEP.publishedOnlyField to true)).let {
            it[CFEP.client] shouldBe parent
            it[CFEP.publishedOnlyField] shouldBe true
        }

        // Naming the sandbox, an administrator of every client saves a draft the sandbox shows.
        setBrand(TestUser.createFullAdmin(cxt, "full@$parent.test"), "From The Sandbox", sandbox)[CPY.mode] shouldBe EDM.draft
        brand(sandbox) shouldBe "From The Sandbox"
        brand(parent) shouldBe shipped
        copyPublished(parent) shouldBe false

        // Signed in to the sandbox, the client's own administrator saves and writes drafts too.
        admin.postData(AEP.openSandbox, emptyMap())
        setBrand(admin, "From Inside")[CPY.mode] shouldBe EDM.draft
        brand(sandbox) shouldBe "From Inside"
        val written = admin.postData(CFEP.bundleWrite, write)
        written[CFEP.client] shouldBe parent
        written[CFEP.published] shouldBe false
        (fact in cfacts(sandbox)) shouldBe true
        (fact in cfacts(parent)) shouldBe false
        brand(parent) shouldBe shipped
    }

    "a copy edit made in the sandbox lands in the parent's configuration, attributed to the parent's user" {
        val parent = "sbxattr"
        defineParent(parent, publishedOnly = true)
        val admin = TestUser.create(cxt, "chief@$parent.test", level = ROLE.admin, userClient = parent)
        val parentUserId = admin.userId
        val sandboxUserId = admin.postData(AEP.openSandbox, emptyMap())[UPF.userId].toOptLong()

        val saved = setBrand(admin, "From The Sandbox")
        saved[CPY.mode] shouldBe EDM.draft
        brand(sandboxOf(parent)) shouldBe "From The Sandbox"
        copyPublished(parent) shouldBe false

        // The parent's listing, read from the sandbox (which has none of its own), shows the edit by the parent's user.
        val entries = admin.getItems(CFEP.slotEntries, mapOf(CFEP.name to CPY.copyConfigName))
        val fragment = entries.single { it[CFEP.slot] == CCT.fragmentDef }
        fragment[GE.updatedBy].toOptLong() shouldBe parentUserId
        sandboxUserId shouldNotBe parentUserId
    }

    "a config write in the sandbox runs there while a published-only parent stays put, and publishing moves the parent" {
        val parent = "sbxbundle"
        defineParent(parent, publishedOnly = true)
        val admin = TestUser.create(cxt, "chief@$parent.test", level = ROLE.admin, userClient = parent)
        admin.postData(AEP.openSandbox, emptyMap())
        val fact = "${parent}Ready"
        val written = admin.postData(
            CFEP.bundleWrite,
            mapOf(
                CFEP.name to "extra", CFEP.namespaceField to clientNamespace(parent),
                CFEP.slots to mapOf(
                    CCT.cfactDef to listOf(mapOf(CCT.name to fact, CCT.group to "grp", CCT.description to "Ready.",
                        CCT.toFrontend to false, CCT.scope to "form")),
                ),
            ),
        )
        written[CFEP.client] shouldBe parent
        written[CFEP.published] shouldBe false
        (fact in cfacts(sandboxOf(parent))) shouldBe true
        (fact in cfacts(parent)) shouldBe false

        onlyConfig(admin.postData(CFEP.bundlePublish, mapOf(CFEP.names to listOf("extra"))))[CFEP.published] shouldBe true
        (fact in cfacts(parent)) shouldBe true
    }

    "the tier set from the sandbox is the parent's" {
        val parent = "sbxtier"
        defineParent(parent)
        val admin = TestUser.create(cxt, "chief@$parent.test", level = ROLE.admin, userClient = parent)
        admin.postData(AEP.openSandbox, emptyMap())
        admin.postData(CFEP.publishedOnly, mapOf(CFEP.publishedOnlyField to true))[CFEP.client] shouldBe parent
        svc.publishedOnly(cxt, parent) shouldBe true
    }

    // A client with a sandbox is published-only (issue #930): previewing there before going live is the point, so
    // nothing an editor saves is live in the client before it is published -- whatever its tier toggle says.
    "a published definition asking for a sandbox makes the client published-only, toggle or not" {
        val parent = "sbximply"
        defineParent(parent)
        svc.publishedOnly(cxt, parent) shouldBe true
        val admin = TestUser.create(cxt, "chief@$parent.test", level = ROLE.admin, userClient = parent)
        val shipped = brand(parent)
        // Saved naming the sandbox, where a client with one is changed, by an administrator of every client.
        setBrand(TestUser.createFullAdmin(cxt, "full@$parent.test"), "Not Yet", sandboxOf(parent))[CPY.mode] shouldBe EDM.draft
        brand(parent) shouldBe shipped
        brand(sandboxOf(parent)) shouldBe "Not Yet"
        // Switching the toggle off does not take it off the tier: the answer says what the client runs.
        admin.postData(CFEP.publishedOnly, mapOf(CFEP.publishedOnlyField to false))[CFEP.publishedOnlyField] shouldBe true
    }

    // The published definition decides: one asking for a sandbox only in a draft has nothing published to protect.
    "a definition asking for a sandbox only in a draft leaves the client on its latest revision" {
        val parent = "sbxdraftdef"
        val setup = cxt.mkSubContext("setup", parent).also { it.userId = 9301L }
        svc.writeConfig(
            setup,
            gedraConfig(cxt, "main", clientNamespace(parent), parent) {
                defineClient(
                    ClientDef(
                        clientId = parent, name = "Client $parent", usageType = ClientUsageType.dev,
                        audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local), sandbox = true,
                    ),
                )
            },
        )
        svc.publishedOnly(cxt, parent) shouldBe false
        svc.publish(setup, listOf(GedraId.of(GedraConfigType.configDoc, parent, "main")))
        svc.publishedOnly(cxt, parent) shouldBe true
    }

    "a menu edit for a client with a sandbox stays a draft too" {
        val parent = "sbxmenu"
        defineParent(parent, publishedOnly = true)
        val admin = TestUser.create(cxt, "chief@$parent.test", level = ROLE.admin, userClient = parent)
        admin.postData(AEP.openSandbox, emptyMap())
        admin.postData(MNU.setPath, mapOf(COV.itemId to HMENU.docs, MNU.label to "Papers"))[CPY.mode] shouldBe EDM.draft
    }

    "a sandbox user whose admin role does not take effect is refused" {
        val parent = "sbxrefuse"
        defineParent(parent)
        val member = "member@$parent.test"
        TestUser.create(cxt, member, userClient = parent)
        val granted = TestUser.create(cxt, member, level = ROLE.admin, userClient = sandboxOf(parent))
        granted.expectError(EXC.notAuthorized, CPY.setPath, mapOf(COV.fileId to HFRAG.home, COV.namespaceField to "home", COV.key to "brand", COV.value to "x"))
        granted.expectError(EXC.notAuthorized, CFEP.bundles)
    }

    "from inside the sandbox, the definition, its traits, a trait of its own and a workflow are drafts of the parent's (issue #1358)" {
        val parent = "sbxeditors"
        defineParent(parent, publishedOnly = true)
        val admin = TestUser.create(cxt, "chief@$parent.test", level = ROLE.admin, userClient = parent)
        // From here on the session is in the sandbox, and names no client: each call is the sandbox's own.
        admin.postData(AEP.openSandbox, emptyMap())
        val sandbox = sandboxOf(parent)
        fun present(client: String) = ClientService.get(cxt).present(client)!!
        fun latest(name: String) = svc.readLatest(cxt.mkSubContext("check", parent), GedraId.of(GedraConfigType.configDoc, parent, name))

        // The definition: the parent's stored one is what the sandbox's page reads and edits.
        admin.getItem(UADEP.clientDefinition)[CLD.storedDefinition].toJsonMapOrEmpty()[CLD.name] shouldBe "Client $parent"
        admin.postData(UADEP.clientDefinitionSet, mapOf(CLD.name to "Renamed"))[CPY.mode] shouldBe EDM.draft
        present(sandbox).name shouldBe "Renamed (sandbox)"
        present(parent).name shouldBe "Client $parent"

        // The global traits it includes.
        admin.postData(UADEP.clientTraitsSet, mapOf(CLD.includedTraits to listOf(GT.name)))[CPY.mode] shouldBe EDM.draft
        present(sandbox).includedTraits shouldBe listOf(GT.name)
        present(parent).includedTraits shouldBe emptyList()

        // A trait of its own lands in a configuration of the parent's, never one filed under the sandbox.
        val design = TraitDesign(null, "Site safety", "How a site is kept safe.", listOf(TraitFieldDesign(null, "Notes", TraitFieldKind.text)))
        val made = admin.postData(UADEP.clientTraitDesign, mapOf(CIT.design to design.toInfo()))
        made[CPY.mode] shouldBe EDM.draft
        val configName = made[CIT.configName].toString()
        latest(configName)?.isPublished shouldBe false
        svc.readLatest(cxt.mkSubContext("check", sandbox), GedraId.of(GedraConfigType.configDoc, sandbox, configName)) shouldBe null
        // ...and the sandbox's catalog, which reads the parent's stored configuration, lists it.
        admin.getItem(UADEP.clientTraits)[CIT.ownTraits].toJsonListOfMaps().map { it[CIT.configName] } shouldContain configName

        // A workflow made from a template, collecting the trait the draft now includes.
        val slots = WfTemplateSlots(null, WFT.coreDetails, "Site details", listOf(WfTaskSlot("details", "The site",
            listOf(WfTraitRef(GT.name)))))
        val workflow = admin.postData(UADEP.clientWorkflowSave, mapOf(CWF.slots to slots.toInfo()))
        workflow[CPY.mode] shouldBe EDM.draft
        val workflowConfig = workflow[CWF.configName].toString()
        latest(workflowConfig)?.isPublished shouldBe false
        admin.getItem(UADEP.clientWorkflows)[CWF.workflows].toJsonListOfMaps().size shouldBe 1

        // Whether there is a sandbox stays the parent's to say.
        admin.expectError(EXC.badInput, UADEP.clientSandbox, mapOf(CLD.sandbox to false))

        // Published together from the sandbox, the parent runs all of it.
        admin.postData(CFEP.bundlePublish, mapOf(CFEP.names to listOf("main", configName, workflowConfig)))
        GedraConfigReload.reloadClient(cxt, parent)
        present(parent).name shouldBe "Renamed"
        present(parent).includedTraits shouldBe listOf(GT.name)
    }

    // A write made from the sandbox runs in the parent, and reloads the parent and with it the sandbox, so the sandbox
    // shows it. One asking for the reload itself reloaded them once more after that (issue #2002), which the request's
    // spans show: the reload is a span, `reload <client>`, holding one per client it reloaded.
    "a write from the sandbox reloads the parent and its sandbox once, whether or not it asks for the reload" {
        val parent = "sbxonce"
        defineParent(parent)
        val admin = TestUser.create(cxt, "chief@$parent.test", level = ROLE.admin, userClient = parent)
        admin.postData(AEP.openSandbox, emptyMap())
        admin.client.timing = true
        fun write(name: String, reload: Boolean): RequestHandler {
            val data = mapOf(
                CFEP.name to name, CFEP.namespaceField to clientNamespace(parent), CFEP.reloadField to reload,
                CFEP.slots to mapOf(
                    CCT.cfactDef to listOf(
                        mapOf(CCT.name to "${name}Ready", CCT.group to "grp", CCT.description to "Ready.", CCT.toFrontend to false,
                            CCT.scope to "form"),
                    ),
                ),
            )
            return admin.client.sendEditRequest(CFEP.bundleWrite, null, data, HttpMethod.POST).also { it.rptStatusCode shouldBe EXC.ok }
        }
        fun reloads(handler: RequestHandler): List<KdrTimer.Span> = handler.timer.shouldNotBeNull().root.children
            .getValue("handler").children.values.filter { it.name.startsWith("${SPAN.reload} ") }

        for (reload in listOf(true, false)) {
            val span = reloads(write(if (reload) "asked" else "unasked", reload)).single()
            span.name shouldBe "${SPAN.reload} $parent"
            span.count shouldBe 1
            span.children.values.filter { it.name.startsWith("reload.client ") }.associate { it.name to it.count } shouldBe
                mapOf("reload.client $parent" to 1, "reload.client ${sandboxOf(parent)}" to 1)
            span.children.getValue("reload.client $parent").children.keys shouldContain "reload.schema"
        }
    }
})

/** The one configuration a single-config patch or publish answered with (issue #1352). */
private fun onlyConfig(result: Map<String, Any?>): Map<String, Any?> = result[CFEP.configs].toJsonListOfMaps().single()
