package com.dynamicruntime.assistant

import com.dynamicruntime.common.assistant.ACNV
import com.dynamicruntime.common.assistant.ASST
import com.dynamicruntime.common.assistant.ATOOL
import com.dynamicruntime.common.context.UPF
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.CFEP
import com.dynamicruntime.common.gedra.CIT
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.CWF
import com.dynamicruntime.common.gedra.DSV
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.TraitDesign
import com.dynamicruntime.common.gedra.TraitFieldDesign
import com.dynamicruntime.common.gedra.TraitFieldKind
import com.dynamicruntime.common.gedra.sandboxOf
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFP
import com.dynamicruntime.common.gedra.workflow.WFT
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfTaskSlot
import com.dynamicruntime.common.gedra.workflow.WfTemplateSlots
import com.dynamicruntime.common.gedra.workflow.WfTraitRef
import com.dynamicruntime.common.gedra.workflow.WfVisibilityMode
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.AFLD
import com.dynamicruntime.common.user.GuestAccounts
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.kdn.Startup
import com.dynamicruntime.kdn.WalkThrough
import com.dynamicruntime.kdn.WalkThroughPage
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File

/**
 * Part 1 of the walk-through, "Describe it to the AI" (issue #2152), followed as a guest from signing in to a submitted
 * form, through the endpoints its pages use. The page's message is sent as the page has it, word for word, and a scripted
 * model stands in for the AI: it makes the tool calls Claude made of the same message when it was sent to it (2026-12-17)
 * -- a trait designed, a workflow made of it from the template that collects information, and its button reworded -- by the
 * names the message quotes, so the forms the page has the reader fill in afterward are checked against what was asked.
 * What it cannot check is that the AI goes on making the same of the message.
 *
 * The other parts are `PublicWalkThroughTest`'s, in `kdn`. An instance of its own, for its settings and its model.
 *
 * Theme: #DOCDR, #GUEST.
 */
