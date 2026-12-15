package com.dynamicruntime.kdn.claimsdemo

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.content.DOCORDER
import com.dynamicruntime.common.content.MarkdownDocDef
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrCxtBase
import com.dynamicruntime.common.context.LiteCxt
import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.filekind.FKIND
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientJoinRole
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GCFG
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.ListingDef
import com.dynamicruntime.common.gedra.WorkflowLayout
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.report.RMETA
import com.dynamicruntime.common.gedra.report.RUSR
import com.dynamicruntime.common.gedra.report.RWF
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.gedra.report.ReportSource
import com.dynamicruntime.common.gedra.traitDataTypeName
import com.dynamicruntime.common.gedra.workflow.CDF
import com.dynamicruntime.common.gedra.workflow.CTAK
import com.dynamicruntime.common.gedra.workflow.PFO
import com.dynamicruntime.common.gedra.workflow.RCF
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.computeCFactsFromData
import com.dynamicruntime.common.gedra.workflow.ctaFilterByUser
import com.dynamicruntime.common.gedra.workflow.ctaFilterByValue
import com.dynamicruntime.common.gedra.workflow.prefillFromOwner
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.gedra.workflow.userInField
import com.dynamicruntime.common.home.HCARD
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.home.HomeCardLink
import com.dynamicruntime.common.home.homeCard
import com.dynamicruntime.common.home.menuItem
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.schema.layout
import com.dynamicruntime.common.simulation.SimulationReport
import com.dynamicruntime.common.simulation.Simulations
import com.dynamicruntime.common.simulation.simulationEndpoint
import com.dynamicruntime.common.test.SIM
import com.dynamicruntime.common.uiblock.UiRoute
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.user.assignUser
import com.dynamicruntime.common.util.toOptStr

/*
 * The claims demo (issue #1897): a small insurer's claims, from the first report of an incident to an approved outcome.
 * It shows three things the other demos do not:
 *
 * - a **counter that issues as the form is saved**, with a prefix that changes each day: a report being filed need not
 *   show its number, and an abandoned one uses none up;
 * - **approval limits by role**: a value computed from the amount decides who the approval waits on;
 * - a decision that **cannot change once it is made**, but by an administrator who says why.
 *
 * The documentation in `docs/claims-demo/` shows the JSON of each bundle and walks through it, in the conference demo's
 * style, and `ClaimsDemoDocsTest` holds the two to each other: a change here that changes a bundle fails that test until
 * the page is changed with it. A trait is appended, never inserted, since the pages address each by its place.
 *
 * Provisioned as stored bundles, by the `claims-demo` simulation on a test instance and as the node starts on a
 * reference deployment ([ClaimsDemo.provisionAtBootKey]).
 */

/** The demo's names: the client, its bundles, and what its pages and its tests address. */
@Suppress("ConstPropertyName")
object ClaimsDemo {
    const val client = "claimsdemo"
    const val simulationName = "claims-demo"

    /** The bundle holding the client itself, its traits, its counter, and its forms list. */
    const val baseConfig = "base"

    // One bundle per workflow, so each is read and written on its own, and the report's.
    const val reportConfig = "reportIncident"
    const val detailsConfig = "incidentDetails"
    const val evidenceConfig = "evidence"
    const val settlementConfig = "settlement"
    const val registerConfig = "register"
    const val inspectionConfig = "vehicleInspection"

    const val reportWorkflow = "reportIncident"
    const val describeTask = "describe"
    const val fileSave = "file"

    const val detailsWorkflow = "incidentDetails"
    const val reviseTask = "revise"
    const val saveDetails = "saveDetails"

    const val evidenceWorkflow = "evidence"
    const val attachTask = "attach"
    const val saveEvidence = "saveEvidence"

    const val settlementWorkflow = "settlement"
    const val assessTask = "assess"
    const val saveAssessment = "saveAssessment"
    const val approveTask = "approveOutcome"

    /** A vehicle claim's inspection (issue #2084): a workflow for the vehicle kind alone. */
    const val inspectionWorkflow = "vehicleInspection"
    const val inspectTask = "inspect"
    const val saveInspection = "saveInspection"

    /** The claim's outcome is approved, so the claim is settled. */
    const val settled = "settled"
    const val cfactGroup = "claimsDemo"

    /** Where the assessment is assigned (issue #1937): the claim is routed to a region, and maybe to one adjuster there. */
    const val routeTask = "route"
    const val saveRouting = "saveRouting"

    /** Holds for the adjuster the claim names, who assesses it (issue #1937). */
    const val isAssignedAdjuster = "isAssignedAdjuster"

    /** Holds for every adjuster of the claim's region, who assess it while it names nobody (issue #1937). */
    const val isRegionAdjuster = "isRegionAdjuster"

    /** Holds for everyone who saved the claim's assessment, none of whom may approve its outcome (issue #1937). */
    const val isAssessor = "isAssessor"

    /** The claim is about a vehicle (issue #2088): the details workflow works it out from the claim's kind. */
    const val isVehicle = "isVehicle"

    /** The inspection workflow's own fact (issue #2088): its inspection is recorded, with a verdict. */
    const val inspectionRecorded = "inspectionRecorded"

    /**
     * The claim's vehicle is inspected (issue #2088): what the inspection workflow gives the claim once its inspection is
     * recorded, which the settlement's assessment waits on.
     */
    const val inspected = "inspected"

    /** The label an adjuster carries, which the settlement's tasks ask for. */
    const val adjusterLabel = "adjuster"

    /** The label of each region's adjusters: `region-northwest`. */
    const val regionLabelPrefix = "region-"

    /** The label an adjuster of the claim's own region holds: a template reading the handling trait's `region` field. */
    const val regionLabel = $$"region-${region}"

    // The roles a visitor joins the demo as: an adjuster of either region, by a role each.
    const val policyholderRole = "policyholder"
    const val adjusterRole = "adjuster"
    const val adjusterSouthwestRole = "adjusterSouthwest"
    const val managerRole = "manager"

    /**
     * The kinds of incident (issue #1949): the client's form types, each asking questions of its own but the last, which
     * only classifies. The forms list's and the register's column of the kind.
     */
    const val kindVehicle = "vehicle"
    const val kindProperty = "property"
    const val kindInjury = "injury"
    const val kindOther = "other"
    const val kindColumn = "kind"

