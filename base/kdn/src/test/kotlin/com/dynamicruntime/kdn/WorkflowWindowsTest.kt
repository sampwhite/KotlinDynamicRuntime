package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WAGG
import com.dynamicruntime.common.gedra.workflow.WCOL
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.SWF
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfPhase
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.computeCFactsFromData
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.simulation.Simulations
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptInstant
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.gedra.workflow.WfParams
import com.dynamicruntime.common.gedra.workflow.WfWindow
import com.dynamicruntime.common.gedra.workflow.WfWindows
import com.dynamicruntime.common.gedra.workflow.WorkflowParamsService
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * A normal workflow's time windows end to end (issue #790), walking the instance clock through every phase of one
 * workflow: before its lifetime, lifetime only, relevant, open for engagement, relevant again, past relevancy
 * (frozen), and past its lifetime. At each step it checks what the stored state says and what the engage, view,
 * save and approve endpoints allow.
 *
 * A per-test dynamic client, so the windows can be placed relative to the clock the test controls -- minutes
 * apart rather than days, so the test user's session outlives the walk.
 */
class WorkflowWindowsTest : StringSpec({
    // Its own instance (issue #1075): it freezes and sets the instance clock, which is instance-wide.
    val cxt = Startup.mkTestBootCxt("wfWindows790", "wfWindows790")
    val client = "wfwin790"
    val clock = cxt.instanceConfig.clock
    clock.freeze()
    // Whole seconds: a stored definition keeps its instants to the millisecond, as the wire does.
    val t0 = Instant.fromEpochSeconds(cxt.instanceNow().epochSeconds)
    fun at(minutes: Int) = (t0 + minutes.minutes).toString()
    fun moveTo(minutes: Int) = clock.setAbsolute(t0 + minutes.minutes)

    fun asClient(c: String): KdrCxt = cxt.mkSubContext("setup", c).also { it.userId = 9000L }

    // Lifetime [10, 100), relevancy [20, 80), engagement [30, 50): every phase has room to be visited.
    val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev,
                audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                userLabels = listOf("reviewer"),
            ),
        )
        cfact("inspApproved", "Inspection", "The inspection was approved.", scope = CScope.engagement)
        cfact("inspDone", "Inspection", "The visit's notes say it is done.", scope = CScope.engagement)
        trait("VisitEntry", "visit", setOf(GedraDataType.formDoc), "A site visit.") {
            property("notes", "What was seen.") { type = SCT.string }
        }
        workflow("inspection", WfEntry.normal) {
            label = "Inspection"
            // Finished once the notes say "done" -- data-driven, so a frozen entry is told apart from a recalculated
            // one by changing the notes after relevancy closes.
            function(computeCFactsFromData {
                trait = "visit"
                valuePath = "notes"
                map("done", "inspDone")
            })
            formFact(WSC.finished, "inspDone")
            task("record", "Record the visit") { trait("visit"); save("saveVisit", "Save", WfSaveKind.edit) }
            task("approve", "Approve") {
                approval("inspApproved", "Read it.", "Approve")
                function(userHasLabel { label = "reviewer" })
            }
        }
        // A peer with no windows, held off while any workflow says the form is finished -- so a frozen Finished is
        // seen gating it, and a workflow past its lifetime is seen to stop.
        workflow("followUp", WfEntry.normal) {
            eligibility("notFinished", "~${WSC.finished}", "Already finished elsewhere.")
            task("note", "Note") { trait("visit"); save("saveNote", "Save", WfSaveKind.edit) }
        }
    }
    GedraConfigService.get(cxt).writeConfig(asClient(client), config)
    GedraConfigReload.reloadClient(cxt, client)
    // The windows are the workflow's parameters in the client (issue #1356), not part of its definition.
    fun window(start: Int, end: Int) = WfWindow(t0 + start.minutes, t0 + end.minutes)
    WorkflowParamsService.get(cxt).save(
        asClient(client), client, "inspection",
        WfParams(WfWindows(lifetime = window(10, 100), relevancy = window(20, 80), engagement = window(30, 50))),
    )

    val user = TestUser.create(cxt, "u@$client.test", userClient = client)
    // Someone who may give the approval: a reviewer who does not own the forms.
    val reviewer = TestUser.create(cxt, "reviewer@$client.test", capabilities = listOf(ROLE.editor), userClient = client).also {
        Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, it.userId)!!, listOf("reviewer"))
    }

    fun newForm(): String = user.postItem(
        GEP.formDocCreate,
        mapOf(GDF.entries to listOf(mapOf(GE.traitId to "visit", GE.data to mapOf("notes" to "fine")))),
    )[GDF.gedraId].toOptStr()!!

    fun recompute(gid: String) = user.postData(GEP.formDocRecomputeState, mapOf(GDF.gedraId to gid))[GDF.states].toJsonListOfMaps()
    fun entry(states: List<Map<String, Any?>>, workflowId: String = "inspection"): Map<String, Any?>? = states
        .firstOrNull { it[GE.traitId].toOptStr() == WFS.workflowState && it[GE.data].toJsonMapOrEmpty()[WFD.workflowId] == workflowId }
        ?.get(GE.data)?.toJsonMapOrEmpty()
    // What the workflow pages say about the windowed workflow (issue #792): its phase and counts, or null when unlisted.
    fun aggregate(): Map<String, Any?>? = user.getItems(GEP.workflowAggregate).firstOrNull { it[WFD.workflowId] == "inspection" }
    fun countsOf(entry: Map<String, Any?>?) = listOf(entry?.get(WAGG.eligible), entry?.get(WAGG.engaged), entry?.get(WAGG.finished))
    // What the Finished chip's popover lists for the form (issue #789), as this caller sees it.
    fun behindFinished(gid: String) = user.getData(GEP.formDocSingletonWorkflows, mapOf(GDF.gedraId to gid, WFD.cfact to WSC.finished))[
        SWF.workflows].toJsonListOfMaps()
    fun formFacts(states: List<Map<String, Any?>>) = states.filter { it[GE.traitId].toOptStr() == GT.cfacts }
        .flatMap { it[GE.data].toJsonMapOrEmpty()[GT.facts].toJsonListOrEmpty() }
    fun engage(gid: String, engaged: Boolean = true) =
        user.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, GDF.workflowId to "inspection", WFS.engaged to engaged))
    fun engageFails(gid: String) =
        user.expectError(EXC.badInput, GEP.workflowEngage, mapOf(GDF.gedraId to gid, GDF.workflowId to "inspection"))[
            "errorMessage"].toOptStr().orEmpty()
    fun view(gid: String) = user.getData(GEP.workflowView, mapOf(GDF.workflowId to "inspection", GDF.gedraId to gid))
    fun taskFor(who: TestUser, gid: String, taskId: String) =
        who.getData(GEP.workflowView, mapOf(GDF.workflowId to "inspection", GDF.gedraId to gid))[WFD.tasks].toJsonListOfMaps()
            .single { it[WFD.id] == taskId }
    fun viewFails(gid: String) =
        user.expectError(EXC.notFound, GEP.workflowView, args = mapOf(GDF.workflowId to "inspection", GDF.gedraId to gid))
    fun saveBody(gid: String, notes: String = "done") = mapOf(
        GDF.workflowId to "inspection", GDF.taskId to "record", GDF.saveId to "saveVisit", GDF.gedraId to gid,
        GDF.entries to listOf(mapOf(GE.traitId to "visit", GE.data to mapOf("notes" to notes))),
    )
    // A raw patch, which no workflow window governs -- how the data changes underneath a frozen workflow.
    fun patchNotes(gid: String, notes: String) = user.postItems(
        GEP.patch,
        mapOf(
            GPF.targets to mapOf(
                GedraDataType.formDoc.name to listOf(
                    mapOf(
                        GDF.gedraId to gid,
                        GPF.edits to listOf(
                            mapOf(
                                GED.action to GedraEditAction.addOrReplace.name,
                                GE.traitId to "visit", GE.data to mapOf("notes" to notes),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    val engagedForm = newForm()
    val otherForm = newForm()

    "before its lifetime a workflow is not there at all" {
        entry(recompute(engagedForm)).shouldBeNull()
        viewFails(engagedForm)
        engageFails(engagedForm) shouldContain "is not a normal workflow"
        // Nor on the workflow pages (issue #792).
        aggregate().shouldBeNull()
    }

    "in its lifetime but before relevancy, nothing is calculated and nothing may engage" {
        moveTo(15)
        entry(recompute(engagedForm)).shouldBeNull()
        viewFails(engagedForm)
        engageFails(engagedForm) shouldContain "engagement opens at ${at(30)}"
        // Neither being calculated nor on any form: not on the workflow pages.
        aggregate().shouldBeNull()
    }

    "relevant: calculated, eligibility and all, but engagement has not opened" {
        moveTo(25)
        entry(recompute(engagedForm)).shouldNotBeNull()[WFS.eligible] shouldBe true
        // Being calculated, so listed -- but nothing counts as eligible while no form may engage.
        aggregate().shouldNotBeNull()[WCOL.phase] shouldBe WfPhase.relevant.name
        countsOf(aggregate()) shouldBe listOf(0L, 0L, 0L)
        viewFails(engagedForm)
        engageFails(engagedForm) shouldContain "engagement opens at ${at(30)}"
    }

    "in the engagement window a form engages, and the workflow is shown and saved" {
        moveTo(35)
        view(otherForm)[WVF.phase] shouldBe WfPhase.engageable.name
        // The visit is already recorded, so the call to action is the approval, which carries `review` (issue #1596):
        // the form waits on a review from the moment it engages.
        entry(engage(engagedForm)[GDF.states].toJsonListOfMaps()).shouldNotBeNull()[WFS.formFacts] shouldBe
            listOf(WSC.needsReview)
        user.postData(GEP.workflowSave, saveBody(engagedForm))
        val states = recompute(engagedForm)
        entry(states).shouldNotBeNull()[WFS.formFacts] shouldBe listOf(WSC.finished, WSC.needsReview)
        formFacts(states) shouldContain WSC.finished
        // Live: the popover names the current task and what it asks.
        behindFinished(engagedForm).single()[WFS.ctaTask] shouldBe "approve"
        // Finished by its rule, and counted so on the workflow pages.
        countsOf(aggregate()) shouldBe listOf(0L, 0L, 1L)
    }

    // Two visit forms, one put into the inspection and one not. A reviewer opens the inspection for each. Only the form
    // that is in it can be approved there, so only there is the approval offered. Whose the visit is to record is said of
    // both, though neither can be saved until it is in the inspection.
    "a task is offered to approve only on a form that is in the workflow" {
        moveTo(35)
        view(otherForm)[WVF.engaged] shouldBe false
        taskFor(reviewer, otherForm, "approve")[WVF.canApprove] shouldBe false
        // Only who may save it, which is not yet that it can be saved.
        taskFor(user, otherForm, "record")[WVF.canSave] shouldBe true
        reviewer.expectError(
            EXC.badInput, GEP.workflowApprove,
            mapOf(GDF.gedraId to otherForm, GDF.workflowId to "inspection", GDF.taskId to "approve"),
        )["errorMessage"].toOptStr().orEmpty() shouldContain "has to be engaged"
        user.expectError(EXC.badInput, GEP.workflowSave, saveBody(otherForm))
        taskFor(reviewer, engagedForm, "approve")[WVF.canApprove] shouldBe true
        taskFor(user, engagedForm, "approve")[WVF.canApprove] shouldBe false
    }

    "once engagement closes, only the engaged form still sees the workflow" {
        moveTo(60)
        view(engagedForm)[WVF.phase] shouldBe WfPhase.relevant.name
        viewFails(otherForm)
        engageFails(otherForm) shouldContain "engagement closed at ${at(50)}"
        // Still calculated, so the engaged form's work goes on, and is offered.
        user.postData(GEP.workflowSave, saveBody(engagedForm))
        taskFor(reviewer, engagedForm, "approve")[WVF.canApprove] shouldBe true
    }

    // An inspection workflow has closed for good, and one form had finished it. Somebody then changes the notes that made it finished.
    // The form still counts as finished: a closed workflow is no longer worked out, so its last answer stands. A form that was
    // never in the workflow has nothing to keep, and loses its entry.
    "past relevancy an engaged form's state is frozen, and an unengaged one's is gone" {
        moveTo(60)
        val before = entry(recompute(engagedForm)).shouldNotBeNull()
        before[WFS.formFacts] shouldBe listOf(WSC.finished, WSC.needsReview)
        moveTo(90)
        // The notes no longer say "done": a recalculation would drop Finished, and the frozen entry must not.
        patchNotes(engagedForm, "reopened")
        val states = recompute(engagedForm)
        entry(states) shouldBe before
        // Its singleton still counts: the form still reads Finished while the workflow lives, and still holds off
        // the peer that waits on it.
        formFacts(states) shouldContain WSC.finished
        entry(states, "followUp").shouldNotBeNull()[WFS.eligible] shouldBe false
        // The popover still lists it, but with no action: nothing can be done in a frozen workflow.
        val frozenRow = behindFinished(engagedForm).single()
        frozenRow[WFD.workflowId] shouldBe "inspection"
        frozenRow[WFS.ctaTask].shouldBeNull()
        frozenRow[SWF.actionText].shouldBeNull()
        entry(recompute(otherForm)).shouldBeNull()
        view(engagedForm)[WVF.phase] shouldBe WfPhase.lifetimeOnly.name
        // Past relevancy it is no longer calculated, but it still stands behind its engaged form, so it stays listed.
        aggregate().shouldNotBeNull()[WCOL.phase] shouldBe WfPhase.lifetimeOnly.name
        countsOf(aggregate()) shouldBe listOf(0L, 0L, 1L)
        // The forms listing's summary says when it closed, the reason the engaged form's link to it waits (issue #1598),
        // and the row gives no reason of its own for a step nobody can take.
        val listing = user.client.sendJsonGetRequest(GEP.formDocs, mapOf(GDF.withStates to true, GDF.withWorkflowSummary to true))
        listing[EP.summary].toJsonMapOrEmpty()[WCOL.workflows].toJsonListOfMaps().single { it[WFD.workflowId] == "inspection" }
            .let { it[WCOL.closedAt].toOptInstant() shouldBe t0 + 80.minutes; it[WCOL.opensAt].shouldBeNull() }
        listing[EP.items].toJsonListOfMaps().single { it[GDF.gedraId] == engagedForm }[GDF.waitingReasons] shouldBe emptyList<Any>()
    }

    // In the same closed workflow, nobody may save its tasks or give its approval, and an administrator may not take back an
    // approval either: what the workflow recorded is kept as it was when it closed. Its page offers no approval.
    "past relevancy nothing is saved, approved, or taken back in the workflow" {
        taskFor(reviewer, engagedForm, "approve")[WVF.canApprove] shouldBe false
        user.expectError(EXC.conflict, GEP.workflowSave, saveBody(engagedForm))["errorMessage"].toOptStr()
            .orEmpty() shouldContain "closed at ${at(80)}"
        user.expectError(
            EXC.conflict, GEP.workflowApprove,
            mapOf(GDF.gedraId to engagedForm, GDF.workflowId to "inspection", GDF.taskId to "approve"),
        )
        reviewer.expectError(
            EXC.conflict, GEP.workflowApprove,
            mapOf(GDF.gedraId to engagedForm, GDF.workflowId to "inspection", GDF.taskId to "approve"),
        )
        // Nor is an approval taken back (issue #1787): a frozen workflow keeps what it recorded, even from an administrator.
        TestUser.createFullAdmin(cxt, "reverser@windows790.test").expectError(
            EXC.conflict, clientPath(GEP.workflowReverseApproval, client),
            mapOf(GDF.gedraId to engagedForm, GDF.workflowId to "inspection", GDF.taskId to "approve", GDF.reason to "Late"),
        )["errorMessage"].toOptStr().orEmpty() shouldContain "cannot be reversed now"
    }

    "past its lifetime the workflow vanishes, but the engagement is kept and can still be withdrawn" {
        moveTo(110)
        // Before any recompute the stored entry still says Finished; the popover already knows better.
        behindFinished(engagedForm) shouldBe emptyList()
        val states = recompute(engagedForm)
        entry(states).shouldBeNull()
        formFacts(states) shouldNotContain WSC.finished
        entry(states, "followUp").shouldNotBeNull()[WFS.eligible] shouldBe true
        // Nothing about it is shown (issue #1354), its engagement included -- but the engagement is still stored.
        states.any { it[GE.traitId].toOptStr() == WFS.workflowEngagement } shouldBe false
        TestUser.createFullAdmin(cxt, "full@windows790.test").getItem(GEP.adminGedraState, mapOf(GDF.gedraId to engagedForm))[GDF.states]
            .toJsonListOfMaps().any { it[GE.traitId].toOptStr() == WFS.workflowEngagement } shouldBe true
        viewFails(engagedForm)
        aggregate().shouldBeNull()
        engage(engagedForm, engaged = false)
    }

    afterSpec { clock.reset() }
})
