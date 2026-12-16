package com.dynamicruntime.kdn.grantsdemo

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.content.DOCORDER
import com.dynamicruntime.common.content.MarkdownDocDef
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrCxtBase
import com.dynamicruntime.common.context.LiteCxt
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientJoinRole
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.traitDataTypeName
import com.dynamicruntime.common.gedra.report.RMETA
import com.dynamicruntime.common.gedra.report.RWF
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.gedra.report.ReportSource
import com.dynamicruntime.common.gedra.workflow.CTAK
import com.dynamicruntime.common.gedra.workflow.CtaKeywordCopy
import com.dynamicruntime.common.gedra.workflow.CTKF
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WfApprovalWords
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.home.HCARD
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.home.HomeCardLink
import com.dynamicruntime.common.home.homeCard
import com.dynamicruntime.common.home.menuItem
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.mail.MCOPY
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SLLA
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SchLayoutBuilder
import com.dynamicruntime.common.schema.layout
import com.dynamicruntime.common.simulation.SimulationReport
import com.dynamicruntime.common.simulation.Simulations
import com.dynamicruntime.common.simulation.simulationEndpoint
import com.dynamicruntime.common.test.SIM
import com.dynamicruntime.common.uiblock.UiRoute
import com.dynamicruntime.common.user.AFRAG
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.util.toOptStr

/*
 * The grants demo (issue #1799): a small community fund's grant program, in the fund's own words. It changes every piece
 * of copy a client is likely to reword -- each key whose copy note names where a person sees it -- and nothing else, so
 * it is the worked example of a client's wording, and the documentation in `docs/grants-demo/` shows it theme by theme.
 * `GrantsDemoDocsTest` holds the two to each other and to the notes: a key that gains a location fails it until the demo
 * rewords it and a page shows it, and a page that shows anything else fails it too.
 *
 * Its workflows are only what its words need something to name: a form to make, its core details, a step with a list,
 * and a review, whose last step commits the decision (issue #2007). An application's proposal, its kind of project and
 * the case for it, is there for its member site to ask and show (issue #2022). How a client's workflows are written is
 * the conference demo's subject, in `docs/demo-client/`.
 *
 * Joinable on a reference deployment, as an applicant or a reviewer, and never as an administrator: a visitor who joins
 * sees the fund's words, and cannot change them for everyone else. A visitor who wants to try rewording makes a client of
 * their own.
 *
 * Theme: #CUSTX.
 */

/** The demo's names: the client, its bundles, and what its pages and its test address. */
@Suppress("ConstPropertyName")
object GrantsDemo {
    const val client = "grantsdemo"
    const val simulationName = "grants-demo"

    /** The bundle holding the client itself, its traits, and its forms list's columns. */
    const val baseConfig = "base"
    const val workflowsConfig = "workflows"
    const val reportsConfig = "reports"

    // The words, one bundle per theme, each the subject of one page.
    const val siteWordsConfig = "siteWords"
    const val homeWordsConfig = "homeWords"
    const val formsWordsConfig = "formsWords"
    const val mailWordsConfig = "mailWords"

    /** The bundles holding the demo's words, in the order its pages show them. */
    val wordsConfigs = listOf(siteWordsConfig, homeWordsConfig, formsWordsConfig, mailWordsConfig)

    const val applyWorkflow = "apply"
    const val nameTask = "name"
    const val createSave = "create"

    /**
     * The core details workflow: everything an application holds, in one place, so each value can be found and seen. Only
     * the project and the amount are required there; the budget and the score are required by workflows of their own.
     */
    const val detailsWorkflow = "details"
    const val detailsTask = "application"
    const val saveDetails = "saveDetails"

    const val budgetWorkflow = "budget"
    const val listTask = "list"
    const val saveBudget = "saveBudget"

    const val reviewWorkflow = "review"
    const val scoreTask = "score"
    const val saveScore = "saveScore"

    /**
     * The review's last step (issue #2007): an approval task that commits the reviewer's decision, approved or denied, so
     * it is final and the applicant sees it. It approves that the decision stands, not the application.
     */
    const val commitTask = "commit"

    /** The fact the commit sets: the decision is final. It finishes the review. */
    const val decided = "decided"

    /** The fact a caller holding [reviewerLabel] has: who may read a score before its decision is committed. */
    const val isReviewer = "isReviewer"