    // The client's traits, and their fields.
    const val incident = "incident"
    const val incidentEntry = "IncidentEntry"
    const val occurredAt = "occurredAt"
    const val place = "place"
    const val whatHappened = "whatHappened"

    const val reporter = "reporter"
    const val reporterEntry = "ReporterEntry"
    const val reporterName = "name"
    const val involvement = "involvement"
    const val involvementWitness = "witness"

    /** The incident's number: a trait whose one field takes its value from the counter as the report is saved. */
    const val filing = "filing"
    const val filingEntry = "FilingEntry"
    const val incidentNumber = "incidentNumber"
    const val incidentCounter = "incident"
    const val counterDigits = 3

    const val evidence = "evidence"
    const val evidenceEntry = "EvidenceEntry"
    const val photos = "photos"
    const val maxPhotos = 4
    const val photoMaxBytes = 5L * 1024 * 1024
    const val document = "document"
    const val evidenceNotes = "notes"

    const val assessment = "assessment"
    const val assessmentEntry = "AssessmentEntry"
    const val outcome = "outcome"
    const val outcomePay = "pay"
    const val outcomeDecline = "decline"
    const val amount = "amount"
    const val reasons = "reasons"

    /** Whether the adjuster is finished with the assessment (issue #2053): until then its task stays the step to do. */
    const val finished = "finished"
    const val overLimit = "overLimit"

    /** Everyone who saved the assessment (issue #1937), a list the server keeps. */
    const val assessedBy = "assessedBy"

    /** Where a claim is handled (issue #1937): its region, and the adjuster there it is assigned to, if any. */
    const val handling = "handling"
    const val handlingEntry = "HandlingEntry"
    const val region = "region"
    const val regionNorthwest = "northwest"
    const val regionSouthwest = "southwest"
    const val handlingAdjuster = "adjuster"

    /** Whether the claim's adjuster is chosen by the server (issue #2050): the region's adjuster with the least open work. */
    const val autoAssign = "autoAssign"

    /** A vehicle incident's questions (issue #1949): the policyholder's vehicle, and the others involved. */
    const val vehicles = "vehicles"
    const val vehiclesEntry = "VehiclesEntry"
    const val yourVehicle = "yourVehicle"
    const val drivable = "drivable"
    const val otherVehicles = "otherVehicles"

    /** A property incident's questions (issue #1949): what was damaged, and whether it is safe now. */
    const val damage = "damage"
    const val damageEntry = "DamageEntry"
    const val damaged = "damaged"
    const val repairEstimate = "estimate"
    const val secured = "secured"

    /** An injury's questions (issue #1949): who was hurt, how, and where they were treated, if they were. */
    const val injuries = "injuries"
    const val injuriesEntry = "InjuriesEntry"
    const val injured = "injured"
    const val injuryDetails = "details"
    const val treated = "treated"
    const val treatedAt = "treatedAt"

    /** What an inspection of a vehicle found (issue #2084): whether it can be repaired, and if so what that will cost. */
    const val inspection = "inspection"
    const val inspectionEntry = "InspectionEntry"
    const val inspectedOn = "inspectedOn"
    const val findings = "findings"
    const val verdict = "verdict"
    const val verdictRepair = "repair"
    const val verdictTotalLoss = "totalLoss"

    /** The most an adjuster approves, in whole dollars: a larger payment waits on a claims manager. */
    const val adjusterLimit = 5000
    const val maxAmount = 250_000

    const val claimsRegister = "claimsRegister"

    /** Where the documentation lives in the repository, and the prefix its pages take as doc ids. */
    const val docsDir = "docs/claims-demo"
    const val docIdPrefix = "claims-demo-"

    /**
     * The instance-config key that has the demo provisioned as the node starts, by [ClaimsDemoBootService]. The
     * `reference` deployment flavor sets it, so a visitor there finds it to join.
     */
    const val provisionAtBootKey = "claimsDemoProvisionAtBoot"
}

/**
 * The demo's documentation: the opening page is listed on the Documents page, after the grants demo's; the pages it leads
 * to are linked from it. The build copies `docs/claims-demo/<name>.md` onto the classpath as `claims-demo-<name>.md`, so
 * the ids here follow the file names.
 */
fun claimsDemoDocs(): List<MarkdownDocDef> = listOf(
    claimsDemoDoc("README", "Claims demo", "A worked example of a claims process: incidents numbered as they are filed, " +
        "evidence, approval limits by role, and a register for the auditors.", listed = true),
    claimsDemoDoc("client", "Claims demo: client", "The demo's client definition, its roles, and its forms list."),
    claimsDemoDoc("reporting", "Claims demo: reporting an incident", "The demo's creation workflow, and the two traits it asks for."),
    claimsDemoDoc("kinds", "Claims demo: kinds of claim", "The kinds of incident, each a form type asking questions of its own."),
    claimsDemoDoc("numbering", "Claims demo: numbering incidents", "The counter that numbers each incident as its report is " +
        "filed, with a prefix that changes each day, and why it does so then."),
    claimsDemoDoc("evidence", "Claims demo: evidence", "A workflow that collects files: photographs and a document."),
    claimsDemoDoc("settlement", "Claims demo: settlement", "An assessment, approval limits by role, and a decision that cannot " +
        "change once it is made."),
    claimsDemoDoc("inspection", "Claims demo: vehicle inspection", "A workflow for vehicle claims only, where an adjuster " +
        "records an inspection."),
    claimsDemoDoc("register", "Claims demo: the claims register", "The demo's report: every claim, what was decided, and who approved it."),
)

private fun claimsDemoDoc(name: String, label: String, description: String, listed: Boolean = false) =
    MarkdownDocDef(
        ClaimsDemo.docIdPrefix + name, label, "${ClaimsDemo.docsDir}/$name.md", description, listed,
        order = if (listed) DOCORDER.claimsDemo else 0,
    )

