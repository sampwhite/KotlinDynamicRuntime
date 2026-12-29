package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ACEP
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.CFEP
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GIF
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.GedraRecompute
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.CDF
import com.dynamicruntime.common.gedra.workflow.RCF
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A trait's write rule (issue #2065): an entry of it is added, changed, or removed only while a fact about the form holds.
 * Over a client of its own, whose `rel` trait is written only once the form is approved: refused as a form is created,
 * however it is, as one is imported, before the approval workflow starts, and before the approval; allowed after it; and
 * refused again once the approval is reversed or the form taken out of the workflow. The pages are told the same, and a rule
 * that cannot be judged is a configuration problem that leaves its trait unwritable.
 */
class TraitWriteRuleTest : StringSpec({
    val cxt = TestInstances.default("traitWriteRule")
    val client = "writerule"
    val workflowId = "approval"
    val says = "Release is set once the piece is approved."

    fun clientDef(id: String) = ClientDef(
        clientId = id, name = id, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
        enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
    )

    fun GedraConfigBuilder.titleAndRelease(writeWhen: String?, writeMessage: String? = null) {
        cfact("approved", "Approval", "The piece was approved.", scope = CScope.engagement)
        trait("TitleEntry", "title", setOf(GedraDataType.formDoc), "The title.") { property("text", "The title.") }
        trait(
            "ReleaseEntry", "rel", setOf(GedraDataType.formDoc), "The release.",
            writeWhen = writeWhen, writeMessage = writeMessage,
        ) { property("text", "The release note.") }
    }

    fun GedraConfigBuilder.approvalWorkflow() = workflow(workflowId, WfEntry.normal) {
        task("approve", "Approve the piece") {
            approval("approved", "Approve the piece.", "Approve")
            function(userHasLabel { label = "reviewer" })
        }
    }

    val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
        defineClient(clientDef(client))
        titleAndRelease("approved", says)
        workflow("start", WfEntry.creation) {
            task("details", "Details") {
                trait("title")
                trait("rel", required = false)
                save("create", "Create", WfSaveKind.create)
            }
        }
        workflow("core", WfEntry.coreDetails) {
            task("details", "Details") {
                trait("title")
                trait("rel", required = false)
                save("save", "Save", WfSaveKind.edit)
            }
        }
        approvalWorkflow()
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 20651L }, config)
    GedraConfigReload.reloadClient(cxt, client)

    val owner = TestUser.create(cxt, "owner@$client.test", userClient = client)
    val admin = TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client)
    val reviewer = TestUser.create(cxt, "reviewer@$client.test", capabilities = listOf(ROLE.editor), userClient = client)
    admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to reviewer.userId, ADF.labels to listOf("reviewer")))

    fun entry(traitId: String, text: String) = mapOf(GE.traitId to traitId, GE.data to mapOf("text" to text))

    fun edit(traitId: String, text: String?, action: GedraEditAction = GedraEditAction.addOrReplace) = buildMap {
        put(GED.action, action.name)
        put(GE.traitId, traitId)
        text?.let { put(GE.data, mapOf("text" to it)) }
    }

    fun patch(gid: String, vararg edits: Map<String, Any?>, reason: String? = null) = buildMap {
        put(GPF.targets, mapOf(GedraDataType.formDoc.name to listOf(mapOf(GDF.gedraId to gid, GPF.edits to edits.toList()))))
        reason?.let { put(GPF.overrideReason, it) }
    }

    fun coreSave(gid: String, vararg entries: Map<String, Any?>) = mapOf(
        WFD.workflowId to "core", GDF.taskId to "details", GDF.saveId to "save", GDF.gedraId to gid, GDF.entries to entries.toList(),
    )

    fun create(): String =
        owner.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(entry("title", "One"))))[GDF.gedraId].toOptStr()!!

    fun engage(gid: String, engaged: Boolean = true) =
        owner.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId, WFS.engaged to engaged))

    fun approve(gid: String) =
        reviewer.postData(GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to workflowId, GDF.taskId to "approve"))

    fun textOf(gid: String, traitId: String): String? =
        owner.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps()
            .firstOrNull { it[GE.traitId] == traitId }?.get(GE.data).toJsonMapOrEmpty()["text"].toOptStr()

    /** What the rule says of [gid], as the locks endpoint lists it: the one held trait's message, or null for none. */
    fun heldSays(gid: String): String? =
        owner.getData(GEP.formDocLocks, mapOf(GDF.gedraId to gid))[WVF.lockedTraits].toJsonListOfMaps()
            .singleOrNull()?.also { it[WFD.traitId] shouldBe "rel"; it[WVF.canOverride] shouldBe false }?.get(WVF.writeMessage).toOptStr()

    /** Refuses every way of writing the release of [gid], whoever asks, in the rule's words. */
    fun refusedEverywhere(gid: String) {
        val before = textOf(gid, "rel")
        for (user in listOf(owner, admin)) {
            user.expectError(EXC.conflict, GEP.patch, patch(gid, edit("rel", "Too soon.")))[EP.errorMessage] shouldBe says
            user.expectError(EXC.conflict, GEP.workflowSave, coreSave(gid, entry("rel", "Too soon.")))[EP.errorMessage] shouldBe says
        }
        // A reason overrides a lock, and not a rule.
        admin.expectError(EXC.conflict, GEP.patch, patch(gid, edit("rel", "Too soon."), reason = "I say so."))[EP.errorMessage] shouldBe says
        textOf(gid, "rel") shouldBe before
        heldSays(gid) shouldBe says
    }

    // A new form is in no workflow, and nothing has been approved, so nobody may create one that has a release already: not by a
    // plain create, not through the creation workflow, and not in an imported file, none of whose forms is then stored.
    "a new form may not hold the trait, whichever way it is made" {
        fun forms() = owner.getItems(GEP.formDocs).size
        val before = forms()
        val both = listOf(entry("title", "One"), entry("rel", "Out now."))
        owner.expectError(EXC.conflict, GEP.formDocCreate, mapOf(GDF.entries to both))[EP.errorMessage] shouldBe says
        // Through the creation workflow too, in the rule's words rather than as a trait the task does not collect.
        val save = mapOf(WFD.workflowId to "start", GDF.taskId to "details", GDF.saveId to "create")
        owner.expectError(EXC.conflict, GEP.workflowSave, save + (GDF.entries to both))[EP.errorMessage] shouldBe says
        // An import is refused before any form of it is stored, whatever it is asked to forgive.
        val docs = listOf(mapOf(GDF.entries to listOf(entry("title", "Fine"))), mapOf(GDF.entries to both))
        val import = mapOf(GIF.data to mapOf(EP.items to docs), GIF.forgiveUnknownTraits to true, GIF.forgiveInvalidEntries to true)
        owner.expectError(EXC.conflict, GEP.formDocImport, import)[EP.errorMessage] shouldBe says
        forms() shouldBe before
        // Without it, each goes through.
        owner.postData(GEP.workflowSave, save + (GDF.entries to listOf(entry("title", "One"))))
        owner.postData(GEP.formDocImport, mapOf(GIF.data to docs.first()))
        forms() shouldBe before + 2
    }

    "the creation view and the catalog leave the trait out" {
        val task = owner.getData(GEP.workflowView)[WFD.tasks].toJsonListOfMaps().single()
        task[WFD.traits].toJsonListOfMaps().map { it[WFD.traitId] } shouldBe listOf("title")
        owner.catalogLookup(clientPath(GEP.formDocCreate, client), HttpMethod.POST)[EI.notAtCreation].toJsonListOfStrings() shouldBe listOf("rel")
    }

    // A piece's release is set only once the piece is approved. Before that, its owner and an administrator are refused alike,
    // however they write it. Approved, it is set and changed. The approval is then taken back: the release that was set stays,
    // and nobody may change or remove it, while the rest of the form is edited as before.
    "the trait is written only while the form is approved" {
        val gid = create()
        refusedEverywhere(gid)
        engage(gid)
        refusedEverywhere(gid)

        approve(gid)
        heldSays(gid) shouldBe null
        owner.postData(GEP.patch, patch(gid, edit("rel", "Out now.")))
        owner.postData(GEP.workflowSave, coreSave(gid, entry("rel", "Out again.")))
        textOf(gid, "rel") shouldBe "Out again."

        // What was written while the rule held stays, and is not changed or removed once it does not.
        admin.postData(
            GEP.workflowReverseApproval,
            mapOf(GDF.gedraId to gid, GDF.workflowId to workflowId, GDF.taskId to "approve", GDF.reason to "Approved too soon."),
        )
        refusedEverywhere(gid)
        owner.expectError(EXC.conflict, GEP.patch, patch(gid, edit("rel", null, GedraEditAction.deleteOrNoOp)))
        textOf(gid, "rel") shouldBe "Out again."

        // Other traits are still edited, with the held one sent back as it is.
        owner.postData(GEP.patch, patch(gid, edit("title", "Two"), edit("rel", "Out again.")))
        owner.postData(GEP.workflowSave, coreSave(gid, entry("title", "Three"), entry("rel", "Out again.")))
        textOf(gid, "title") shouldBe "Three"

        // The form itself may be deleted: that is no write of the trait.
        owner.deleteData(GEP.formDoc, mapOf(GDF.gedraId to gid))
    }

    "taking the form out of the workflow takes the approval's fact with it" {
        val gid = create()
        engage(gid)
        approve(gid)
        owner.postData(GEP.patch, patch(gid, edit("rel", "Out now.")))
        engage(gid, engaged = false)
        refusedEverywhere(gid)
    }

    "the core details view lists the trait with what the rule says" {
        val gid = create()
        fun held() = owner.getData(GEP.workflowView, mapOf(GDF.gedraId to gid))[WVF.lockedTraits].toJsonListOfMaps()
        held().single().let {
            it[WFD.traitId] shouldBe "rel"
            it[WVF.writeMessage] shouldBe says
            it.containsKey(WFD.workflowId) shouldBe false
        }
        engage(gid)
        approve(gid)
        held().shouldBeEmpty()
    }

    // --- the configuration checks ---

    /** A client [id] with the release ruled by [writeWhen], and what else [more] declares. */
    fun ruled(id: String, writeWhen: String?, writeMessage: String? = null, more: GedraConfigBuilder.() -> Unit = {}): GedraConfig =
        gedraConfig(cxt, "${id}cfg", clientNamespace(id), id) {
            defineClient(clientDef(id))
            titleAndRelease(writeWhen, writeMessage)
            approvalWorkflow()
            more()
        }

    fun refusedReload(config: GedraConfig): String {
        val id = config.gedraId.client
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", id).also { it.userId = 20652L }, config)
        return shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, id) }.message.orEmpty()
    }

    "a rule that cannot be judged is refused" {
        refusedReload(ruled("wrparse", "approved,(")) shouldContain "Trait 'rel' (config 'wrparsecfg') has a ${CCT.writeWhen} that does not parse"
        refusedReload(ruled("wrunknown", "aproved")) shouldContain "does not parse"
        // Facts of the caller, or of a task as it is shown, are never a form's: negated, one would always hold.
        refusedReload(ruled("wrowner", "~${RCF.isOwner}")) shouldContain "about the caller or a task"
        refusedReload(ruled("wrtask", "approved,${WFC.reviewer}")) shouldContain "about the caller or a task"
        val viewer = ruled("wrviewer", "~isReviewer") {
            cfact("isReviewer", "Approval", "The caller reviews.", scope = CScope.caller)
            workflow("other", WfEntry.normal) {
                task("look", "Look") {
                    trait("title")
                    save("save", "Save", WfSaveKind.edit)
                    function(userHasLabel { label = "reviewer"; cfact = "isReviewer" })
                }
            }
        }
        refusedReload(viewer) shouldContain "names [isReviewer]"
        refusedReload(ruled("wrmessage", null, says)) shouldContain "no ${CCT.writeWhen}"
    }

    "a trait creation requires that a new form may not hold is refused" {
        val config = ruled("wrrequired", "approved") {
            workflow("start", WfEntry.creation) {
                task("details", "Details") {
                    trait("title")
                    trait("rel", required = true)
                    save("create", "Create", WfSaveKind.create)
                }
            }
        }
        refusedReload(config) shouldContain
            "Workflow 'gc.cd.wrrequired.wrrequiredcfg#start' requires the trait 'rel', but the trait's ${CCT.writeWhen}"
    }

    "core details may not require a trait only a later workflow lets be written" {
        fun GedraConfigBuilder.core() = workflow("core", WfEntry.coreDetails) {
            task("details", "Details") {
                trait("title")
                trait("rel")
                save("save", "Save", WfSaveKind.edit)
            }
        }
        refusedReload(ruled("wrcore", "approved") { core() }) shouldContain "requires the trait 'rel', but the trait's ${CCT.writeWhen}"
        // Nor one that waits for core details themselves.
        refusedReload(ruled("wrcoreself", CDF.coreDetailsComplete) { core() }) shouldContain "requires the trait 'rel'"
        // A rule the form meets by its own data is no such trap, though a new form does not meet it.
        for ((id, rule) in listOf("wrcorevalid" to CDF.coreDetailsValid, "wrcoreeither" to "approved|${CDF.coreDetailsValid}")) {
            val config = ruled(id, rule) { core() }
            GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", id).also { it.userId = 20655L }, config)
            GedraConfigReload.reloadClient(cxt, id).issues.shouldBeEmpty()
        }
    }

    /** Pieces, whose type brings the title and the release, and asks, with creation and core details that go by the type. */
    fun GedraConfigBuilder.typedPieces(releaseRequired: Boolean) {
        trait("AskEntry", "ask", setOf(GedraDataType.formDoc), "A question.") { property("text", "The question.") }
        ftype("piece", "Piece", mayLeave = true) { trait("title"); trait("rel", required = releaseRequired) }
        ftype("ask", "Ask", mayLeave = true) { trait("ask") }
        for ((id, entry, kind) in listOf(
            Triple("start", WfEntry.creation, WfSaveKind.create), Triple("core", WfEntry.coreDetails, WfSaveKind.edit),
        )) {
            workflow(id, entry) {
                task("details", "Details") {
                    trait(GT.ftype)
                    ftypeTraits = true
                    save("save", "Save", kind)
                }
            }
        }
    }

    "a form type that brings the trait brings it to core details, and not to creation" {
        val id = "wrtyped"
        val typed = ruled(id, "approved", says) { typedPieces(releaseRequired = false) }
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", id).also { it.userId = 20657L }, typed)
        GedraConfigReload.reloadClient(cxt, id).issues.shouldBeEmpty()
        val user = TestUser.create(cxt, "user@$id.test", userClient = id)
        val chief = TestUser.create(cxt, "chief@$id.test", level = ROLE.admin, userClient = id)
        chief.postData(UADEP.userSetLabels, mapOf(ADF.userId to chief.userId, ADF.labels to listOf("reviewer")))
        fun ofType(type: String) = mapOf(GE.traitId to GT.ftype, GE.data to mapOf(GT.ftypeField to type))
        fun traitsOf(drawn: Map<String, Any?>) = drawn[WFD.traits].toJsonListOfMaps().map { it[WFD.traitId].toOptStr() }

        /** What the page draws for each type that may be chosen on it, for a new form or for [gid]. */
        fun byType(gid: String? = null): Map<String?, List<String?>> {
            val view = user.getData(GEP.workflowView, gid?.let { mapOf(GDF.gedraId to it) } ?: emptyMap())
            return view[WFD.tasks].toJsonListOfMaps().single()[WVF.byFtype].toJsonListOfMaps()
                .associate { it[FTYPE.ftypeId].toOptStr() to traitsOf(it) }
        }
        fun save(workflow: String, gid: String?, vararg entries: Map<String, Any?>) = buildMap {
            put(WFD.workflowId, workflow)
            put(GDF.taskId, "details")
            put(GDF.saveId, "save")
            gid?.let { put(GDF.gedraId, it) }
            put(GDF.entries, entries.toList())
        }
        val (title, release) = entry("title", "One") to entry("rel", "Out now.")

        byType() shouldBe mapOf(null to listOf(GT.ftype), "piece" to listOf(GT.ftype, "title"), "ask" to listOf(GT.ftype, "ask"))
        val early = save("start", null, ofType("piece"), title, release)
        user.expectError(EXC.conflict, GEP.workflowSave, early)[EP.errorMessage] shouldBe says
        user.postData(GEP.workflowSave, save("start", null, ofType("piece"), title))

        // A form of another type, made a piece in core details: the release is drawn with the type, and held.
        val gid = user.postData(GEP.workflowSave, save("start", null, ofType("ask"), entry("ask", "Why?")))[EP.item]
            .toJsonMapOrEmpty()[GDF.gedraId].toOptStr()!!
        byType(gid)["piece"] shouldBe listOf(GT.ftype, "title", "rel")
        user.getData(GEP.workflowView, mapOf(GDF.gedraId to gid))[WVF.lockedTraits].toJsonListOfMaps().single()[WFD.traitId] shouldBe "rel"
        user.expectError(EXC.conflict, GEP.workflowSave, save("core", gid, ofType("piece"), title, release))[EP.errorMessage] shouldBe says
        user.postData(GEP.workflowSave, save("core", gid, ofType("piece"), title))
        user.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId, WFS.engaged to true))
        chief.postData(GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to workflowId, GDF.taskId to "approve"))
        user.postData(GEP.workflowSave, save("core", gid, ofType("piece"), title, release))
    }

    "a form type that requires the trait is what is refused, and not the workflow that collects it" {
        val refusal = refusedReload(ruled("wrtypedreq", "approved") { typedPieces(releaseRequired = true) })
        refusal shouldContain "Form type 'piece' of client 'wrtypedreq' (config 'wrtypedreqcfg') requires the trait 'rel'"
        refusal shouldContain "Make the trait optional in the form type."
    }

    "a save rule needs its lock on a trait with a write rule too" {
        fun config(id: String, locked: Boolean) = ruled(id, "approved") {
            workflow("release", WfEntry.normal) {
                task("release", "Release") {
                    trait("rel")
                    save("save", "Save", WfSaveKind.edit)
                    function(userHasLabel { label = "reviewer" })
                    saveWhen(WFC.reviewer)
                }
                if (locked) lock("rel", writableVia = "release")
            }
        }
        // The rule says when the release is written, and not by whom: once approved, anyone could by a patch.
        refusedReload(config("wrnolock", locked = false)) shouldContain "no lock covers its trait(s) 'rel'"
        val id = "wrlocked"
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", id).also { it.userId = 20653L }, config(id, locked = true))
        GedraConfigReload.reloadClient(cxt, id).issues.shouldBeEmpty()
    }

    /**
     * A client [id] with a title anyone may write and a release only an approved piece may have, each with a `shown` computed
     * from its text, in capitals until [stale]. One form has both: it was approved, released, and then taken out of the workflow, so
     * its release may no longer be written.
     */
    class HeldRelease(private val id: String) {
        fun load(script: String) {
            val config = gedraConfig(cxt, "${id}cfg", clientNamespace(id), id) {
                defineClient(clientDef(id))
                cfact("approved", "Approval", "The piece was approved.", scope = CScope.engagement)
                for ((type, traitId, rule) in listOf(Triple("TitleEntry", "title", null), Triple("ReleaseEntry", "rel", "approved"))) {
                    trait(type, traitId, setOf(GedraDataType.formDoc), "A trait with a computed field.", writeWhen = rule) {
                        property("text", "What a person writes.")
                        property("shown", "Computed from it.") { derived = true }
                        onWrite(computeValue("shown", script))
                    }
                }
                approvalWorkflow()
            }
            GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", id).also { it.userId = 20656L }, config)
            GedraConfigReload.reloadClient(cxt, id)
        }

        init {
            load("upper(text)")
        }

        val user = TestUser.create(cxt, "user@$id.test", userClient = id)
        private val chief = TestUser.create(cxt, "chief@$id.test", level = ROLE.admin, userClient = id).also {
            it.postData(UADEP.userSetLabels, mapOf(ADF.userId to it.userId, ADF.labels to listOf("reviewer")))
        }
        val gid = user.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(entry("title", "One"))))[GDF.gedraId].toOptStr()!!
        fun shown(traitId: String) = user.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps()
            .first { it[GE.traitId] == traitId }[GE.data].toJsonMapOrEmpty()["shown"].toOptStr()

        private fun engaged(on: Boolean) =
            user.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId, WFS.engaged to on))

        init {
            engaged(true)
            chief.postData(GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to workflowId, GDF.taskId to "approve"))
            user.postData(GEP.patch, patch(gid, edit("rel", "Out now.")))
            engaged(false)
            shown("rel") shouldBe "OUT NOW."
        }

        /** Changes the formula, so both stored values are stale. */
        fun stale() = load("lower(text)")
    }

    // The formula behind two computed values is corrected, and the release, approved and set, may no longer be written. The
    // recompute corrects the title's value and leaves the release's as it was approved. The form then counts as up to date,
    // so nothing lists it as holding a value the formula no longer gives.
    "a recompute leaves a held trait's computed value as it was, and refreshes the others" {
        val held = HeldRelease("wrcomputed")
        held.stale()
        val service = GedraDataService.get(cxt)
        fun row() = service.queryGedra(cxt, held.gid, GedraDataType.formDoc, ReadScope.unrestricted)!!
        GedraRecompute.computedDataCurrent(cxt, row()) shouldBe false
        GedraRecompute.recomputeDerivedState(cxt, row())
        held.shown("title") shouldBe "one"
        held.shown("rel") shouldBe "OUT NOW."
        GedraRecompute.computedDataCurrent(cxt, row()) shouldBe true
    }

    // The same form, before or after that recompute. Its owner changes the title, and the page sends the release back as it was read.
    // The corrected formula would give the release another value now, but the owner changed nothing of it, so the title is
    // saved and the release stays. Had they changed the release itself, the save would have been refused, title and all.
    "a held trait sent back as it was is no change, though its computed value is out of date" {
        val held = HeldRelease("wrcomputed2")
        held.stale()
        held.user.postData(GEP.patch, patch(held.gid, edit("title", "Two"), edit("rel", "Out now.")))
        held.shown("title") shouldBe "two"
        held.shown("rel") shouldBe "OUT NOW."
        held.user.expectError(EXC.conflict, GEP.patch, patch(held.gid, edit("title", "Three"), edit("rel", "Out later.")))
        held.shown("title") shouldBe "two"
    }

    "a shared trait's rule is judged against each client's workflows" {
        val failure = shouldThrow<KdrException> {
            // Its own instance (issue #1075): a global trait is a component's, and the boot itself is under test.
            Startup.mkTestBootCxt("sharedWriteRule", "sharedWriteRule2065", additionalComponents = listOf(SharedWriteRuleComponent()))
        }
        failure.fullMessage() shouldContain "gives [srcwr:cleared] only to a person, and the ${CCT.writeWhen}"
    }

    "a rule in source configuration is held to the same, as the node boots" {
        val failure = shouldThrow<KdrException> {
            // Its own instance (issue #1075): the boot itself is under test.
            Startup.mkTestBootCxt("srcWriteRule", "sourceWriteRule2065", additionalComponents = listOf(SourceWriteRuleComponent()))
        }
        failure.fullMessage() shouldContain "Trait 'rel' (config 'srcwriterulecfg') has a ${CCT.writeWhen} that names [${CFACTS.loggedIn}]"
    }

    "where configuration is forgiven, the trait is kept and nothing may write it" {
        val warn = TestInstances.storedConfigWarn("traitWriteRuleWarn")
        val id = "wrforgiven"
        GedraConfigService.get(warn).writeConfig(
            warn.mkSubContext("setup", id).also { it.userId = 20654L }, ruled(id, "~${RCF.isOwner}"),
        )
        val issue = GedraConfigReload.reloadClient(warn, id).issues.single()
        issue.elementKind shouldBe GCEL.trait
        issue.elementId shouldBe "rel"
        val user = TestUser.create(warn, "user@$id.test", userClient = id)
        val gid = user.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(entry("title", "One"))))[GDF.gedraId].toOptStr()!!
        // With no message of its own, the rule says it in the trait's name.
        user.expectError(EXC.conflict, GEP.patch, patch(gid, edit("rel", "Now.")))[EP.errorMessage].toOptStr().orEmpty() shouldContain
            "can't be added, changed, or removed now."
    }

    "the rule is stored with the trait, and read back" {
        val slots = TestUser.createFullAdmin(cxt, "chief@$client.test")
            .getItem(ACEP.bundle, mapOf(CFEP.client to client, CFEP.name to "${client}cfg"))[CFEP.slots].toJsonMapOrEmpty()
        val stored = slots[CCT.traitDef].toJsonListOfMaps().single { it[CCT.traitId] == "rel" }
        stored[CCT.writeWhen] shouldBe "approved"
        stored[CCT.writeMessage] shouldBe says
    }
})