    /** The group of the demo's own facts. */
    const val cfactGroup = "grantsDemo"

    /** The label a reviewer carries, which the review's task asks for. */
    const val reviewerLabel = "reviewer"

    const val applicantRole = "applicant"
    const val reviewerRole = "reviewer"

    const val request = "request"
    const val requestEntry = "RequestEntry"
    const val amount = "amount"

    /**
     * What the project is (issue #2022): its kind, where it is, about how many people it serves, and the applicant's case
     * for it. Starting an application asks for the kind and the case; the rest is the applicant's to add.
     */
    const val proposal = "proposal"
    const val proposalEntry = "ProposalEntry"
    const val projectType = "projectType"
    const val neighborhood = "neighborhood"
    const val serves = "serves"
    const val whyItMatters = "whyItMatters"

    /**
     * The kinds of project the fund pays for, as values and their labels. The member site draws each by its value (its
     * art has a drawing with the value as its id), and its own copy says what each covers.
     */
    val projectTypes: List<Pair<String, String>> = listOf(
        "garden" to "Gardens and green space",
        "art" to "Public art",
        "repair" to "Repair and reuse",
        "gathering" to "Gathering spaces",
        "learning" to "Youth and learning",
        "other" to "Something else",
    )

    /** Riverbend's neighborhoods, made up for the demo, as values and their labels. */
    val neighborhoods: List<Pair<String, String>> = listOf(
        "hollisFlats" to "Hollis Flats",
        "millLane" to "Mill Lane",
        "ferryPoint" to "Ferry Point",
        "upperWeir" to "Upper Weir",
        "coopersBend" to "Cooper's Bend",
        "oldOrchard" to "Old Orchard",
    )

    const val budget = "budget"
    const val budgetEntry = "BudgetEntry"
    const val lines = "lines"
    const val budgetLineType = "BudgetLine"

    const val scoreTrait = "score"
    const val scoreEntry = "ScoreEntry"
    const val scoreField = "score"
    const val notes = "notes"

    /** The fund's decision on the application, beside its score: [approved] or [denied]. */
    const val decisionField = "decision"
    const val approved = "approved"
    const val denied = "denied"

    const val applicationsReport = "applications"

    /** Where the documentation lives in the repository, and the prefix its pages take as doc ids. */
    const val docsDir = "docs/grants-demo"
    const val docIdPrefix = "grants-demo-"

    /**
     * The instance-config key that has the demo provisioned as the node starts, by [GrantsDemoBootService]. The
     * `reference` deployment flavor sets it, so a visitor there finds it to join.
     */
    const val provisionAtBootKey = "grantsDemoProvisionAtBoot"
}

/**
 * The demo's documentation: the opening page is listed on the Documents page, after the conference demo's; the pages it
 * leads to are linked from it. The build copies `docs/grants-demo/<name>.md` onto the classpath as
 * `grants-demo-<name>.md`, so the ids here follow the file names.
 */
fun grantsDemoDocs(): List<MarkdownDocDef> = listOf(
    grantsDemoDoc("README", "Grants demo", "A worked example of a client in its own words: every piece of copy a client is " +
        "likely to reword, reworded, theme by theme.", listed = true),
    grantsDemoDoc("site-name", "Grants demo: the site's name", "The wordmark in the app bar, and the title on the browser tab."),
    grantsDemoDoc("home-page", "Grants demo: the home page", "The home page's title and introduction."),
    grantsDemoDoc("process-words", "Grants demo: the words of the process", "What the forms list, a workflow's page, a form, " +
        "and a report call things."),
    grantsDemoDoc("mails", "Grants demo: the mails", "The mails the fund's people are sent, and how every mail closes and looks."),
    grantsDemoDoc("member-site", "Grants demo: the member site", "The applicants' own pages, in the fund's words, beside the application."),
)

private fun grantsDemoDoc(name: String, label: String, description: String, listed: Boolean = false) =
    MarkdownDocDef(
        GrantsDemo.docIdPrefix + name, label, "${GrantsDemo.docsDir}/$name.md", description, listed,
        order = if (listed) DOCORDER.grantsDemo else 0,
    )

/**
 * What the demo's description adds where a visitor can join it to reach its website (issue #2110): the home page's demo
 * card shows the description to a visitor signed in to `public`, whom the site is not shown to until they join.
 */