/** The `base` bundle: the client, the traits its forms hold, the counter that numbers them, and its forms list. */
fun claimsDemoBase(cxt: KdrCxtBase = LiteCxt(), client: String = ClaimsDemo.client): GedraConfig =
    gedraConfig(cxt, ClaimsDemo.baseConfig, clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client,
                name = "Claims demo",
                // Shown to visitors on the home page's demo card and the Join page, so it says what the demo is.
                description = "A small insurer's claims: policyholders report incidents, each numbered as it is filed, " +
                    "adjusters assess them, and a claims manager approves the larger payments.",
                usageType = ClientUsageType.demo,
                audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local, ENV.dev),
                userLabels = listOf(
                    ClaimsDemo.adjusterLabel,
                    ClaimsDemo.regionLabelPrefix + ClaimsDemo.regionNorthwest,
                    ClaimsDemo.regionLabelPrefix + ClaimsDemo.regionSouthwest,
                ),
                userLabelNotes = mapOf(
                    ClaimsDemo.adjusterLabel to "Give this to the people who assess claims.",
                    ClaimsDemo.regionLabelPrefix + ClaimsDemo.regionNorthwest to "Give this to the adjusters of the Northwest.",
                    ClaimsDemo.regionLabelPrefix + ClaimsDemo.regionSouthwest to "Give this to the adjusters of the Southwest.",
                ),
                joinRoles = listOf(
                    ClientJoinRole(
                        name = ClaimsDemo.policyholderRole,
                        label = "Policyholder",
                        persona = PERSONA.member,
                        summary = "Report an incident, see the number it is given, and follow the claim.",
                    ),
                    ClientJoinRole(
                        name = ClaimsDemo.adjusterRole,
                        label = "Adjuster, Northwest",
                        // An editor: it sees every claim, and administers nothing.
                        persona = PERSONA.editor,
                        userLabels = listOf(ClaimsDemo.adjusterLabel, ClaimsDemo.regionLabelPrefix + ClaimsDemo.regionNorthwest),
                        summary = "Assess the Northwest's claims, and approve payments up to $5,000.",
                        nameSuffix = "Adjuster NW",
                    ),
                    // The same, for the other region: a person may hold both, each a user of their own.
                    ClientJoinRole(
                        name = ClaimsDemo.adjusterSouthwestRole,
                        label = "Adjuster, Southwest",
                        persona = PERSONA.editor,
                        personaSuffix = "sw",
                        userLabels = listOf(ClaimsDemo.adjusterLabel, ClaimsDemo.regionLabelPrefix + ClaimsDemo.regionSouthwest),
                        summary = "Assess the Southwest's claims, and approve payments up to $5,000.",
                        nameSuffix = "Adjuster SW",
                    ),
                    ClientJoinRole(
                        name = ClaimsDemo.managerRole,
                        label = "Claims manager",
                        persona = PERSONA.admin,
                        summary = "See every claim, approve the payments over $5,000, and run the claims register.",
                        nameSuffix = "Manager",
                    ),
                ),
            ),
        )
        cfact(ClaimsDemo.settled, ClaimsDemo.cfactGroup, "True once the claim's outcome is approved.", scope = CScope.engagement)
        cfact(
            ClaimsDemo.isAssignedAdjuster, ClaimsDemo.cfactGroup, "True for the adjuster the claim is assigned to.",
            scope = CScope.task,
        )
        cfact(ClaimsDemo.isRegionAdjuster, ClaimsDemo.cfactGroup, "True for every adjuster of the claim's region.", scope = CScope.task)
        cfact(ClaimsDemo.isAssessor, ClaimsDemo.cfactGroup, "True for everyone who saved the claim's assessment.", scope = CScope.task)
        // What one workflow tells another (issue #2088): a vehicle claim is assessed only once its vehicle is inspected.
        cfact(ClaimsDemo.isVehicle, ClaimsDemo.cfactGroup, "True when the claim is about a vehicle.", scope = CScope.form)
        cfact(
            ClaimsDemo.inspectionRecorded, ClaimsDemo.cfactGroup, "True once the inspection has a verdict.",
            scope = CScope.engagement,
        )
        cfact(ClaimsDemo.inspected, ClaimsDemo.cfactGroup, "True once the claim's vehicle is inspected.", scope = CScope.form)

        // The workflow pages are off in the shipped menu; a client with normal workflows turns them on (issue #792). A form
        // is a claim to the demo's people, and every file is evidence, so the forms and files items say so: the forms list
        // is headed by its item's label.
        uiBlockOverlay(HMENU.block) {
            items(HFLD.menu) {
                menuItem(HMENU.workflows, cfactExpression = "${CFACTS.loggedIn},${CFACTS.app}")
                menuItem(HMENU.forms, label = "My claims")
                menuItem(HMENU.clientForms, label = "Claims")
                menuItem(HMENU.files, label = "My evidence")
                menuItem(HMENU.clientFiles, label = "Evidence")
            }
        }
        // Home's cards are data too, so the two that say "forms" are reworded the same way (issue #1940).
        uiBlockOverlay(HCARD.block) {
            items(HCARD.cards) {
                homeCard(HCARD.waiting, text = "Claims with a step that is yours to take.")
                homeCard(
                    HCARD.edit, "Your client's claims",
                    "You see and work on every claim in your client, and see who its people are.",
                    jumpLabel = "Your client's claims",
                    links = listOf(
                        HomeCardLink("Claims", UiRoute(HMENU.pageForms)),
                        HomeCardLink("Users", UiRoute(HMENU.pageUsers)),
                    ),
                )
            }
        }

        // The platform's form type trait, as the demo's forms show it (issue #1949): a claim's type is its kind of incident.
        type("${GCFG.globalNamespace}.${traitDataTypeName(GT.ftypeEntry)}") {
            layout(label = "Kind of incident", comment = "The platform's form type, as the demo's forms show it.") {
                field(
                    GT.ftypeField, label = "What kind of incident was it?",
                    description = "Choose the closest. The questions at the end follow from it.",
                )
            }
        }

        trait(ClaimsDemo.incidentEntry, ClaimsDemo.incident, setOf(GedraDataType.formDoc), "What happened, when, and where.") {
            title = "Incident"
            property(ClaimsDemo.occurredAt, "If you are not sure, give the time you think it was.", required = true) {
                title = "When did it happen?"
                dateTime()
            }
            property(ClaimsDemo.place, "An address, or the nearest crossing.", required = true) {
                title = "Where did it happen?"
                trimmed()
            }
            property(ClaimsDemo.whatHappened, "In your own words.", required = true) {
                title = "What happened?"
                longText = true
                minLength = 20
                maxLength = 4000
                trimmed()
                errors { belowMinimum($$"Say a little more: an adjuster needs at least ${min} characters to go on.") }
            }
            // The descriptions above help the policyholder fill the report in; these tell whoever reads it what it holds
            // (issue #1876).
            layout(comment = "Descriptions for the adjuster and the claims manager, who read what the policyholder filled in.") {
                field(ClaimsDemo.occurredAt, readDescription = "The policyholder's best guess, if they were not sure.")
                field(ClaimsDemo.whatHappened, readDescription = "In the policyholder's own words.")
            }
        }
        trait(ClaimsDemo.reporterEntry, ClaimsDemo.reporter, setOf(GedraDataType.formDoc), "Who reports the incident.") {
            title = "Reported by"
            property(ClaimsDemo.reporterName, "The name an adjuster asks for.", required = true) {
                title = "Your name"
                trimmed()
            }
            property(ClaimsDemo.involvement, "Your part in it.", required = true) {
                title = "How were you involved?"
                option("insured", "It happened to me, or to something of mine")
                option(ClaimsDemo.involvementWitness, "I saw it happen")
                option("representative", "I am reporting it for someone else")
            }
        }
        // The incident's number: a field the counter below fills as the report is saved, collected by the creation workflow.
        trait(
            ClaimsDemo.filingEntry, ClaimsDemo.filing, setOf(GedraDataType.formDoc),
            "The incident's number, given as its report is filed.",
        ) {
            title = "Filing"
            property(ClaimsDemo.incidentNumber, "The incident's number, given by the insurer's counter.", required = true) {
                title = "Incident number"
                counter = ClaimsDemo.incidentCounter
            }
        }
        trait(ClaimsDemo.evidenceEntry, ClaimsDemo.evidence, setOf(GedraDataType.formDoc), "What shows what happened.") {
            title = "Evidence"
            property(ClaimsDemo.photos, "Of the damage, or of the place.") {
                title = "Photographs"
                type = SCT.array
                maxItems = ClaimsDemo.maxPhotos
                items { dataFile(FKIND.png, FKIND.jpeg, FKIND.webp, maxSize = ClaimsDemo.photoMaxBytes) }
            }
            property(ClaimsDemo.document, "A police report, an estimate, or a receipt.") {
                title = "Document"
                dataFile(FKIND.pdf)
            }
            property(ClaimsDemo.evidenceNotes, "For whoever assesses the claim.") {
                title = "What do these show?"
                longText = true
            }
            layout(comment = "Descriptions for the adjuster and the claims manager, who read what the policyholder sent.") {
                field(ClaimsDemo.photos, readDescription = "Of the damage, or of the place, as the policyholder took them.")
                field(ClaimsDemo.document, readDescription = "A police report, an estimate, or a receipt.")
                field(ClaimsDemo.evidenceNotes, readDescription = "The policyholder's note on what the files show.")
            }
        }
        trait(ClaimsDemo.assessmentEntry, ClaimsDemo.assessment, setOf(GedraDataType.formDoc), "What the adjuster concludes.") {
            title = "Assessment"
            property(ClaimsDemo.outcome, "What the adjuster recommends.", required = true) {
                title = "Outcome"
                option(ClaimsDemo.outcomePay, "Pay the claim")
                option(ClaimsDemo.outcomeDecline, "Decline the claim")
            }
            property(ClaimsDemo.amount, "The amount to pay, in whole dollars.") {
                title = "Amount to pay (dollars)"
                type = SCT.integer
                minimum = 1
                maximum = ClaimsDemo.maxAmount
            }
            property(ClaimsDemo.reasons, "Why, for whoever approves it and for the claim's record.", required = true) {
                title = "Reasons"
                longText = true
                trimmed()
            }
            // Read by the settlement's assessing task, which is done once this is yes.
            val finishedDescription = "Yes once the assessment is ready to be approved. Until then it can be saved as a draft, and changed."
            property(ClaimsDemo.finished, finishedDescription) {
                title = "Finished with assessment"
                type = SCT.boolean
            }
            // Computed as the assessment is saved, and never typed. The settlement's approval reads it.
            property(ClaimsDemo.overLimit, "Whether the amount is over what an adjuster may approve.") {
                title = "Over the adjusters' limit"
                type = SCT.boolean
                derived = true
            }
            // Filled as the assessment is saved, with each person whose save changed it, and never typed. The approval
            // reads it, so that nobody approves an outcome they assessed.
            property(ClaimsDemo.assessedBy, "Everyone who saved the assessment.") {
                title = "Assessed by"
                writers()
            }
            presentWhen(ClaimsDemo.amount, on = ClaimsDemo.outcome, value = ClaimsDemo.outcomePay)
            onWrite(computeValue(ClaimsDemo.overLimit, "(${ClaimsDemo.amount} ?: 0) > ${ClaimsDemo.adjusterLimit}"))
        }
        // Where a claim is handled (issue #1937): who may be named its adjuster follows the region chosen beside it.
        val handlingDescription = "Which region handles the claim, and who there."
        trait(ClaimsDemo.handlingEntry, ClaimsDemo.handling, setOf(GedraDataType.formDoc), handlingDescription) {
            title = "Handling"
            property(ClaimsDemo.region, "The region whose adjusters assess the claim.", required = true) {
                title = "Region"
                option(ClaimsDemo.regionNorthwest, "Northwest")
                option(ClaimsDemo.regionSouthwest, "Southwest")
            }
            property(ClaimsDemo.autoAssign, "Whether the region's adjuster with the fewest open steps is named, when none is.") {
                title = "Assign automatically"
                type = SCT.boolean
            }
            val adjusterDescription = "The adjuster who assesses it. Enter one if you have a specific adjuster in mind for this " +
                "claim, otherwise leave this empty to either be assigned automatically or for others to choose."
            property(ClaimsDemo.handlingAdjuster, adjusterDescription) {
                title = "Adjuster"
                user(ClaimsDemo.adjusterLabel, ClaimsDemo.regionLabel)
            }
            // While it is yes, a save naming no adjuster, or one of another region, names the region's least-loaded one.
            onWrite(assignUser(ClaimsDemo.handlingAdjuster, condition = ClaimsDemo.autoAssign))
        }
        // The questions of each kind of incident (issue #1949), which its form type lists.
        trait(ClaimsDemo.vehiclesEntry, ClaimsDemo.vehicles, setOf(GedraDataType.formDoc), "The vehicles involved.") {
            title = "Vehicles"
            property(ClaimsDemo.yourVehicle, "Its year, make, and model, and its license plate.", required = true) {
                title = "Your vehicle"
                trimmed()
            }
            // A yes or no starts at No, a box left clear, rather than unanswered, which would take a tick and a clear to say No.
            property(ClaimsDemo.drivable, "Leave it clear if you are not sure.", required = true) {
                title = "Can it still be driven?"
                type = SCT.boolean
                default = false
            }
            property(ClaimsDemo.otherVehicles, "None, if yours was the only one.", required = true) {
                title = "How many other vehicles were involved?"
                type = SCT.integer
                minimum = 0
                maximum = 20
            }
        }
        trait(ClaimsDemo.damageEntry, ClaimsDemo.damage, setOf(GedraDataType.formDoc), "What was damaged.") {
            title = "Damage"
            property(ClaimsDemo.damaged, "Each thing, and how badly.", required = true) {
                title = "What was damaged?"
                longText = true
                trimmed()
            }
            property(ClaimsDemo.repairEstimate, "A rough figure, in whole dollars. Leave it empty if you have no idea.") {
                title = "What do you think repairs will cost?"
                type = SCT.integer
                minimum = 1
                maximum = ClaimsDemo.maxAmount
            }
            property(ClaimsDemo.secured, "Locked, covered, or otherwise safe from more damage.", required = true) {
                title = "Is the property secure now?"
                type = SCT.boolean
                default = false
            }
        }
        trait(ClaimsDemo.injuriesEntry, ClaimsDemo.injuries, setOf(GedraDataType.formDoc), "Who was hurt, and their treatment.") {
            title = "Injuries"
            property(ClaimsDemo.injured, "Their names, or how they were involved if you do not know them.", required = true) {
                title = "Who was hurt?"
                trimmed()
            }
            property(ClaimsDemo.injuryDetails, "As far as you know them.", required = true) {
                title = "What are the injuries?"
                longText = true
                trimmed()
            }
            property(ClaimsDemo.treated, "By a doctor, a hospital, or an ambulance crew.", required = true) {
                title = "Was anyone treated?"
                type = SCT.boolean
                default = false
            }
            property(ClaimsDemo.treatedAt, "A hospital or clinic, and its town.") {
                title = "Where were they treated?"
                trimmed()
            }
            presentWhen(ClaimsDemo.treatedAt, on = ClaimsDemo.treated, value = true)
        }
        // What an adjuster's inspection of a vehicle found (issue #2084), which the vehicle inspection workflow collects.
        trait(
            ClaimsDemo.inspectionEntry, ClaimsDemo.inspection, setOf(GedraDataType.formDoc), "What an inspection of the vehicle found.",
        ) {
            title = "Inspection"
            property(ClaimsDemo.inspectedOn, "The day the vehicle was seen.", required = true) {
                title = "When was it inspected?"
                dayOnlyDate()
            }
            property(ClaimsDemo.findings, "The damage seen, and anything that does not match the report.", required = true) {
                title = "What did the inspection find?"
                longText = true
                trimmed()
            }
            // A choice with no default, not a yes or no starting at No: the inspector has to choose an answer, so a vehicle is
            // never recorded as a total loss because the question was passed over.
            property(ClaimsDemo.verdict, "A total loss would cost more to repair than the vehicle is worth.", required = true) {
                title = "Can it be repaired?"
                option(ClaimsDemo.verdictRepair, "Yes, it can be repaired")
                option(ClaimsDemo.verdictTotalLoss, "No, it is a total loss")
            }
            property(ClaimsDemo.repairEstimate, "In whole dollars, as the inspection puts it.") {
                title = "What will repairs cost?"
                type = SCT.integer
                minimum = 1
                maximum = ClaimsDemo.maxAmount
            }
            presentWhen(ClaimsDemo.repairEstimate, on = ClaimsDemo.verdict, value = ClaimsDemo.verdictRepair)
        }
        // The kinds of incident (issue #1949). A kind may be changed, since a policyholder may choose the wrong one.
        ftype(ClaimsDemo.kindVehicle, "Vehicle", "A road accident, or damage to a vehicle.", mayLeave = true) {
            trait(ClaimsDemo.vehicles)
        }
        ftype(ClaimsDemo.kindProperty, "Property", "Damage to a home or a building, or to what is in it.", mayLeave = true) {
            trait(ClaimsDemo.damage)
        }
        ftype(ClaimsDemo.kindInjury, "Injury", "Someone hurt.", mayLeave = true) {
            trait(ClaimsDemo.injuries)
        }
        ftype(ClaimsDemo.kindOther, "Something else", "Anything the others do not cover. It asks no more questions.", mayLeave = true)

        // Numbers the incidents as their reports are saved, starting over each day.
        counter(
            ClaimsDemo.incidentCounter, $$"INC-${compactDay}-", digits = ClaimsDemo.counterDigits, reset = CTR.resetDaily,
            description = "Numbers the incidents, day by day, in the order their reports are filed.",
            issue = CTR.issueOnSave,
        )

        // The forms list names a claim by its incident's number, which a person on the phone can read out. Not narrow: with
        // its day, a number is as long as a name.
        traitUsage(ClaimsDemo.filing, "Incident", $$"${incidentNumber}", substring = true, columnId = ClaimsDemo.incidentNumber)
        traitUsage(GT.ftype, "Kind", $$"${ftype}", columnId = ClaimsDemo.kindColumn)
        traitUsage(ClaimsDemo.incident, "Where", $$"${place}", substring = true, columnId = ClaimsDemo.place)
        // Whose claim it is, for as long as it is theirs -- not only while a step waits on them, as the Workflows column says.
        traitUsage(ClaimsDemo.handling, "Adjuster", $$"${adjuster}", columnId = ClaimsDemo.handlingAdjuster)
        listing(ListingDef(workflowLayout = WorkflowLayout.combined))

        // Its home page's own words (issue #1692): what the demo is, and where each role starts. Then the forms list's
        // words that name a form, as a claim.
        fragmentOverlay(HFRAG.home) {
            namespace(HFRAG.homeNs) {
                key(HFRAG.title, "Claims demo")
                key(
                    HFRAG.intro,
                    "The **Claims demo** is a small insurer's claims. A policyholder reports an incident, which is given a " +
                        "number as the report is filed, and adds photographs and a document as evidence. An adjuster " +
                        "assesses the claim and approves a payment of up to $5,000, while a larger one waits for a claims " +
                        "manager. The demo is shared with everyone who joins it: as an adjuster or a claims " +
                        "manager, you see the claims every visitor makes, and they see yours.\n\n" +
                        "As a policyholder, open **My claims** from the menu, and choose **Create a claim** to report an " +
                        "incident. As an adjuster, this page lists the claims you can assess under **Waiting on you**, and " +
                        "as a claims manager, so does each payment over $5,000, for you to approve. " +
                        "[The demo's pages](/docs/claims-demo/README.md) show the configuration behind each step.",
                )
            }
            namespace(HFRAG.formsNs) {
                key(HFRAG.formWord, "claim")
                key(HFRAG.formsWord, "claims")
                key(HFRAG.aFormWord, "a claim")
                key(
                    HFRAG.explanation,
                    "Each row is one **claim**: an incident a policyholder reported, and everything added to it since. Its " +
                        "number, its kind, and where it happened lead the row, and **Contains** lists its parts.\n\n" +
                        "A claim goes through **steps**, such as its evidence and its settlement. Each is something somebody " +
                        "does, and the **Workflows** column shows where the claim stands in each.",
                )
            }
            namespace(HFRAG.workflowCellNs) {
                key(HFRAG.wcWaitingOnOwner, "With the policyholder")
                key(HFRAG.wcNotStarted, "This claim has not started this step. Start it to work on it.")
            }
        }
    }

