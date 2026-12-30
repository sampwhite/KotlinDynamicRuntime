package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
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
import com.dynamicruntime.common.gedra.workflow.SWF
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfParams
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.WfWindow
import com.dynamicruntime.common.gedra.workflow.WfWindows
import com.dynamicruntime.common.gedra.workflow.WorkflowParamsService
import com.dynamicruntime.common.gedra.workflow.ctaFilterByUser
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.simulation.Simulations
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.hours

/**
 * A step taken from its pool, and given back (issue #1937): a `ctaFilterByUser` function setting `selfAssign` lets an
 * adjuster of the claim's region take the claim's assessment while nobody is assigned it -- naming themselves in its
 * user field, which a lock keeps to a manager's routing otherwise -- and its assignee give it back. One outside the pool
 * is refused, and of two takes the second is, naming who took it. Neither reverses an approval that shows the routing
 * (issue #2054). The field may be one only the server sets, so that a step is taken in no other way (issue #2113).
 */
@Suppress("BlockingMethodInNonBlockingContext")
class StepTakeTest : StringSpec({
    val cxt = TestInstances.default("stepTake1937")
    val client = "take1937"
    val regional = $$"region-${region}"

    val waitsOnAdjuster = ctaFilterByUser {
        trait = "handling"
        valuePath = "adjuster"
        fact = "isAssignedAdjuster"
        poolFact = "isRegionAdjuster"
        selfAssign = true
        label = "Waiting on the claim's adjuster"
        otherwise("isRegionAdjuster", "Waiting on an adjuster of the claim's region")
    }

    val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("adjuster", "region-northwest", "region-southwest"),
            ),
        )
        cfact("isAdjuster", "Claims", "The viewer adjusts claims.", scope = CScope.task)
        cfact("isAssignedAdjuster", "Claims", "The viewer is the claim's assigned adjuster.", scope = CScope.task)
        cfact("routingChecked", "Claims", "The claim's routing was approved.", scope = CScope.engagement)
        cfact("isRegionAdjuster", "Claims", "The viewer adjusts claims in the claim's region.", scope = CScope.task)
        trait("HandlingEntry", "handling", setOf(GedraDataType.formDoc), "Where a claim is handled, and by whom.") {
            property("region", "The region that handles it.", required = true) {
                option("northwest", "Northwest")
                option("southwest", "Southwest")
            }
            property("adjuster", "Who adjusts it.") { user("adjuster", regional) }
        }
        trait("AssessmentEntry", "assessment", setOf(GedraDataType.formDoc), "The adjuster's assessment.") {
            property("amount", "What the claim is worth.", required = true) { type = SCT.integer }
        }
        trait("VisitEntry", "visit", setOf(GedraDataType.formDoc), "A visit, whose visitor only takes it.") {
            property("region", "Where it is.", required = true) { option("northwest"); option("southwest") }
            property("visitor", "Who makes it.") { user("adjuster", regional); derived = true }
        }
        workflow("visiting", WfEntry.normal) {
            label = "Visit"
            task("visitIt", "Make the visit") {
                trait("assessment")
                save("saveVisit", "Save", WfSaveKind.edit)
                function(
                    ctaFilterByUser {
                        trait = "visit"
                        valuePath = "visitor"
                        fact = "isAssignedAdjuster"
                        poolFact = "isRegionAdjuster"
                        selfAssign = true
                        otherwise("isRegionAdjuster", "Waiting on an adjuster of the region")
                    },
                )
            }
        }
        workflow("settle", WfEntry.normal) {
            label = "Settlement"
            task("route", "Route the claim") {
                trait("handling")
                save("saveRouting", "Save", WfSaveKind.edit)
                saveWhen(CFACTS.hasAdminLevel)
            }
            task("assess", "Assess the claim") {
                trait("assessment")
                save("saveAssessment", "Save", WfSaveKind.edit)
                saveWhen("isAdjuster|${CFACTS.hasAdminLevel}")
                function(userHasLabel { label = "adjuster"; cfact = "isAdjuster" })
                function(waitsOnAdjuster)
            }
            // The routing is the manager's once given: an adjuster changes it only by taking the step or giving it back.
            lock("handling", writableVia = "route")
            lock("assessment", writableVia = "assess")
        }
        // The routing approved before the assessment, by an approval a change to it reverses (issue #2054).
        workflow("checked", WfEntry.normal) {
            label = "Checked settlement"
            task("route", "Route the claim") {
                trait("handling")
                save("saveRouting", "Save", WfSaveKind.edit)
            }
            task("check", "Check the routing") {
                approval("routingChecked", "Check the routing.", "Approve", approveWhen = CFACTS.hasAdminLevel, reverseOnEdit = true)
            }
            task("assess", "Assess the claim") {
                trait("assessment")
                save("saveAssessment", "Save", WfSaveKind.edit)
                function(waitsOnAdjuster)
            }
        }
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 19372L }, config)
    GedraConfigReload.reloadClient(cxt, client)

    fun adjuster(name: String, region: String): TestUser =
        TestUser.create(cxt, "$name@$client.test", capabilities = listOf(ROLE.editor), userClient = client, name = name).also {
            Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, it.userId)!!, listOf("adjuster", "region-$region"))
        }

    val nora = adjuster("Nora", "northwest")
    val ned = adjuster("Ned", "northwest")
    val sal = adjuster("Sal", "southwest")
    val manager = TestUser.create(cxt, "manager@$client.test", level = ROLE.admin, userClient = client, name = "Max Manager")

    /** A claim the manager has routed to [region], with no adjuster: its assessment waits on the region's pool. */
    fun claim(region: String = "northwest", workflowId: String = "settle"): String {
        val entries = listOf(mapOf(GE.traitId to "handling", GE.data to mapOf("region" to region)))
        val gid = manager.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries))[GDF.gedraId].toOptStr()!!
        manager.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId))
        return gid
    }

    fun step(gid: String): Map<String, Any?> = mapOf(GDF.gedraId to gid, WFD.workflowId to "settle", GDF.taskId to "assess")

    fun assessTask(gid: String, by: TestUser): Map<String, Any?> =
        by.getData(GEP.workflowView, mapOf(GDF.gedraId to gid, WFD.workflowId to "settle"))[WFD.tasks].toJsonListOfMaps()
            .single { it[WFD.id] == "assess" }

    fun handling(gid: String): Map<String, Any?> =
        manager.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps()
            .single { it[GE.traitId] == "handling" }[GE.data].toJsonMapOrEmpty()

    fun waitingFor(user: TestUser): Set<String> =
        user.getItems(GEP.formDocs, mapOf(GDF.needsMe to true)).mapTo(HashSet()) { it[GDF.gedraId].toOptStr()!! }

    /** How the step waiting on [user] in [gid] is flagged (issue #1937): assigned to them, or not taken yet. */
    fun flags(user: TestUser, gid: String): Set<String> =
        user.getItems(GEP.formDocs, mapOf(GDF.needsMe to true)).single { it[GDF.gedraId] == gid }[GDF.waitingSteps]
            .toJsonListOfMaps().single().filterValues { it == true }.keys.intersect(setOf(SWF.assignedToYou, SWF.unassigned))

    fun trail(gid: String): List<Map<String, Any?>> =
        manager.getItems(GEP.formDocs, mapOf(GDF.withStates to true)).single { it[GDF.gedraId] == gid }[GDF.states]
            .toJsonListOfMaps().single { it[GE.traitId] == WFS.workflowEngagement }[GE.data].toJsonMapOrEmpty()[WFS.events]
            .toJsonListOfMaps()

    "a person in the pool takes the step, which then waits on them alone" {
        val gid = claim()
        flags(nora, gid) shouldBe setOf(SWF.unassigned)
        // The state records that its pool may take it, which is what the flag and the button go by.
        manager.getItems(GEP.formDocs, mapOf(GDF.withStates to true)).single { it[GDF.gedraId] == gid }[GDF.states]
            .toJsonListOfMaps().filter { it[GE.traitId] == WFS.workflowState }.map { it[GE.data].toJsonMapOrEmpty() }
            .single { it[WFD.workflowId] == "settle" }[WFS.ctaPoolTakes] shouldBe true
        assessTask(gid, nora)[WVF.canTake] shouldBe true
        assessTask(gid, sal).containsKey(WVF.canTake) shouldBe false
        // Taking it is not changing the routing: that stays the manager's, which the lock holds the adjuster to.
        val edit = mapOf(
            GED.action to GedraEditAction.addOrMerge.name, GE.traitId to "handling", GE.data to mapOf("adjuster" to nora.userId.toString()),
        )
        nora.expectError(
            EXC.conflict, GEP.patch,
            mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(mapOf(GDF.gedraId to gid, GPF.edits to listOf(edit))))),
        )
        nora.postData(GEP.workflowTake, step(gid))
        handling(gid) shouldBe mapOf("region" to "northwest", "adjuster" to nora.userId.toString())
        waitingFor(nora).contains(gid) shouldBe true
        waitingFor(ned).contains(gid) shouldBe false
        flags(nora, gid) shouldBe setOf(SWF.assignedToYou)
        assessTask(gid, nora).let {
            it[WVF.canRelease] shouldBe true
            it[WVF.canSave] shouldBe true
        }
        assessTask(gid, ned).let {
            it.containsKey(WVF.canTake) shouldBe false
            it[WVF.waitingOn] shouldBe "Waiting on the claim's adjuster"
        }
        trail(gid).last().let {
            it[WFS.kind] shouldBe WFS.stepTakenEvent
            it[WFS.by].toString() shouldBe nora.userId.toString()
            it[WFS.note] shouldBe "assess"
        }
    }

    "one outside the pool may not take it, nor anyone a step no pool takes" {
        val gid = claim()
        sal.expectError(EXC.notAuthorized, GEP.workflowTake, step(gid)).toString() shouldContain "not among the people"
        nora.expectError(EXC.badInput, GEP.workflowTake, step(gid) + (GDF.taskId to "route")).toString() shouldContain
            "not one a person takes"
    }

    "the second of two takes is refused, saying who took it" {
        val gid = claim()
        nora.postData(GEP.workflowTake, step(gid))
        ned.expectError(EXC.conflict, GEP.workflowTake, step(gid)).toString() shouldContain "Already taken by Nora"
        nora.expectError(EXC.conflict, GEP.workflowTake, step(gid)).toString() shouldContain "already taken this step"
        // Two pressing at once: the form's lock lets one through, and the other is refused.
        val race = claim()
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val outcomes = listOf(nora, ned).map { who ->
                pool.submit(
                    Callable {
                        barrier.await()
                        runCatching { who.postData(GEP.workflowTake, step(race)) }.isSuccess
                    },
                )
            }.map { it.get() }
            outcomes.count { it } shouldBe 1
        } finally {
            pool.shutdown()
        }
        handling(race)["adjuster"] shouldBe listOf(nora, ned).single { waitingFor(it).contains(race) }.userId.toString()
    }

    "the assignee gives it back to the pool, and nobody else can" {
        val gid = claim()
        nora.postData(GEP.workflowTake, step(gid))
        ned.expectError(EXC.conflict, GEP.workflowRelease, step(gid)).toString() shouldContain "not assigned to you"
        nora.postData(GEP.workflowRelease, step(gid))
        handling(gid) shouldBe mapOf("region" to "northwest")
        listOf(nora, ned).map { waitingFor(it).contains(gid) } shouldContainExactly listOf(true, true)
        assessTask(gid, ned)[WVF.canTake] shouldBe true
        trail(gid).last()[WFS.kind] shouldBe WFS.stepReleasedEvent
        // Back in the pool, anyone in it may take it again.
        ned.postData(GEP.workflowTake, step(gid))
        handling(gid)["adjuster"] shouldBe ned.userId.toString()
    }

    "a step is taken through a field only the server sets, which nobody can send" {
        val entry = mapOf(
            GE.traitId to "visit", GE.data to mapOf("region" to "northwest", "visitor" to ned.userId.toString()),
        )
        val gid = manager.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(entry)))[GDF.gedraId].toOptStr()!!
        fun visit(): Map<String, Any?> =
            manager.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps().single()[GE.data].toJsonMapOrEmpty()
        visit() shouldBe mapOf("region" to "northwest")
        manager.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "visiting"))
        val step = mapOf(GDF.gedraId to gid, WFD.workflowId to "visiting", GDF.taskId to "visitIt")
        nora.postData(GEP.workflowTake, step)
        visit() shouldBe mapOf("region" to "northwest", "visitor" to nora.userId.toString())
        trail(gid).last()[WFS.kind] shouldBe WFS.stepTakenEvent
        nora.postData(GEP.workflowRelease, step)
        visit() shouldBe mapOf("region" to "northwest")
    }

    // Nora, an adjuster of the region, opens a visit nobody has taken. It is hers to take once the form is in the workflow,
    // and not before. She takes it, and then the workflow closes: she can no longer give it back, nor Ned take the visit on
    // another form, so neither is offered.
    "a step is offered to take or give back only while the workflow is under way on the form" {
        fun visitForm(): String = manager.postItem(
            GEP.formDocCreate, mapOf(GDF.entries to listOf(mapOf(GE.traitId to "visit", GE.data to mapOf("region" to "northwest")))),
        )[GDF.gedraId].toOptStr()!!
        fun step(gid: String) = mapOf(GDF.gedraId to gid, WFD.workflowId to "visiting", GDF.taskId to "visitIt")
        fun engage(gid: String) = manager.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "visiting"))
        fun task(gid: String, by: TestUser) =
            by.getData(GEP.workflowView, mapOf(GDF.gedraId to gid, WFD.workflowId to "visiting"))[WFD.tasks].toJsonListOfMaps().single()
        val taken = visitForm()
        val open = visitForm()
        task(taken, nora).containsKey(WVF.canTake) shouldBe false
        // Whose step it is, someone outside the region is told before the start as well.
        task(taken, sal)[WVF.waitingOn] shouldBe "Waiting on an adjuster of the region"
        listOf(taken, open).forEach { engage(it) }
        task(taken, nora)[WVF.canTake] shouldBe true
        nora.postData(GEP.workflowTake, step(taken))
        task(taken, nora)[WVF.canRelease] shouldBe true
        val params = WorkflowParamsService.get(cxt)
        val setup = cxt.mkSubContext("setup", client).also { it.userId = 19372L }
        val now = cxt.instanceNow()
        params.save(setup, client, "visiting", WfParams(WfWindows(relevancy = WfWindow(now - 2.hours, now - 1.hours))))
        try {
            task(taken, nora).containsKey(WVF.canRelease) shouldBe false
            task(open, ned).containsKey(WVF.canTake) shouldBe false
            nora.expectError(EXC.conflict, GEP.workflowRelease, step(taken))
            ned.expectError(EXC.conflict, GEP.workflowTake, step(open))
        } finally {
            params.save(setup, client, "visiting", WfParams(WfWindows()))
        }
        task(open, ned)[WVF.canTake] shouldBe true
    }

    "a take and a give-back reverse no approval of the routing, which naming an adjuster by hand does" {
        val gid = claim(workflowId = "checked")
        val assess = mapOf(GDF.gedraId to gid, WFD.workflowId to "checked", GDF.taskId to "assess")
        fun reversals() = trail(gid).count { it[WFS.kind] == WFS.approvalReversedEvent }
        manager.postData(GEP.workflowApprove, assess + (GDF.taskId to "check"))
        // Who does the next step is not what was approved: the take stands, and so does the approval before it.
        nora.postData(GEP.workflowTake, assess)
        handling(gid)["adjuster"] shouldBe nora.userId.toString()
        reversals() shouldBe 0
        waitingFor(nora).contains(gid) shouldBe true
        nora.postData(GEP.workflowRelease, assess)
        handling(gid).containsKey("adjuster") shouldBe false
        reversals() shouldBe 0
        // The manager's own change to the same field is an edit of what was approved.
        val edit = mapOf(
            GED.action to GedraEditAction.addOrMerge.name, GE.traitId to "handling", GE.data to mapOf("adjuster" to ned.userId.toString()),
        )
        val target = mapOf(GDF.gedraId to gid, GPF.edits to listOf(edit))
        manager.postData(GEP.patch, mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(target))))
        reversals() shouldBe 1
    }

    // The routing is not shown to the adjusters, who may take the step all the same. It has since been made one for each visit, so a
    // take cannot say which it means, and one claim's routing was stored with no visit. An adjuster is told the same of both.
    "a take that a hidden trait's key stands in the way of says nothing of the trait, nor whether an old entry is there" {
        val id = "take2164"
        fun write(keyed: Boolean) {
            val hidden = gedraConfig(cxt, "${id}cfg", clientNamespace(id), id) {
                defineClient(
                    ClientDef(
                        clientId = id, name = id, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                        enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("adjuster"),
                    ),
                )
                cfact("isAssignedAdjuster", "Claims", "The viewer is the claim's assigned adjuster.", scope = CScope.task)
                cfact("isAnAdjuster", "Claims", "The viewer adjusts claims.", scope = CScope.task)
                trait("RoutingEntry", "routing", setOf(GedraDataType.formDoc), "Who has it.", readWhen = CFACTS.hasAdminLevel) {
                    if (keyed) primaryKey("visit")
                    property("visit", "Which visit it is for.", required = keyed)
                    property("adjuster", "Who adjusts it.") { user("adjuster") }
                }
                trait("AssessmentEntry", "assessment", setOf(GedraDataType.formDoc), "The assessment.") { property("text", "It.") }
                workflow("settle", WfEntry.normal) {
                    task("assess", "Assess the claim") {
                        trait("assessment")
                        save("saveAssessment", "Save", WfSaveKind.edit)
                        function(
                            ctaFilterByUser {
                                trait = "routing"
                                valuePath = "adjuster"
                                fact = "isAssignedAdjuster"
                                poolFact = "isAnAdjuster"
                                selfAssign = true
                                otherwise("isAnAdjuster", "Waiting on an adjuster")
                            },
                        )
                    }
                }
            }
            GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", id).also { it.userId = 21641L }, hidden)
            GedraConfigReload.reloadClient(cxt, id)
        }
        write(keyed = false)
        val chief = TestUser.create(cxt, "chief@$id.test", level = ROLE.admin, userClient = id)
        val taker = TestUser.create(cxt, "taker@$id.test", capabilities = listOf(ROLE.editor), userClient = id)
        for (user in listOf(chief, taker)) {
            Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, user.userId)!!, listOf("adjuster"))
        }
        fun made(routing: Map<String, Any?>): Map<String, Any?> {
            val entries = listOf(mapOf(GE.traitId to "routing", GE.data to routing))
            val gid = chief.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries))[GDF.gedraId]
            chief.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "settle"))
            return mapOf(GDF.gedraId to gid, WFD.workflowId to "settle", GDF.taskId to "assess")
        }
        val (old, visited) = listOf(made(emptyMap()), made(mapOf("visit" to "first")))
        taker.postData(GEP.workflowTake, made(emptyMap())) // as it is before the key
        write(keyed = true)
        fun TestUser.told(step: Map<String, Any?>) = expectError(EXC.badInput, GEP.workflowTake, step)[EP.errorMessage].toString()
        listOf(old, visited).map { taker.told(it) }.toSet() shouldBe
            setOf("This can't be saved until an administrator corrects a problem with this form or with how it is set up.")
        // Someone who may read it is told what is wrong with each.
        chief.told(old) shouldContain "holds a 'routing' entry stored before the trait was keyed on 'visit'"
        chief.told(visited) shouldContain "keyed by 'visit'"
    }
})
