package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.CEXT
import com.dynamicruntime.common.gedra.CIT
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientExtension
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.CustomerDef
import com.dynamicruntime.common.gedra.GCFG
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigLoadService
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraConfigType
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraId
import com.dynamicruntime.common.gedra.copyOverrides
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.report.ReportService
import com.dynamicruntime.common.gedra.sandboxOf
import com.dynamicruntime.common.gedra.traitDataTypeName
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.layout
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.webasset.WebResourcesDef
import com.dynamicruntime.common.webasset.webResources
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.core.spec.style.stringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.maps.shouldNotContainKey
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A client built on a template (issue #945): the template's source configuration cloned under the client, with the
 * client's own applied over it -- at boot for a source client, on a reload for a data-defined one, in the trial a
 * write runs, and for the sandbox of an extending client.
 *
 * Also, since issue #1739, the tests that were `ClientTemplateInheritanceTest`, each kept whole below.
 */
class ClientExtensionTest : StringSpec({
    include(clientExtensionTests())
    include(clientTemplateInheritanceTests())
})

/** This file's own tests, as the class describes them. */
private fun clientExtensionTests() = stringSpec {
    val tpl = ExtensionTemplateComponent.template
    val kid = ExtensionTemplateComponent.child
    val cxt = TestInstances.extensionTemplate("clientExtension")

    fun traits(client: String) = SchemaService.get(cxt).gedraTraitsFor(client)
    fun traitIds(client: String) = traits(client).map { it.traitId }
    fun typeOf(client: String, traitId: String) = traits(client).single { it.traitId == traitId }.typeName
    fun title(client: String) =
        MarkdownFragmentService.get(cxt).resolveFragment(cxt.mkSubContext("read", client), "home", "home", "title")
    fun brand(client: String) =
        MarkdownFragmentService.get(cxt).resolveFragment(cxt.mkSubContext("read", client), "home", "home", "brand")
    fun writer(client: String): KdrCxt = cxt.mkSubContext("extensionWrite", client).also { it.userId = 9450L }

    fun dataDef(client: String, labels: List<String> = emptyList()) = ClientDef(
        clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
        enabledEnvironments = setOf(ENV.unit, ENV.local), extendsFromClientId = tpl, userLabels = labels,
    )

    fun store(client: String, name: String = "main", define: Boolean = true, trial: Boolean = false, build: GedraConfigBuilder.() -> Unit = {}) {
        val config = gedraConfig(cxt, name, "${clientNamespace(client)}.$name", client) {
            if (define) defineClient(dataDef(client))
            build()
        }
        GedraConfigService.get(cxt).writeConfig(writer(client), config, trial = trial)
    }

    "a source client gets its template's traits, types, cfacts, workflows and copy" {
        traitIds(kid) shouldContain "tplNote"
        SchemaService.get(cxt).storeFor(kid).types shouldContainKey "client.tplbase.Shared"
        SchemaService.get(cxt).cfactsFor(kid).defs shouldContainKey "tplFlag"
        WorkflowService.get(cxt).forClient(kid).workflow("tplFlow").shouldNotBeNull()
        // The template's default parameters for its workflow are the client's, and its sandbox's (issue #1386).
        for (scope in listOf(kid, sandboxOf(kid))) {
            WorkflowService.get(cxt).forClient(scope).paramDefaults.getValue("tplFlow").windows.shouldNotBeNull()
        }
        // A key only the template sets reads the template's; one the client sets reads the client's.
        brand(kid) shouldBe "TPL"
        title(kid) shouldBe "Kid title"
        // The template's copies are filed under the client, keep the template's namespace, and are the loader's.
        val copies = GedraConfigLoadService.get(cxt).loadedFor(kid).filter { it.inheritedFrom == tpl }
        copies.map { it.name } shouldContainExactly listOf(ClientExtension.cloneName(tpl, "base"))
        copies.single().namespace shouldBe "client.tplbase"
    }

    "a trait the client redefines replaces the template's and appears once" {
        traitIds(kid).count { it == "tplScore" } shouldBe 1
        typeOf(kid, "tplScore") shouldBe "client.tplkid.KidScoreEntry"
        // The template still has its own.
        typeOf(tpl, "tplScore") shouldBe "client.tplbase.TplScoreEntry"
    }

    "the client's definition takes the template's defaults" {
        val def = ClientService.get(cxt).present(kid).shouldNotBeNull()
        def.webResourcesId shouldBe ExtensionTemplateComponent.packageId
        def.userLabels shouldContainExactly listOf("vip", "kidlabel")
        def.includedTraits shouldContain "tplNote"
    }

    "a client's cfact may be given by a label only its template suggests" {
        // Issue #2076: the client suggests no labels of its own, so `vip` is the template's alone.
        val client = "tpllabel2076"
        store(client) { cfact("isVip", "People", "True when the caller holds the vip label.", userLabel = "vip",
            scope = CScope.caller) }
        GedraConfigReload.reloadClient(cxt, client)
        SchemaService.get(cxt).cfactsFor(client).requestNames shouldContain "isVip"
    }

    "nothing reaches a client that does not extend the template" {
        traitIds(CL.hub) shouldNotContain "tplNote"
        SchemaService.get(cxt).storeFor(CL.hub).types shouldNotContainKey "client.tplbase.Shared"
        brand(CL.hub) shouldBe "KDR"
    }

    "the copy report names the template for a value only the template sets" {
        val fragments = MarkdownFragmentService.get(cxt)
        val rows = copyOverrides(MarkdownFragmentService.registeredFragmentSources(cxt), kid) { f, c ->
            fragments.effectiveFragmentsFor(cxt, f, c)
        }
        rows.single { it.key == "brand" }.inheritedFrom shouldBe tpl
        rows.single { it.key == "title" }.inheritedFrom.shouldBeNull()
        rows.single { it.key == "title" }.value shouldBe "Kid title"
    }

    // Issue #979: a template's reports reach a client built on it, the client's own replacing the template's of the
    // same id; the sandbox of the client sees the same set.
    "a client built on a template sees the template's reports, its own replacing one" {
        fun labels(client: String) = SchemaCollector.get(cxt).shouldNotBeNull().gedraConfigs.reportsFor(client)
            .associate { it.reportId to it.label }
        labels(kid) shouldBe mapOf("overview" to "Kid overview", "notes" to "Template notes")
        labels(sandboxOf(kid)) shouldBe mapOf("overview" to "Kid overview", "notes" to "Template notes")
        // A client that does not extend the template sees none of them.
        labels(CL.hub).keys.none { it == "notes" || it == "overview" } shouldBe true
        // Bound against the client (issue #980): its own `overview` reads the field its own `tplScore` declares, and
        // the template's `notes` is the client's copy.
        val bound = ReportService.get(cxt).forClient(kid)
        bound.report("overview").shouldNotBeNull().bound.columns.single().path.path.toString() shouldBe "form.tplScore.stars"
        bound.report("notes").shouldNotBeNull().fromTemplate shouldBe true
        // The sandbox has a registry of its own, bound against its own copies.
        val sandbox = ReportService.get(cxt).forClient(sandboxOf(kid))
        sandbox.client shouldBe sandboxOf(kid)
        sandbox.reports.keys.toList() shouldContainExactly listOf("overview", "notes")
        sandbox.report("overview").shouldNotBeNull().bundle.gedraId.client shouldBe sandboxOf(kid)
    }

    "the sandbox of an extending client is extended itself rather than carrying its parent's copy" {
        val sandbox = sandboxOf(kid)
        traitIds(sandbox) shouldContain "tplNote"
        typeOf(sandbox, "tplScore") shouldBe "client.tplkid.KidScoreEntry"
        val loaded = GedraConfigLoadService.get(cxt).loadedFor(sandbox)
        // One copy of the template, its own; the parent's copy is not among the rebound configs.
        loaded.count { it.inheritedFrom == tpl } shouldBe 1
        loaded.none { it.name.startsWith(CEXT.clonePrefix) && it.inheritedFrom == null } shouldBe true
        ClientService.get(cxt).present(sandbox)?.extendsFromClientId shouldBe tpl
    }

    "a data-defined client is built on the template at reload, and rebuilt when it stops redefining" {
        val client = "tpldata"
        store(client) {
            trait("DataNoteEntry", "tplNote", setOf(GedraDataType.formDoc), "The client's note.") { property("memo", "A memo.") }
            // The template's `notes` reads `note`, which this redefinition takes away (issue #980), so it is redefined too.
            report("notes", "Memos") { column("memo", "Memo", "form.tplNote.memo") }
            // Each stands over the template's (issue #1634), and says so.
            overridesCode("tplNote", "notes")
        }
        // `loaded` counts what the client stores, not the template's copy beside it.
        GedraConfigReload.reloadClient(cxt, client).loaded shouldBe 1
        typeOf(client, "tplNote") shouldBe "${clientNamespace(client)}.main.DataNoteEntry"
        typeOf(client, "tplScore") shouldBe "client.tplbase.TplScoreEntry"
        brand(client) shouldBe "TPL"
        ClientService.get(cxt).present(client)?.webResourcesId shouldBe ExtensionTemplateComponent.packageId

        // The next revision drops the redefinition: the copy is rebuilt with the template's trait back in it.
        store(client)
        GedraConfigReload.reloadClient(cxt, client)
        typeOf(client, "tplNote") shouldBe "client.tplbase.TplNoteEntry"
        traitIds(client).count { it == "tplNote" } shouldBe 1
    }

    "a write that newly redefines a template trait passes its trial" {
        val client = "tpltrial"
        store(client, trial = true)
        GedraConfigReload.reloadClient(cxt, client)
        typeOf(client, "tplScore") shouldBe "client.tplbase.TplScoreEntry"
        // The trial remakes the copy without `tplScore`, rather than judging the revision beside the copy holding it.
        store(client, trial = true) {
            trait("TrialScoreEntry", "tplScore", setOf(GedraDataType.formDoc), "The client's score.") { property("grade", "A grade.") }
            report("overview", "Grades") { column("grade", "Grade", "form.tplScore.grade") }
            overridesCode("tplScore", "overview")
        }
        GedraConfigReload.reloadClient(cxt, client)
        typeOf(client, "tplScore") shouldBe "${clientNamespace(client)}.main.TrialScoreEntry"
    }

    // Issue #980: a template's report is the client's by its copy, so it is bound against the client -- a redefinition
    // that takes away a field it reads is refused at the write, naming the report and the path, until the client
    // redefines the report as well.
    "a write redefining a template trait out from under a template report is refused, naming the path" {
        val client = "tplbreak"
        store(client, trial = true)
        GedraConfigReload.reloadClient(cxt, client)
        ReportService.get(cxt).forClient(client).report("overview").shouldNotBeNull()
        val message = shouldThrow<KdrException> {
            store(client, trial = true) {
                trait("BreakScoreEntry", "tplScore", setOf(GedraDataType.formDoc), "Renamed.") { property("points", "Points.") }
                overridesCode("tplScore")
            }
        }.message.shouldNotBeNull()
        message shouldContain "Report 'overview'"
        message shouldContain "form.tplScore.score"
    }

    "two of the client's own configs redefining one template trait are still a collision" {
        val client = "tpldup"
        store(client) {
            trait("DupOneEntry", "tplNote", setOf(GedraDataType.formDoc), "One.") { property("one", "One.") }
            overridesCode("tplNote")
        }
        store(client, name = "second", define = false) {
            trait("DupTwoEntry", "tplNote", setOf(GedraDataType.formDoc), "Two.") { property("two", "Two.") }
            overridesCode("tplNote")
        }
        // Strict in unit tests: the reload refuses, naming both declarations.
        val message = shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, client) }.message.shouldNotBeNull()
        message shouldContain "Trait 'tplNote' is declared by both"
    }

    // Last, since it gives the template a stored layer: only the template's source is ever cloned, so a stored edit
    // of the template reaches the template and no client built on it, however the client is rebuilt.
    "a template's stored configuration is never cloned" {
        store(tpl, name = "edits", define = false) {
            trait("TplStoredEntry", "tplStored", setOf(GedraDataType.formDoc), "Stored on the template.") { property("s", "S.") }
        }
        GedraConfigReload.reloadClient(cxt, tpl)
        traitIds(tpl) shouldContain "tplStored"
        GedraConfigReload.reloadClient(cxt, kid)
        traitIds(kid) shouldNotContain "tplStored"
        traitIds(kid) shouldContain "tplNote"
        val client = "tplafter"
        store(client)
        GedraConfigReload.reloadClient(cxt, client)
        traitIds(client) shouldNotContain "tplStored"
        traitIds(client) shouldContain "tplNote"
    }

    "a client may not author into the template's namespace" {
        val client = "tplns"
        val config = gedraConfig(cxt, "main", "client.tplbase", client) {
            defineClient(dataDef(client))
            type("Mine") { type = SCT.kObject; property("x", "X.") }
        }
        shouldThrow<KdrException> { GedraConfigService.get(cxt).writeConfig(writer(client), config, trial = true) }
            .message.shouldNotBeNull() shouldContain "client.tplbase"
    }
}