/** The `reportIncident` bundle: the workflow that runs when a policyholder reports an incident. */
fun claimsDemoReport(cxt: KdrCxtBase = LiteCxt(), client: String = ClaimsDemo.client): GedraConfig =
    gedraConfig(cxt, ClaimsDemo.reportConfig, clientNamespace(client), client) {
        workflow(ClaimsDemo.reportWorkflow, WfEntry.creation) {
            comment = "The first notice of an incident. It also collects the incident's number, which the server fills as " +
                "the report is saved."
            label = "Report an incident"
            task(ClaimsDemo.describeTask, "What happened") {
                // The kind first, since the questions at the end of the report follow from it.
                trait(GT.ftype)
                trait(ClaimsDemo.incident)
                trait(ClaimsDemo.reporter)
                // Filled by the server, never typed, and not required, so a program filing a report need not send it.
                trait(ClaimsDemo.filing, required = false)
                ftypeTraits = true
                save(ClaimsDemo.fileSave, "File the report", WfSaveKind.create)
                function(prefillFromOwner {
                    userAttribute = PFO.name
                    targetTrait = ClaimsDemo.reporter
                    targetValuePath = ClaimsDemo.reporterName
                })
            }
        }
    }

/** The `incidentDetails` bundle: the core details workflow, which a report is complete by, and is corrected through. */
fun claimsDemoDetails(cxt: KdrCxtBase = LiteCxt(), client: String = ClaimsDemo.client): GedraConfig =
    gedraConfig(cxt, ClaimsDemo.detailsConfig, clientNamespace(client), client) {
        workflow(ClaimsDemo.detailsWorkflow, WfEntry.coreDetails) {
            comment = "What every claim needs. The report asks for all of it, so a claim is complete from the start, unless a " +
                "program made it without. Its number comes first, so a claim's own page opens with it."
            label = "Incident details"
            task(ClaimsDemo.reviseTask, "What happened") {
                // First, so a claim's own page opens with its number.
                trait(ClaimsDemo.filing, required = false)
                trait(GT.ftype)
                trait(ClaimsDemo.incident)
                trait(ClaimsDemo.reporter)
                ftypeTraits = true
                save(ClaimsDemo.saveDetails, "Save", WfSaveKind.edit)
            }
            // A fact about the claim, worked out from its kind after every save (issue #2088): the settlement's assessment
            // waits on an inspection for a vehicle claim alone.
            function(computeCFactsFromData {
                trait = GT.ftype
                valuePath = GT.ftypeField
                map(ClaimsDemo.kindVehicle, ClaimsDemo.isVehicle)
            })
        }
    }

