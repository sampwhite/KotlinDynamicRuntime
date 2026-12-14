package com.dynamicruntime.kdn

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GSORT
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.ListingColumn
import com.dynamicruntime.common.gedra.UF
import com.dynamicruntime.common.gedra.report.RRUN
import com.dynamicruntime.common.gedra.workflow.FSV
import com.dynamicruntime.common.gedra.workflow.WCOL
import com.dynamicruntime.common.gedra.workflow.WDSP
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfWaitsOn
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.simulation.Simulations
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.user.UserLabelDetail
import com.dynamicruntime.common.user.UserLabelUseKind
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.kdn.claimsdemo.ClaimsDemo
import com.dynamicruntime.kdn.claimsdemo.provisionClaimsDemo
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain

/**
 * The claims demo's process (issue #1897), as its documentation says it goes: an incident numbered as its report is filed,
 * a claim routed to a region and maybe to one adjuster there (issue #1937), an approval that waits on whoever the amount
 * calls for but never on whoever assessed the claim (issue #1937), and an assessment saved as a draft until its adjuster is
 * finished with it (issue #2053), which nobody changes after that but an administrator who says why. On a copy of the demo
 * of its own, with the users its simulation makes.
 */
class ClaimsDemoTest : StringSpec({
    val cxt = TestInstances.default("claimsDemo1897")
    val client = provisionClaimsDemo(cxt, "t1897").clients.single()
    val policyholder = TestUser.create(cxt, "policyholder@$client.example", userClient = client)
    // Editors with the labels, as the simulation makes them: an adjuster of the Northwest, and one of the Southwest.
    val adjuster = TestUser.create(cxt, "adjuster@$client.example", userClient = client)
    val southwest = TestUser.create(cxt, "adjuster.southwest@$client.example", userClient = client)
    val manager = TestUser.create(cxt, "manager@$client.example", level = ROLE.admin, userClient = client)

    fun entry(traitId: String, vararg data: Pair<String, Any?>) = mapOf(GE.traitId to traitId, GE.data to mapOf(*data))
    val incident = entry(
        ClaimsDemo.incident, ClaimsDemo.occurredAt to "2026-11-20T18:30:00Z",
        ClaimsDemo.place to "12 Harbor Road", ClaimsDemo.whatHappened to "A branch came down on the porch roof in the storm.",
    )
    val reporter = entry(
        ClaimsDemo.reporter, ClaimsDemo.reporterName to "Parker", ClaimsDemo.involvement to ClaimsDemo.involvementWitness,
    )
    /** The claim's kind of incident (issue #1949): its form type. */
    fun kind(kind: String) = entry(GT.ftype, GT.ftypeField to kind)
    val damage = entry(
        ClaimsDemo.damage, ClaimsDemo.damaged to "The porch roof, and a window under it.", ClaimsDemo.secured to true,
    )

    /** What filing a report of [entries] answers, the number left to the server. */
    fun fileBody(vararg entries: Map<String, Any?>) = mapOf(
        WFD.workflowId to ClaimsDemo.reportWorkflow, GDF.taskId to ClaimsDemo.describeTask, GDF.saveId to ClaimsDemo.fileSave,
        GDF.entries to entries.toList() + listOf(incident, reporter, entry(ClaimsDemo.filing)),
    )

    /** A report of a damaged property filed by the policyholder; its form's id. */
    fun file(vararg entries: Map<String, Any?> = arrayOf(kind(ClaimsDemo.kindProperty), damage)): String =
        policyholder.postData(GEP.workflowSave, fileBody(*entries))[WSF.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr()!!

    fun dataOf(gid: String, traitId: String): Map<String, Any?> = policyholder.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries]
        .toJsonListOfMaps().single { it[GE.traitId] == traitId }[GE.data].toJsonMapOrEmpty()
    fun numberOf(gid: String) = dataOf(gid, ClaimsDemo.filing)[ClaimsDemo.incidentNumber].toOptStr().orEmpty()

    fun assessBody(gid: String, vararg data: Pair<String, Any?>) = mapOf(
        WFD.workflowId to ClaimsDemo.settlementWorkflow, GDF.taskId to ClaimsDemo.assessTask, GDF.saveId to ClaimsDemo.saveAssessment,
        GDF.gedraId to gid, GDF.entries to listOf(entry(ClaimsDemo.assessment, *data)),
    )
    /** An assessment paying [amount], [finished] or a draft. */
    fun pays(amount: Int, finished: Boolean? = true) = arrayOf(
        ClaimsDemo.outcome to ClaimsDemo.outcomePay, ClaimsDemo.amount to amount, ClaimsDemo.reasons to "The storm is confirmed.",
        ClaimsDemo.finished to finished,
    )

    fun routeBody(gid: String, region: String, named: TestUser? = null) = mapOf(
        WFD.workflowId to ClaimsDemo.settlementWorkflow, GDF.taskId to ClaimsDemo.routeTask, GDF.saveId to ClaimsDemo.saveRouting,
        GDF.gedraId to gid,
        GDF.entries to listOf(
            entry(ClaimsDemo.handling, ClaimsDemo.region to region, ClaimsDemo.handlingAdjuster to named?.userId?.toString()),
        ),
    )
    fun engage(user: TestUser, gid: String, workflowId: String = ClaimsDemo.settlementWorkflow) =
        user.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId))

    /** A claim routed to the Northwest, and its adjuster's to assess; its form's id. */
    fun routed(): String = file().also { gid ->
        engage(adjuster, gid)
        adjuster.postData(GEP.workflowSave, routeBody(gid, ClaimsDemo.regionNorthwest))
    }

    /** A claim an adjuster has assessed; its form's id. */
    fun assessed(vararg data: Pair<String, Any?>): String = routed().also { gid ->
        adjuster.postData(GEP.workflowSave, assessBody(gid, *data))
    }
    fun approvalOf(gid: String) =
        mapOf(GDF.gedraId to gid, GDF.workflowId to ClaimsDemo.settlementWorkflow, GDF.taskId to ClaimsDemo.approveTask)
    fun waitsOn(user: TestUser, gid: String): Boolean =
        user.getItems(GEP.formDocs, mapOf(GDF.needsMe to true)).any { it[GDF.gedraId] == gid }
    fun approvalTask(user: TestUser, gid: String): Map<String, Any?> =
        user.getData(GEP.workflowView, mapOf(WFD.workflowId to ClaimsDemo.settlementWorkflow, GDF.gedraId to gid))[WFD.tasks]
            .toJsonListOfMaps().single { it[WFD.id] == ClaimsDemo.approveTask }
    fun hasStatus(gid: String, status: String): Boolean =
        policyholder.getItems(GEP.formDocs, mapOf(GDF.formStatus to status)).any { it[GDF.gedraId] == gid }
    fun patchBody(gid: String, data: Map<String, Any?>, reason: String? = null, traitId: String = ClaimsDemo.assessment) = buildMap {
        val edit = mapOf(GED.action to GedraEditAction.addOrReplace.name, GE.traitId to traitId, GE.data to data)
        put(GPF.targets, mapOf(GedraDataType.formDoc.name to listOf(mapOf(GDF.gedraId to gid, GPF.edits to listOf(edit)))))
        reason?.let { put(GPF.overrideReason, it) }
    }

    "a report is numbered as it is filed, the day in its number, and the forms list finds it by that" {
        val first = numberOf(file())
        first shouldMatch Regex("""INC-\d{8}-\d{3}""")
        // The next one filed that day: an unfinished report between them would have used no number up.
        val gid = file()
        val second = numberOf(gid)
        // The day of both, unless the spec runs across midnight.
        if (second.substringBeforeLast('-') == first.substringBeforeLast('-')) {
            second.substringAfterLast('-').toInt() shouldBe first.substringAfterLast('-').toInt() + 1
        }
        val listing = policyholder.client.sendJsonGetRequest(clientPath(GEP.formDocs, client), mapOf(ClaimsDemo.incidentNumber to second))
        listing[EP.items].toJsonListOfMaps().map { it[GDF.gedraId] } shouldBe listOf(gid)
        val columns = ListingColumn.listFrom(listing[EP.summary].toJsonMapOrEmpty()[GDF.columns])
        columns.map { it.label } shouldBe listOf("Incident", "Kind", "Where", "Adjuster")
        // The last names a user (issue #1937), which the list shows by name.
        columns.map { it.user } shouldBe listOf(false, false, false, true)
    }

    "the Adjuster column names the claim's adjuster for as long as it has one, and sorts by the name it shows" {
        val northwest = file().also { gid ->
            engage(adjuster, gid)
            adjuster.postData(GEP.workflowSave, routeBody(gid, ClaimsDemo.regionNorthwest, adjuster))
            adjuster.postData(GEP.workflowSave, assessBody(gid, *pays(700)))
        }
        val southwestClaim = file().also { gid ->
            engage(southwest, gid)
            southwest.postData(GEP.workflowSave, routeBody(gid, ClaimsDemo.regionSouthwest, southwest))
        }
        // An adjuster made after the others, whose name sorts before theirs: an order by id would put them last.
        val abe = TestUser.create(cxt, "abe@$client.example", userClient = client, name = "Abe Adjuster").also {
            val labels = listOf(ClaimsDemo.adjusterLabel, ClaimsDemo.regionLabelPrefix + ClaimsDemo.regionNorthwest)
            Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, it.userId)!!, labels)
        }
        val abeClaim = file().also { gid ->
            engage(manager, gid)
            manager.postData(GEP.workflowSave, routeBody(gid, ClaimsDemo.regionNorthwest, abe))
        }
        fun listed(args: Map<String, Any?> = emptyMap()) =
            manager.getItems(GEP.formDocs, args).filter { it[GDF.gedraId] in setOf(northwest, southwestClaim, abeClaim) }
        fun adjusterOf(row: Map<String, Any?>) =
            row[GDF.displayValues].toJsonListOfMaps().single { it[UF.columnId] == ClaimsDemo.handlingAdjuster }[UF.value]
        // Assessed, the claim waits on its approval, but its adjuster is still its adjuster.
        val rows = listed()
        adjusterOf(rows.single { it[GDF.gedraId] == northwest }) shouldBe adjuster.userId.toString()
        // Ordered by the names the rows show their adjusters by (Abe, Ash, then Rae), not by their ids.
        fun shownName(row: Map<String, Any?>) =
            row[GDF.users].toJsonMapOrEmpty()[adjusterOf(row).toString()].toJsonMapOrEmpty()[GDF.shownName].toOptStr().orEmpty()
        val byName = rows.sortedBy { shownName(it) }.map { it[GDF.gedraId] }
        byName shouldBe listOf(abeClaim, northwest, southwestClaim)
        fun sorted(dir: String) =
            listed(mapOf(GSORT.sort to GSORT.displayColumnPrefix + ClaimsDemo.handlingAdjuster, GSORT.sortDir to dir)).map { it[GDF.gedraId] }
        sorted(GSORT.asc) shouldBe byName
        sorted(GSORT.desc) shouldBe byName.reversed()
    }

    "a report asks the questions of its kind, and something else asks none" {
        // Without the kind's questions it is not filed, and says what it lacks.
        val unfiled = policyholder.postData(GEP.workflowSave, fileBody(kind(ClaimsDemo.kindVehicle)))
        unfiled[WSF.saved] shouldBe false
        unfiled[WSF.unmetTraits].toJsonListOfStrings() shouldBe listOf(ClaimsDemo.vehicles)
        val vehicle = entry(
            ClaimsDemo.vehicles, ClaimsDemo.yourVehicle to "2019 Subaru Outback, 7ABC123", ClaimsDemo.drivable to false,
            ClaimsDemo.otherVehicles to 1,
        )
        dataOf(file(kind(ClaimsDemo.kindVehicle), vehicle), ClaimsDemo.vehicles)[ClaimsDemo.drivable] shouldBe false
        // Another kind's questions are not this one's to ask.
        policyholder.expectError(EXC.badInput, GEP.workflowSave, fileBody(kind(ClaimsDemo.kindVehicle), vehicle, damage))
        file(kind(ClaimsDemo.kindOther)).let { gid -> dataOf(gid, GT.ftype)[GT.ftypeField] shouldBe ClaimsDemo.kindOther }
        // An injury asks where they were treated only of one who was.
        val injured = arrayOf(ClaimsDemo.injured to "Sam, a neighbor", ClaimsDemo.injuryDetails to "A cut hand.")
        file(kind(ClaimsDemo.kindInjury), entry(ClaimsDemo.injuries, *injured, ClaimsDemo.treated to false))
        val untold = fileBody(kind(ClaimsDemo.kindInjury), entry(ClaimsDemo.injuries, *injured, ClaimsDemo.treated to true))
        policyholder.expectError(EXC.badInput, GEP.workflowSave, untold).toString() shouldContain ClaimsDemo.treatedAt
    }

    "the report's page is sent what each kind asks, and words the kind for a claim" {
        val view = policyholder.getData(GEP.workflowView, mapOf(WFD.workflowId to ClaimsDemo.reportWorkflow))
        val task = view[WFD.tasks].toJsonListOfMaps().single()
        task[WVF.byFtype].toJsonListOfMaps().associate { alt ->
            alt[FTYPE.ftypeId] to alt[WFD.traits].toJsonListOfMaps().map { it[WFD.traitId] }.drop(4)
        } shouldBe mapOf(
            null to emptyList(), ClaimsDemo.kindVehicle to listOf(ClaimsDemo.vehicles),
            ClaimsDemo.kindProperty to listOf(ClaimsDemo.damage), ClaimsDemo.kindInjury to listOf(ClaimsDemo.injuries),
            ClaimsDemo.kindOther to emptyList(),
        )
        // The kind is first, and the client's layout of the platform's type calls it the kind of incident.
        task[WFD.traits].toJsonListOfMaps().first()[WFD.traitId] shouldBe GT.ftype
        view[WVF.fieldLayouts].toString() shouldContain "What kind of incident was it?"
    }

    "a claim's kind may be corrected, with the questions of the kind it becomes" {
        val gid = file()
        val revise = mapOf(
            WFD.workflowId to ClaimsDemo.detailsWorkflow, GDF.taskId to ClaimsDemo.reviseTask, GDF.saveId to ClaimsDemo.saveDetails,
            GDF.gedraId to gid,
        )
        val injuries = entry(
            ClaimsDemo.injuries, ClaimsDemo.injured to "Parker", ClaimsDemo.injuryDetails to "A sprained wrist.",
            ClaimsDemo.treated to true, ClaimsDemo.treatedAt to "Harbor Clinic, Seaside",
        )
        val result = policyholder.postData(GEP.workflowSave, revise + (GDF.entries to listOf(kind(ClaimsDemo.kindInjury), injuries)))
        result[WSF.saved] shouldBe true
        dataOf(gid, GT.ftype)[GT.ftypeField] shouldBe ClaimsDemo.kindInjury
        hasStatus(gid, FSV.valid) shouldBe true
    }

    "the Kind column and the claims register name a kind by its label" {
        file()
        val listing = manager.client.sendJsonGetRequest(clientPath(GEP.formDocs, client), emptyMap())
        val kinds = listOf(
            ClaimsDemo.kindVehicle to "Vehicle", ClaimsDemo.kindProperty to "Property", ClaimsDemo.kindInjury to "Injury",
            ClaimsDemo.kindOther to "Something else",
        )
        ListingColumn.listFrom(listing[EP.summary].toJsonMapOrEmpty()[GDF.columns]).single { it.columnId == ClaimsDemo.kindColumn }
            .choices.map { it.value to it.label } shouldBe kinds
        val run = manager.client.sendJsonGetRequest(UADEP.reportRun, mapOf(RRUN.reportId to ClaimsDemo.claimsRegister))
        val column = run[EP.summary].toJsonMapOrEmpty()[RRUN.columns].toJsonListOfMaps()
            .single { it[RRUN.columnId] == ClaimsDemo.kindColumn }
        column[RRUN.choices].toJsonListOfMaps().map { it[RRUN.value] to it[RRUN.label] } shouldBe kinds
    }

    /** A road accident reported by the policyholder (issue #2084); its form's id. */
    val vehicles = entry(
        ClaimsDemo.vehicles, ClaimsDemo.yourVehicle to "2019 Subaru Outback, 7ABC123", ClaimsDemo.drivable to true,
        ClaimsDemo.otherVehicles to 1,
    )
    fun vehicleClaim(): String = file(kind(ClaimsDemo.kindVehicle), vehicles)
    val inspected = arrayOf(
        ClaimsDemo.inspectedOn to "2026-12-01", ClaimsDemo.findings to "The rear bumper and the trunk lid are crushed.",
        ClaimsDemo.verdict to ClaimsDemo.verdictRepair, ClaimsDemo.repairEstimate to 2400,
    )
    fun inspectionBody(gid: String, vararg data: Pair<String, Any?>) = mapOf(
        WFD.workflowId to ClaimsDemo.inspectionWorkflow, GDF.taskId to ClaimsDemo.inspectTask, GDF.saveId to ClaimsDemo.saveInspection,
        GDF.gedraId to gid, GDF.entries to listOf(entry(ClaimsDemo.inspection, *data)),
    )
    fun inspectionOf(user: TestUser, gid: String) = mapOf(GDF.gedraId to gid, GDF.workflowId to ClaimsDemo.inspectionWorkflow)
        .let { user.getData(GEP.workflowView, it) }
    fun noInspection(user: TestUser, gid: String) = user.expectError(
        EXC.notFound, GEP.workflowView, args = mapOf(GDF.gedraId to gid, GDF.workflowId to ClaimsDemo.inspectionWorkflow),
    ).toString() shouldContain "is not for a form of this type"
    fun reviseBody(gid: String, vararg entries: Map<String, Any?>) = mapOf(
        WFD.workflowId to ClaimsDemo.detailsWorkflow, GDF.taskId to ClaimsDemo.reviseTask, GDF.saveId to ClaimsDemo.saveDetails,
        GDF.gedraId to gid, GDF.entries to entries.toList(),
    )

    "a vehicle claim has an inspection, which any adjuster records, and a claim of another kind has none" {
        val gid = vehicleClaim()
        inspectionOf(adjuster, gid)[WVF.found] shouldBe true
        noInspection(adjuster, file())
        noInspection(adjuster, file(kind(ClaimsDemo.kindOther)))
        // An adjuster of either region records it, and nobody else.
        engage(southwest, gid, ClaimsDemo.inspectionWorkflow)
        for (user in listOf(policyholder, manager)) user.expectError(EXC.notAuthorized, GEP.workflowSave, inspectionBody(gid, *inspected))
        southwest.postData(GEP.workflowSave, inspectionBody(gid, *inspected))[WSF.saved] shouldBe true
        dataOf(gid, ClaimsDemo.inspection)[ClaimsDemo.repairEstimate] shouldBe 2400L
        // A total loss is not repaired, so it has no estimate.
        val totalLoss = inspected.toMap() + (ClaimsDemo.verdict to ClaimsDemo.verdictTotalLoss)
        southwest.expectError(EXC.badInput, GEP.workflowSave, inspectionBody(gid, *totalLoss.toList().toTypedArray()))
        southwest.postData(GEP.workflowSave, inspectionBody(gid, *(totalLoss - ClaimsDemo.repairEstimate).toList().toTypedArray()))
        dataOf(gid, ClaimsDemo.inspection)[ClaimsDemo.verdict] shouldBe ClaimsDemo.verdictTotalLoss
        // Nor may it be left unsaid.
        val unsaid = (totalLoss - ClaimsDemo.verdict).toList().toTypedArray()
        southwest.expectError(EXC.badInput, GEP.workflowSave, inspectionBody(gid, *unsaid))
        // What was found changes only through the task.
        val changed = mapOf(*inspected, ClaimsDemo.findings to "Nothing is wrong with it.")
        policyholder.expectError(EXC.conflict, GEP.patch, patchBody(gid, changed, traitId = ClaimsDemo.inspection))
    }

    "a vehicle claim corrected to another kind loses its inspection and its lock, and has both back when corrected again" {
        val gid = vehicleClaim()
        engage(adjuster, gid, ClaimsDemo.inspectionWorkflow)
        adjuster.postData(GEP.workflowSave, inspectionBody(gid, *inspected))
        val injuries = entry(
            ClaimsDemo.injuries, ClaimsDemo.injured to "Parker", ClaimsDemo.injuryDetails to "A sore neck.", ClaimsDemo.treated to false,
        )
        policyholder.postData(GEP.workflowSave, reviseBody(gid, kind(ClaimsDemo.kindInjury), injuries))[WSF.saved] shouldBe true
        noInspection(adjuster, gid)
        // Kept, and no longer locked: a workflow the claim does not have holds nothing.
        dataOf(gid, ClaimsDemo.inspection)[ClaimsDemo.repairEstimate] shouldBe 2400L
        val changed = mapOf(*inspected, ClaimsDemo.repairEstimate to 2500)
        policyholder.postData(GEP.patch, patchBody(gid, changed, traitId = ClaimsDemo.inspection))
        policyholder.postData(GEP.workflowSave, reviseBody(gid, kind(ClaimsDemo.kindVehicle), vehicles))[WSF.saved] shouldBe true
        // Back in the workflow, with what the policyholder wrote meanwhile, which the page says.
        inspectionOf(adjuster, gid)[WVF.engaged] shouldBe true
        dataOf(gid, ClaimsDemo.inspection)[ClaimsDemo.repairEstimate] shouldBe 2500L
        policyholder.expectError(EXC.conflict, GEP.patch, patchBody(gid, mapOf(*inspected), traitId = ClaimsDemo.inspection))
    }

    /** The workflows whose step on claim [gid] waits on [user] (issue #2088), by id, as Waiting on you lists them. */
    fun turnsOf(user: TestUser, gid: String): List<String> = user.getItems(GEP.formDocs, mapOf(GDF.needsMe to true))
        .singleOrNull { it[GDF.gedraId] == gid }?.get(GDF.waitingSteps).toJsonListOfMaps().map { it[WFD.workflowId].toOptStr()!! }
    fun assessTask(user: TestUser, gid: String): Map<String, Any?> =
        user.getData(GEP.workflowView, mapOf(WFD.workflowId to ClaimsDemo.settlementWorkflow, GDF.gedraId to gid))[WFD.tasks]
            .toJsonListOfMaps().single { it[WFD.id] == ClaimsDemo.assessTask }
    val waitsText = "A vehicle claim is assessed once its vehicle is inspected."

    /** Why the settlement's step on claim [gid] waits, as the forms list gives [user] the reason, or null when it gives none. */
    fun settlementReason(user: TestUser, gid: String): Map<String, Any?>? =
        user.getItems(GEP.formDocs, mapOf(GDF.withStates to true)).single { it[GDF.gedraId] == gid }[GDF.waitingReasons]
            .toJsonListOfMaps().singleOrNull { it[WFD.workflowId] == ClaimsDemo.settlementWorkflow }

    // Issue #2088: one workflow waits on another, through a fact the inspection gives the claim. In the Southwest, so the
    // Northwest's adjusters' open steps, which routing a claim automatically counts, are as the other tests expect.
    "a vehicle claim is assessed once its vehicle is inspected, and an injury claim never waits" {
        val gid = vehicleClaim()
        engage(southwest, gid)
        southwest.postData(GEP.workflowSave, routeBody(gid, ClaimsDemo.regionSouthwest, named = southwest))
        // The assessment is the step to do, says why it waits, and may not be saved, so it is not the adjuster's turn.
        assessTask(southwest, gid).let {
            it[WVF.canSave] shouldBe false
            it.toString() shouldContain waitsText
        }
        southwest.expectError(EXC.notAuthorized, GEP.workflowSave, assessBody(gid, *pays(1200)))
        turnsOf(southwest, gid) shouldBe listOf(ClaimsDemo.inspectionWorkflow)
        // The forms list says why, not that the step waits on someone else.
        settlementReason(southwest, gid).shouldNotBeNull().let {
            it[WCOL.waitsOn] shouldBe WfWaitsOn.others.name
            it[WFS.ctaFilterLabel].toString() shouldContain waitsText
        }
        // Once the inspection is saved, the claim is inspected, and the assessment opens for its adjuster.
        engage(adjuster, gid, ClaimsDemo.inspectionWorkflow)
        adjuster.postData(GEP.workflowSave, inspectionBody(gid, *inspected))
        assessTask(southwest, gid).let {
            it[WVF.canSave] shouldBe true
            it.toString() shouldNotContain waitsText
        }
        turnsOf(southwest, gid) shouldBe listOf(ClaimsDemo.settlementWorkflow)
        settlementReason(southwest, gid) shouldBe null
        southwest.postData(GEP.workflowSave, assessBody(gid, *pays(1200)))[WSF.saved] shouldBe true
        // A claim of another kind never waits.
        val injury = file(
            kind(ClaimsDemo.kindInjury),
            entry(
                ClaimsDemo.injuries, ClaimsDemo.injured to "Parker", ClaimsDemo.injuryDetails to "A sore neck.",
                ClaimsDemo.treated to false,
            ),
        )
        engage(southwest, injury)
        southwest.postData(GEP.workflowSave, routeBody(injury, ClaimsDemo.regionSouthwest, named = southwest))
        assessTask(southwest, injury)[WVF.canSave] shouldBe true
        turnsOf(southwest, injury) shouldBe listOf(ClaimsDemo.settlementWorkflow)
    }

    "a vehicle claim corrected to another kind stops waiting for its inspection" {
        val gid = vehicleClaim()
        engage(southwest, gid)
        southwest.postData(GEP.workflowSave, routeBody(gid, ClaimsDemo.regionSouthwest, named = southwest))
        assessTask(southwest, gid)[WVF.canSave] shouldBe false
        val injuries = entry(
            ClaimsDemo.injuries, ClaimsDemo.injured to "Parker", ClaimsDemo.injuryDetails to "A sore neck.", ClaimsDemo.treated to false,
        )
        policyholder.postData(GEP.workflowSave, reviseBody(gid, kind(ClaimsDemo.kindInjury), injuries))[WSF.saved] shouldBe true
        assessTask(southwest, gid)[WVF.canSave] shouldBe true
        // Back to a vehicle, it waits again, until an inspection is saved.
        policyholder.postData(GEP.workflowSave, reviseBody(gid, kind(ClaimsDemo.kindVehicle), vehicles))[WSF.saved] shouldBe true
        assessTask(southwest, gid)[WVF.canSave] shouldBe false
        southwest.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to ClaimsDemo.inspectionWorkflow))
        southwest.postData(GEP.workflowSave, inspectionBody(gid, *inspected))
        assessTask(southwest, gid)[WVF.canSave] shouldBe true
    }

    "the reporter's name starts as the one on their profile" {
        val view = policyholder.getData(GEP.workflowView, mapOf(WFD.workflowId to ClaimsDemo.reportWorkflow))
        view.toString() shouldContain "Parker Policyholder"
    }

    "a claim is under every adjuster's and the manager's Waiting on you before it is routed" {
        val gid = file()
        for (user in listOf(adjuster, southwest, manager)) waitsOn(user, gid) shouldBe true
        waitsOn(policyholder, gid) shouldBe false
        engage(policyholder, gid)
        policyholder.expectError(EXC.notAuthorized, GEP.workflowSave, routeBody(gid, ClaimsDemo.regionNorthwest))
        // Nothing is assessed before the claim is routed.
        adjuster.expectError(EXC.notAuthorized, GEP.workflowSave, assessBody(gid, *pays(100)))
        manager.postData(GEP.workflowSave, routeBody(gid, ClaimsDemo.regionSouthwest))
        waitsOn(southwest, gid) shouldBe true
        waitsOn(adjuster, gid) shouldBe false
        waitsOn(manager, gid) shouldBe false
    }

    "a routed claim waits on its region's adjusters, or on the one it names, who alone assesses it" {
        val gid = routed()
        waitsOn(adjuster, gid) shouldBe true
        waitsOn(southwest, gid) shouldBe false
        southwest.expectError(EXC.notAuthorized, GEP.workflowSave, assessBody(gid, *pays(100)))
        // Only an adjuster of the claim's region may be named.
        manager.expectError(EXC.badInput, GEP.workflowSave, routeBody(gid, ClaimsDemo.regionNorthwest, southwest))
            .toString() shouldContain "does not hold 'region-northwest'"
        // Once routed, an adjuster may not route it again, so as not to take it for themselves; a claims manager may.
        southwest.expectError(EXC.notAuthorized, GEP.workflowSave, routeBody(gid, ClaimsDemo.regionSouthwest, southwest))
        // The manager reassigns it to the Southwest's adjuster, routing it again.
        manager.postData(GEP.workflowSave, routeBody(gid, ClaimsDemo.regionSouthwest, southwest))
        waitsOn(southwest, gid) shouldBe true
        waitsOn(adjuster, gid) shouldBe false
        adjuster.expectError(EXC.notAuthorized, GEP.workflowSave, assessBody(gid, *pays(100)))
        southwest.postData(GEP.workflowSave, assessBody(gid, *pays(100)))
    }

    "routed with Assign automatically, a claim is given to an adjuster of its region, and of the new one when it moves" {
        val gid = file()
        engage(adjuster, gid)
        // As the form sends it: Assign automatically checked, and Adjuster left empty, or cleared as the region changes.
        fun autoRoute(region: String) = routeBody(gid, region).let { body ->
            body + (GDF.entries to listOf(entry(ClaimsDemo.handling, ClaimsDemo.region to region, ClaimsDemo.autoAssign to true)))
        }
        adjuster.postData(GEP.workflowSave, autoRoute(ClaimsDemo.regionSouthwest))
        dataOf(gid, ClaimsDemo.handling)[ClaimsDemo.handlingAdjuster] shouldBe southwest.userId.toString()
        waitsOn(southwest, gid) shouldBe true
        waitsOn(adjuster, gid) shouldBe false
        manager.postData(GEP.workflowSave, autoRoute(ClaimsDemo.regionNorthwest))
        dataOf(gid, ClaimsDemo.handling)[ClaimsDemo.handlingAdjuster] shouldBe adjuster.userId.toString()
        waitsOn(adjuster, gid) shouldBe true
    }

    "an assessment is an adjuster's to save" {
        val gid = routed()
        for (user in listOf(policyholder, manager)) user.expectError(EXC.notAuthorized, GEP.workflowSave, assessBody(gid, *pays(100)))
        adjuster.postData(GEP.workflowSave, assessBody(gid, *pays(100)))
        // What the adjuster did not type: worked out from the amount as it was saved, and who saved it.
        dataOf(gid, ClaimsDemo.assessment)[ClaimsDemo.overLimit] shouldBe false
        dataOf(gid, ClaimsDemo.assessment)[ClaimsDemo.assessedBy] shouldBe listOf(adjuster.userId.toString())
    }

    "a payment up to the adjusters' limit waits on another adjuster, who approves it, and the claim is finished" {
        val gid = assessed(*pays(ClaimsDemo.adjusterLimit))
        // Not on the adjuster who assessed it (issue #1937), who is told why.
        waitsOn(adjuster, gid) shouldBe false
        waitsOn(southwest, gid) shouldBe true
        waitsOn(manager, gid) shouldBe false
        approvalTask(adjuster, gid)[WFD.display].toJsonMapOrEmpty()[WDSP.text] shouldBe
            "You assessed this claim, so someone else approves its outcome."
        adjuster.expectError(EXC.notAuthorized, GEP.workflowApprove, approvalOf(gid))
        policyholder.expectError(EXC.notAuthorized, GEP.workflowApprove, approvalOf(gid))
        manager.expectError(EXC.notAuthorized, GEP.workflowApprove, approvalOf(gid))[EP.errorMessage]
            .toString() shouldContain "An adjuster approves the outcome"
        southwest.postData(GEP.workflowApprove, approvalOf(gid))
        hasStatus(gid, FSV.finished) shouldBe true
    }

    "a payment over the limit waits on a claims manager, whom an adjuster is told of" {
        val gid = assessed(*pays(ClaimsDemo.adjusterLimit + 1))
        dataOf(gid, ClaimsDemo.assessment)[ClaimsDemo.overLimit] shouldBe true
        waitsOn(adjuster, gid) shouldBe false
        waitsOn(manager, gid) shouldBe true
        hasStatus(gid, FSV.needsReview) shouldBe true
        val told = approvalTask(adjuster, gid)
        told[WVF.canApprove] shouldBe false
        told[WVF.waitingOn] shouldBe "A claims manager approves the outcome, since it pays more than $5,000."
        adjuster.expectError(EXC.notAuthorized, GEP.workflowApprove, approvalOf(gid))
        manager.postData(GEP.workflowApprove, approvalOf(gid))
        hasStatus(gid, FSV.finished) shouldBe true
    }

    "a declined claim has no amount, and waits on an adjuster" {
        val gid = assessed(
            ClaimsDemo.outcome to ClaimsDemo.outcomeDecline, ClaimsDemo.reasons to "The policy had lapsed.", ClaimsDemo.finished to true,
        )
        dataOf(gid, ClaimsDemo.assessment).let {
            (ClaimsDemo.amount in it) shouldBe false
            it[ClaimsDemo.overLimit] shouldBe false
        }
        waitsOn(southwest, gid) shouldBe true
        approvalTask(policyholder, gid)[WFD.display].toJsonMapOrEmpty()[WDSP.text] shouldBe
            "The claim has been assessed, and its outcome waits for approval."
    }

    "an assessment does not change once finished, before its approval or after, but by a manager who says why" {
        val gid = assessed(*pays(400))
        adjuster.expectError(EXC.notAuthorized, GEP.workflowSave, assessBody(gid, *pays(90_000)))
        southwest.postData(GEP.workflowApprove, approvalOf(gid))
        adjuster.expectError(EXC.notAuthorized, GEP.workflowSave, assessBody(gid, *pays(90_000)))
        adjuster.expectError(EXC.conflict, GEP.patch, patchBody(gid, mapOf(*pays(90_000))))
        manager.expectError(EXC.conflict, GEP.patch, patchBody(gid, mapOf(*pays(450))))
        manager.postData(GEP.patch, patchBody(gid, mapOf(*pays(450)), reason = "The estimate left out the tax."))
        dataOf(gid, ClaimsDemo.assessment)[ClaimsDemo.amount] shouldBe 450L
        // The manager's correction makes them one of its assessors (issue #1937).
        dataOf(gid, ClaimsDemo.assessment)[ClaimsDemo.assessedBy] shouldBe listOf(adjuster.userId.toString(), manager.userId.toString())
    }

    "an assessment is a draft until its adjuster is finished with it, and waits on them meanwhile" {
        val gid = routed()
        for (finished in listOf(null, false)) {
            adjuster.postData(GEP.workflowSave, assessBody(gid, *pays(400, finished)))
            waitsOn(adjuster, gid) shouldBe true
            waitsOn(southwest, gid) shouldBe false
            approvalTask(adjuster, gid)[WFD.display].toJsonMapOrEmpty()[WDSP.text] shouldBe
                "The claim has to be assessed before its outcome can be approved."
        }
        adjuster.postData(GEP.workflowSave, assessBody(gid, *pays(450)))
        waitsOn(adjuster, gid) shouldBe false
        waitsOn(southwest, gid) shouldBe true
    }

    "a manager reopens a settled claim's assessment, which its adjuster corrects and someone else approves again" {
        val gid = file()
        engage(adjuster, gid)
        adjuster.postData(GEP.workflowSave, routeBody(gid, ClaimsDemo.regionNorthwest, named = adjuster))
        adjuster.postData(GEP.workflowSave, assessBody(gid, *pays(400)))
        southwest.postData(GEP.workflowApprove, approvalOf(gid))
        hasStatus(gid, FSV.finished) shouldBe true

        manager.postData(GEP.patch, patchBody(gid, mapOf(*pays(400, finished = false)), reason = "The estimate was revised."))
        // The change reversed the approval (issue #2054), and the step is its adjuster's again, the lock open to them alone.
        hasStatus(gid, FSV.finished) shouldBe false
        waitsOn(adjuster, gid) shouldBe true
        for (user in listOf(southwest, manager)) waitsOn(user, gid) shouldBe false
        southwest.expectError(EXC.conflict, GEP.patch, patchBody(gid, mapOf(*pays(90_000))))
        adjuster.postData(GEP.patch, patchBody(gid, mapOf(*pays(5_500, finished = false))))
        adjuster.postData(GEP.workflowSave, assessBody(gid, *pays(6_000)))
        // Over the limit now, so a manager's to approve, but not the one who reopened it, whom that made an assessor.
        waitsOn(manager, gid) shouldBe false
        manager.expectError(EXC.notAuthorized, GEP.workflowApprove, approvalOf(gid))
        val other = TestUser.create(cxt, "manager2@$client.example", level = ROLE.admin, userClient = client)
        waitsOn(other, gid) shouldBe true
        other.postData(GEP.workflowApprove, approvalOf(gid))
        hasStatus(gid, FSV.finished) shouldBe true
    }

    "a reopened assessment routed again first waits on whoever the routing names" {
        val gid = assessed(*pays(400))
        manager.postData(GEP.patch, patchBody(gid, mapOf(*pays(400, finished = false)), reason = "It needs another look."))
        manager.postData(GEP.workflowSave, routeBody(gid, ClaimsDemo.regionSouthwest, named = southwest))
        waitsOn(adjuster, gid) shouldBe false
        waitsOn(southwest, gid) shouldBe true
        southwest.postData(GEP.workflowSave, assessBody(gid, *pays(500)))
    }

    "the claims register says what was decided on a claim, and who approved it" {
        val gid = assessed(*pays(700))
        southwest.postData(GEP.workflowApprove, approvalOf(gid))
        val number = numberOf(gid)
        val row = manager.getItems(UADEP.reportRun, mapOf(RRUN.reportId to ClaimsDemo.claimsRegister))
            .map { it[RRUN.values].toJsonMapOrEmpty() }.single { it["number"] == number }
        row["outcome"] shouldBe ClaimsDemo.outcomePay
        row["amount"] shouldBe 700L
        row["policyholder"] shouldBe "Parker Policyholder"
        row["approvedBy"] shouldBe southwest.userId
        row["status"] shouldBe FSV.finished
    }

    "the Users page says what the region labels are for, though only the handling's template names them" {
        val details = UserLabelDetail.listFrom(manager.getData(UADEP.userLabelSuggestions)).associateBy { it.label }
        val southwest = details.getValue(ClaimsDemo.regionLabelPrefix + ClaimsDemo.regionSouthwest).uses.single()
        southwest.kind shouldBe UserLabelUseKind.assigned
        southwest.taskId shouldBe ClaimsDemo.assessTask
        southwest.sentence shouldBe "Can be assigned “Assess the claim” in “Settlement” while Region is Southwest"
        // The label as written is required whatever the region, beside what its userHasLabel functions make of it.
        val adjusterUses = details.getValue(ClaimsDemo.adjusterLabel).uses
        adjusterUses.single { it.kind == UserLabelUseKind.assigned }.condition shouldBe null
    }

    "provisioning it again, as each start of a reference deployment does, adds no revision" {
        val bound = cxt.mkSubContext("claimsDemoAgain", client)
        val configs = GedraConfigService.get(cxt)
        fun revisions() = configs.listConfigs(bound).map { it.gedraId to it.version }
        val before = revisions()
        provisionClaimsDemo(cxt, "t1897", skipUnchanged = true)
        revisions() shouldBe before
    }
})