/**
 * What a client built on a template inherits, as the Clients page reads it (issue #1621): the traits the template
 * includes, which the trait catalog names with the template; the template's own traits, listed among the client's
 * own and marked as the template's; and the definition fields the template fills in, which the definition read
 * names. One booted instance with the extension fixture; a stored client per case.
 */
private fun clientTemplateInheritanceTests() = stringSpec {
    val cxt = TestInstances.extensionTemplate("clientTemplateInheritance1621")
    val svc = GedraConfigService.get(cxt)
    val tpl = ExtensionTemplateComponent.template
    val pub = ExtensionTemplateComponent.publicTemplate

    /** Defines [client] in stored configuration on [template], published and reloaded, with [own] of its definition. */
    fun defineClient(client: String, template: String, own: ClientDef.() -> ClientDef = { this }, sandbox: Boolean = false) {
        val setup = cxt.mkSubContext("setup", client).also { it.userId = 16210L }
        val def = ClientDef(
            clientId = client, name = "Client $client", usageType = ClientUsageType.dev, audience = ClientAudience.internal,
            enabledEnvironments = setOf(ENV.unit, ENV.local), extendsFromClientId = template, sandbox = sandbox,
        ).own()
        svc.writeConfig(setup, gedraConfig(cxt, "main", clientNamespace(client), client) { defineClient(def) })
        svc.publish(setup, listOf(GedraId.of(GedraConfigType.configDoc, client, "main")))
        GedraConfigReload.reloadClient(cxt, client)
    }

    fun admin(client: String) = TestUser.create(cxt, "chief@$client.test", level = ROLE.admin, userClient = client)

    "what the template fills in is what the merge adds, and nothing the client sets itself" {
        val template = ClientDef(
            clientId = "t", name = "T", usageType = ClientUsageType.template, audience = ClientAudience.internal,
            webResourcesId = "pack", sessionHours = 12, refreshIntervalSeconds = 90,
            includedTraits = listOf("a", "b"), userLabels = listOf("vip", "shared"),
        )
        val child = ClientDef(
            clientId = "c", name = "C", usageType = ClientUsageType.dev, audience = ClientAudience.internal,
            sessionHours = 4, includedTraits = listOf("b", "c"), userLabels = listOf("shared"), extendsFromClientId = "t",
        )
        val fills = ClientExtension.templateFills(child, template)
        fills shouldBe mapOf(
            CLD.webResourcesId to "pack",
            CLD.refreshIntervalSeconds to 90,
            CLD.includedTraits to listOf("a"),
            CLD.userLabels to listOf("vip"),
        )
        // Held to the merge: each value it names is the one the merged definition runs with.
        val merged = ClientExtension.mergeDef(child, template)
        merged.webResourcesId shouldBe fills[CLD.webResourcesId]
        merged.refreshIntervalSeconds shouldBe fills[CLD.refreshIntervalSeconds]
        merged.sessionHours shouldBe child.sessionHours
        merged.includedTraits.filterNot { it in child.includedTraits } shouldBe fills[CLD.includedTraits]
        merged.userLabels.filterNot { it in child.userLabels } shouldBe fills[CLD.userLabels]
        // A client that sets everything itself takes nothing.
        val full = child.copy(
            webResourcesId = "own", refreshIntervalSeconds = 30, includedTraits = listOf("a", "b"), userLabels = listOf("vip", "shared"),
        )
        ClientExtension.templateFills(full, template) shouldBe emptyMap()
    }

    "the definition read names what the template fills in, and the stored definition holds none of it" {
        val client = "tplinhdef"
        defineClient(client, tpl, own = { copy(userLabels = listOf("own")) })
        val read = admin(client).getItem(UADEP.clientDefinition)
        val fills = read[CLD.templateFills].toJsonMapOrEmpty()
        fills[CLD.webResourcesId] shouldBe ExtensionTemplateComponent.packageId
        fills[CLD.userLabels].toJsonListOfStrings() shouldContainExactly listOf("vip")
        fills[CLD.includedTraits].toJsonListOfStrings() shouldContainExactly listOf("tplNote")
        // What it runs has the template's; what an edit starts from does not.
        read[CLD.client].toJsonMapOrEmpty()[CLD.userLabels].toJsonListOfStrings() shouldContainExactly listOf("vip", "own")
        read[CLD.storedDefinition].toJsonMapOrEmpty()[CLD.userLabels].toJsonListOfStrings() shouldContainExactly listOf("own")
    }

    "a sandbox of a client on a template is told what the template fills in, as its parent is" {
        val client = "tplinhsbx"
        defineClient(client, tpl, sandbox = true)
        ClientService.get(cxt).templateFills(sandboxOf(client))[CLD.webResourcesId] shouldBe ExtensionTemplateComponent.packageId
    }

    "a client on no template has no fills" {
        val full = TestUser.createFullAdmin(cxt, "full@tplinhnone.test")
        val read = full.getItem(UADEP.clientDefinition, mapOf(CLD.client to ExtensionTemplateComponent.plainClient))
        read.containsKey(CLD.templateFills) shouldBe false
        ClientService.get(cxt).templateFills(ExtensionTemplateComponent.plainClient) shouldBe emptyMap()
    }

    "the trait catalog names the template and what it includes, and lists the template's own traits as its" {
        val client = "tplinhcat"
        defineClient(client, pub)
        val catalog = admin(client).getItem(UADEP.clientTraits)
        catalog[CIT.template] shouldBe pub
        catalog[CIT.templateIncluded].toJsonListOfStrings() shouldContainExactly listOf(GT.name, "pubNote")
        val own = catalog[CIT.ownTraits].toJsonListOfMaps().associateBy { it[CIT.traitId].toOptStr() }
        own.getValue("pubNote")[CIT.fromTemplate] shouldBe pub
        own.getValue("pubNote")[CIT.notEditable].toOptStr().orEmpty() shouldBe
            "From its template, $pub. A trait of this client's own with the same id replaces it whole."
    }

    "a trait of the client's own that replaces the template's is the client's, not the template's" {
        val client = "tplinhown"
        val setup = cxt.mkSubContext("setup", client).also { it.userId = 16211L }
        svc.writeConfig(
            setup,
            gedraConfig(cxt, "main", clientNamespace(client), client) {
                defineClient(
                    ClientDef(
                        clientId = client, name = "Client $client", usageType = ClientUsageType.dev,
                        audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                        extendsFromClientId = pub,
                    ),
                )
                trait("OwnNoteEntry", "pubNote", setOf(GedraDataType.formDoc), "The client's own note.") { property("memo", "A memo.") }
                overridesCode("pubNote")
            },
        )
        svc.publish(setup, listOf(GedraId.of(GedraConfigType.configDoc, client, "main")))
        GedraConfigReload.reloadClient(cxt, client)
        val own = admin(client).getItem(UADEP.clientTraits)[CIT.ownTraits].toJsonListOfMaps()
        val note = own.filter { it[CIT.traitId] == "pubNote" }
        note.size shouldBe 1
        note.single()[CIT.fromTemplate].shouldBeNull()
        note.single()[CIT.configName] shouldBe "main"
    }

    "a client on no template has no template in its catalog" {
        val full = TestUser.createFullAdmin(cxt, "full@tplinhcatnone.test")
        val catalog = full.getItem(UADEP.clientTraits, mapOf(CLD.client to ExtensionTemplateComponent.plainClient))
        catalog.containsKey(CIT.template) shouldBe false
        catalog[CIT.ownTraits].toJsonListOfMaps().none { it.containsKey(CIT.fromTemplate) } shouldBe true
        catalog.keys shouldContain CIT.traits
    }
}

