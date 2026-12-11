package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.CDF
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A task done only when a field says so (issue #2053, `doneWhen`). Over a client of its own, whose `settle` workflow has a
 * claim assessed -- the step an assessor may save only while it is the call to action, its trait locked to it -- then
 * approved, the approval reversed by an edit of the assessment. A save that does not say it is finished is a draft: the step,
 * the lock, and Waiting on you stay as they are. One that does moves the workflow on, and an administrator setting the
 * field back opens the step, and its lock, again. A rule the load could not judge is refused. The rule itself is the
 * kernel's `WfDefTest`.
 */
class DoneWhenTest : StringSpec({
    val cxt = TestInstances.default("doneWhen2053")
    val client = "done2053"

    /** A client [id] whose assessing task is finished when [rule] says, collecting `assessment`, `notes`, and `item`. */
    fun store(id: String, rule: String) {
        val config = gedraConfig(cxt, "${id}cfg", clientNamespace(id), id) {
            defineClient(
                ClientDef(
                    clientId = id, name = id, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("assessor"),
                ),
            )
            cfact("settled", "Claims", "The outcome is approved.", scope = CScope.engagement)
            trait("AssessmentEntry", "assessment", setOf(GedraDataType.formDoc), "The assessment.") {
                property("amount", "What the claim is worth.", required = true) { type = SCT.integer }
                property("finished", "Whether the assessment is finished.") { type = SCT.boolean }
                property("text", "The reasons.")
                property("reasons", "Why.")
                property("large", "Whether the amount is large.") {
                    type = SCT.boolean
                    derived = true
                }
                onWrite(computeValue("large", "amount > 1000"))
            }
            trait("NotesEntry", "notes", setOf(GedraDataType.formDoc), "Notes.") { property("text", "The notes.") }
            trait("ItemEntry", "item", setOf(GedraDataType.formDoc), "An item of the claim, of several.") {
                primaryKey("itemId")
                property("itemId", "Which item.", required = true)
                property("checked", "Whether it was checked.") { type = SCT.boolean }
            }
            workflow("settle", WfEntry.normal) {
                task("assess", "Assess the claim") {
                    trait("assessment")
                    trait("notes", required = false)
                    if ("checked" in rule) trait("item", required = false)
                    save("saveAssessment", "Save", WfSaveKind.edit)
                    function(userHasLabel { label = "assessor" })
                    saveWhen("${WFC.reviewer},${WFC.isCta}")
                    doneWhen(rule)
                }
                task("approve", "Approve the outcome") {
                    approval("settled", "Approve it.", "Approve", showTraits = listOf("assessment"), reverseOnEdit = true)
                    function(userHasLabel { label = "assessor" })
                }
                for (traitId in listOfNotNull("assessment", "notes", "item".takeIf { "checked" in rule })) {
                    lock(traitId, writableVia = "assess", overrideWhen = CFACTS.hasAdminLevel)
                }
            }
        }
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", id).also { it.userId = 20531L }, config)
        GedraConfigReload.reloadClient(cxt, id).issues shouldBe emptyList()
    }
    store(client, "finished")

    val owner = TestUser.create(cxt, "owner@$client.test", userClient = client)
    val admin = TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client)
    val assessor = TestUser.create(cxt, "assessor@$client.test", capabilities = listOf(ROLE.editor), userClient = client)
    admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to assessor.userId, ADF.labels to listOf("assessor")))

    fun claim(): String {
        val gid = owner.postItem(GEP.formDocCreate, mapOf(GDF.entries to emptyList<Any?>()))[GDF.gedraId].toOptStr()!!
        owner.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "settle"))
        return gid
    }

    fun saveBody(gid: String, vararg data: Pair<String, Any?>) = mapOf(
        WFD.workflowId to "settle", GDF.taskId to "assess", GDF.saveId to "saveAssessment", GDF.gedraId to gid,
        GDF.entries to listOf(mapOf(GE.traitId to "assessment", GE.data to mapOf(*data))),
    )

    /** A change of the assessment around the workflow, as the raw editor makes it: [reason] overrides its lock. */
    fun patchBody(gid: String, reason: String?, vararg data: Pair<String, Any?>): Map<String, Any?> = buildMap {
        val edit = mapOf(GED.action to GedraEditAction.addOrMerge.name, GE.traitId to "assessment", GE.data to mapOf(*data))
        put(GPF.targets, mapOf(GedraDataType.formDoc.name to listOf(mapOf(GDF.gedraId to gid, GPF.edits to listOf(edit)))))
        reason?.let { put(GPF.overrideReason, it) }
    }

    fun state(gid: String): Map<String, Any?> =
        admin.getItems(GEP.formDocs, mapOf(GDF.withStates to true)).single { it[GDF.gedraId] == gid }[GDF.states]
            .toJsonListOfMaps().single { it[GE.traitId] == WFS.workflowState }[GE.data].toJsonMapOrEmpty()

    fun view(gid: String) = assessor.getData(GEP.workflowView, mapOf(GDF.gedraId to gid, WFD.workflowId to "settle"))
    fun assessTask(gid: String) = view(gid)[WFD.tasks].toJsonListOfMaps().single { it[WFD.id] == "assess" }
    fun waits(user: TestUser, gid: String) = user.getItems(GEP.formDocs, mapOf(GDF.needsMe to true)).any { it[GDF.gedraId] == gid }
    val approve = { gid: String -> mapOf(GDF.gedraId to gid, GDF.workflowId to "settle", GDF.taskId to "approve") }

    "a save that does not say it is finished is a draft, and the step stays open to whoever may save it" {
        val gid = claim()
        // Left out, and said to be no: each is a draft, saved over the one before it.
        for (data in listOf(arrayOf<Pair<String, Any?>>("amount" to 400), arrayOf("amount" to 450, "finished" to false))) {
            assessor.postData(GEP.workflowSave, saveBody(gid, *data))[WSF.saved] shouldBe true
            state(gid).let {
                it[WFS.ctaTask] shouldBe "assess"
                it[WFS.ctaStatus].toJsonMapOrEmpty().let { status ->
                    status[CDF.complete] shouldBe false
                    status[CDF.unfinished] shouldBe true
                    status[CDF.missingTraits] shouldBe emptyList<Any?>()
                }
            }
            view(gid)[WVF.focusTask] shouldBe "assess"
            assessTask(gid).let {
                it[WVF.canSave] shouldBe true
                it[WFD.doneWhen] shouldBe "finished"
                it[WVF.facts].toJsonListOfStrings() shouldContain WFC.isCta
                it[WVF.facts].toJsonListOfStrings() shouldNotContain WFC.taskComplete
            }
            waits(assessor, gid) shouldBe true
        }
        // The approval waits, and the lock is open to the assessor and to nobody else.
        assessor.expectError(EXC.badInput, GEP.workflowApprove, approve(gid))
        assessor.postData(GEP.patch, patchBody(gid, null, "amount" to 475))
        owner.expectError(EXC.conflict, GEP.patch, patchBody(gid, null, "amount" to 9000))
    }

    "a save that says it is finished moves the workflow on, and closes the step and its lock" {
        val gid = claim()
        assessor.postData(GEP.workflowSave, saveBody(gid, "amount" to 400))
        assessor.postData(GEP.workflowSave, saveBody(gid, "amount" to 400, "finished" to true))
        state(gid)[WFS.ctaTask] shouldBe "approve"
        assessTask(gid).let {
            it[WVF.canSave] shouldBe false
            it[WVF.status].toJsonMapOrEmpty()[CDF.complete] shouldBe true
            it[WVF.status].toJsonMapOrEmpty()[CDF.unfinished] shouldBe null
        }
        assessor.expectError(EXC.notAuthorized, GEP.workflowSave, saveBody(gid, "amount" to 500, "finished" to true))
        // Nor can the assessor reopen it: only whoever may override the lock.
        assessor.expectError(EXC.conflict, GEP.patch, patchBody(gid, null, "finished" to false))
        assessor.expectError(EXC.conflict, GEP.patch, patchBody(gid, "A mistake.", "finished" to false))
    }

    "setting the field back reopens the step after its approval, which the edit reverses, and it is approved again" {
        val gid = claim()
        assessor.postData(GEP.workflowSave, saveBody(gid, "amount" to 400, "finished" to true))
        assessor.postData(GEP.workflowApprove, approve(gid))
        state(gid).let {
            it[WFS.tasksDone] shouldBe true
            it[WFS.cfacts].toJsonListOfStrings() shouldContain "settled"
        }
        waits(assessor, gid) shouldBe false

        admin.postData(GEP.patch, patchBody(gid, "The estimate was revised.", "finished" to false))

        state(gid).let {
            it[WFS.tasksDone] shouldBe false
            it[WFS.ctaTask] shouldBe "assess"
            it[WFS.cfacts].toJsonListOfStrings() shouldNotContain "settled"
        }
        waits(assessor, gid) shouldBe true
        // The lock opened with the step, for the assessor and nobody else.
        owner.expectError(EXC.conflict, GEP.patch, patchBody(gid, null, "amount" to 9000))
        assessor.postData(GEP.patch, patchBody(gid, null, "amount" to 600))
        assessor.postData(GEP.workflowSave, saveBody(gid, "amount" to 650, "finished" to true))
        state(gid)[WFS.ctaTask] shouldBe "approve"
        assessor.postData(GEP.workflowApprove, approve(gid))
        state(gid)[WFS.tasksDone] shouldBe true
    }

    "a field not filled in leaves the rest of the rule to decide" {
        store("doneeither2053", "reasons == 'Waived.' || finished")
        val filer = TestUser.create(cxt, "owner@doneeither2053.test", userClient = "doneeither2053")
        val judge = TestUser.create(cxt, "admin@doneeither2053.test", level = ROLE.admin, userClient = "doneeither2053")
        val gid = filer.postItem(GEP.formDocCreate, mapOf(GDF.entries to emptyList<Any?>()))[GDF.gedraId].toOptStr()!!
        filer.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "settle"))
        fun ctaAfter(vararg data: Pair<String, Any?>): Any? {
            judge.postData(GEP.patch, patchBody(gid, "Filling it in.", *data))
            return judge.getItems(GEP.formDocs, mapOf(GDF.withStates to true)).single { it[GDF.gedraId] == gid }[GDF.states]
                .toJsonListOfMaps().single { it[GE.traitId] == WFS.workflowState }[GE.data].toJsonMapOrEmpty()[WFS.ctaTask]
        }
        ctaAfter("amount" to 400) shouldBe "assess"
        // No reasons given, which the rule reads first.
        ctaAfter("finished" to true) shouldBe "approve"
        ctaAfter("finished" to false) shouldBe "assess"
        ctaAfter("reasons" to "Waived.") shouldBe "approve"
    }

    "a rule that could not be judged is refused as the client loads" {
        for ((id, rule, why) in listOf(
            Triple("donesyntax2053", "finished &&", "does not parse"),
            Triple("donemiss2053", "finnished", "reads 'finnished', which no trait the task collects has"),
            Triple(
                "doneboth2053", "finished && text == 'ok'",
                "reads 'text', which more than one trait of the task has: 'assessment', 'notes'",
            ),
            Triple("donemany2053", "checked", "reads 'checked' of the trait 'item', which a form can hold several entries of"),
            Triple("doneconst2053", "true", "reads no field"),
            Triple("donetext2053", "reasons", "can never come out as yes"),
            Triple("donesum2053", "finished ? amount + 1 : reasons", "can never come out as yes"),
            Triple("donecomputed2053", "finished && !large", "reads 'large', which the server computes"),
        )) {
            shouldThrow<KdrException> { store(id, rule) }.message.orEmpty().let {
                it shouldContain "has a rule for when task 'assess' is finished ('doneWhen': '$rule')"
                it shouldContain why
            }
        }
    }
})
