package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CFACT
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.CWF
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.GCFG
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.ImpactKind
import com.dynamicruntime.common.gedra.IMP
import com.dynamicruntime.common.gedra.GedraId
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WAGG
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WFT
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.WfTaskSlot
import com.dynamicruntime.common.gedra.workflow.WfTemplateSlots
import com.dynamicruntime.common.gedra.workflow.WfTraitRef
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.startup.BootCheckMode
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A normal workflow bound to form types (issue #1905): absent from a form of another type, or of none, wherever a form
 * meets its workflows; still shown, with its reasons, to a form of its type that fails an eligibility test; hidden and
 * kept when the form's type changes, its locks released, and back as it was when the type does; and its type ids
 * checked at a write and at a load. Over the shared instance, a client per scenario.
 */
class FTypeWorkflowsTest : StringSpec({
    val cxt = TestInstances.default("ftypeWorkflows1905")
    fun asClient(client: String, on: KdrCxt = cxt): KdrCxt = on.mkSubContext("ftypeWorkflows", client).also { it.userId = 19050L }

    /**
     * Leads, videos, and memos; a workflow for leads that locks `contact`, one for leads no form is eligible for, one that
     * locks the form's type, and one for every form.
     */
    fun siteConfig(
        client: String,
        on: KdrCxt = cxt,
        notesFor: List<String>? = null,
        more: GedraConfigBuilder.() -> Unit = {},
    ): GedraConfig =
        gedraConfig(on, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), includedTraits = listOf(GT.name),
                ),
            )
            for (id in listOf("ask", "contact")) {
                trait("${id.replaceFirstChar { it.uppercase() }}Entry", id, setOf(GedraDataType.formDoc), "The $id.") {
                    property("text", "Its text.")
                }
            }
            ftype("lead", "Lead", mayLeave = true) { trait("ask", required = false) }
            ftype("video", "Video", mayLeave = true)
            ftype("memo", "Memo", mayLeave = true)
            workflow("followUp", WfEntry.normal) {
                ftypes = listOf("lead")
                task("call", "Call") {
                    trait("ask")
                    save("save", "Save", WfSaveKind.edit)
                }
                task("review", "Review") {
                    trait("contact")
                    saveWhen(CFACTS.hasAdminLevel)
                    save("saveReview", "Save", WfSaveKind.edit)
                }
                lock("contact", writableVia = "review")
            }
            workflow("gated", WfEntry.normal) {
                ftypes = listOf("lead")
                eligibility("notYet", CFACT.neverName, "Not yet.")
                task("look", "Look") { trait("ask"); save("s", "Save", WfSaveKind.edit) }
            }
            workflow("pinned", WfEntry.normal) {
                ftypes = listOf("lead", "video")
                task("hold", "Hold") { trait("ask"); save("s", "Save", WfSaveKind.edit) }
                task("decide", "Decide") {
                    trait(GT.ftype, required = false)
                    saveWhen(CFACTS.hasAdminLevel)
                    save("d", "Save", WfSaveKind.edit)
                }
                lock(GT.ftype, writableVia = "decide")
            }
            workflow("notes", WfEntry.normal) {
                ftypes = notesFor
                task("note", "Note") { trait("ask"); save("s", "Save", WfSaveKind.edit) }
            }
            more()
        }

    fun write(config: GedraConfig, client: String, trial: Boolean = true, on: KdrCxt = cxt) {
        GedraConfigService.get(on).writeConfig(asClient(client, on), config, trial = trial)
        GedraConfigReload.reloadClient(on, client)
    }

    fun typed(type: String) = mapOf(GE.traitId to GT.ftype, GE.data to mapOf(GT.ftypeField to type))
    fun entry(traitId: String, text: String = "x") = mapOf(GE.traitId to traitId, GE.data to mapOf("text" to text))

    fun TestUser.make(vararg entries: Map<String, Any?>): String =
        postItem(GEP.formDocCreate, mapOf(GDF.entries to entries.toList()))[GDF.gedraId].toOptStr()!!

    fun patchOf(gedraId: String, traitId: String, data: Map<String, Any?>) = mapOf(
        GPF.targets to mapOf(
            GedraDataType.formDoc.name to listOf(
                mapOf(
                    GDF.gedraId to gedraId,
                    GPF.edits to listOf(mapOf(GED.action to GedraEditAction.addOrReplace.name, GE.traitId to traitId, GE.data to data)),
                ),
            ),
        ),
    )

    fun setType(gedraId: String, type: String) = patchOf(gedraId, GT.ftype, mapOf(GT.ftypeField to type))

    /** The form's state as its owner is shown it: the workflows it has state for, and those it is engaged with. */
    fun TestUser.workflowsOf(gedraId: String): Pair<List<String>, List<String>> {
        val states = getData(GEP.formDocStates, mapOf(GDF.gedraId to gedraId))[GDF.states].toJsonListOfMaps()
        fun ids(traitId: String) =
            states.filter { it[GE.traitId] == traitId }.map { it[GE.data].toJsonMapOrEmpty()[WFD.workflowId] as String }
        return ids(WFS.workflowState) to ids(WFS.workflowEngagement)
    }

    fun TestUser.engage(gedraId: String, workflowId: String) =
        postData(GEP.workflowEngage, mapOf(GDF.gedraId to gedraId, WFD.workflowId to workflowId))

    fun TestUser.view(gedraId: String, workflowId: String) =
        getData(GEP.workflowView, mapOf(GDF.gedraId to gedraId, GDF.workflowId to workflowId))

    class Site(val client: String, val user: TestUser, val admin: TestUser)

    fun createSite(client: String): Site {
        write(siteConfig(client), client)
        return Site(
            client, TestUser.create(cxt, "user@$client.test", userClient = client),
            TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client),
        )
    }

    "a bound workflow is absent from a form of another type, and from one with no type" {
        val site = createSite("types1905a")
        val user = site.user
        val lead = user.make(typed("lead"))
        user.workflowsOf(lead).first shouldContainExactly listOf("followUp", "gated", "pinned", "notes")
        user.workflowsOf(user.make(typed("video"))).first shouldContainExactly listOf("pinned", "notes")
        val memo = user.make(typed("memo"))
        val untyped = user.make(entry("ask"))
        for (form in listOf(memo, untyped)) {
            user.workflowsOf(form).first shouldContainExactly listOf("notes")
            // Not shown, not offered: the view is refused as an unknown one is, and so is engaging.
            user.expectError(EXC.notFound, GEP.workflowView, args = mapOf(GDF.gedraId to form, GDF.workflowId to "followUp"))
                .toString() shouldContain "is not for a form of this type"
            user.expectError(EXC.badInput, GEP.workflowEngage, mapOf(GDF.gedraId to form, WFD.workflowId to "followUp"))
                .toString() shouldContain "is not for a form of this type"
            // Nor is anything given or taken back in it there.
            val act = mapOf(GDF.gedraId to form, GDF.workflowId to "followUp", GDF.taskId to "call")
            user.expectError(EXC.badInput, GEP.workflowApprove, act).toString() shouldContain "is not for a form of this type"
            site.admin.expectError(EXC.badInput, GEP.workflowReverseApproval, act + (GDF.reason to "Wrong form."))
                .toString() shouldContain "is not for a form of this type"
        }
        // The one for every form is every form's.
        user.view(untyped, "notes")[WVF.found] shouldBe true
        // The workflow pages count a bound workflow's forms of its types alone: the lead's followUp, the lead's and the
        // video's pinned, and every form's notes. The lead fails gated's test, so gated is listed with none eligible.
        user.getItems(GEP.workflowAggregate).associate { it[WFD.workflowId] to it[WAGG.eligible] } shouldBe mapOf(
            "followUp" to 1L, "gated" to 0L, "pinned" to 2L, "notes" to 4L,
        )
    }

    "a form of the type that fails an eligibility test still shows the workflow and its reasons" {
        val site = createSite("types1905b")
        val lead = site.user.make(typed("lead"))
        site.user.view(lead, "gated").let { view ->
            view[WVF.eligible] shouldBe false
            view[WVF.ineligibleReasons].toJsonListOfStrings() shouldContainExactly listOf("Not yet.")
        }
    }

    "a change of type hides an engagement and releases its locks, and changing back restores it" {
        val site = createSite("types1905c")
        val user = site.user
        val form = user.make(typed("lead"), entry("contact", "first"))
        user.engage(form, "followUp")
        user.workflowsOf(form).second shouldContainExactly listOf("followUp")
        // Engaged, its lock on `contact` holds for the owner, who may not save the review that writes it.
        user.expectError(EXC.conflict, GEP.patch, patchOf(form, "contact", mapOf("text" to "second")))
        // A video: the engagement is kept and not shown, the workflow is not the form's, and its lock is released.
        user.postItems(GEP.patch, setType(form, "video"))
        user.workflowsOf(form) shouldBe (listOf("pinned", "notes") to emptyList())
        user.postItems(GEP.patch, patchOf(form, "contact", mapOf("text" to "second")))
        val save = mapOf(
            GDF.workflowId to "followUp", GDF.taskId to "call", GDF.saveId to "save", GDF.gedraId to form,
            GDF.entries to listOf(entry("ask")),
        )
        user.expectError(EXC.badInput, GEP.workflowSave, save).toString() shouldContain "is not for a form of this type"
        // A lead again: the engagement is back as it was, and so is its lock.
        user.postItems(GEP.patch, setType(form, "lead"))
        user.workflowsOf(form).second shouldContainExactly listOf("followUp")
        user.view(form, "followUp")[WVF.engaged] shouldBe true
        user.expectError(EXC.conflict, GEP.patch, patchOf(form, "contact", mapOf("text" to "third")))
    }

    "a workflow that locks the form's type keeps it from changing" {
        val site = createSite("types1905d")
        val form = site.user.make(typed("lead"))
        site.user.engage(form, "pinned")
        site.user.expectError(EXC.conflict, GEP.patch, setType(form, "video"))
        site.user.workflowsOf(form).second shouldContainExactly listOf("pinned")
    }

    "the types a workflow is bound to are checked at a write" {
        val site = createSite("types1905e")
        fun refusal(more: GedraConfigBuilder.() -> Unit) =
            shouldThrow<KdrException> { write(siteConfig(site.client, more = more), site.client) }.message.orEmpty()
        refusal { workflow("other", WfEntry.normal) { ftypes = listOf("lead", "nosuch"); task("t", "T") { trait("ask") } } } shouldContain
            "is bound to the form type 'nosuch', which client '${site.client}' does not define"
        refusal { workflow("other", WfEntry.normal) { ftypes = emptyList(); task("t", "T") { trait("ask") } } } shouldContain
            "is bound to no form type"
        // Only a normal workflow is bound to types: a creation or core details workflow serves every type.
        shouldThrow<KdrException> {
            siteConfig(site.client) {
                workflow("details", WfEntry.coreDetails) {
                    ftypes = listOf("lead")
                    task("d", "D") { trait("ask"); save("s", "Save", WfSaveKind.edit) }
                }
            }
        }.message.orEmpty() shouldContain "only a normal workflow may be"
    }

    "a load leaves out a type the client does not define, and with none left the workflow is for no form" {
        // Its own instance: stored configuration is judged forgivingly, as outside the unit tests.
        val forgiving = Startup.mkTestBootCxt(
            "ftypeWorkflowsWarn", "ftypeWorkflowsForgiving", mapOf(GCFG.storedCheckEnvVar.name to BootCheckMode.warn.name),
        )
        val client = "types1905f"
        write(
            siteConfig(client, forgiving) {
                workflow("some", WfEntry.normal) { ftypes = listOf("video", "nosuch"); task("t", "T") { trait("ask") } }
                workflow("none", WfEntry.normal) { ftypes = listOf("nosuch"); task("t", "T") { trait("ask") } }
            },
            client, trial = false, on = forgiving,
        )
        val registry = WorkflowService.get(forgiving).forClient(client)
        registry.workflow("some").shouldNotBeNull().def.ftypes shouldBe listOf("video")
        registry.workflow("none").shouldNotBeNull().def.ftypes shouldBe emptyList()
        val user = TestUser.create(forgiving, "user@$client.test", userClient = client)
        user.workflowsOf(user.make(typed("video"))).first shouldContainExactly listOf("pinned", "notes", "some")
    }

    "the workflow editor shows and sets the types, and each type says which workflows it has" {
        val site = createSite("types1905g")
        val catalog = site.admin.getItem(UADEP.clientWorkflows)
        catalog[CWF.ftypes].toJsonListOfMaps().associate { it[FTYPE.ftypeId] to it[CWF.workflows] } shouldBe mapOf(
            "lead" to listOf("followUp", "gated", "pinned", "notes"),
            "video" to listOf("pinned", "notes"),
            "memo" to listOf("notes"),
        )
        fun save(ftypes: List<String>?, label: String, id: String? = "survey") = mapOf(
            CWF.slots to WfTemplateSlots(
                id, WFT.collect, label, listOf(WfTaskSlot("collect", "Step", listOf(WfTraitRef("ask")))), ftypes = ftypes,
            ).toInfo(),
        )
        fun bound() = WorkflowService.get(cxt).forClient(site.client).workflow("survey").shouldNotBeNull().def.ftypes
        site.admin.postData(UADEP.clientWorkflowSave, save(listOf("video"), "Survey", id = null))
        bound() shouldBe listOf("video")
        // A caller who does not say leaves it as it is; none chosen is every form.
        site.admin.postData(UADEP.clientWorkflowSave, save(null, "Survey again"))
        bound() shouldBe listOf("video")
        site.admin.postData(UADEP.clientWorkflowSave, save(emptyList(), "Survey"))
        bound() shouldBe null
        site.admin.expectError(EXC.badInput, UADEP.clientWorkflowSave, save(listOf("nosuch"), "Survey")).toString() shouldContain
            "is bound to the form type 'nosuch'"
    }

    "a newly bound workflow leaves a form of another type before its state is recomputed" {
        val site = createSite("types1905h")
        val user = site.user
        val video = user.make(typed("video"))
        user.engage(video, "notes")
        // Bound to leads by a write whose reload recomputes no form: the video form's stored state still names it.
        write(siteConfig(site.client, notesFor = listOf("lead")), site.client)
        val stored = GedraDataService.get(cxt).readState(asClient(site.client), GedraId.parse(video), ReadScope.ofClient(site.client))
        stored.any { it[GE.traitId] == WFS.workflowState && it[GE.data].toJsonMapOrEmpty()[WFD.workflowId] == "notes" } shouldBe true
        // What the form is shown goes by its type, so the listing offers nothing the view would refuse.
        user.workflowsOf(video) shouldBe (listOf("pinned") to emptyList())
        user.expectError(EXC.notFound, GEP.workflowView, args = mapOf(GDF.gedraId to video, GDF.workflowId to "notes"))
    }

    "binding a workflow a form of another type is engaged with says so before it is saved" {
        val site = createSite("types1905i")
        fun save(id: String?, ftypes: List<String>?, acknowledge: Boolean = false) = buildMap {
            val step = listOf(WfTaskSlot("collect", "Step", listOf(WfTraitRef("ask"))))
            put(CWF.slots, WfTemplateSlots(id, WFT.collect, "Survey", step, ftypes).toInfo())
            if (acknowledge) put(IMP.acknowledgeImpact, true)
        }
        site.admin.postData(UADEP.clientWorkflowSave, save(null, null))
        // Made in the editor, it is seen by administrators only.
        val memo = site.admin.make(typed("memo"))
        site.admin.engage(memo, "survey")
        val refused = site.admin.expectError(EXC.badInput, UADEP.clientWorkflowSave, save("survey", listOf("lead")))
        refused[EP.errorCode] shouldBe IMP.refusedCode
        val finding = refused[EP.extraData].toJsonMapOrEmpty()[IMP.report].toJsonMapOrEmpty()[IMP.findings].toJsonListOfMaps().single()
        finding[IMP.kind] shouldBe ImpactKind.workflowNotForType.name
        site.admin.postData(UADEP.clientWorkflowSave, save("survey", listOf("lead"), acknowledge = true))
        site.admin.workflowsOf(memo).second shouldBe emptyList()
    }
})