// Declared with what was `ClientExtensionTest`.
/** A fixture component with a source template and a source client built on it (issue #945). */
class ExtensionTemplateComponent : ComponentDefinition {
    override val providerName: String = "extensionTemplateFixture"

    /** The root its web resources package is under (issue #1301). */
    override val ownerRoot: String = "tplfix"

    /** The package the template names, which a client built on it presents (issue #1301). */
    override fun webResources(cxt: KdrCxt): List<WebResourcesDef> = listOf(webResources(packageId, favicon = "fixture/dot.png"))

    override fun gedraConfigs(cxt: KdrCxt): List<GedraConfig> = listOf(
        gedraConfig(cxt, "base", "client.tplbase", template) {
            defineClient(
                ClientDef(
                    clientId = template, name = "Template", usageType = ClientUsageType.template,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    webResourcesId = packageId, includedTraits = listOf("tplNote"), userLabels = listOf("vip"),
                ),
            )
            type("Shared") { type = SCT.kObject; property("code", "A code.") }
            trait("TplNoteEntry", "tplNote", setOf(GedraDataType.formDoc), "A note.") { property("note", "A note.") }
            trait("TplScoreEntry", "tplScore", setOf(GedraDataType.formDoc), "A score.") {
                property("score", "A score.") { type = SCT.integer }
            }
            cfact("tplFlag", "tpl", "A template flag.", scope = CScope.form)
            workflow("tplFlow", WfEntry.normal) { task("a", "A") { trait("tplNote"); save("s", "Save", WfSaveKind.edit) } }
            // Wide enough to change nothing any case here sees (issue #1386).
            workflowParams("tplFlow") { lifetime(start = "2000-01-01T00:00:00Z", end = "2999-01-01T00:00:00Z") }
            fragmentOverlay("home") {
                namespace("home") {
                    key("title", "Template title")
                    key("brand", "TPL")
                }
            }
            report("notes", "Template notes") { column("note", "Note", "form.tplNote.note") }
            report("overview", "Template overview") { column("score", "Score", "form.tplScore.score") }
        },
        // A template marked for public use, which a person may start a self-serve client from; one retired, which
        // nobody may; and a code client that is no template, which only the platform may build on. The template above
        // is not marked, so it is not offered to the public either.
        gedraConfig(cxt, "pub", "client.tplpub", publicTemplate) {
            defineClient(
                ClientDef(
                    clientId = publicTemplate, name = "Public template", usageType = ClientUsageType.template,
                    audience = ClientAudience.customer, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    includedTraits = listOf(GT.name, "pubNote"), publicTemplate = true,
                ),
            )
            trait("PubNoteEntry", "pubNote", setOf(GedraDataType.formDoc), "A note.") { property("note", "A note.") }
            // What a client started from the template makes forms with, until it writes its own.
            workflow(creationWorkflow, WfEntry.creation) { task("n", "Name") { trait(GT.name); save("c", "Create") } }
        },
        // One with a New form, no core details workflow, and the name trait under a name of its own (issue #1851).
        gedraConfig(cxt, "named", "client.tplnamed", namedTemplate) {
            defineClient(
                ClientDef(
                    clientId = namedTemplate, name = "Named template", usageType = ClientUsageType.template,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    includedTraits = listOf(GT.name),
                ),
            )
            type("${GCFG.globalNamespace}.${traitDataTypeName(GT.nameEntry)}") { layout(label = "Project") {} }
            workflow("namedCreate", WfEntry.creation) { task("n", "Name") { trait(GT.name); save("c", "Create") } }
        },
        gedraConfig(cxt, "gone", "client.tplgone", retiredTemplate) {
            defineClient(
                ClientDef(
                    clientId = retiredTemplate, name = "Retired template", usageType = ClientUsageType.template,
                    audience = ClientAudience.customer, enabledEnvironments = setOf(ENV.unit, ENV.local), retired = true,
                    publicTemplate = true,
                ),
            )
        },
        gedraConfig(cxt, "plain", "client.tplplain", plainClient) {
            defineClient(
                ClientDef(
                    clientId = plainClient, name = "Plain", usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
        },
        gedraConfig(cxt, "kid", "client.tplkid", child) {
            defineClient(
                ClientDef(
                    clientId = child, name = "Kid", usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    extendsFromClientId = template, userLabels = listOf("kidlabel"), sandbox = true,
                ),
            )
            trait("KidScoreEntry", "tplScore", setOf(GedraDataType.formDoc), "The child's score.") {
                property("stars", "Stars.") { type = SCT.integer }
            }
            fragmentOverlay("home") { namespace("home") { key("title", "Kid title") } }
            report("overview", "Kid overview") { column("stars", "Stars", "form.tplScore.stars") }
        },
        // A client of its own code, extending nothing, with a sandbox: what stored entries stand over (issue #1634).
        gedraConfig(cxt, "own", "client.$ownCode", ownCode) {
            defineClient(
                ClientDef(
                    clientId = ownCode, name = "Own code", usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    includedTraits = listOf("ownNote"), sandbox = true,
                ),
            )
            trait("OwnNoteEntry", "ownNote", setOf(GedraDataType.formDoc), "A note.") { property("note", "A note.") }
            workflow("ownFlow", WfEntry.normal) { task("a", "Code's task") { trait("ownNote"); save("s", "Save", WfSaveKind.edit) } }
            // A type declared directly, which a stored overlay changes (issue #1657).
            type("OwnShared") {
                type = SCT.kObject
                property("code", "A code.")
                property("size", "A size.") { type = SCT.integer }
            }
        },
        // A customer of code, its root, and a code-defined client of its own by its id that is not marked for public
        // use: what the customer's root administrators may build on beside the public templates (issue #1820).
        gedraConfig(cxt, "cu", "client.$customerRoot", customerRoot) {
            defineCustomer(CustomerDef(customerId = customerRoot, name = "Template customer", rootClientId = customerRoot))
            defineClient(
                ClientDef(
                    clientId = customerRoot, name = "Template customer root", usageType = ClientUsageType.production,
                    audience = ClientAudience.customer, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    customerId = customerRoot,
                ),
            )
        },
        gedraConfig(cxt, "kit", "client.$customerKit", customerKit) {
            defineClient(
                ClientDef(
                    clientId = customerKit, name = "Customer kit", usageType = ClientUsageType.template,
                    audience = ClientAudience.customer, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    customerId = customerRoot, includedTraits = listOf("kitNote"),
                ),
            )
            trait("KitNoteEntry", "kitNote", setOf(GedraDataType.formDoc), "A note.") { property("note", "A note.") }
        },
        // Under the customer's prefix but linked to no customer: not the customer's, whatever its id says (issue #1820).
        gedraConfig(cxt, "loose", "client.$customerLoose", customerLoose) {
            defineClient(
                ClientDef(
                    clientId = customerLoose, name = "Loose kit", usageType = ClientUsageType.template,
                    audience = ClientAudience.customer, enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
        },
        // Linked to the customer under its prefix in another case, which the load holds without regard to case.
        gedraConfig(cxt, "cased", "client.$customerCased", customerCased) {
            defineClient(
                ClientDef(
                    clientId = customerCased, name = "Cased kit", usageType = ClientUsageType.template,
                    audience = ClientAudience.customer, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    customerId = customerRoot,
                ),
            )
        },
        // Another, so the bundle editor's tests of its code layer (issue #1646) have one of their own.
        gedraConfig(cxt, "own", "client.$ownLayer", ownLayer) {
            defineClient(
                ClientDef(
                    clientId = ownLayer, name = "Own layer", usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            trait("OwnNoteEntry", "ownNote", setOf(GedraDataType.formDoc), "A note.") { property("note", "A note.") }
        },
    )

    @Suppress("ConstPropertyName")
    companion object {
        const val template = "tplbase"
        const val publicTemplate = "tplpub"
        const val namedTemplate = "tplnamed"
        const val retiredTemplate = "tplgone"
        const val plainClient = "tplplain"
        const val creationWorkflow = "pubCreate"
        const val packageId = "tplfix:tplres"
        const val child = "tplkid"
        const val ownCode = "tplowncode"
        const val ownLayer = "tplownlayer"
        const val customerRoot = "tplcu"
        const val customerKit = "tplcu_kit"
        const val customerLoose = "tplcu_loose"
        const val customerCased = "TPLCU_cased"
    }
}