private const val grantsSiteNote =
    " It also has a website of its own, where its applicants apply: join the demo, then open the website from the demo's home page."

/** Whether [client] is the one the website belongs to, a fresh copy of the demo having none, and joining it leads there. */
private fun offersSite(cxt: KdrCxtBase, client: String): Boolean =
    client == GrantsDemo.client && cxt is KdrCxt && GrantsSite.isReachedByJoining(cxt)

/** The `base` bundle: the client, the traits its forms hold, and its forms list's columns. */
fun grantsDemoBase(cxt: KdrCxtBase = LiteCxt(), client: String = GrantsDemo.client): GedraConfig =
    gedraConfig(cxt, GrantsDemo.baseConfig, clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client,
                name = "Grants demo",
                // Shown to visitors on the home page's demo card and the Join page, so it says what the demo is.
                description = "A small community fund's grant program, in the fund's own words: its home page, its forms " +
                    "list, and its mails all speak the fund's language rather than the platform's." +
                    if (offersSite(cxt, client)) grantsSiteNote else "",
                usageType = ClientUsageType.demo,
                audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local, ENV.dev),
                includedTraits = listOf(GT.name),
                userLabels = listOf(GrantsDemo.reviewerLabel),
                userLabelNotes = mapOf(GrantsDemo.reviewerLabel to "Give this to the people who score applications."),
                // No administrator's role: a visitor sees the fund's words, and cannot change them for everyone else.
                joinRoles = listOf(
                    ClientJoinRole(
                        name = GrantsDemo.applicantRole,
                        label = "Applicant",
                        persona = PERSONA.member,
                        summary = "Apply for a grant, and see the forms list, the steps, and the mails in the fund's words.",
                    ),
                    ClientJoinRole(
                        name = GrantsDemo.reviewerRole,
                        label = "Reviewer",
                        // An editor: it sees every application, and administers nothing.
                        persona = PERSONA.editor,
                        userLabels = listOf(GrantsDemo.reviewerLabel),
                        summary = "Score the applications other visitors make.",
                        nameSuffix = "Reviewer",
                    ),
                ),
            ),
        )
        cfact(GrantsDemo.decided, GrantsDemo.cfactGroup, "True once a reviewer commits the decision on the application.",
            scope = CScope.engagement)
        cfact(
            GrantsDemo.isReviewer, GrantsDemo.cfactGroup, "True when the person holds the reviewer label.",
            userLabel = GrantsDemo.reviewerLabel, scope = CScope.caller,
        )

        trait(GrantsDemo.requestEntry, GrantsDemo.request, setOf(GedraDataType.formDoc), "What an application asks the fund for.") {
            title = "Request"
            property(GrantsDemo.amount, "The amount asked for, in whole dollars.", required = true) {
                title = "Amount requested (dollars)"
                type = SCT.integer
                minimum = 100
                maximum = 5000
            }
        }
        trait(
            GrantsDemo.proposalEntry, GrantsDemo.proposal, setOf(GedraDataType.formDoc),
            "What the project is, where, for whom, and why it matters.",
        ) {
            title = "Proposal"
            // None required here: starting an application requires the kind and the case, in its own layout, so the core
            // details workflow can save an application whatever it is missing.
            property(GrantsDemo.projectType, "The kind of project, one of those the fund pays for.") {
                title = "Kind of project"
                for ((value, label) in GrantsDemo.projectTypes) option(value, label)
            }
            property(GrantsDemo.neighborhood, "The neighborhood the project is in.") {
                title = "Neighborhood"
                for ((value, label) in GrantsDemo.neighborhoods) option(value, label)
            }
            property(GrantsDemo.serves, "About how many people the project serves.") {
                title = "People it serves"
                type = SCT.integer
                minimum = 1
            }
            property(GrantsDemo.whyItMatters, "The applicant's case: why the project matters, and to whom.") {
                title = "Why it matters"
                longText = true
            }
        }
        type(GrantsDemo.budgetLineType) {
            type = SCT.kObject
            property("item", "What the money pays for.", required = true) { title = "Item" }
            property("cost", "What it costs, in whole dollars.") {
                title = "Cost (dollars)"
                type = SCT.integer
            }
        }
        trait(GrantsDemo.budgetEntry, GrantsDemo.budget, setOf(GedraDataType.formDoc), "What the grant pays for.") {
            title = "Budget"
            property(GrantsDemo.lines, "One line per thing the grant pays for.") {
                title = "Budget lines"
                type = SCT.array
                items { ref(GrantsDemo.budgetLineType) }
            }
            // A line is an item and a cost, so the form edits the lines as a grid, a row each.
            layout(comment = "The budget lines are a grid: typed or pasted from a spreadsheet, a row each.") {
                field(GrantsDemo.lines, listAs = SLLA.grid)
            }
        }
        // The score is read by a reviewer, and by the applicant only once the decision is committed (issue #2078). Theme: #RDRUL.
        trait(
            GrantsDemo.scoreEntry, GrantsDemo.scoreTrait, setOf(GedraDataType.formDoc), "A reviewer's score of the application.",
            readWhen = "${GrantsDemo.isReviewer}|${GrantsDemo.decided}",
        ) {
            title = "Score"
            property(GrantsDemo.scoreField, "The score, from 1 to 5.") {
                title = "Score"
                type = SCT.integer
                minimum = 1
                maximum = 5
            }
            property(GrantsDemo.notes, "What the reviewer tells the applicant.") {
                title = "Notes for the applicant"
                longText = true
            }
            property(GrantsDemo.decisionField, "Whether the fund gives the grant: final once the review commits it.", required = true) {
                title = "Decision"
                option(GrantsDemo.approved, "Approved")
                option(GrantsDemo.denied, "Denied")
            }
        }

        traitUsage(GT.name, "Project", $$"${name}", substring = true)
        traitUsage(GrantsDemo.request, "Amount", $$"${amount}")
        traitUsage(GrantsDemo.proposal, "Kind", $$"${projectType}", columnId = GrantsDemo.projectType)
    }

