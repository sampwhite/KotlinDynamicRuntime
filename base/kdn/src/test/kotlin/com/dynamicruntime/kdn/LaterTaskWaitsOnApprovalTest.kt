package com.dynamicruntime.kdn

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
import com.dynamicruntime.common.gedra.workflow.CTAK
import com.dynamicruntime.common.gedra.workflow.SWF
import com.dynamicruntime.common.gedra.workflow.ULH
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * A later task waits on an earlier approval by naming its cfact (issue #2056). Over a client of its own, whose `publish`
 * workflow is cleared by a reviewer and then released by one, the release task's save rule and display name the
 * clearance's cfact: an approval is about the workflow, so every task of it holds the cfacts of the approvals given so
 * far. The workflow view, its save, the lock writable via the task, and the two surfaces reading stored state -- the steps
 * waiting on a caller and the workflows behind a singleton -- agree, and a reversal takes the fact away again. A function
 * that would emit an approval's cfact is refused, since the stored state could not tell the two apart.
 */
class LaterTaskWaitsOnApprovalTest : StringSpec({
    val cxt = TestInstances.default("laterTaskWaits")
    val client = "laterwait"
    val workflowId = "publish"
    val svc = GedraConfigService.get(cxt)

    val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
            ),
        )
        cfact("cleared", "Publish", "The piece was cleared.", scope = CScope.engagement)
        trait("ReleaseEntry", "rel", setOf(GedraDataType.formDoc), "The release.") { property("text", "The release note.") }
        workflow(workflowId, WfEntry.normal) {
            task("clear", "Clear the piece") {
                approval("cleared", "Clear the piece.", "Clear")
                function(userHasLabel { label = "reviewer" })
            }
            task("release", "Release the piece") {
                // So the form needs review while the step is current, and lists the workflow behind it, with the step's
                // words for the caller.
                keyword(CTAK.review)
                trait("rel")
                save("saveRel", "Save", WfSaveKind.edit)
                function(userHasLabel { label = "reviewer" })
                saveWhen("cleared,${WFC.reviewer}")
                display {
                    whenCfacts("~cleared") {
                        text("The piece has to be cleared first.")
                        disabled = true
                    }
                    otherwise { defaultRendering() }
                }
            }
            // Always held, so only whoever may save the release task may change the release, by any path.
            lock("rel", writableVia = "release")
        }
    }
    svc.writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 19001L }, config)
    GedraConfigReload.reloadClient(cxt, client)

    val owner = TestUser.create(cxt, "owner@$client.test", userClient = client)
    val admin = TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client)
    // A reviewer reads every form of the client as an editor, as a reviewer is set up in ApprovalReversalTest.
    val reviewer = TestUser.create(cxt, "reviewer@$client.test", capabilities = listOf(ROLE.editor), userClient = client)
    admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to reviewer.userId, ADF.labels to listOf("reviewer")))

    fun engagedForm(): String {
        val gid = owner.postItem(GEP.formDocCreate, mapOf(GDF.entries to emptyList<Any>()))[GDF.gedraId].toOptStr()!!
        owner.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId))
        return gid
    }

    fun releaseTask(gid: String): Map<String, Any?> =
        reviewer.getData(GEP.workflowView, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId))[WFD.tasks]
            .toJsonListOfMaps().single { it[WFD.id] == "release" }

    fun save(gid: String, text: String) = mapOf(
        WFD.workflowId to workflowId, GDF.taskId to "release", GDF.saveId to "saveRel", GDF.gedraId to gid,
        GDF.entries to listOf(mapOf(GE.traitId to "rel", GE.data to mapOf("text" to text))),
    )

    /**
     * The steps of [gid] waiting on the reviewer, each its task and words: what the forms listing's `needsMe` reads from
     * state.
     */
    fun waitingSteps(gid: String): List<Pair<String?, String?>> =
        reviewer.getItems(GEP.formDocs, mapOf(GDF.needsMe to true)).filter { it[GDF.gedraId] == gid }
            .flatMap { it[GDF.waitingSteps].toJsonListOfMaps() }.map { it[WFS.ctaTask].toOptStr() to it[SWF.actionText].toOptStr() }

    /** The workflows behind [gid]'s Needs Review, as the reviewer reads them: each its task and words, from state. */
    fun behindNeedsReview(gid: String): List<Pair<String?, String?>> =
        reviewer.getData(GEP.formDocSingletonWorkflows, mapOf(GDF.gedraId to gid, WFD.cfact to WSC.needsReview))[SWF.workflows]
            .toJsonListOfMaps().map { it[WFS.ctaTask].toOptStr() to it[SWF.actionText].toOptStr() }

    /** A raw edit of [gid]'s release, outside the task: what the lock governs. */
    fun patch(gid: String, text: String) = mapOf(
        GPF.targets to mapOf(
            GedraDataType.formDoc.name to listOf(
                mapOf(
                    GDF.gedraId to gid,
                    GPF.edits to listOf(
                        mapOf(GED.action to GedraEditAction.addOrReplace.name, GE.traitId to "rel", GE.data to mapOf("text" to text)),
                    ),
                ),
            ),
        ),
    )

    "a later task waits on the approval, and is the reviewer's to save once it is given" {
        val gid = engagedForm()
        releaseTask(gid).let {
            it[WVF.facts].toJsonListOrEmpty() shouldNotContain "cleared"
            it[WVF.canSave] shouldBe false
            it.toString() shouldContain "has to be cleared first"
        }
        reviewer.expectError(EXC.notAuthorized, GEP.workflowSave, save(gid, "Too soon."))
        reviewer.expectError(EXC.conflict, GEP.patch, patch(gid, "Too soon."))
        waitingSteps(gid).map { it.first } shouldBe listOf("clear")

        reviewer.postData(GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to workflowId, GDF.taskId to "clear"))
        releaseTask(gid).let {
            it[WVF.facts].toJsonListOrEmpty() shouldContain "cleared"
            it[WVF.canSave] shouldBe true
            it.toString() shouldNotContain "has to be cleared first"
        }
        // The surfaces reading the stored state see the clearance as the view does: the step is the reviewer's, and its
        // display branch is the task's own rendering, not the waiting text.
        waitingSteps(gid) shouldBe listOf("release" to "Release the piece")
        behindNeedsReview(gid) shouldBe listOf("release" to "Release the piece")
        reviewer.postData(GEP.workflowSave, save(gid, "Out now."))
        // Saved, the task is complete and no longer the call to action; the clearance still lets it change.
        reviewer.postData(GEP.workflowSave, save(gid, "Out again."))
        // The lock holds for whoever may not save the task: the reviewer may now change the release by any path, the
        // owner by none.
        reviewer.postData(GEP.patch, patch(gid, "Out by hand."))
        owner.expectError(EXC.conflict, GEP.patch, patch(gid, "Not mine to say."))
    }

    "reversing the approval takes the fact away from the later task" {
        val gid = engagedForm()
        reviewer.postData(GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to workflowId, GDF.taskId to "clear"))
        reviewer.postData(GEP.workflowSave, save(gid, "Out now."))
        admin.postData(
            GEP.workflowReverseApproval,
            mapOf(GDF.gedraId to gid, GDF.workflowId to workflowId, GDF.taskId to "clear", GDF.reason to "Cleared too soon."),
        )
        releaseTask(gid)[WVF.canSave] shouldBe false
        reviewer.expectError(EXC.notAuthorized, GEP.workflowSave, save(gid, "Out again."))
        reviewer.expectError(EXC.conflict, GEP.patch, patch(gid, "Out by hand."))
    }

    "a function emitting an approval's cfact is refused before it goes live" {
        // The steps waiting on a caller read an approval's cfact from the workflow's stored cfacts, where a function's
        // would look the same: a form would read as cleared that nobody cleared.
        val clashing = "laterwaitclash"
        val bad = gedraConfig(cxt, "${clashing}cfg", clientNamespace(clashing), clashing) {
            defineClient(
                ClientDef(
                    clientId = clashing, name = clashing, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
                ),
            )
            cfact("cleared", "Publish", "The piece was cleared.", scope = CScope.engagement)
            workflow(workflowId, WfEntry.normal) {
                task("clear", "Clear the piece") {
                    approval("cleared", "Clear the piece.", "Clear")
                    function(userHasLabel { label = "reviewer" })
                    function(userHasLabel { label = "reviewer"; cfact = "cleared" })
                }
            }
        }
        svc.writeConfig(cxt.mkSubContext("setup", clashing).also { it.userId = 19002L }, bad)
        // A unit instance checks stored config strictly: the reload is refused, naming the function and the fact.
        shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, clashing) }.message.orEmpty().let {
            it shouldContain "declares function '${ULH.fn}' on task 'clear'"
            it shouldContain "emits cfact(s) [cleared] that an approval of the workflow gives"
        }
        WorkflowService.get(cxt).forClient(clashing).workflows.containsKey(workflowId) shouldBe false
    }
})
