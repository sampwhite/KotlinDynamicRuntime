package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.endpoint.clientPath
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
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.CTAK
import com.dynamicruntime.common.gedra.workflow.CTKQ
import com.dynamicruntime.common.gedra.workflow.CtaFilterByUserBuilder
import com.dynamicruntime.common.gedra.workflow.StepAssignees
import com.dynamicruntime.common.gedra.workflow.WCOL
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WfApprovalStep
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.WfWaitsOn
import com.dynamicruntime.common.gedra.workflow.ctaFilterByUser
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.simulation.Simulations
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UserFieldUsers
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A step that waits on the user a form names (issue #1937, a `ctaFilterByUser` function): who it waits on, who may take
 * it, whom it falls back to with nobody assigned or the assignee disabled or without the field's label, and what the
 * forms listing is told. Over a client of its own: a claim names its adjuster (a user field holding the `adjuster`
 * label), and its assessment waits on that adjuster -- or, for a manager, on anyone, by the filter's override.
 */
class AssignedStepTest : StringSpec({
    val cxt = TestInstances.default("assignedStep1937")
    val client = "assign1937"

    fun CtaFilterByUserBuilder.adjusters() {
        trait = "claim"
        valuePath = "adjuster"
        fact = "isAssignedAdjuster"
        filter = "isAssignedAdjuster|${CFACTS.hasAdminLevel}"
        label = "Waiting on the assigned adjuster"
        otherwise("isAdjuster|${CFACTS.hasAdminLevel}", "Waiting on an adjuster")
    }

    fun config(id: String, assign: CtaFilterByUserBuilder.() -> Unit, more: GedraConfigBuilder.() -> Unit = {}) =
        gedraConfig(cxt, "${id}cfg", clientNamespace(id), id) {
            defineClient(
                ClientDef(
                    clientId = id, name = id, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("adjuster"),
                ),
            )
            cfact("isAdjuster", "Claims", "The viewer adjusts claims.", scope = CScope.task)
            cfact("signedOff", "Claims", "The claim's adjuster approved it.", scope = CScope.engagement)
            more()
            trait("ClaimEntry", "claim", setOf(GedraDataType.formDoc), "A claim.") {
                property("summary", "What happened.")
                property("adjuster", "Who adjusts it.") { user("adjuster") }
            }
            trait("CallNoteEntry", "callNote", setOf(GedraDataType.formDoc), "What the call settled.") {
                property("text", "The note.")
            }
            trait("AssessmentEntry", "assessment", setOf(GedraDataType.formDoc), "The adjuster's assessment.") {
                property("amount", "What the claim is worth.") { type = SCT.integer }
            }
            workflow("assess", WfEntry.normal) {
                label = "Assessment"
                task("assess", "Assess the claim") {
                    trait("assessment")
                    save("saveAssessment", "Save", WfSaveKind.edit)
                    saveWhen("isAdjuster|${CFACTS.hasAdminLevel}")
                    function(userHasLabel { label = "adjuster"; cfact = "isAdjuster" })
                    function(ctaFilterByUser { assign() })
                }
                lock("assessment", writableVia = "assess")
            }
            // A save naming nobody: without an assignee, the owner's step.
            workflow("callBack", WfEntry.normal) {
                label = "Call back"
                task("call", "Call the policyholder") {
                    trait("callNote")
                    save("saveCall", "Save", WfSaveKind.edit)
                    function(userHasLabel { label = "adjuster"; cfact = "isAdjuster" })
                    function(ctaFilterByUser { assign() })
                }
            }
            // An approval assigned to the adjuster, which a review search finds.
            workflow("signoff", WfEntry.normal) {
                label = "Sign-off"
                task("approve", "Approve the claim") {
                    val step = WfApprovalStep(
                        "adjuster", label = "Adjuster", prompt = "Approve the claim.", button = "Approve",
                        approveWhen = "isAdjuster|${CFACTS.hasAdminLevel}", waiting = "Waiting on an adjuster's approval", cfact = null,
                    )
                    approvalSteps("signedOff", listOf(step))
                    function(userHasLabel { label = "adjuster"; cfact = "isAdjuster" })
                    function(ctaFilterByUser { assign(); keyword = CTAK.review })
                }
            }
        }

    fun store(id: String, assign: CtaFilterByUserBuilder.() -> Unit = { adjusters() }, more: GedraConfigBuilder.() -> Unit = {}) {
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", id).also { it.userId = 19370L }, config(id, assign, more))
        GedraConfigReload.reloadClient(cxt, id)
    }
    store(client, more = { cfact("isAssignedAdjuster", "Claims", "The viewer is the claim's assigned adjuster.", scope = CScope.task) })

    fun adjuster(name: String): TestUser =
        TestUser.create(cxt, "$name@$client.test", capabilities = listOf(ROLE.editor), userClient = client, name = name).also {
            Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, it.userId)!!, listOf("adjuster"))
        }

    val ada = adjuster("Ada")
    val bo = adjuster("Bo")
    val manager = TestUser.create(cxt, "manager@$client.test", level = ROLE.admin, userClient = client, name = "Max Manager")

    /** A new claim, made by [manager] (only an editor or administrator may name a user), engaged with the assessment. */
    fun claim(adjuster: TestUser?, workflowId: String = "assess"): String {
        val data = buildMap {
            put("summary", "A dented fender.")
            adjuster?.let { put("adjuster", it.userId.toString()) }
        }
        val gid = manager.postItem(
            GEP.formDocCreate, mapOf(GDF.entries to listOf(mapOf(GE.traitId to "claim", GE.data to data))),
        )[GDF.gedraId].toOptStr()!!
        manager.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId))
        return gid
    }

    fun waitingFor(user: TestUser): Set<String> =
        user.getItems(GEP.formDocs, mapOf(GDF.needsMe to true)).mapTo(HashSet()) { it[GDF.gedraId].toOptStr()!! }

    fun listedRow(user: TestUser, gid: String): Map<String, Any?> =
        user.getItems(GEP.formDocs, mapOf(GDF.withStates to true)).single { it[GDF.gedraId] == gid }

    fun stateOf(row: Map<String, Any?>, workflowId: String = "assess"): Map<String, Any?> = row[GDF.states].toJsonListOfMaps()
        .filter { it[GE.traitId] == WFS.workflowState }.map { it[GE.data].toJsonMapOrEmpty() }.single { it[WFD.workflowId] == workflowId }

    fun assessment(gid: String) = mapOf(
        WFD.workflowId to "assess", GDF.taskId to "assess", GDF.saveId to "saveAssessment", GDF.gedraId to gid,
        GDF.entries to listOf(mapOf(GE.traitId to "assessment", GE.data to mapOf("amount" to 400))),
    )

    fun disable(user: TestUser) {
        val row = UserService.get(cxt).queryByUserId(cxt, user.userId)!!.also { it.enabled = false }
        UserService.get(cxt).updateUser(cxt, row)
    }

    "an assigned step stores its assignee, and waits on them alone" {
        val gid = claim(ada)
        stateOf(listedRow(manager, gid)).let {
            it[WFS.ctaAssignee] shouldBe ada.userId
            it[WFS.ctaAssigneeFact] shouldBe "isAssignedAdjuster"
            it[WFS.ctaFilterRule] shouldBe "isAssignedAdjuster|${CFACTS.hasAdminLevel}"
            it[WFS.ctaFilterLabel] shouldBe "Waiting on the assigned adjuster"
            it[WFS.ctaFallbackRule] shouldBe "isAdjuster|${CFACTS.hasAdminLevel}"
            it[WFS.ctaFallbackLabel] shouldBe "Waiting on an adjuster"
        }
        // The assignee's, not another adjuster's -- nor the manager's, whom the filter's override lets act but whose
        // list it does not fill.
        waitingFor(ada).contains(gid) shouldBe true
        waitingFor(bo).contains(gid) shouldBe false
        waitingFor(manager).contains(gid) shouldBe false
        // Another adjuster is told whom it waits on: the client's label, and the assignee, whom the cell names.
        listedRow(bo, gid)[GDF.waitingReasons].toJsonListOfMaps().single().let {
            it[WCOL.waitsOn] shouldBe WfWaitsOn.filter.name
            it[WFS.ctaFilterLabel] shouldBe "Waiting on the assigned adjuster"
            it[WFS.ctaAssignee] shouldBe ada.userId.toString()
        }
    }

    "a save naming nobody waits on its assignee rather than on the form's owner" {
        val gid = claim(ada, "callBack")
        waitingFor(ada).contains(gid) shouldBe true
        waitingFor(manager).contains(gid) shouldBe false
        // With nobody assigned it is the owner's again, as any save naming nobody is.
        val open = claim(null, "callBack")
        waitingFor(manager).contains(open) shouldBe true
        waitingFor(ada).contains(open) shouldBe false
    }

    "the save admits the assignee and the override, and refuses another adjuster" {
        val gid = claim(ada)
        bo.expectError(EXC.notAuthorized, GEP.workflowSave, assessment(gid)).toString() shouldContain
            "Waiting on the assigned adjuster"
        ada.postData(GEP.workflowSave, assessment(gid))
        // The override: the manager takes another claim assigned to Ada.
        manager.postData(GEP.workflowSave, assessment(claim(ada)))
    }

    "with nobody assigned, the step waits on every adjuster" {
        val gid = claim(null)
        stateOf(listedRow(manager, gid)).let {
            it.containsKey(WFS.ctaAssignee) shouldBe false
            it[WFS.ctaFilterRule] shouldBe "isAdjuster|${CFACTS.hasAdminLevel}"
        }
        waitingFor(ada).contains(gid) shouldBe true
        waitingFor(bo).contains(gid) shouldBe true
        bo.postData(GEP.workflowSave, assessment(gid))
    }

    "an assignee since disabled hands the step to the fallback, with no write to the form" {
        val gil = adjuster("Gil")
        val gid = claim(gil)
        waitingFor(bo).contains(gid) shouldBe false
        disable(gil)
        // Nothing has been written since: the stored state still names Gil, and is read with the fallback in Gil's place.
        stateOf(listedRow(manager, gid))[WFS.ctaAssignee] shouldBe gil.userId
        waitingFor(bo).contains(gid) shouldBe true
        waitingFor(ada).contains(gid) shouldBe true
        bo.postData(GEP.workflowSave, assessment(gid))
    }

    "a field naming a disabled user assigns nobody when the form is next worked out" {
        val hal = adjuster("Hal")
        val gid = claim(hal)
        disable(hal)
        // The editor's patch to the summary carries Hal along (a stored value is forgiven), and the state is worked out
        // again: Hal is not active, so nobody is assigned.
        manager.postData(
            GEP.patch,
            mapOf(
                GPF.targets to mapOf(
                    GedraDataType.formDoc.name to listOf(
                        mapOf(
                            GDF.gedraId to gid,
                            GPF.edits to listOf(
                                mapOf(
                                    GED.action to GedraEditAction.addOrReplace.name,
                                    GE.traitId to "claim",
                                    GE.data to mapOf("summary" to "A dented fender, reworded.", "adjuster" to hal.userId.toString()),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        stateOf(listedRow(manager, gid)).containsKey(WFS.ctaAssignee) shouldBe false
    }

    "an assignee who loses the field's label hands the step to the fallback, with no write to the form" {
        val ivy = adjuster("Ivy")
        val gid = claim(ivy)
        stateOf(listedRow(manager, gid))[WFS.ctaAssigneeLabels] shouldBe listOf("adjuster")
        waitingFor(ivy).contains(gid) shouldBe true
        Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, ivy.userId)!!, emptyList())
        // Still active, but no longer one the field may name: the fallback's adjusters wait on it, and the manager its
        // override admits, as with nobody assigned -- never nobody at all.
        waitingFor(ivy).contains(gid) shouldBe false
        waitingFor(bo).contains(gid) shouldBe true
        waitingFor(manager).contains(gid) shouldBe true
        listedRow(ivy, gid)[GDF.waitingReasons].toJsonListOfMaps().single().let {
            it[WFS.ctaFilterLabel] shouldBe "Waiting on an adjuster"
            // Nobody it waits on by name: the assignee no longer qualifies.
            it.containsKey(WFS.ctaAssignee) shouldBe false
        }
        ivy.expectError(EXC.notAuthorized, GEP.workflowSave, assessment(gid))
        bo.postData(GEP.workflowSave, assessment(gid))
    }

    "an assigned approval joins the step's rule to both rules, and a review search finds it for the assignee alone" {
        val gid = claim(ada, "signoff")
        stateOf(listedRow(manager, gid), "signoff").let {
            it[WFS.ctaFilterRule] shouldBe "(isAssignedAdjuster|${CFACTS.hasAdminLevel}),(isAdjuster|${CFACTS.hasAdminLevel})"
            it[WFS.ctaFilterLabel] shouldBe "Waiting on the assigned adjuster"
            it[WFS.ctaFallbackRule] shouldBe "(isAdjuster|${CFACTS.hasAdminLevel}),(isAdjuster|${CFACTS.hasAdminLevel})"
            it[WFS.ctaFallbackLabel] shouldBe "Waiting on an adjuster"
        }
        // The client's own copy of the listing, which takes its search keywords.
        fun reviewMine(user: TestUser): Set<String> = user.getItems(clientPath(GEP.formDocs, client), mapOf(CTAK.review to CTKQ.mine))
            .mapTo(HashSet()) { it[GDF.gedraId].toOptStr()!! }
        reviewMine(ada).contains(gid) shouldBe true
        reviewMine(bo).contains(gid) shouldBe false
        reviewMine(manager).contains(gid) shouldBe false
        fun approval(gid: String) =
            mapOf(GDF.gedraId to gid, GDF.workflowId to "signoff", GDF.taskId to "approve", GDF.stepId to "adjuster")
        bo.expectError(EXC.notAuthorized, GEP.workflowApprove, approval(gid))
        ada.postData(GEP.workflowApprove, approval(gid))
    }

    "the listing's waiting reason names the assignee, whose name the row has" {
        val gid = claim(ada)
        val row = listedRow(manager, gid)
        row[GDF.waitingReasons].toJsonListOfMaps().single()[WFS.ctaAssignee] shouldBe ada.userId.toString()
        row[GDF.users].toJsonMapOrEmpty()[ada.userId.toString()].toJsonMapOrEmpty()[GDF.shownName] shouldBe "Ada"
    }

    "an assignee no field of the row names is named for the cell all the same, read once for the page" {
        val gid = claim(ada)
        val row = GedraDataService.get(cxt).queryGedra(cxt, gid, GedraDataType.formDoc, ReadScope.ofClient(client))!!
        val reader = cxt.mkSubContext("names", client)
        // The row's fields name Ada; a reason naming Bo -- a list's other user, or a field changed since -- adds him.
        val named = UserFieldUsers.namesOfRows(reader, listOf(row))
        named.single().keys.toList() shouldContainExactly listOf(ada.userId.toString())
        val reasons = listOf(listOf(mapOf(WFS.ctaAssignee to bo.userId.toString())))
        val withBo = UserFieldUsers.withAssignees(reader, listOf(row), named, reasons).single()
        withBo.keys.toList() shouldContainExactly listOf(ada.userId.toString(), bo.userId.toString())
        withBo[bo.userId.toString()].toJsonMapOrEmpty()[GDF.shownName] shouldBe "Bo"
        // One the row already names is left as it is, with nothing read.
        val adaReasons = listOf(listOf(mapOf(WFS.ctaAssignee to ada.userId.toString())))
        UserFieldUsers.withAssignees(reader, listOf(row), named, adaReasons) shouldBe named
    }

    "what a form's steps assign is pulled out of its state: the assignees, and whether a step is open to the rule" {
        val assigned = mapOf(
            GE.traitId to WFS.workflowState,
            GE.data to mapOf(WFD.workflowId to "a", WFS.ctaTask to "t", WFS.ctaAssignee to 7L, WFS.ctaAssigneeLabels to listOf("x")),
        )
        val open = mapOf(GE.traitId to WFS.workflowState, GE.data to mapOf(WFD.workflowId to "b", WFS.ctaTask to "t"))
        val done = mapOf(GE.traitId to WFS.workflowState, GE.data to mapOf(WFD.workflowId to "c", WFS.tasksDone to true))
        StepAssignees.of(listOf(assigned, done)).let {
            it.ids.toList() shouldContainExactly listOf(7L)
            it.labels shouldContainExactly listOf(listOf("x"))
            it.unassigned shouldBe false
        }
        StepAssignees.of(listOf(assigned, open)).unassigned shouldBe true
        // A Start: eligible, and not engaged.
        val start = mapOf(GE.traitId to WFS.workflowState, GE.data to mapOf(WFD.workflowId to "d", WFS.eligible to true))
        StepAssignees.of(listOf(start)).unassigned shouldBe true
        val engaged = mapOf(GE.traitId to WFS.workflowEngagement, GE.data to mapOf(WFD.workflowId to "d", WFS.engaged to true))
        StepAssignees.of(listOf(start, engaged)).unassigned shouldBe false
    }

    "the assignee's fact must be the client's own, and declared" {
        // Not declared: dropped and reported, which a unit test's strict load turns into a refused reload.
        shouldThrow<KdrException> { store("assignundeclared1937") }.message.orEmpty() shouldContain "isAssignedAdjuster"
        shouldThrow<KdrException> {
            store("assigncore1937", assign = { adjusters(); fact = "kdr:isOwner"; filter = "kdr:isOwner" })
        }.message.orEmpty() shouldContain "core fact"
    }

    "the otherwise filter may not name the assignee's fact, which holds for nobody when it is set" {
        shouldThrow<KdrException> {
            store(
                "assignotherwise1937",
                assign = { adjusters(); otherwise("isAssignedAdjuster", "Waiting on nobody") },
                more = { cfact("isAssignedAdjuster", "Claims", "The viewer is the claim's assigned adjuster.", scope = CScope.task) },
            )
        }.message.orEmpty() shouldContain "can set the CTA filter 'isAssignedAdjuster'"
    }
})
