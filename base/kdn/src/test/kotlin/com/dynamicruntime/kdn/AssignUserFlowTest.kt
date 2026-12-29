package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ReadScope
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
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.GedraRecompute
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.ctaFilterByUser
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.simulation.Simulations
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.assignUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * `assignUser` on a running node (issue #2050): a claim's `adjuster`, a user field requiring the claim's region, filled
 * with the region's adjuster who has the fewest steps waiting on them, ties going to the lowest id, while `autoAssign`
 * is yes. A user named by hand is kept, one of another region is replaced as the claim moves, a field given back stays
 * clear, a recompute or a date sent back as stored changes nothing, and a member who may not choose a user is not
 * refused for the server's choice. One client on the shared instance; each scenario a region of its own, so the counts
 * of open steps do not mix.
 */
class AssignUserFlowTest : StringSpec({
    val cxt = TestInstances.default("assignUser2050")
    val client = "assign2050"
    val regions = listOf("northwest", "southwest", "east", "west", "north", "south", "central", "coast", "midlands")

    val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("adjuster") + regions.map { "region-$it" },
            ),
        )
        cfact("isAdjuster", "Claims", "The viewer adjusts claims.", scope = CScope.task)
        cfact("isAssignedAdjuster", "Claims", "The viewer is the claim's assigned adjuster.", scope = CScope.task)
        cfact("isRegionAdjuster", "Claims", "The viewer adjusts claims in the claim's region.", scope = CScope.task)
        trait("HandlingEntry", "handling", setOf(GedraDataType.formDoc), "Where a claim is handled, and by whom.") {
            property("region", "The region that handles it.", required = true) { for (r in regions) option(r) }
            property("adjuster", "Who adjusts it.") { user("adjuster", $$"region-${region}") }
            property("autoAssign", "Whether the region's least-loaded adjuster is named.") { type = SCT.boolean }
            property("note", "Anything to say about it.")
            property("due", "The day it is due.") { dayOnlyDate() }
            onWrite(assignUser("adjuster", condition = "autoAssign"))
        }
        trait("InspectionEntry", "inspection", setOf(GedraDataType.formDoc), "An inspection, whose inspector is named once it has a day.") {
            property("region", "Where it is.", required = true) { for (r in regions) option(r) }
            property("inspector", "Who inspects it.") { user("adjuster", $$"region-${region}") }
            property("day", "The day it is on.") { dayOnlyDate() }
            property("note", "Anything to say about it.")
            onWrite(assignUser("inspector", condition = "day != null"))
        }
        trait("AssessmentEntry", "assessment", setOf(GedraDataType.formDoc), "The adjuster's assessment.") {
            property("amount", "What the claim is worth.", required = true) { type = SCT.integer }
        }
        workflow("settle", WfEntry.normal) {
            label = "Settlement"
            task("assess", "Assess the claim") {
                trait("assessment")
                save("saveAssessment", "Save", WfSaveKind.edit)
                saveWhen("isAdjuster|${CFACTS.hasAdminLevel}")
                function(userHasLabel { label = "adjuster"; cfact = "isAdjuster" })
                function(
                    ctaFilterByUser {
                        trait = "handling"
                        valuePath = "adjuster"
                        fact = "isAssignedAdjuster"
                        poolFact = "isRegionAdjuster"
                        selfAssign = true
                        label = "Waiting on the claim's adjuster"
                        otherwise("isRegionAdjuster", "Waiting on an adjuster of the claim's region")
                    },
                )
            }
            lock("assessment", writableVia = "assess")
        }
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 20500L }, config)
    GedraConfigReload.reloadClient(cxt, client)

    fun adjuster(name: String, region: String): TestUser =
        TestUser.create(cxt, "$name@$client.test", capabilities = listOf(ROLE.editor), userClient = client, name = name).also {
            Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, it.userId)!!, listOf("adjuster", "region-$region"))
        }

    // Created in this order, so each pair's first has the lower id.
    val eve = adjuster("Eve", "east")
    val eli = adjuster("Eli", "east")
    val nora = adjuster("Nora", "northwest")
    val ned = adjuster("Ned", "northwest")
    val sal = adjuster("Sal", "southwest")
    val wes = adjuster("Wes", "west")
    val manager = TestUser.create(cxt, "manager@$client.test", level = ROLE.admin, userClient = client, name = "Max Manager")
    // A member: may create a claim, and may not choose who a user field names.
    val member = TestUser.create(cxt, "member@$client.test", userClient = client, name = "Mel Member")

    /** A claim [by] creates with [handling] as its handling data, its settlement started: the assessment then waits. */
    fun claim(handling: Map<String, Any?>, by: TestUser = manager): String {
        val entries = listOf(mapOf(GE.traitId to "handling", GE.data to handling))
        val gid = by.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries))[GDF.gedraId].toOptStr()!!
        manager.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "settle"))
        return gid
    }

    fun auto(region: String): String = claim(mapOf("region" to region, "autoAssign" to true))

    fun handling(gid: String): Map<String, Any?> =
        manager.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps()
            .single { it[GE.traitId] == "handling" }[GE.data].toJsonMapOrEmpty()

    fun adjusterOf(gid: String): String? = handling(gid)["adjuster"].toOptStr()

    /** A patch merging [data] into [gid]'s [traitId] entry. */
    fun patchBody(gid: String, data: Map<String, Any?>, traitId: String = "handling"): Map<String, Any?> {
        val edit = mapOf(GED.action to GedraEditAction.addOrMerge.name, GE.traitId to traitId, GE.data to data)
        return mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(mapOf(GDF.gedraId to gid, GPF.edits to listOf(edit)))))
    }

    fun patch(by: TestUser, gid: String, data: Map<String, Any?>) {
        by.postData(GEP.patch, patchBody(gid, data))
    }

    fun openSteps(user: TestUser): Int = GedraDataService.get(cxt).openAssignedSteps(cxt, client)[user.userId] ?: 0

    /** Whom the function should pick of [users] now: the fewest open steps, then the lowest id. */
    fun leastLoaded(vararg users: TestUser): String =
        users.minWith(compareBy({ openSteps(it) }, { it.userId })).userId.toString()

    "the region's least-loaded adjuster is named, a tie going to the lowest id" {
        eve.userId shouldBe minOf(eve.userId, eli.userId)
        // Both have nothing open: Eve, the lower id.
        val first = auto("east")
        adjusterOf(first) shouldBe eve.userId.toString()
        openSteps(eve) shouldBe 1
        // Eve has one open, Eli none: Eli.
        adjusterOf(auto("east")) shouldBe eli.userId.toString()
        // One each: Eve again.
        adjusterOf(auto("east")) shouldBe eve.userId.toString()
        // Once Eve's first claim is assessed it no longer waits on her: a tie again, which she takes.
        eve.postData(
            GEP.workflowSave,
            mapOf(
                GDF.gedraId to first, WFD.workflowId to "settle", GDF.taskId to "assess", GDF.saveId to "saveAssessment",
                GDF.entries to listOf(mapOf(GE.traitId to "assessment", GE.data to mapOf("amount" to 100))),
            ),
        )
        openSteps(eve) shouldBe 1
        adjusterOf(auto("east")) shouldBe eve.userId.toString()
    }

    "nobody qualifying leaves the field empty, and the step with its pool" {
        val gid = auto("north")
        adjusterOf(gid) shouldBe null
    }

    "without the condition nobody is named" {
        adjusterOf(claim(mapOf("region" to "west"))) shouldBe null
        adjusterOf(claim(mapOf("region" to "west", "autoAssign" to false))) shouldBe null
    }

    // A manager gives a claim to Ned, who adjusts in its region, although Nora has less to do. Ned keeps it, then and when
    // somebody adds a note. The server looks for an adjuster only when the claim has none who qualifies.
    "a named user who still qualifies is kept" {
        // Ned named by hand while Nora has less open: kept.
        val gid = claim(mapOf("region" to "northwest", "autoAssign" to true, "adjuster" to ned.userId.toString()))
        (openSteps(nora) <= openSteps(ned)) shouldBe true
        adjusterOf(gid) shouldBe ned.userId.toString()
        // And on a later save that changes something else.
        patch(manager, gid, mapOf("note" to "Urgent"))
        adjusterOf(gid) shouldBe ned.userId.toString()
    }

    // A claim moves to another region, where its adjuster does not work. It goes to one who does, whether or not the page cleared
    // the old one. On a claim that does not ask for an adjuster to be chosen, the move is refused until a person names another.
    "a user of the old region is replaced when the claim moves" {
        val expected = leastLoaded(nora, ned)
        val gid = auto("northwest")
        adjusterOf(gid) shouldBe expected
        patch(manager, gid, mapOf("region" to "southwest"))
        adjusterOf(gid) shouldBe sal.userId.toString()
        // As a form sends the move, clearing the field as the region changes: filled for the new region all the same.
        val cleared = auto("northwest")
        patch(manager, cleared, mapOf("region" to "southwest", "adjuster" to null))
        adjusterOf(cleared) shouldBe sal.userId.toString()
        // Without the condition, the same move is refused, as before: the field still names the old region's adjuster.
        val manual = claim(mapOf("region" to "northwest", "adjuster" to nora.userId.toString()))
        manager.expectError(EXC.badInput, GEP.patch, patchBody(manual, mapOf("region" to "southwest"))).toString() shouldContain
            "does not hold 'region-southwest'"
    }

    // Wes gives a claim back, so anybody in the region may take it. A note added later does not give it to Wes again. A manager who
    // turns the choosing off and on again asks for an adjuster, and gets one.
    "a field given back stays clear through later edits, until the claim is routed again" {
        val gid = auto("west")
        adjusterOf(gid) shouldBe wes.userId.toString()
        wes.postData(GEP.workflowRelease, mapOf(GDF.gedraId to gid, WFD.workflowId to "settle", GDF.taskId to "assess"))
        adjusterOf(gid) shouldBe null
        // A later save that changes nothing this reads leaves it with the pool.
        patch(manager, gid, mapOf("note" to "Back to the pool"))
        adjusterOf(gid) shouldBe null
        // Routing it again, asking anew for an adjuster, names one.
        patch(manager, gid, mapOf("autoAssign" to false))
        adjusterOf(gid) shouldBe null
        patch(manager, gid, mapOf("autoAssign" to true))
        adjusterOf(gid) shouldBe wes.userId.toString()
    }

    // A claim came in for a region without an adjuster, so nobody was named. One is then hired there. The claim is not given to
    // them by the nightly recompute, nor by a save that changes nothing the choice depends on, since people may have made
    // arrangements in the meantime. A manager who asks for an adjuster again gets one.
    "a recompute, or a save changing nothing, names nobody new" {
        val gid = auto("south")
        adjusterOf(gid) shouldBe null
        // An adjuster for the south arrives: the stored claim is not reassigned behind anyone's back.
        val sue = adjuster("Sue", "south")
        val service = GedraDataService.get(cxt)
        val row = service.queryGedra(cxt.mkSubContext("read", client), gid, GedraDataType.formDoc, ReadScope.ofClient(client))!!
        GedraRecompute.recomputeDerivedState(cxt, row)
        adjusterOf(gid) shouldBe null
        patch(manager, gid, mapOf("region" to "south", "autoAssign" to true))
        adjusterOf(gid) shouldBe null
        // Nor does an edit changing nothing it reads; routing it again does.
        patch(manager, gid, mapOf("note" to "Sue can take it"))
        adjusterOf(gid) shouldBe null
        patch(manager, gid, mapOf("autoAssign" to false))
        patch(manager, gid, mapOf("autoAssign" to true))
        adjusterOf(gid) shouldBe sue.userId.toString()
    }

    // Cara handles a claim, and then leaves the region. A page sends the claim back exactly as it read it, its due date included.
    // Nothing changed, so Cara keeps the claim.
    "a date sent back as stored is no change, though the client's own endpoint coerces it (issue #2060)" {
        val cara = adjuster("Cara", "central")
        adjuster("Cal", "central")
        val gid = claim(mapOf("region" to "central", "autoAssign" to true, "due" to "2026-12-09"))
        adjusterOf(gid) shouldBe cara.userId.toString()
        Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, cara.userId)!!, listOf("adjuster"))
        manager.postData(clientPath(GEP.patch, client), patchBody(gid, handling(gid)))
        adjusterOf(gid) shouldBe cara.userId.toString()
    }

    // Cleo handles a claim, and then leaves the region. A manager moves the claim's due date, and says nothing of who should have
    // it. Cleo no longer qualifies, so the claim goes to somebody who does, in the same save.
    "an edit of anything else replaces a user who no longer qualifies" {
        val cleo = adjuster("Cleo", "midlands")
        val cy = adjuster("Cy", "midlands")
        val gid = claim(mapOf("region" to "midlands", "autoAssign" to true, "due" to "2026-12-09"))
        adjusterOf(gid) shouldBe cleo.userId.toString()
        Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, cleo.userId)!!, listOf("adjuster"))
        manager.postData(clientPath(GEP.patch, client), patchBody(gid, mapOf("due" to "2026-12-10")))
        adjusterOf(gid) shouldBe cy.userId.toString()
    }

    "an empty field stays empty when the date its condition reads is sent back as stored (issue #2060)" {
        val entries = listOf(mapOf(GE.traitId to "inspection", GE.data to mapOf("region" to "coast", "day" to "2026-12-09")))
        val gid = manager.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries))[GDF.gedraId].toOptStr()!!
        fun inspection() = manager.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps()
            .single { it[GE.traitId] == "inspection" }[GE.data].toJsonMapOrEmpty()
        fun save(data: Map<String, Any?>) {
            manager.postData(clientPath(GEP.patch, client), patchBody(gid, data, traitId = "inspection"))
        }
        inspection()["inspector"] shouldBe null
        val cole = adjuster("Cole", "coast")
        // A note, with the day as it was: nothing the function reads changed, so nobody is named.
        save(inspection() + ("note" to "Bring a ladder"))
        inspection()["note"] shouldBe "Bring a ladder"
        inspection()["inspector"] shouldBe null
        // Another day is a routing like any other.
        save(mapOf("day" to "2026-12-10"))
        inspection()["inspector"] shouldBe cole.userId.toString()
    }

    "a member's save is not refused for the server's choice, while naming someone themselves is" {
        val gid = claim(mapOf("region" to "southwest", "autoAssign" to true), by = member)
        adjusterOf(gid) shouldBe sal.userId.toString()
        member.expectError(
            EXC.notAuthorized, GEP.formDocCreate,
            mapOf(
                GDF.entries to listOf(
                    mapOf(GE.traitId to "handling", GE.data to mapOf("region" to "southwest", "adjuster" to sal.userId.toString())),
                ),
            ),
        ).toString() shouldContain "Only an editor or an administrator"
    }
})
