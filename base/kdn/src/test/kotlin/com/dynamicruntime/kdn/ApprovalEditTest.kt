package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfApprovalStep
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe

/**
 * An edit reverses the approvals that say so (issue #2054). Over a client of its own, whose `review` workflow records
 * notes, is approved at once (`a`, which shows the notes and reverses on an edit of them), records more, then is approved
 * in two steps (`b`, which shows the more and reverses on an edit of it). A saved change to what an approval shows
 * reverses it and every later approval, whoever saves, records each on the trail with the traits changed, and puts the
 * call to action back on it. A change elsewhere and a re-sent entry (its fields in any order) reverse nothing. The view
 * and the locks endpoint say beforehand what a change would reverse, the later approvals that go with it included. That
 * one showing nothing is refused is the kernel's `WfApprovalShowsTest`.
 */
class ApprovalEditTest : StringSpec({
    val cxt = TestInstances.default("approvalEdit2054")
    val client = "edit2054"
    val workflowId = "review"

    val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
            ),
        )
        cfact("aApproved", "Review", "The first approval was given.", scope = CScope.engagement)
        cfact("bApproved", "Review", "The second approval was given.", scope = CScope.engagement)
        trait("NotesEntry", "notes", setOf(GedraDataType.formDoc), "Notes.") {
            property("text", "The notes.")
            property("topic", "What the notes are about.")
            property("source", "Where the notes came from, which no one here says.")
            // Filled by the server with whoever saved the notes: a change to it alone is no one's edit.
            property("savedBy", "Everyone who saved the notes.") { writers() }
        }
        trait("MoreEntry", "more", setOf(GedraDataType.formDoc), "More notes.") { property("text", "The notes.") }
        trait("AsideEntry", "aside", setOf(GedraDataType.formDoc), "An aside no approval shows.") { property("text", "The aside.") }
        workflow(workflowId, WfEntry.normal) {
            task("record", "Record the notes") { trait("notes") }
            task("a", "Approve the notes") {
                approval("aApproved", "Approve the notes.", "Approve", reverseOnEdit = true, label = "Notes approval")
                function(userHasLabel { label = "reviewer" })
            }
            task("more", "Record more") { trait("more") }
            task("b", "Sign it off") {
                approvalSteps(
                    "bApproved",
                    listOf(
                        WfApprovalStep("look", "First look", "Look it over.", "Looked", null, null, null),
                        WfApprovalStep("sign", "Sign-off", "Sign it off.", "Sign off", null, null, null),
                    ),
                    reverseOnEdit = true,
                )
                function(userHasLabel { label = "reviewer" })
            }
            formFact(WSC.finished, "bApproved")
        }
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 20541L }, config)
    GedraConfigReload.reloadClient(cxt, client)

    val owner = TestUser.create(cxt, "owner@$client.test", userClient = client)
    val admin = TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client)
    // A reviewer reads every form of the client as an editor, as a reviewer is set up in ApprovalReversalTest.
    val reviewer = TestUser.create(cxt, "reviewer@$client.test", capabilities = listOf(ROLE.editor), userClient = client)
    val editor = TestUser.create(cxt, "editor@$client.test", capabilities = listOf(ROLE.editor), userClient = client)
    admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to reviewer.userId, ADF.labels to listOf("reviewer")))

    fun entry(traitId: String, text: String) = mapOf(GE.traitId to traitId, GE.data to mapOf("text" to text))

    /** A form with every note recorded, engaged, and every approval given: `a`, then `b`'s two steps. */
    fun approvedForm(): String {
        val notes = mapOf(GE.traitId to "notes", GE.data to mapOf("text" to "Ready.", "topic" to "Roof"))
        val entries = listOf(notes, entry("more", "Ready."), entry("aside", "Ready."))
        val gid = owner.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries))[GDF.gedraId].toOptStr()!!
        owner.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId))
        reviewer.postData(GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to workflowId, GDF.taskId to "a"))
        for (step in listOf("look", "sign")) {
            reviewer.postData(
                GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to workflowId, GDF.taskId to "b", GDF.stepId to step),
            )
        }
        return gid
    }

    /** [by] saves [data] as [gid]'s [traitId] entry by [action], through the patch every edit path takes. */
    fun save(by: TestUser, gid: String, traitId: String, data: Map<String, Any?>, action: GedraEditAction) {
        val change = mapOf(GED.action to action.name, GE.traitId to traitId, GE.data to data)
        val target = mapOf(GDF.gedraId to gid, GPF.edits to listOf(change))
        by.postData(GEP.patch, mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(target))))
    }

    /** [by] saves [text] into [gid]'s [traitId] entry. */
    fun edit(by: TestUser, gid: String, traitId: String, text: String) =
        save(by, gid, traitId, mapOf("text" to text), GedraEditAction.addOrMerge)

    /** The form's whole state, as an administrator of every client reads it, the asserted entries included. */
    val fullAdmin = TestUser.createFullAdmin(cxt, "full@$client.test")
    fun states(gid: String): List<Map<String, Any?>> =
        fullAdmin.getItem(GEP.adminGedraState, mapOf(GDF.gedraId to gid))[GDF.states].toJsonListOfMaps()

    fun dataOf(gid: String, traitId: String): List<Map<String, Any?>> =
        states(gid).filter { it[GE.traitId] == traitId }.map { it[GE.data].toJsonMapOrEmpty() }

    fun workflowState(gid: String) = dataOf(gid, WFS.workflowState).single { it[WFD.workflowId] == workflowId }
    fun approvalKeys(gid: String) = dataOf(gid, WFS.workflowApproval).map { a ->
        val step = a[WFS.stepId].toOptStr()
        if (step == null || step == a[WFS.taskId]) a[WFS.taskId] else "${a[WFS.taskId]}.$step"
    }.toSet()
    fun reversals(gid: String) =
        dataOf(gid, WFS.workflowEngagement).single()[WFS.events].toJsonListOfMaps().filter { it[WFS.kind] == WFS.approvalReversedEvent }
    fun facts(gid: String) = dataOf(gid, GT.cfacts).flatMap { it[GT.facts].toJsonListOrEmpty() }

    fun view(viewer: TestUser, gid: String): Map<String, Any?> =
        viewer.getData(GEP.workflowView, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId))
    fun steps(viewer: TestUser, gid: String, taskId: String) = view(viewer, gid)[WFD.tasks].toJsonListOfMaps()
        .single { it[WFD.id] == taskId }[WVF.approval].toJsonMapOrEmpty()[WVF.steps].toJsonListOfMaps()

    /** What the view says a change to each trait would reverse: trait id to the approvals' names. */
    fun editReverses(answer: Map<String, Any?>): Map<String, List<String>> = answer[WVF.editReverses].toJsonListOfMaps()
        .groupBy({ it[WFD.traitId].toOptStr()!! }, { it[WVF.approvalName].toOptStr()!! })

    // A reviewer has approved a form's notes, and then signed the form off in two steps. Its owner corrects the notes. Nobody has
    // approved the notes as they now are, so that approval is taken back, and the sign-off that rested on it. The form goes back
    // to waiting for the first approval, no longer counts as finished, and says who changed what. Pages say so beforehand.
    "a change to what an approval shows reverses it and every later one, whoever saves, and says what changed" {
        val gid = approvedForm()
        approvalKeys(gid) shouldBe setOf("a", "b.look", "b.sign")
        facts(gid) shouldContain WSC.finished
        // Said beforehand, on the view and the raw editor's locks alike: a change to the notes reverses `a` and with it `b`,
        // and to the more `b` alone.
        val expected = mapOf("notes" to listOf("Notes approval", "Sign it off"), "more" to listOf("Sign it off"))
        editReverses(view(owner, gid)) shouldBe expected
        editReverses(owner.getData(GEP.formDocLocks, mapOf(GDF.gedraId to gid))) shouldBe expected

        // The owner -- no administrator, and no reviewer -- changes the notes.
        edit(owner, gid, "notes", "Corrected.")

        approvalKeys(gid) shouldBe emptySet()
        workflowState(gid)[WFS.ctaTask] shouldBe "a"
        facts(gid) shouldNotContain WSC.finished
        // Each approval taken away is on the trail: who saved, which approval the edit reversed, and what it changed.
        reversals(gid).map {
            listOf(it[WFS.note], it[WFS.reversedFrom], it[WFS.editedTraits], it[WFS.by].toString(), it[WFS.reason])
        } shouldBe listOf("a", "b.look", "b.sign").map { listOf(it, "a", listOf("notes"), owner.userId.toString(), null) }
        // Each task says so, naming the trait as the pages head it.
        steps(owner, gid, "a").single().let {
            it[WVF.approved] shouldBe false
            it[WVF.reversedEdited] shouldBe listOf("Notes")
            it[WVF.reversedReason] shouldBe null
        }
        steps(owner, gid, "b").map { it[WVF.reversedWith] } shouldBe listOf("Notes approval", "Notes approval")
        // Nothing given now, so nothing more an edit would reverse.
        view(owner, gid)[WVF.editReverses] shouldBe null
        // Given again, it is reversed again by the next change.
        reviewer.postData(GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to workflowId, GDF.taskId to "a"))
        approvalKeys(gid) shouldBe setOf("a")
        edit(editor, gid, "notes", "Corrected again.")
        approvalKeys(gid) shouldBe emptySet()
        reversals(gid).last()[WFS.by] shouldBe editor.userId
    }

    "a change to a later approval's trait reverses it alone, in all its steps" {
        val gid = approvedForm()
        edit(owner, gid, "more", "Changed.")
        approvalKeys(gid) shouldBe setOf("a")
        workflowState(gid).let {
            it[WFS.ctaTask] shouldBe "b"
            it[WFS.ctaStep] shouldBe "look"
        }
        reversals(gid).map { it[WFS.note] to it[WFS.reversedFrom] } shouldBe listOf("b.look" to "b.look", "b.sign" to "b.look")
        steps(owner, gid, "b").map { it[WVF.reversedEdited] } shouldBe listOf(listOf("More"), listOf("More"))
    }

    // A fully approved form has an aside that no approval shows. Its owner changes the aside, and every approval stands.
    "a change no approval shows reverses nothing" {
        val gid = approvedForm()
        edit(owner, gid, "aside", "Changed.")
        dataOf(gid, WFS.workflowApproval).size shouldBe 3
        approvalKeys(gid) shouldBe setOf("a", "b.look", "b.sign")
        reversals(gid) shouldBe emptyList()
        facts(gid) shouldContain WSC.finished
    }

    // Two other people open the approved notes and save them without changing anything. One sends the text alone; the other sends the
    // whole entry, its fields in another order, with a blank for one that has no answer. Nothing was changed, so the approvals
    // stand, and neither person is added to those who wrote the notes.
    "an entry sent back unchanged reverses nothing" {
        val gid = approvedForm()
        // The same notes, saved by someone else, and again whole with their fields in another order and a null for one
        // left empty (issue #2060): neither changes anything, so neither adds its saver to who saved them, which is judged
        // on the rest.
        edit(editor, gid, "notes", "Ready.")
        val resent = linkedMapOf("topic" to "Roof", "source" to null, "text" to "Ready.")
        save(reviewer, gid, "notes", resent, GedraEditAction.addOrReplace)
        val notes = owner.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps()
            .single { it[GE.traitId] == "notes" }
        notes[GE.data].toJsonMapOrEmpty()["savedBy"] shouldBe listOf(owner.userId.toString())
        notes[GE.updatedBy].toOptLong() shouldBe owner.userId
        dataOf(gid, WFS.workflowApproval).size shouldBe 3
        approvalKeys(gid) shouldBe setOf("a", "b.look", "b.sign")
        reversals(gid) shouldBe emptyList()
        facts(gid) shouldContain WSC.finished
    }
})