/** The `workflows` bundle: making an application, its core details, its budget, and a reviewer's score. */
fun grantsDemoWorkflows(cxt: KdrCxtBase = LiteCxt(), client: String = GrantsDemo.client): GedraConfig =
    gedraConfig(cxt, GrantsDemo.workflowsConfig, clientNamespace(client), client) {
        workflow(GrantsDemo.applyWorkflow, WfEntry.creation) {
            label = "Start an application"
            alterType(
                "${clientNamespace(client)}.${traitDataTypeName(GrantsDemo.proposalEntry)}",
                mapOf(
                    SCH.layout to SchLayoutBuilder(null, comment = "An application starts with its kind and its case.")
                        .apply {
                            field(GrantsDemo.projectType, required = true)
                            field(GrantsDemo.whyItMatters, required = true)
                        }.build(),
                ),
            )
            task(GrantsDemo.nameTask, "Name your project") {
                trait(GT.name)
                trait(GrantsDemo.request)
                trait(GrantsDemo.proposal)
                save(GrantsDemo.createSave, "Create the application", WfSaveKind.create)
            }
        }
        workflow(GrantsDemo.detailsWorkflow, WfEntry.coreDetails) {
            comment = "Everything an application holds, in one place. Only the project and the amount are required here: " +
                "the budget and the score are required by the workflows that ask for them."
            label = "Your application"
            task(GrantsDemo.detailsTask, "The application") {
                comment = "The budget may be filled in here too. The score is the reviewer's: not shown until there is one, " +
                    "then read-only, and shown to the applicant only once the decision is committed."
                trait(GT.name)
                trait(GrantsDemo.request)
                trait(GrantsDemo.proposal)
                trait(GrantsDemo.budget, required = false)
                trait(GrantsDemo.scoreTrait, onlyWithValue = true)
                save(GrantsDemo.saveDetails, "Save", WfSaveKind.edit)
            }
        }
        workflow(GrantsDemo.budgetWorkflow, WfEntry.normal) {
            label = "Budget"
            alterType(
                "${clientNamespace(client)}.${traitDataTypeName(GrantsDemo.budgetEntry)}",
                mapOf(
                    SCH.layout to SchLayoutBuilder(null, comment = "A budget has at least one line, still as a grid.")
                        .apply { field(GrantsDemo.lines, required = true, listAs = SLLA.grid) }.build(),
                ),
            )
            task(GrantsDemo.listTask, "List what the grant pays for") {
                trait(GrantsDemo.budget)
                save(GrantsDemo.saveBudget, "Save the budget", WfSaveKind.edit)
            }
        }
        workflow(GrantsDemo.reviewWorkflow, WfEntry.normal) {
            label = "Review"
            // Its Begin is highlighted for a reviewer, who may act on its task.
            highlightStart = true
            task(GrantsDemo.scoreTask, "Score the application") {
                keyword(CTAK.review)
                trait(GrantsDemo.scoreTrait)
                save(GrantsDemo.saveScore, "Save the score", WfSaveKind.edit)
                function(userHasLabel { label = GrantsDemo.reviewerLabel })
                // A reviewer saves it while it is the step to do, so the decision cannot change under its commit.
                saveWhen("${WFC.reviewer},${WFC.isCta}")
            }
            task(GrantsDemo.commitTask, "Commit the decision") {
                comment = "Commits the decision, whichever it is: an approval of a denial is still a commit, so every word says so."
                approval(
                    GrantsDemo.decided,
                    prompt = "Read the score and the decision, then commit it. Once you do, the applicant sees the decision.",
                    button = "Commit the decision",
                    showTraits = listOf(GT.name, GrantsDemo.request, GrantsDemo.proposal, GrantsDemo.scoreTrait),
                    label = "Final decision",
                    waiting = "Awaiting the fund's decision",
                    words = WfApprovalWords(
                        confirm = "Commit this decision?",
                        confirmNote = "The applicant sees it once you do. Only an administrator can reverse it.",
                        unsaved = "Save or undo your changes before committing the decision.",
                        failed = "Couldn't commit the decision.",
                    ),
                )
                function(userHasLabel { label = GrantsDemo.reviewerLabel })
            }
            formFact(WSC.finished, GrantsDemo.decided)
            // With the score's save rule: once the score is saved, nobody changes it by any path but an administrator who
            // overrides the lock and says why.
            lock(GrantsDemo.scoreTrait, writableVia = GrantsDemo.scoreTask, overrideWhen = CFACTS.hasAdminLevel)
        }
    }

