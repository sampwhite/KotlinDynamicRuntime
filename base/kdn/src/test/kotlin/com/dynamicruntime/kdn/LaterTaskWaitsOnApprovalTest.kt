package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * A later task waits on an earlier approval by naming its cfact (issue #2056). Over a client of its own, whose `publish` workflow is
 * cleared by a reviewer and then released by one, the release task's save rule, display, and lock name the clearance's
 * cfact: an approval is about the workflow, so every task of it holds the cfacts of the approvals given so far. The
 * workflow view, its save, and the steps waiting on a caller (read from stored state) agree, and a reversal takes the
 * fact away again.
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
        cfact("cleared", "Publish", "The piece was cleared.")
        trait("ReleaseEntry", "rel", setOf(GedraDataType.formDoc), "The release.") { property("text", "The release note.") }
        workflow(workflowId, WfEntry.normal) {
            task("clear", "Clear the piece") {
                approval("cleared", "Clear the piece.", "Clear")
                function(userHasLabel { label = "reviewer" })
            }
            task("release", "Release the piece") {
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
            lock("rel", writableVia = "release", whenCfacts = "~cleared")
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

    /** The steps of [gid] waiting on the reviewer, by their task: what the forms listing's `needsMe` reads from state. */
    fun waitingTasks(gid: String): List<String?> =
        reviewer.getItems(GEP.formDocs, mapOf(GDF.needsMe to true)).filter { it[GDF.gedraId] == gid }
            .flatMap { it[GDF.waitingSteps].toJsonListOfMaps() }.map { it[WFS.ctaTask].toOptStr() }

    "a later task waits on the approval, and is the reviewer's to save once it is given" {
        val gid = engagedForm()
        releaseTask(gid).let {
            it[WVF.facts].toJsonListOrEmpty() shouldNotContain "cleared"
            it[WVF.canSave] shouldBe false
            it.toString() shouldContain "has to be cleared first"
        }
        reviewer.expectError(EXC.notAuthorized, GEP.workflowSave, save(gid, "Too soon."))
        waitingTasks(gid) shouldBe listOf("clear")

        reviewer.postData(GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to workflowId, GDF.taskId to "clear"))
        releaseTask(gid).let {
            it[WVF.facts].toJsonListOrEmpty() shouldContain "cleared"
            it[WVF.canSave] shouldBe true
            it.toString() shouldNotContain "has to be cleared first"
        }
        // The steps waiting on the reviewer, read from the stored state, see the clearance as the view does.
        waitingTasks(gid) shouldBe listOf("release")
        reviewer.postData(GEP.workflowSave, save(gid, "Out now."))
        // Saved, the task is complete and no longer the call to action; the clearance still lets it change.
        reviewer.postData(GEP.workflowSave, save(gid, "Out again."))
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
    }
})