/** The `evidence` bundle: the files that show what happened, open to every claim. */
fun claimsDemoEvidence(cxt: KdrCxtBase = LiteCxt(), client: String = ClaimsDemo.client): GedraConfig =
    gedraConfig(cxt, ClaimsDemo.evidenceConfig, clientNamespace(client), client) {
        workflow(ClaimsDemo.evidenceWorkflow, WfEntry.normal) {
            comment = "No eligibility tests: evidence can be added to any claim, at any time."
            label = "Evidence"
            task(ClaimsDemo.attachTask, "Add the evidence") {
                trait(ClaimsDemo.evidence)
                save(ClaimsDemo.saveEvidence, "Save the evidence", WfSaveKind.edit)
            }
        }
    }

/** The `settlement` bundle: an adjuster's assessment, and its approval by whoever the amount calls for. */
fun claimsDemoSettlement(cxt: KdrCxtBase = LiteCxt(), client: String = ClaimsDemo.client): GedraConfig =
    gedraConfig(cxt, ClaimsDemo.settlementConfig, clientNamespace(client), client) {
        workflow(ClaimsDemo.settlementWorkflow, WfEntry.normal) {
            comment = "The claim is routed to a region, an adjuster there assesses it, and then its outcome is approved: by an " +
                "adjuster up to their limit, by a claims manager above it."
            label = "Settlement"
            // Its Start is highlighted for an adjuster or a claims manager, who may act on its first task.
            highlightStart = true
            eligibility("reportComplete", CDF.coreDetailsComplete, "The incident's report has to be complete before its claim is assessed.")
            task(ClaimsDemo.routeTask, "Route the claim") {
                comment = "An adjuster routes a new claim, and a claims manager may route it again at any time."
                trait(ClaimsDemo.handling)
                save(ClaimsDemo.saveRouting, "Save the routing", WfSaveKind.edit)
                function(userHasLabel { label = ClaimsDemo.adjusterLabel })
                saveWhen("${CFACTS.hasAdminLevel}|(${WFC.reviewer},${WFC.isCta})")
            }
            task(ClaimsDemo.assessTask, "Assess the claim") {
                comment = "An adjuster saves it as a draft until it is finished, and only while it is the step to do, so it cannot " +
                    "change under its approval."
                trait(ClaimsDemo.assessment)
                save(ClaimsDemo.saveAssessment, "Save the assessment", WfSaveKind.edit)
                function(userHasLabel { label = ClaimsDemo.adjusterLabel })
                // Waits on the adjuster the routing names, or on every adjuster of its region while it names nobody, any of
                // whom may take it, and give it back.
                function(ctaFilterByUser {
                    trait = ClaimsDemo.handling
                    valuePath = ClaimsDemo.handlingAdjuster
                    fact = ClaimsDemo.isAssignedAdjuster
                    poolFact = ClaimsDemo.isRegionAdjuster
                    selfAssign = true
                    label = "The claim's adjuster assesses it."
                    otherwise(ClaimsDemo.isRegionAdjuster, "An adjuster of the claim's region assesses it.")
                })
                keyword(CTAK.review)
                // A vehicle claim is assessed only once its vehicle is inspected (issue #2088), which the inspection workflow
                // tells the claim. Until then the step stays the one to do, and waits on nobody.
                saveWhen("${WFC.reviewer},${WFC.isCta},(~${ClaimsDemo.isVehicle}|${ClaimsDemo.inspected})")
                // Only while it is the step to do: an assessment already done shows as it was saved.
                display {
                    whenCfacts("${WFC.isCta},${ClaimsDemo.isVehicle},~${ClaimsDemo.inspected}") {
                        text("A vehicle claim is assessed once its vehicle is inspected. Record the inspection first.")
                        disabled = true
                    }
                    otherwise { defaultRendering() }
                }
                // Saved with this not yet yes, it is a draft, and still the step to do. A claims manager who sets it back to no
                // past the lock gives the step back to the claim's adjuster.
                doneWhen(ClaimsDemo.finished)
            }
            task(ClaimsDemo.approveTask, "Approve the outcome") {
                comment = "The computed overLimit decides who it waits on, and nobody who assessed the claim approves it."
                approval(
                    ClaimsDemo.settled,
                    prompt = "Read the claim and its assessment, then approve the outcome.",
                    button = "Approve the outcome",
                    approveWhen = "(${WFC.reviewer}|${CFACTS.hasAdminLevel}),~${RCF.isOwner},~${ClaimsDemo.isAssessor}",
                    showTraits = listOf(ClaimsDemo.filing, ClaimsDemo.incident, ClaimsDemo.evidence, ClaimsDemo.assessment),
                    // A change to what it shows reverses it, so the outcome is approved again on what was changed.
                    reverseOnEdit = true,
                )
                function(userHasLabel { label = ClaimsDemo.adjusterLabel })
                function(ctaFilterByValue {
                    trait = ClaimsDemo.assessment
                    valuePath = ClaimsDemo.overLimit
                    case("false", WFC.reviewer, "An adjuster approves the outcome, since it pays $5,000 or less.")
                    case("true", CFACTS.hasAdminLevel, "A claims manager approves the outcome, since it pays more than $5,000.")
                    otherwise(CFACTS.hasAdminLevel, "A claims manager approves the outcome.")
                })
                function(userInField {
                    trait = ClaimsDemo.assessment
                    valuePath = ClaimsDemo.assessedBy
                    fact = ClaimsDemo.isAssessor
                })
                display {
                    whenCfacts(ClaimsDemo.settled) { defaultRendering() }
                    whenCfacts("~${WFC.isCta}") {
                        text("The claim has to be assessed before its outcome can be approved.")
                        disabled = true
                    }
                    whenCfacts(ClaimsDemo.isAssessor) {
                        text("You assessed this claim, so someone else approves its outcome.")
                        disabled = true
                    }
                    whenCfacts("${WFC.reviewer}|${CFACTS.hasAdminLevel}") { defaultRendering() }
                    otherwise { text("The claim has been assessed, and its outcome waits for approval.") }
                }
            }
            formFact(WSC.finished, ClaimsDemo.settled)
            // With the task's save rule: once the assessment is finished, nobody changes it by any path, but an administrator
            // who overrides the lock and says why.
            lock(ClaimsDemo.assessment, writableVia = ClaimsDemo.assessTask, overrideWhen = CFACTS.hasAdminLevel)
            // The routing changes only through its task: an adjuster's first routing, or a claims manager's.
            lock(ClaimsDemo.handling, writableVia = ClaimsDemo.routeTask)
        }
    }