/** The `reports` bundle: the applications, with where each stands in its review. */
fun grantsDemoReports(cxt: KdrCxtBase = LiteCxt(), client: String = GrantsDemo.client): GedraConfig =
    gedraConfig(cxt, GrantsDemo.reportsConfig, clientNamespace(client), client) {
        val form = ReportSource.form.name
        report(GrantsDemo.applicationsReport, "Applications") {
            description = "Every application, with what it asks for and where its review stands."
            column("project", "Project", "$form.${GT.name}.${GT.nameField}")
            column("amount", "Amount requested", "$form.${GrantsDemo.request}.${GrantsDemo.amount}", rollup = ReportCombine.sum)
            column("kind", "Kind", "$form.${GrantsDemo.proposal}.${GrantsDemo.projectType}")
            column("neighborhood", "Neighborhood", "$form.${GrantsDemo.proposal}.${GrantsDemo.neighborhood}")
            column("status", "Status", "${ReportSource.meta.name}.${RMETA.formStatus}")
            column("review", "Review", "${ReportSource.workflow.name}.${GrantsDemo.reviewWorkflow}.${RWF.ctaKeyword}")
            column("score", "Score", "$form.${GrantsDemo.scoreTrait}.${GrantsDemo.scoreField}")
            column("decision", "Decision", "$form.${GrantsDemo.scoreTrait}.${GrantsDemo.decisionField}")
        }
    }

/** The `siteWords` bundle: what the fund calls its site, in the app bar and on the browser tab. */
fun grantsDemoSiteWords(cxt: KdrCxtBase = LiteCxt(), client: String = GrantsDemo.client): GedraConfig =
    gedraConfig(cxt, GrantsDemo.siteWordsConfig, clientNamespace(client), client) {
        fragmentOverlay(HFRAG.home) {
            namespace(HFRAG.homeNs) { key(HFRAG.brand, "Riverbend Fund") }
            namespace(HFRAG.siteNs) { key(HFRAG.title, "Riverbend Community Fund grants") }
        }
    }