/** A client declared in code whose trait has a write rule about the caller (issue #2065), which no rule can be judged by. */
private class SourceWriteRuleComponent : ComponentDefinition {
    override val providerName: String = "sourceWriteRule"
    override val ownerRoot: String = "srcwr"
    override fun isLoaded(cxt: KdrCxt): Boolean = true
    override fun gedraConfigs(cxt: KdrCxt): List<GedraConfig> = listOf(
        gedraConfig(cxt, "srcwriterulecfg", clientNamespace("srcwriterule"), "srcwriterule") {
            defineClient(
                ClientDef(
                    clientId = "srcwriterule", name = "Source", usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            trait("ReleaseEntry", "rel", setOf(GedraDataType.formDoc), "The release.", writeWhen = "~${CFACTS.loggedIn}") {
                property("text", "The release note.")
            }
        },
    )
}

/**
 * A trait every client shares, whose write rule is sound on its own (issue #2065), and a client whose workflow gives the fact
 * the rule names only to whoever is looking -- so that there nothing could ever meet it.
 */
private class SharedWriteRuleComponent : ComponentDefinition {
    override val providerName: String = "sharedWriteRule"
    override val ownerRoot: String = "srcwr"
    override fun isLoaded(cxt: KdrCxt): Boolean = true
    override fun gedraConfigs(cxt: KdrCxt): List<GedraConfig> = listOf(
        gedraConfig(cxt, "sharedwriterule", "srcwr.shared") {
            cfact("srcwr:cleared", "Clearance", "The form is cleared.", scope = CScope.form)
            trait("CertEntry", "srcwr:cert", setOf(GedraDataType.formDoc), "A certificate.", writeWhen = "srcwr:cleared") {
                property("text", "The certificate.")
            }
        },
        gedraConfig(cxt, "sharedruleclient", clientNamespace("sharedrule"), "sharedrule") {
            defineClient(
                ClientDef(
                    clientId = "sharedrule", name = "Shared", usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
                ),
            )
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.") { property("text", "The note.") }
            workflow("look", WfEntry.normal) {
                task("look", "Look") {
                    trait("note")
                    save("save", "Save", WfSaveKind.edit)
                    function(userHasLabel { label = "reviewer"; cfact = "srcwr:cleared" })
                }
            }
        },
    )
}