/**
 * The `vehicleInspection` bundle (issue #2084): an adjuster's inspection of the vehicle, on a vehicle claim alone. A claim
 * of another kind does not have the workflow, and one whose kind changes keeps what was recorded, unlocked, until it changes back.
 */
fun claimsDemoInspection(cxt: KdrCxtBase = LiteCxt(), client: String = ClaimsDemo.client): GedraConfig =
    gedraConfig(cxt, ClaimsDemo.inspectionConfig, clientNamespace(client), client) {
        workflow(ClaimsDemo.inspectionWorkflow, WfEntry.normal) {
            comment = "For vehicle claims only. An adjuster records what an inspection of the vehicle found."
            label = "Vehicle inspection"
            // Its Start is highlighted for every adjuster, any of whom may record the inspection.
            highlightStart = true
            ftypes = listOf(ClaimsDemo.kindVehicle)
            task(ClaimsDemo.inspectTask, "Record the inspection") {
                trait(ClaimsDemo.inspection)
                save(ClaimsDemo.saveInspection, "Save the inspection", WfSaveKind.edit)
                function(userHasLabel { label = ClaimsDemo.adjusterLabel })
                saveWhen(WFC.reviewer)
            }
            // Once the inspection has a verdict, the workflow tells the claim its vehicle is inspected, which the settlement's
            // assessment waits on (issue #2088).
            function(computeCFactsFromData {
                trait = ClaimsDemo.inspection
                valuePath = ClaimsDemo.verdict
                map(ClaimsDemo.verdictRepair, ClaimsDemo.inspectionRecorded)
                map(ClaimsDemo.verdictTotalLoss, ClaimsDemo.inspectionRecorded)
            })
            formFact(ClaimsDemo.inspected, ClaimsDemo.inspectionRecorded)
            // What was found changes only through the task, so not on the claim's raw edit by its policyholder.
            lock(ClaimsDemo.inspection, writableVia = ClaimsDemo.inspectTask)
        }
    }