/** The `homeWords` bundle: the home page's title, and its introduction. */
fun grantsDemoHomeWords(cxt: KdrCxtBase = LiteCxt(), client: String = GrantsDemo.client): GedraConfig =
    gedraConfig(cxt, GrantsDemo.homeWordsConfig, clientNamespace(client), client) {
        fragmentOverlay(HFRAG.home) {
            namespace(HFRAG.homeNs) {
                key(HFRAG.title, "Riverbend Community Fund")
                key(
                    HFRAG.intro,
                    "The **Riverbend Community Fund** gives small grants to neighborhood projects: a garden, a mural, a " +
                        "repair café. Ask for up to $5,000, say what it pays for, and the fund's reviewers score your " +
                        "application.\n\n" +
                        "To apply, open **My applications** from the menu and choose **Create an application**. Each " +
                        "application then shows its next step to **Begin**. Reviewers find the applications waiting for " +
                        "them under **To score**.",
                )
            }
        }
    }

/** The `formsWords` bundle: what the forms list, a workflow's page, a form, and a report call things. */
fun grantsDemoFormsWords(cxt: KdrCxtBase = LiteCxt(), client: String = GrantsDemo.client): GedraConfig =
    gedraConfig(cxt, GrantsDemo.formsWordsConfig, clientNamespace(client), client) {
        // What the fund calls a form (issue #1940): an application, in the menu's items that open the forms list, which
        // its heading follows, and in the three words every sentence of the app's about a form follows.
        uiBlockOverlay(HMENU.block) {
            items(HFLD.menu) {
                menuItem(HMENU.forms, label = "My applications")
                menuItem(HMENU.clientForms, label = "Applications")
            }
        }
        // And in Home's two cards that name forms, which are data as the menu is.
        uiBlockOverlay(HCARD.block) {
            items(HCARD.cards) {
                homeCard(HCARD.waiting, text = "Applications with a step that is yours to take.")
                homeCard(
                    HCARD.edit, "The fund's applications",
                    "You see and work on every application to the fund, and see who its people are.",
                    jumpLabel = "The fund's applications",
                    links = listOf(
                        HomeCardLink("Applications", UiRoute(HMENU.pageForms)),
                        HomeCardLink("Users", UiRoute(HMENU.pageUsers)),
                    ),
                )
            }
        }
        fragmentOverlay(HFRAG.home) {
            namespace(HFRAG.formsNs) {
                key(HFRAG.formWord, "application")
                key(HFRAG.formsWord, "applications")
                key(HFRAG.aFormWord, "an application")
                key(HFRAG.noWorkflows, "No steps yet")
                key(HFRAG.waitingToggle, "Needs you")
                key(
                    HFRAG.explanation,
                    "Each row is one **application**: a request for a grant, and everything entered for it. **Contains** " +
                        "lists its parts.\n\n" +
                        "An application goes through **steps**: its budget, and a reviewer's score. Each is something " +
                        "somebody does, and the column beside the application shows where it stands in each.",
                )
            }
            namespace(HFRAG.workflowCellNs) {
                key(HFRAG.wcStart, "Begin")
                key(HFRAG.wcContinue, "Pick up")
                key(HFRAG.wcWaiting, "Waiting its turn")
                key(HFRAG.wcWaitingOnOwner, "With the applicant")
                key(HFRAG.wcWaitingOnOthers, "With someone else")
                key(HFRAG.wcWaitingOnPerson, $$"With ${name}")
                key(HFRAG.wcAssignedToYou, "Given to you")
                key(HFRAG.wcUnassigned, "Not yet claimed")
                key(HFRAG.wcWaitingForApproval, "Awaiting the fund's decision")
                key(HFRAG.wcYourTurnGroup, "Yours to do")
                key(HFRAG.wcAvailableGroup, "Ready to begin")
                key(HFRAG.wcWaitingGroup, "With others")
                key(HFRAG.wcFinishedGroup, "Done")
                key(HFRAG.wcYourTurnCount, $$"${n} yours to do")
                key(HFRAG.wcAvailableCount, $$"${n} ready to begin")
                key(HFRAG.wcWaitingCount, $$"${n} with others")
                key(HFRAG.wcFinishedCount, $$"${n} done")
                key(HFRAG.wcNotStarted, "This application has not begun this step. Begin it to work on it.")
            }
            namespace(HFRAG.formEntriesNs) { key(HFRAG.formEntryLabel, $$"Line ${n}") }
            namespace(HFRAG.ftypeNs) {
                key(HFRAG.ftypeSettles, $$"Once saved, this application stays ${type}, and its kind can't be changed.")
                key(HFRAG.ftypeSettled, "This application's kind was fixed when it was saved, and can't be changed.")
            }
            namespace(CtaKeywordCopy.homeNamespace(CTAK.review)) {
                key(CTKF.verb, "Score")
                key(CTKF.filterLabel, "Needs a score")
                key(CTKF.columnHeader, "To score")
                key(CTKF.reportLabel, "Needs a score")
                key(CTKF.statusText, "Needs a Score")
            }
        }
    }

