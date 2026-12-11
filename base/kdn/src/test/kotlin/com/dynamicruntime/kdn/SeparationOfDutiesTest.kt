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
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.gedra.workflow.userInField
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.simulation.Simulations
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Separation of duties (issue #1937): a claim's assessment keeps a `g-writers` list of everyone who saved it, and a
 * `userInField` function holds the client's `isAssessor` for each of them on the approval, whose rule says `~isAssessor`.
 * So whoever assessed a claim -- or corrected the assessment, a manager overriding its lock -- cannot also approve it,
 * at the gate and in Waiting on you alike, while another adjuster can. A list that went wrong would fail silently (an
 * approval anyone could give, or nobody), so the list itself is checked as well as what it decides.
 */
class SeparationOfDutiesTest : StringSpec({
    val cxt = TestInstances.default("separationOfDuties1937")
    val client = "sod1937"

    val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("adjuster"),
            ),
        )
        cfact("isAdjuster", "Claims", "The viewer adjusts claims.", scope = CScope.task)
        cfact("isAssessor", "Claims", "The viewer saved the claim's assessment.", scope = CScope.task)
        cfact("settled", "Claims", "The claim's outcome is approved.", scope = CScope.engagement)
        trait("NotesEntry", "notes", setOf(GedraDataType.formDoc), "The claim.") { property("text", "What happened.") }
        trait("AssessmentEntry", "assessment", setOf(GedraDataType.formDoc), "The adjuster's assessment.") {
            property("amount", "What the claim is worth.", required = true) { type = SCT.integer }
            property("assessedBy", "Everyone who saved the assessment.") { writers() }
        }
        workflow("settle", WfEntry.normal) {
            task("assess", "Assess the claim") {
                trait("assessment")
                save("saveAssessment", "Save", WfSaveKind.edit)
                saveWhen("isAdjuster|${CFACTS.hasAdminLevel}")
                function(userHasLabel { label = "adjuster"; cfact = "isAdjuster" })
            }
            task("approve", "Approve the outcome") {
                approval(
                    "settled", prompt = "Approve the outcome.", button = "Approve",
                    approveWhen = "(isAdjuster|${CFACTS.hasAdminLevel}),~isAssessor",
                )
                function(userHasLabel { label = "adjuster"; cfact = "isAdjuster" })
                function(userInField { trait = "assessment"; valuePath = "assessedBy"; fact = "isAssessor" })
            }
            formFact(WSC.finished, "settled")
            lock("assessment", writableVia = "assess", overrideWhen = CFACTS.hasAdminLevel)
        }
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 19373L }, config)
    GedraConfigReload.reloadClient(cxt, client).issues shouldBe emptyList()

    fun adjuster(name: String): TestUser =
        TestUser.create(cxt, "$name@$client.test", capabilities = listOf(ROLE.editor), userClient = client, name = name).also {
            Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, it.userId)!!, listOf("adjuster"))
        }

    val ann = adjuster("Ann")
    val bea = adjuster("Bea")
    val manager = TestUser.create(cxt, "manager@$client.test", level = ROLE.admin, userClient = client, name = "Max Manager")
    val claimant = TestUser.create(cxt, "claimant@$client.test", capabilities = listOf(ROLE.editor), userClient = client)

    fun claim(): String {
        val notes = mapOf(GE.traitId to "notes", GE.data to mapOf("text" to "A fender bender."))
        val gid = claimant.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(notes)))[GDF.gedraId].toOptStr()!!
        claimant.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "settle"))
        return gid
    }

    fun assess(by: TestUser, gid: String, amount: Int, vararg extra: Pair<String, Any?>) = by.postData(
        GEP.workflowSave,
        mapOf(
            WFD.workflowId to "settle", GDF.taskId to "assess", GDF.saveId to "saveAssessment", GDF.gedraId to gid,
            GDF.entries to listOf(mapOf(GE.traitId to "assessment", GE.data to mapOf("amount" to amount, *extra))),
        ),
    )

    /** An administrator's correction, past the assessment's lock, replacing its data: the manager's, unless [by] says. */
    fun correct(gid: String, amount: Int, by: TestUser = manager) {
        val edit = mapOf(GED.action to GedraEditAction.addOrReplace.name, GE.traitId to "assessment", GE.data to mapOf("amount" to amount))
        by.postData(
            GEP.patch,
            mapOf(
                GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(mapOf(GDF.gedraId to gid, GPF.edits to listOf(edit)))),
                GPF.overrideReason to "The repair estimate was revised.",
            ),
        )
    }

    fun assessment(gid: String): Map<String, Any?> =
        manager.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps()
            .single { it[GE.traitId] == "assessment" }[GE.data].toJsonMapOrEmpty()

    fun assessors(gid: String): List<String> = assessment(gid)["assessedBy"].toJsonListOrEmpty().map { it.toString() }

    fun approve(gid: String) = mapOf(GDF.gedraId to gid, GDF.workflowId to "settle", GDF.taskId to "approve")

    fun waitingFor(user: TestUser): Set<String> =
        user.getItems(GEP.formDocs, mapOf(GDF.needsMe to true)).mapTo(HashSet()) { it[GDF.gedraId].toOptStr()!! }

    fun state(gid: String): Map<String, Any?> =
        manager.getItems(GEP.formDocs, mapOf(GDF.withStates to true)).single { it[GDF.gedraId] == gid }[GDF.states]
            .toJsonListOfMaps().single { it[GE.traitId] == WFS.workflowState }[GE.data].toJsonMapOrEmpty()

    "everyone who saved the assessment is listed on it, once each, and a save changing nothing adds nobody" {
        val gid = claim()
        // A value sent for the list is not what it holds: the save fills it.
        assess(ann, gid, 400, "assessedBy" to listOf(bea.userId.toString()))
        assessors(gid) shouldBe listOf(ann.userId.toString())
        assess(bea, gid, 400)
        assessors(gid) shouldBe listOf(ann.userId.toString())
        assess(bea, gid, 450)
        assessors(gid) shouldBe listOf(ann.userId.toString(), bea.userId.toString())
        assess(ann, gid, 500)
        assessors(gid) shouldBe listOf(ann.userId.toString(), bea.userId.toString())
        assessment(gid)["amount"] shouldBe 500
    }

    "whoever assessed the claim may not approve it, and it waits on another adjuster instead" {
        val gid = claim()
        assess(ann, gid, 400)
        // The approval holds the fact for the assessor, stored where a listing reads it.
        state(gid)[WFS.ctaNamedFacts].toJsonListOfMaps().single().let {
            it[WFS.namedFact] shouldBe "isAssessor"
            it[WFS.namedUsers].toJsonListOrEmpty().map { u -> u.toString() } shouldBe listOf(ann.userId.toString())
        }
        waitingFor(ann).contains(gid) shouldBe false
        waitingFor(bea).contains(gid) shouldBe true
        ann.expectError(EXC.notAuthorized, GEP.workflowApprove, approve(gid))
        bea.postData(GEP.workflowApprove, approve(gid))
        state(gid)[WFS.cfacts].toJsonListOfStrings() shouldContain "settled"
    }

    "a manager who corrects the assessment past its lock becomes one of its assessors" {
        val gid = claim()
        assess(ann, gid, 400)
        waitingFor(manager).contains(gid) shouldBe true
        correct(gid, 900)
        // The replace kept who saved it before, and added the manager.
        assessment(gid)["amount"] shouldBe 900
        assessors(gid) shouldBe listOf(ann.userId.toString(), manager.userId.toString())
        waitingFor(manager).contains(gid) shouldBe false
        manager.expectError(EXC.notAuthorized, GEP.workflowApprove, approve(gid))
        ann.expectError(EXC.notAuthorized, GEP.workflowApprove, approve(gid))
        bea.postData(GEP.workflowApprove, approve(gid))
    }

    "an operator from outside the client who corrects the assessment is listed too, not refused" {
        val operator = TestUser.create(cxt, "operator@sodops1937.test", level = ROLE.admin, capabilities = listOf(ROLE.allClients))
        val gid = claim()
        assess(ann, gid, 400)
        // Whom the list names is whoever wrote the entry, not a choice of the caller's to judge against the client's users.
        correct(gid, 650, by = operator)
        assessment(gid)["amount"] shouldBe 650
        assessors(gid) shouldBe listOf(ann.userId.toString(), operator.userId.toString())
    }

    "a function reading a field that names no users is refused, since its fact would hold for nobody" {
        fun withReader(id: String, valuePath: String) = gedraConfig(cxt, "${id}cfg", clientNamespace(id), id) {
            defineClient(
                ClientDef(
                    clientId = id, name = id, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            cfact("isAssessor", "Claims", "The viewer saved the claim's assessment.", scope = CScope.task)
            cfact("settled", "Claims", "The claim's outcome is approved.", scope = CScope.engagement)
            trait("AssessmentEntry", "assessment", setOf(GedraDataType.formDoc), "The assessment.") {
                property("amount", "What the claim is worth.") { type = SCT.integer }
                property("assessedBy", "Everyone who saved the assessment.") { writers() }
            }
            workflow("settle", WfEntry.normal) {
                task("assess", "Assess") {
                    trait("assessment")
                    save("saveAssessment", "Save", WfSaveKind.edit)
                }
                task("approve", "Approve") {
                    approval("settled", prompt = "Approve.", button = "Approve", approveWhen = "${CFACTS.hasAdminLevel},~isAssessor")
                    function(userInField { trait = "assessment"; this.valuePath = valuePath; fact = "isAssessor" })
                }
            }
        }
        // A misspelling, and a field holding no users: each would let whoever assessed it approve it.
        for ((id, path, why) in listOf(
            Triple("sodmiss1937", "assesedBy", "which the trait has no field at"),
            Triple("sodtext1937", "amount", "which is not a user field or a list of them"),
        )) {
            GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", id).also { it.userId = 19375L }, withReader(id, path))
            shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, id) }.message.orEmpty() shouldContain
                "has function 'userInField' on task 'approve' reading '$path' of trait 'assessment', $why"
        }
    }

    "a list of writers inside another field is refused, since nothing fills it" {
        val nested = "sodnest1937"
        val bad = gedraConfig(cxt, "${nested}cfg", clientNamespace(nested), nested) {
            defineClient(
                ClientDef(
                    clientId = nested, name = nested, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            trait("ReviewEntry", "review", setOf(GedraDataType.formDoc), "A review.") {
                property("detail", "Its detail.") {
                    type = SCT.kObject
                    property("by", "Who wrote the detail.") { writers() }
                }
            }
        }
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", nested).also { it.userId = 19374L }, bad)
        // Refused outright in a unit test, as any stored-config problem is; reported and loaded elsewhere.
        shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, nested) }.message.orEmpty() shouldContain
            "Field 'detail.by' of trait 'review' (client '$nested', config '${nested}cfg') has '${SCH.writers}' inside another field"
    }
})