/** The `register` bundle: the report an auditor reads, with what was decided on each claim and who approved it. */
fun claimsDemoRegister(cxt: KdrCxtBase = LiteCxt(), client: String = ClaimsDemo.client): GedraConfig =
    gedraConfig(cxt, ClaimsDemo.registerConfig, clientNamespace(client), client) {
        val form = ReportSource.form.name
        val approval = "${ReportSource.workflow.name}.${ClaimsDemo.settlementWorkflow}.${RWF.approval}[${ClaimsDemo.approveTask}]"
        report(ClaimsDemo.claimsRegister, "Claims register") {
            comment = "Per form, a row for each claim. Grouped, how many claims of each kind were paid or declined, and what was paid."
            description = "Every claim, what was decided on it, and when and by whom the decision was approved."
            column("number", "Incident", "$form.${ClaimsDemo.filing}.${ClaimsDemo.incidentNumber}")
            column("filed", "Filed", "${ReportSource.meta.name}.${RMETA.createdAt}")
            column(ClaimsDemo.kindColumn, "Kind", "$form.${GT.ftype}.${GT.ftypeField}")
            column("policyholder", "Policyholder", "${ReportSource.user.name}.${RUSR.name}")
            column("status", "Status", "${ReportSource.meta.name}.${RMETA.formStatus}")
            column("outcome", "Outcome", "$form.${ClaimsDemo.assessment}.${ClaimsDemo.outcome}")
            column("amount", "Amount", "$form.${ClaimsDemo.assessment}.${ClaimsDemo.amount}", rollup = ReportCombine.sum)
            column("approvedAt", "Approved", "$approval.${RWF.approvedAt}")
            column("approvedBy", "Approved by (user)", "$approval.${RWF.approvedBy}")
            groupBy = listOf(ClaimsDemo.kindColumn, "outcome")
        }
    }