/** The `mailWords` bundle: the mails the fund's people are sent, and how every mail closes and looks. */
fun grantsDemoMailWords(cxt: KdrCxtBase = LiteCxt(), client: String = GrantsDemo.client): GedraConfig =
    gedraConfig(cxt, GrantsDemo.mailWordsConfig, clientNamespace(client), client) {
        fragmentOverlay(AFRAG.mail) {
            namespace(MCOPY.common) {
                key(MCOPY.fromName, "Riverbend Community Fund")
                // The closing lines centered (issue #1800), as many mails' are: a fenced div each, since each is its own key.
                key(MCOPY.footer, "::: {.center}\nFrom the grants team at the Riverbend Community Fund.\n:::")
                key(MCOPY.sentFrom, $$"::: {.center}\nSent from the fund's grant site, ${siteHost}.\n:::")
                key(MCOPY.htmlStyle, "font-family: Georgia, serif; font-size: 16px; line-height: 1.6; color: #1f3b2d;")
                key(
                    MCOPY.panelStyle,
                    "background-color: #eef5f0; border: 1px solid #c9dccf; border-radius: 6px; padding: 4px 16px; margin: 16px 0;",
                )
                key(MCOPY.accentStyle, "color: #2e7d4f; font-weight: bold;")
                key(MCOPY.mutedStyle, "color: #6b7c72;")
            }
            namespace(MCOPY.verifyCode) {
                key(MCOPY.subject, "Your Riverbend sign-in code")
                key(
                    MCOPY.body,
                    $$"Your verification code is:\n\n[${code}]{.code}\n\n" +
                        "Enter it on the Riverbend grant site to sign in. It expires in fifteen minutes.\n\n" +
                        "[If you did not ask to sign in, you can ignore this mail.]{.muted}",
                )
            }
            namespace(MCOPY.verifyCodePassword) {
                key(MCOPY.subject, "Your Riverbend password code")
                key(
                    MCOPY.body,
                    $$"Your verification code is:\n\n[${code}]{.code}\n\n" +
                        "Enter it to set or change your password for the Riverbend grant site. It expires in fifteen minutes.",
                )
            }
            namespace(MCOPY.invitation) {
                key(MCOPY.subject, "Your account with the Riverbend Community Fund")
                key(
                    MCOPY.body,
                    $$"The Riverbend Community Fund has made you an account on its grant site, for [${address}]{.value}, as " +
                        $$"[${personaLabel}]{.value}.\n\n" +
                        $$"Accept it and sign in here: ${url}\n\n" +
                        "[The link expires in seven days.]{.accent}\n\n" +
                        "::: {.panel}\n" +
                        "If the link does not work for you, go to the login page, choose \"Claim an account created for " +
                        "you\", and enter:\n\n" +
                        $$"- Email: [${address}]{.value}\n" +
                        $$"- Client ID: [${client}]{.value}\n" +
                        $$"- Persona: [${personaLabel}]{.value}\n\n" +
                        $$"A code will then be sent to [${address}]{.value}.\n" +
                        ":::",
                )
            }
            namespace(MCOPY.signInReminder) {
                key(MCOPY.subject, "Signing in to the Riverbend grant site")
                key(
                    MCOPY.body,
                    $$"You have an account for [${address}]{.value} on the Riverbend Community Fund's grant site, as " +
                        $$"[${personaLabel}]{.value}.\n\n" +
                        $$"Sign in here: ${url}\n\n" +
                        "Use this address, with your password if you set one, or a code sent to it.",
                )
            }
            namespace(MCOPY.claimCode) {
                key(MCOPY.subject, "Claiming your Riverbend account")
                key(
                    MCOPY.body,
                    $$"Your verification code for claiming the account [${address}]{.value} at the Riverbend Community Fund " +
                        $$"as [${personaLabel}]{.value} is:\n\n[${code}]{.code}\n\n" +
                        "Enter it on the page where you asked for it. It expires in fifteen minutes.",
                )
            }
            namespace(MCOPY.claimNoMatchInClient) {
                key(MCOPY.subject, "Claiming your Riverbend account")
                key(
                    MCOPY.body,
                    "We could not find a Riverbend account matching what was entered on the claim page:\n\n" +
                        $$"- Email: [${address}]{.value}\n" +
                        $$"- Client ID: [${client}]{.value}\n" +
                        $$"- Persona: [${personaLabel}]{.value}\n\n" +
                        "This address does have an account with the fund. Check the persona (and persona suffix) against " +
                        "what your invitation gave you.",
                )
            }
        }
    }