class WalkThroughAssistantTest : StringSpec({
    val model = ScriptedModel(emptyList())
    val cxt = Startup.mkTestBootCxt(
        "assistantWalkThrough2152", "assistantWalkThrough2152",
        mapOf(
            AssistantService.modelConfigKey to model, AENV.selfServe.name to "true", GuestAccounts.signInEnvVar.name to "true",
        ),
        additionalComponents = listOf(AssistantComponent()),
    )
    val walk = WalkThroughPage(File(File("..").canonicalFile, WalkThrough.sourcePath).readText())
    val message = walk.assistantMessage

    "part 1, followed as a guest, ends with an offer sent on the workflow the page's message asks for" {
        val browser = TestHttpClient(cxt.instanceConfig)
        val signedIn = browser.sendEditRequest(AEP.guestSignIn, null, mapOf(AFLD.guestId to "walker2152"), HttpMethod.POST)
            .rptResponseData.shouldNotBeNull().jsonMap().shouldNotBeNull()
        val guest = TestUser(browser, cxt, signedIn[EP.results].toJsonMapOrEmpty())
        val client = guest.postData(AEP.createOwnClient, mapOf(CLD.name to walk.cell("aiClient", "Name")))[CLD.client].toOptStr()
            .shouldNotBeNull()
        guest.selfClient() shouldBe client
        val administrator = guest.getData(AEP.selfInfo)[UPF.userId].toOptLong().shouldNotBeNull()

        // Switched on from the client, and used in its sandbox, as the page has it.
        guest.postData(ACNV.switchOnPath, mapOf(ASST.acknowledgeDataNotice to true))[ACNV.on] shouldBe true
        guest.postData(AEP.openSandbox, emptyMap())

        // The message names the workflow, its step, the three fields in the page's order, and the button.
        val quoted = quotedRegex.findAll(message).map { it.groupValues[1] }.toList()
        val labels = walk.tables.getValue("aiOffer").map { it[0] }
        walk.tables.getValue("aiSandboxOffer").map { it[0] } shouldBe labels
        quoted.drop(2).dropLast(1) shouldBe labels
        val (workflowLabel, step) = quoted
        val button = quoted.last()
        walk.text shouldContain "**$workflowLabel**"
        walk.text shouldContain "**$button**"

        val design = TraitDesign(
            null, workflowLabel, "A member's offer to host a meeting.",
            labels.zip(listOf(TraitFieldKind.date, TraitFieldKind.integer, TraitFieldKind.longText)).map { (label, kind) ->
                TraitFieldDesign(null, label, kind, required = kind == TraitFieldKind.date)
            },
        ).toInfo()
        val slots = WfTemplateSlots(
            null, WFT.collect, workflowLabel, listOf(WfTaskSlot(offerTask, step, listOf(WfTraitRef(offerTrait, required = true)))),
        ).toInfo()
        val visibility = mapOf(WFP.mode to WfVisibilityMode.everyone.name)
        fun trait(dryRun: Boolean) = ScriptedModel.toolResponse(ATOOL.designTrait to mapOf(CIT.design to design, CFEP.dryRun to dryRun))
        fun workflow(dryRun: Boolean) = ScriptedModel.toolResponse(
            ATOOL.saveTemplateWorkflow to mapOf(CWF.slots to slots, CWF.visibility to visibility, CFEP.dryRun to dryRun),
        )
        model.add(
            { trait(dryRun = true) }, { trait(dryRun = false) }, { workflow(dryRun = true) }, { workflow(dryRun = false) },
            { ScriptedModel.toolResponse(ATOOL.readDefinition to mapOf(DSV.slot to CCT.workflowDef, DSV.key to offerWorkflow)) },
            { request ->
                // The button is the template's until it is reworded, against the definition just read.
                val read = request.messages.last().toString()
                val basedOn = basedOnRegex.find(read).shouldNotBeNull().groupValues[1]
                ScriptedModel.toolResponse(
                    ATOOL.setWorkflowLabel to mapOf(
                        DSV.workflowId to offerWorkflow, DSV.taskId to offerTask, DSV.saveId to offerSave, DSV.label to button,
                        DSV.basedOn to basedOn,
                    ),
                )
            },
            { ScriptedModel.textResponse("\"$workflowLabel\" is a draft in your sandbox.") },
        )
        val started = guest.postData(ACNV.messagePath, mapOf(ACNV.clientMessageId to "walk1", ACNV.text to message))
        AssistantService.get(cxt).awaitTurn(started[ACNV.turnId].toString())
        val conversation = guest.getData(ACNV.conversationPath, mapOf(ACNV.conversationId to started[ACNV.conversationId]))
        conversation[ACNV.turns].toJsonListOfMaps().last()[ACNV.status] shouldBe ACNV.statusDone
        conversation[ACNV.messages].toJsonListOfMaps().flatMap { it[ACNV.content].toJsonListOfMaps() }
            .filter { it[MSG.type] == TOOL.toolResult }.forEach { it[TOOL.isError].shouldBeNull() }
        val workflows = WorkflowService.get(cxt)
        val made = workflows.forClient(sandboxOf(client)).workflow(offerWorkflow).shouldNotBeNull().def
        made.tasks.single().label shouldBe step
        made.tasks.single().saves.single().label shouldBe button
        workflows.forClient(client).workflow(offerWorkflow).shouldBeNull()

        /** A form made, and the offer sent on it, as the tables [formKey] and [offerKey] say: the form's id. */
        fun offer(formKey: String, offerKey: String): String {
            val gid = walk.createForm(guest, formKey)
            guest.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to offerWorkflow))
            guest.postData(
                GEP.workflowSave,
                mapOf(
                    WFD.workflowId to offerWorkflow, GDF.taskId to offerTask, GDF.saveId to offerSave, GDF.gedraId to gid,
                    GDF.entries to walk.shownEntries(guest, offerKey, offerWorkflow, gid),
                ),
            )
            val sent = guest.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps()
                .single { it[GE.traitId] == offerTrait }[GE.data].toJsonMapOrEmpty()
            sent.values.map { it.toString() } shouldBe walk.tables.getValue(offerKey).map { it[1] }
            return gid
        }
        val tried = offer("aiSandboxForm", "aiSandboxOffer")

        // Published as Select all unpublished selects it, and used back in the client, where the sandbox's form is not.
        val unpublished = guest.getItems(CFEP.bundles).filter { it[CFEP.published] == false }.map { it[CFEP.name] }
        unpublished.size shouldBe 2
        guest.postData(CFEP.bundlePublish, mapOf(CFEP.names to unpublished))
        guest.postData(AEP.leaveSandbox, mapOf(AFLD.userId to administrator))
        guest.selfClient() shouldBe client
        val sent = offer("aiForm", "aiOffer")
        val forms = guest.getItems(GEP.formDocs, mapOf(EP.limit to 50)).map { it[GDF.gedraId] }
        forms shouldContain sent
        (tried in forms) shouldBe false

        // A member sees the workflow only once the page's last step opens it to everyone, though the sandbox showed it to all.
        val member = TestUser.create(cxt, "member@walk2152.test", userClient = client)
        val view = mapOf(WFD.workflowId to offerWorkflow)
        member.expectError(EXC.notFound, GEP.workflowView, args = view)
        walk.cell("aiVisibility", "Seen by") shouldBe "Everyone"
        guest.postData(
            UADEP.clientWorkflowParams, mapOf(WFD.workflowId to offerWorkflow, WFP.params to mapOf(WFP.visibility to visibility)),
        )
        member.getData(GEP.workflowView, view)[WVF.found] shouldBe true
    }
})

/** What the page's message puts in quotes: the workflow's label, its step's, each field's, and its button's. */
private val quotedRegex = Regex("\"([^\"]+)\"")

private val basedOnRegex = Regex("basedOn[^0-9a-f]+([0-9a-f]+)")

/** What the message's names become: the trait's id and the workflow's, and the template's own task and save. */
private const val offerTrait = "offerToHost"
private const val offerWorkflow = "offerToHost"
private const val offerTask = "collect"
private const val offerSave = "saveInformation"