/** Every bundle of the demo, in the order they are written: the client first, since the others need it to exist. */
fun claimsDemoConfigs(cxt: KdrCxtBase = LiteCxt(), client: String = ClaimsDemo.client): List<GedraConfig> =
    listOf(
        claimsDemoBase(cxt, client), claimsDemoReport(cxt, client), claimsDemoDetails(cxt, client),
        claimsDemoEvidence(cxt, client), claimsDemoSettlement(cxt, client), claimsDemoRegister(cxt, client),
        claimsDemoInspection(cxt, client),
    )

/**
 * Provisions the demo: its bundles written, published, and made live on every node together, then a policyholder, an adjuster
 * of each region, and a claims manager to sign in as. [suffix] makes a fresh copy, `claimsdemo<suffix>` (see
 * [SIM.suffix]). A rerun rewrites the demo's configuration and keeps its users and forms. With [skipUnchanged], as every
 * start of a reference deployment provisions it, a bundle already published as it is written is left alone, adding no
 * revision.
 */
fun provisionClaimsDemo(cxt: KdrCxt, suffix: String? = null, skipUnchanged: Boolean = false): SimulationReport {
    val client = ClaimsDemo.client + Simulations.checkedSuffix(suffix)
    val configs = GedraConfigService.get(cxt)
    val bound = cxt.mkSubContext("claimsDemo", client)
    val changed = claimsDemoConfigs(cxt, client).filterNot { skipUnchanged && configs.publishedAsIs(bound, it) }
    Simulations.provisionConfigs(cxt, changed)
    val manager = Simulations.provisionUser(cxt, "manager@$client.example", client, ROLE.admin, name = "Mo Manager")
    val policyholder = Simulations.provisionUser(cxt, "policyholder@$client.example", client, ROLE.user, name = "Parker Policyholder")
    val editor = listOf(ROLE.editor)
    // An adjuster of each region.
    val adjuster = Simulations.provisionUser(
        cxt, "adjuster@$client.example", client, ROLE.user, name = "Ash Adjuster", capabilities = editor,
    )
    Simulations.setLabels(cxt, adjuster, listOf(ClaimsDemo.adjusterLabel, ClaimsDemo.regionLabelPrefix + ClaimsDemo.regionNorthwest))
    val southwest = Simulations.provisionUser(
        cxt, "adjuster.southwest@$client.example", client, ROLE.user, name = "Rae Adjuster", capabilities = editor,
    )
    Simulations.setLabels(cxt, southwest, listOf(ClaimsDemo.adjusterLabel, ClaimsDemo.regionLabelPrefix + ClaimsDemo.regionSouthwest))
    return SimulationReport(
        clients = listOf(client),
        users = listOf(
            Simulations.reported(policyholder, ROLE.user, "a policyholder -- reports incidents"),
            Simulations.reported(
                adjuster, ROLE.user, "an adjuster of the Northwest -- an editor labeled 'adjuster' and 'region-northwest'", editor,
            ),
            Simulations.reported(
                southwest, ROLE.user, "an adjuster of the Southwest -- an editor labeled 'adjuster' and 'region-southwest'", editor,
            ),
            Simulations.reported(manager, ROLE.admin, "a claims manager -- an administrator, who approves the larger payments"),
        ),
        startPage = "page=${HMENU.pageNewForm}",
        summary = "Client '$client' is ready. Sign in as the policyholder to report an incident.",
    )
}

/** The demo's simulation, in `kdn`'s own module: a test instance offers it beside `common`'s. */
fun claimsDemoSimulationSchema(cxt: KdrCxt): SchModule = schemaModule(cxt, "kdr.claimsdemo") {
    simulationEndpoint(
        ClaimsDemo.simulationName,
        "Provisions the claims demo -- the client the documentation in docs/claims-demo walks through, whose incidents are " +
            "numbered as their reports are filed, routed to a region's adjusters, and whose payments are approved by whoever " +
            "the amount calls for -- and a policyholder, an adjuster of each of two regions, and a claims manager to sign in " +
            "as. Give a suffix for a fresh copy (claimsdemo2). A rerun rewrites that client's configuration; its users and " +
            "forms stay.",
        inputFields = {
            field(SIM.suffix, "Appended to the client id for a fresh copy; lowercase letters and digits. Absent, the demo client itself.")
        },
    ) { c, request -> provisionClaimsDemo(c, request[SIM.suffix].toOptStr()) }
}