/** Every bundle of the demo, in the order they are written: the client first, since the others need it to exist. */
fun grantsDemoConfigs(cxt: KdrCxtBase = LiteCxt(), client: String = GrantsDemo.client): List<GedraConfig> =
    listOf(
        grantsDemoBase(cxt, client), grantsDemoWorkflows(cxt, client), grantsDemoReports(cxt, client),
        grantsDemoSiteWords(cxt, client), grantsDemoHomeWords(cxt, client), grantsDemoFormsWords(cxt, client),
        grantsDemoMailWords(cxt, client),
    )

/**
 * Provisions the demo: its bundles written, published, and made live on every node together, then an applicant, a reviewer, and
 * the fund's administrator to sign in as. [suffix] makes a fresh copy, `grantsdemo<suffix>` (see [SIM.suffix]). A rerun
 * rewrites the demo's configuration and keeps its users and forms. With [skipUnchanged], as every start of a reference
 * deployment provisions it, a bundle already published as it is written is left alone, adding no revision.
 */
fun provisionGrantsDemo(cxt: KdrCxt, suffix: String? = null, skipUnchanged: Boolean = false): SimulationReport {
    val client = GrantsDemo.client + Simulations.checkedSuffix(suffix)
    val configs = GedraConfigService.get(cxt)
    val bound = cxt.mkSubContext("grantsDemo", client)
    val changed = grantsDemoConfigs(cxt, client).filterNot { skipUnchanged && configs.publishedAsIs(bound, it) }
    Simulations.provisionConfigs(cxt, changed)
    val admin = Simulations.provisionUser(cxt, "fund@$client.example", client, ROLE.admin, name = "Morgan Manager")
    val applicant = Simulations.provisionUser(cxt, "applicant@$client.example", client, ROLE.user, name = "Avery Applicant")
    val editor = listOf(ROLE.editor)
    val reviewer = Simulations.provisionUser(
        cxt, "reviewer@$client.example", client, ROLE.user, name = "Robin Reviewer", capabilities = editor,
    )
    Simulations.setLabels(cxt, reviewer, listOf(GrantsDemo.reviewerLabel))
    return SimulationReport(
        clients = listOf(client),
        users = listOf(
            Simulations.reported(applicant, ROLE.user, "an applicant -- makes applications"),
            Simulations.reported(reviewer, ROLE.user, "a reviewer -- an editor carrying the 'reviewer' label, who scores them", editor),
            Simulations.reported(admin, ROLE.admin, "the fund's administrator -- rewords the client, and invites people"),
        ),
        startPage = "page=${HMENU.pageForms}",
        summary = "Client '$client' is ready. Sign in as the applicant to apply, in the fund's words.",
    )
}

/** The demo's simulation, in `kdn`'s own module: a test instance offers it beside `common`'s. */
fun grantsDemoSimulationSchema(cxt: KdrCxt): SchModule = schemaModule(cxt, "kdr.grantsdemo") {
    simulationEndpoint(
        GrantsDemo.simulationName,
        "Provisions the grants demo -- the client the documentation in docs/grants-demo walks through, which rewords every " +
            "piece of copy a client is likely to reword -- and an applicant, a reviewer and an administrator to sign in as. " +
            "Give a suffix for a fresh copy (grantsdemo2). A rerun rewrites that client's configuration; its users and " +
            "forms stay.",
        inputFields = {
            field(SIM.suffix, "Appended to the client id for a fresh copy; lowercase letters and digits. Absent, the demo client itself.")
        },
    ) { c, request -> provisionGrantsDemo(c, request[SIM.suffix].toOptStr()) }
}
