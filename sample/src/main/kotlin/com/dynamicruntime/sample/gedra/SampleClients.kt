package com.dynamicruntime.sample.gedra

import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.CustomerDef
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.UsageKind
import com.dynamicruntime.common.cfact.CFACT
import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.home.HACT
import com.dynamicruntime.common.home.HCARD
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.mail.MCOPY
import com.dynamicruntime.common.user.AFRAG
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.home.homeMenuOrderAfter
import com.dynamicruntime.common.home.menuItem
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.report.RENV
import com.dynamicruntime.common.gedra.report.RMETA
import com.dynamicruntime.common.gedra.report.RPT
import com.dynamicruntime.common.gedra.report.RUSR
import com.dynamicruntime.common.gedra.report.RWF
import com.dynamicruntime.common.gedra.report.ReportChartKind
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.gedra.report.ReportSource
import com.dynamicruntime.common.gedra.workflow.PFO
import com.dynamicruntime.common.gedra.workflow.CDF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.CTAK
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.computeCFactsFromData
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.gedra.workflow.prefillFromOwner
import com.dynamicruntime.common.gedra.traitDataTypeName
import com.dynamicruntime.common.schema.LAYSTR
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SLDM
import com.dynamicruntime.common.schema.layout
import com.dynamicruntime.common.uiblock.UIB
import com.dynamicruntime.common.uiblock.UiCall
import com.dynamicruntime.common.gedra.ClientJoinRole
import com.dynamicruntime.common.user.PERSONA

/**
 * The sample fragment file and the keys it carries (issue #456) -- named rather than written as literals
 * because four different layers refer to them, and a typo in any one of them is a key that silently never wins.
 */
@Suppress("ConstPropertyName")
object SF {
    /** The fragment file every sample layer contributes to. */
    const val content = "sampleContent"

    const val welcome = "welcome"
    const val footer = "footer"
    const val title = "title"
    const val intro = "intro"
    const val support = "support"
    const val copyright = "copyright"

    /**
     * Acme's workflow copy: a **backend** fragment file (issue #533), pulled by its creation workflow's labels
     * and never served. Shipped by the component, since client-declared base files are deferred.
     */
    const val acmeWf = "acmeWf"

    /**
     * Layout-copy help: a **backend** fragment file (issue #605), pulled by a `g-layout`'s `description` with
     * `%{@t("questionnaire.topicHelp")}` and resolved server-side at delivery. Never served.
     */
    const val formHelp = "sampleFormHelp"

    /**
     * An image the sample component ships (issue #1339): a site visit's three steps, which acme's site-visits page
     * ([siteVisitsPage]) shows as `![...](img:sample:siteVisitFlow)`. Read from `component-images/` on the classpath.
     */
    const val siteVisitFlow = "sample:siteVisitFlow"

    /**
     * Acme's own page (issue #1796): a key of the home file's page documents, at `/wa/page/siteVisits`, which its menu
     * opens and its home page links.
     */
    const val siteVisitsPage = "siteVisits"

    /** The feed on [siteVisitsPage] (issue #2093): acme's planned site visits ([plannedVisitsFeed]). */
    const val plannedVisits = "sample:plannedVisits"

    /** The file [siteVisitFlow] is read from. */
    const val siteVisitFlowFile = "site-visit-flow.svg"

    /**
     * The questionnaire's and the expense report's icons (issue #1534): one text line high, floated at the left of each
     * trait's introduction on a workflow form, as `![...](img:sample:questionnaireIcon){.float-left .icon width=20}`.
     */
    const val questionnaireIcon = "sample:questionnaireIcon"
    const val questionnaireIconFile = "questionnaire-icon.svg"
    const val expenseIcon = "sample:expenseIcon"
    const val expenseIconFile = "expense-icon.svg"

    /**
     * Acme's web resources package (issue #1301): its favicon and brand mark, made for it in October 2026 -- a bold
     * geometric "A" that is also a peak. Read from `web-resources/acme/` on the classpath, and named by acme's
     * definition, so a fresh deployment shows them with nothing uploaded.
     */
    const val acmeWeb = "sample:acme"
}

/** The sample workflows' ids (issue #533): one creation workflow per client, under one shared name. */
@Suppress("ConstPropertyName")
object SW {
    /** Both clients' creation workflow -- the same id in two scopes, which is what per-client registries are for. */
    const val createForm = "createForm"
    const val identify = "identify"
    const val create = "create"

    /**
     * Acme's core details workflow (issue #656): the owner revisits the same form data outside creation. Two tasks, to
     * exercise the core details workflow's multi-task allowance (creation is capped at one) and the task list. Its
     * labels come from the same `acmeWf` backend fragment file the creation workflow uses.
     *
     * `details` is the review task -- both of the creation workflow's traits in one panel, mirroring
     * `createForm` (issue #710); `profile` is the supplied-defaults demo (issue #711), a `userInfo` trait
     * prefilled from the form owner.
     */
    const val reviewForm = "reviewForm"
    const val details = "details"
    const val profile = "profile"
    const val saveDetails = "saveDetails"
    const val saveProfile = "saveProfile"

    /**
     * Acme's **normal** workflow (issue #794) -- many-per-form and chosen rather than automatic, unlike the
     * one-per-form creation and core details workflow. It is what the per-workflow state is computed against: a form in
     * acme carries a `workflowState` entry for it, and can be engaged with it. The sample's fullest workflow: it has
     * eligibility tests (#783), its own cfact and a form-fact rule (#784), a record task then an approval task (#785,
     * #787) -- so not the fixture to reach for when a plain normal workflow is wanted.
     */
    const val auditReview = "auditReview"
    const val recordAudit = "recordAudit"
    const val saveAudit = "saveAudit"

    /** `auditReview`'s approval task (issue #787). */
    const val approveAudit = "approveAudit"

    /**
     * `auditReview`'s eligibility test ids (issue #783): the core details are complete, and its entries are valid. The
     * first explains itself from the `acmeWf` fragment file, the second with literal text, so both paths show.
     */
    const val coreDetailsDone = "coreDetailsDone"
    const val coreDetailsClean = "coreDetailsClean"

    /**
     * An eligibility test on both acme normal workflows (issue #784 review): not while a review is pending. It
     * reads `needsReview`, which `auditReview` itself emits -- so it shows both halves of the rule that a
     * workflow is gated by its *peers'* singletons and never its own.
     */
    const val noOpenReview = "noOpenReview"

    /**
     * Acme's second normal workflow (issue #784): a follow-up visit that waits for any pending review. Exists so
     * one workflow's singleton can be seen gating another.
     */
    const val siteFollowUp = "siteFollowUp"
    const val confirmContact = "confirmContact"
    const val saveContact = "saveContact"
    const val recordFollowUp = "recordFollowUp"
    const val saveFollowUp = "saveFollowUp"
}

/** The sample UiBlock and the keys inside it (issue #457). */
@Suppress("ConstPropertyName")
object SB {
    /** The block the sample registers. */
    const val nav = "sampleNav"

    const val title = "title"
    const val items = "items"

    /** The primary key its items merge by -- what makes an overlay's item *the same item*. */
    const val id = "id"
    const val label = "label"

    const val overview = "overview"
    const val users = "users"
    const val perimeter = "perimeter"
    const val retired = "retired"

    /** Acme's own item, added by overlay rather than present in the base. */
    const val siteAudits = "siteAudits"
}

/** The sample clients' own names (issue #379). */
@Suppress("ConstPropertyName")
object SC {
    /** A client that narrows what it took and adds one thing of its own. */
    const val acme = "acme"

    /** A client that takes everything global offers and builds beside it. */
    const val globex = "globex"

    // Acme's own trait, in its own namespace, which no other client can see.
    const val acmeNamespace = "client.acme"
    const val siteAudit = "acmeSiteAudit"
    const val siteAuditEntry = "SiteAuditEntry"
    const val auditor = "auditor"
    const val findings = "findings"

    /**
     * The site follow-up's own trait (issue #856): what a follow-up visit recorded -- kept apart from the audit, so
     * following up can never rewrite an audit a reviewer recorded and approved.
     */
    const val siteFollowUpTrait = "acmeSiteFollowUp"
    const val siteFollowUpEntry = "SiteFollowUpEntry"
    const val followUpBy = "followUpBy"
    const val followUpOutcome = "outcome"

    /** The [findings] value that means the audit is still open (issue #784) -- what sets [underAudit]. */
    const val findingsOpen = "open"

    // The supplied-defaults demo trait (issue #711): the owner's name and email, both prefilled from the form
    // owner, presented by their `defaultMode` -- name filled, email offered.
    const val userInfo = "userInfo"
    const val userInfoEntry = "UserInfoData"
    const val userName = "name"
    const val userEmail = "email"

    /**
     * A cfact acme declares (issue #455) -- the ordinary shape of a client declaration, since a client's config
     * is data and cannot carry the Kotlin that would decide it. Produced, since issue #784, by the audit review's
     * `cfactCalc` from the audit's findings: data-driven, which is how a client's own cfact gets a producer.
     */
    const val underAudit = "acmeUnderAudit"

    /** The cfact an approved audit review emits (issue #787) -- acme's own, declared beside [underAudit]. */
    const val auditApproved = "acmeAuditApproved"

    /** The user labels acme suggests (issue #786); the first is the one its audit review tests for. */
    const val reviewerLabel = "reviewer"
    const val siteLeadLabel = "siteLead"

    /** The friendly label [underAudit] presents under. */
    const val auditGroup = "Site audits"

    /**
     * The sample reports (issue #981): acme's over its audits, expense reports and audit review, and globex's over the
     * keyed `yearly` trait -- between them every source a report path reads, and a keyed trait read several ways.
     */
    const val auditOverview = "auditOverview"
    const val yearlyNotes = "yearlyNotes"

    /** The aggregation example: expense reports grouped by year -- counted, their totals and items summed, prices averaged. */
    const val expensesByYear = "expensesByYear"

    /** The straight-up example: one row per form, nothing grouped or rolled up. */
    const val formRoster = "formRoster"

    // Globex extends a global type rather than altering it: a new name, constraining nothing.
    const val globexNamespace = "client.globex"
    const val richAddress = "RichAddress"
    const val what3words = "what3words"

    /** The countries acme operates in -- a subset of what the global schema admits. */
    val acmeCountries: List<String> = listOf("gb", "ie")

    /** The topics acme's questionnaire offers, where the global one offers free text. */
    val acmeTopics: List<String> = listOf("delivery", "billing")
}

/**
 * The clients the `sample` module defines (issue #379).
 *
 * Between them, they exercise everything a client may do to schema, which is the point of having two rather
 * than one: the interesting cases are the ones where two clients disagree about the same type, and a single
 * client cannot show that.
 *
 * | | acme | globex |
 * |---|---|---|
 * | takes | two global traits, named | everything, via `#allGlobal` |
 * | alters a trait | yes -- `questionnaire`'s data | no |
 * | alters an interior type | yes -- `SiteAddress` | no |
 * | extends | no | yes -- `RichAddress` |
 * | declares its own trait | yes -- `acmeSiteAudit` | no |
 * | omits a global trait | yes -- `managerApproval` | no |
 * | has a Shadow Sandbox | yes -- so published-only (#994) | no -- edits go live at once |
 *
 * Both are `dev` and `customer`, which is what lets them take a functional group at all: `#allGlobal` is
 * refused only to a `customer` client in `production`.
 *
 * Beside them, a template a client may start from ([templateClient]), used by no one directly.
 */
fun sampleClients(cxt: KdrCxt): List<GedraConfig> = listOf(acmeClient(cxt), globexClient(cxt), templateClient(cxt))

/**
 * A client that narrows what it took.
 *
 * **It omits `managerApproval`**, and what that does is worth being exact about: excluding a trait does not
 * stop acme's users storing one, it stops it being *validated*. An entry carrying an unsupported trait lands
 * on the union's open default branch and is kept as supplied -- which is #301's answer to meeting a trait a
 * reader does not know, reached from the other end. `includedTraits` is a statement about forms and
 * validation, never a prohibition.
 */
private fun acmeClient(cxt: KdrCxt): GedraConfig =
    gedraConfig(cxt, "${SC.acme}Client", SC.acmeNamespace, SC.acme) {
        // Its own customer (issue #1107), whose root it is: the clients acme's people make are `acme_<name>`.
        defineCustomer(CustomerDef(customerId = SC.acme, name = "Acme Corporation", rootClientId = SC.acme))
        defineClient(
            ClientDef(
                clientId = SC.acme,
                name = "Acme",
                // Shown to visitors on a reference deployment's demo card and Join page (issue #1686), so it says what Acme is to
                // them; what it demonstrates to a developer is in this file's KDoc.
                description = "A sample company, set up as a business customer would be, with its own forms, reports, and a " +
                    "sandbox for trying changes.",
                usageType = ClientUsageType.dev,
                audience = ClientAudience.customer,
                enabledEnvironments = setOf(ENV.unit, ENV.local, ENV.dev),
                // Named one at a time rather than by group, which is what leaves `managerApproval` out.
                // `siteVisit` is here so the interior alteration below has something to reach it through.
                includedTraits = listOf(ST.expenseReport, ST.questionnaire, ST.siteVisit),
                // Opt in to the demo state derivation (issue #599): on a test instance, acme's forms get
                // `traitPresenceByYear` computed on create. A test-only behavior toggle, not a schema variant.
                testFeatures = setOf(ST.captureTraitPresenceByYear),
                // The user labels acme suggests (issue #786): what the admin console's label editor offers, and
                // what a workflow function naming a label is checked against. Suggestions -- any label may be set.
                userLabels = listOf(SC.reviewerLabel, SC.siteLeadLabel),
                userLabelNotes = mapOf(
                    SC.reviewerLabel to "Give this to whoever checks submitted site audits.",
                    SC.siteLeadLabel to "Give this to the person who runs a site and records its follow-ups.",
                ),
                // A Shadow Sandbox (issue #994), so the sample's showpiece client demonstrates one: `acme:sandbox`
                // runs acme's latest configuration, published or not, where an administrator previews a change
                // before publishing it. Asking for one makes acme published-only (#930), so the copy and menu
                // editors save drafts for it; globex keeps the live-at-once path.
                sandbox = true,
                customerId = SC.acme,
                // Its favicon and brand mark (issue #1301), shipped with the sample; an upload on the Clients page
                // stands in front of either, and removing it brings the package's back.
                webResourcesId = SF.acmeWeb,
                // A visitor to a reference deployment may join acme as an administrator (issue #1248), to look around
                // a client from its administrator's side: its users, its configuration, its sandbox.
                joinRoles = listOf(
                    ClientJoinRole(
                        name = PERSONA.admin,
                        label = "Administrator",
                        persona = PERSONA.admin,
                        summary = "Manage Acme: its users, its copy and menu, its forms and reports, and its sandbox.",
                    ),
                ),
            ),
        )

        // --- altering a trait ---------------------------------------------------------------------------
        //
        // Reached through the trait's **data** type, which is a type of its own since #379 -- an overlay
        // reaches a type's keys and its property set and stops, so the generated entry envelope around it is
        // neither restated nor at risk of being dropped.
        //
        // Two of the three narrowings at once: a choice list applied to a field that offered none, and a
        // property (`notes`) left out. Every property acme keeps is named, because mentioning keys *is* how
        // the set is reduced; `keepProperty` says "as it already is" so that keeping one is not restating it.
        type("${ST.namespace}.${traitDataTypeName(ST.questionnaireEntry)}") {
            property(ST.topic, "What this questionnaire is about.") {
                for (t in SC.acmeTopics) option(t)
            }
            keepProperty(ST.hasIssue)
            keepProperty(ST.explanation)
        }

        // --- altering an interior type ------------------------------------------------------------------
        //
        // The case that cannot be faked with namespacing. Nothing about `SiteVisitEntry` is edited, and it
        // does not know: its `$ref` names `SiteAddress`, and for acme that name resolves here.
        type("${ST.namespace}.${ST.siteAddress}") {
            type = SCT.kObject
            description = "Where a visit happened."
            property(ST.country, "Country the site is in.", required = true) {
                for (c in SC.acmeCountries) option(c)
            }
            property(ST.postcode, "Postal code, as written locally.")
        }

        // --- copy of its own ----------------------------------------------------------------------------
        //
        // Applied after every component layer, so acme's wording wins over both the base and the sample's own
        // overlay -- a client is the most specific thing with an opinion. It names two keys and says nothing
        // about the rest of the file, which keep whatever the layers underneath say.
        fragmentOverlay(SF.content) {
            namespace(SF.welcome) {
                key(SF.title, "Welcome to Acme")
                key(SF.support, "Acme site services will help.")
            }
        }

        // --- copy of the real UI ------------------------------------------------------------------------
        //
        // The shell's own wordmark, not a fixture: an acme user sees "ACME KDR" where everybody else sees
        // "KDR", in the app bar and in the home hero, and no frontend code knows acme exists.
        //
        // The namespace and key are literals here and in `Home.kt`/`AppBar.kt`, which is the tension
        // `vocabulary-code-vs-data.md` is about -- and the reason the orphan check earns its place: a typo in
        // either of these fails the boot with "overlay keys no base declares" rather than quietly leaving
        // acme reading the default.
        fragmentOverlay(HFRAG.home) {
            namespace("home") {
                key("brand", "ACME KDR")
                // Its home page's own title and introduction (issue #1692): what Acme is and where its administrator
                // starts, in place of the deployment's, which say what the site is.
                key(HFRAG.title, "Acme")
                key(
                    HFRAG.intro,
                    "**Acme** is a sample company, set up as a business customer would be. Its people file expense reports, " +
                        "which go through a review and an audit, and its reports sum them up. You joined as its " +
                        "administrator, so all of it is yours to look at and change.\n\n" +
                        "Open **Forms** from the menu, and choose **Create a form** to file an expense report. **My client**, " +
                        "on the **Your client** card on this page, holds Acme's configuration: a change you make there is a " +
                        "draft, which you try in Acme's sandbox before you publish it.\n\n" +
                        // Its own page (issue #1796), which its menu opens too.
                        "Every site visit goes the same way: [How a site visit goes](/wa/page/${SF.siteVisitsPage}).",
                )
            }
            // A page of its own (issue #1796): a key of the home file's page documents, which a client adds, drawn at
            // `/wa/page/siteVisits` by the renderer that draws Home. Its title is literal, since a client's page adds no
            // key but its document; its image is one the sample component ships (issue #1339), the same for every
            // client that names it. Its cards block draws the Your client card, which only an administrator is sent.
            namespace(HFRAG.pageNs) {
                key(
                    SF.siteVisitsPage,
                    "```kdr-ui\n{\"id\": \"title\", \"widget\": \"pageTitle\", \"text\": \"How a site visit goes\"}\n```\n" +
                        "Every site visit at Acme goes the same way: someone asks for one, an auditor makes it, and a " +
                        "report records what was found.\n\n" +
                        "![How a site visit flows: request, visit, report](img:${SF.siteVisitFlow})\n\n" +
                        "The **Audit review** and **Site follow-up** workflows carry each visit through; open **Workflows** " +
                        "from the menu to see where each one stands.\n" +
                        // A list the sample component supplies (issue #2093), drawn for whoever is signed in to acme.
                        "```kdr-ui\n{\"id\": \"planned\", \"widget\": \"feed\", \"source\": \"${SF.plannedVisits}\", " +
                        "\"emptyText\": \"No visits are planned.\"}\n```\n" +
                        "```kdr-ui\n{\"id\": \"yourClient\", \"widget\": \"cardsBlock\", \"block\": \"${HCARD.block}\", " +
                        "\"ids\": [\"${HCARD.administer}\"]}\n```",
                )
            }
            // What a form with no workflows shows in the forms list's workflow column (issue #791).
            namespace(HFRAG.formsNs) {
                key(HFRAG.noWorkflows, "No workflows available.")
            }
        }

        // The mails too (issue #773): every mail about an acme user -- a code, an invitation, a claim answer
        // -- is signed by acme, because the footer is shared by every mail and the copy is rendered for the
        // client of the user the mail is about, whoever sent it. One key; the bodies stay as shipped.
        fragmentOverlay(AFRAG.mail) {
            namespace(MCOPY.common) {
                key(MCOPY.footer, "Sent on behalf of Acme. Acme site services will help if something looks wrong.")
            }
        }

        // --- an interface of its own --------------------------------------------------------------------
        //
        // Acme renames one item and adds one of its own. The renamed item is matched by the base's primary
        // key, so it changes that item rather than becoming a second; the added one states its own
        // displayOrder, because only acme knows where it belongs. Nothing else in the block is mentioned.
        uiBlockOverlay(SB.nav) {
            items(SB.items) {
                item { set(SB.id, SB.overview); set(SB.label, "Acme overview") }
                item { set(SB.id, SB.siteAudits); set(SB.label, "Site audits"); set(UIB.displayOrder, 150) }
            }
        }

        // --- suppressing a shared menu item (issue #488) ------------------------------------------------
        //
        // Acme hides the "Client facts" entry from the *home* menu, though every other qualifying caller keeps
        // it: the overlay names the item by its id and sets its condition to `#never`, the documented way an
        // overlay turns an item off without the merge having to learn to delete an element. The endpoint stays
        // reachable -- this is presentation, not permission -- so an acme operator who navigates to it directly
        // still sees the page; only the menu offer is withdrawn.
        uiBlockOverlay(HMENU.block) {
            items(HFLD.menu) {
                menuItem(HMENU.cfactReference, cfactExpression = CFACT.neverName)
                // ...and turns one on (issue #792): the workflow pages are off in the base menu, and acme, whose users
                // work in its audit review and site follow-up, offers them to anyone signed in to the app.
                menuItem(HMENU.workflows, cfactExpression = "${CFACTS.loggedIn},${CFACTS.app}")
                // ...and adds its own page (issue #1796), opened in the app by its id, just after Workflows.
                menuItem(
                    SF.siteVisitsPage, "How a site visit goes", UiCall(HACT.openPage, listOf(SF.siteVisitsPage)),
                    cfactExpression = "${CFACTS.loggedIn},${CFACTS.app}",
                    displayOrder = homeMenuOrderAfter(HMENU.workflows),
                )
            }
        }

        // --- a cfact of its own -------------------------------------------------------------------------
        //
        // A client declaration is what lets acme's own data write `acmeUnderAudit` in an expression. Nothing
        // else's registry has it, which is the half that matters -- a global expression naming it would refuse
        // to parse everywhere, rather than parsing here and quietly meaning nothing anywhere else. Declared
        // ahead of its producer at first; the audit review's cfactCalc now sets it (issue #784).
        cfact(
            SC.auditApproved, SC.auditGroup,
            "True, in the audit review, once a reviewer has approved the recorded audit (issue #787).",
            scope = CScope.engagement,
        )
        cfact(
            SC.underAudit, SC.auditGroup,
            "True while a site acme is looking at has an audit open against it -- the audit review concludes it " +
                "when the audit's findings are '${SC.findingsOpen}'.",
            scope = CScope.engagement,
        )

        // --- a creation workflow (issue #533) --------------------------------------------------------------
        //
        // The richer of the two sample fixtures, so the gate and the view see more than one trait: an expense
        // report (required) beside a questionnaire (optional), a layout that puts the optional one first, and
        // labels pulled from a backend fragment file -- which is what drives the label boot check. Acme does
        // not include `name`, so its forms stay untitled, as they always have; globex has the name-only one.
        workflow(SW.createForm, WfEntry.creation) {
            // The page's title (issue #719), from the same fragment file as the task labels.
            label = "%{@t(\"${SF.acmeWf}.${SW.createForm}.label\")}"
            alterType(expenseReportDataType, expenseAnswerRequired())
            task(SW.identify, "%{@t(\"${SF.acmeWf}.${SW.identify}.label\")}") {
                trait(ST.expenseReport)
                trait(ST.questionnaire, required = false)
                layout(listOf(ST.questionnaire, ST.expenseReport))
                save(SW.create, "%{@t(\"${SF.acmeWf}.${SW.identify}.save\")}")
            }
        }

        // --- a core details workflow (issue #656) ----------------------------------------------------------------
        //
        // The second face of the create/edit paradigm: an owner revisits the same global form data outside
        // creation, over the very traits the creation workflow collected. Two tasks -- which a creation
        // workflow may not have -- so the core details workflow exercises the multi-task allowance and the task list, and its
        // saves are `edit` (they update the existing form, they do not create a second one). Labels come from
        // the same `acmeWf` backend fragment file, so the core details workflow's own labels ride the label boot check too.
        workflow(SW.reviewForm, WfEntry.coreDetails) {
            label = "%{@t(\"${SF.acmeWf}.${SW.reviewForm}.label\")}"
            alterType(expenseReportDataType, expenseAnswerRequired())
            // The review task -- both of the creation workflow's traits in one panel (issue #710), so the core details workflow
            // edits the same data the creation form collected rather than splitting it across two tasks. Same
            // trait pair and layout order as `createForm.identify`, with an `edit` save.
            task(SW.details, "%{@t(\"${SF.acmeWf}.${SW.details}.label\")}") {
                trait(ST.expenseReport)
                trait(ST.questionnaire, required = false)
                layout(listOf(ST.questionnaire, ST.expenseReport))
                save(SW.saveDetails, "%{@t(\"${SF.acmeWf}.${SW.details}.save\")}", WfSaveKind.edit)
            }
            // The supplied-defaults demo (issue #711): a `userInfo` trait whose `name` and `email` are both
            // prefilled from the form owner. The two prefill functions supply the values; how each is presented
            // is the trait's `defaultMode` (name `filled`, email `offer`), so one task exercises both modes.
            task(SW.profile, "%{@t(\"${SF.acmeWf}.${SW.profile}.label\")}") {
                trait(SC.userInfo)
                function(prefillFromOwner {
                    // The owner's **name** -- a person's full name. Not `publicName`, which is the login
                    // username and falls back to the email when the user has not chosen one, so it would show
                    // the email in a "Name" field. An owner with no name on file simply prefills nothing here.
                    userAttribute = PFO.name
                    targetTrait = SC.userInfo
                    targetValuePath = SC.userName
                })
                function(prefillFromOwner {
                    userAttribute = PFO.email
                    targetTrait = SC.userInfo
                    targetValuePath = SC.userEmail
                })
                save(SW.saveProfile, "%{@t(\"${SF.acmeWf}.${SW.profile}.save\")}", WfSaveKind.edit)
            }
        }

        // A normal workflow (issue #794): the many-per-form kind a user chooses for a form, and the first thing
        // the per-workflow state is computed against. Literal labels rather than fragment pulls -- this exists to
        // exercise the state machinery, and a fragment key per label would be noise until it has a real page.
        workflow(SW.auditReview, WfEntry.normal) {
            label = "Audit review"
            // Eligibility (issue #783), against the cfacts the core details workflow emits: a form is offered the audit review
            // once its review is done and still valid. Every test is evaluated, so a form failing both says both.
            // Requiring the core details workflow is this workflow's choice, not the framework's (issue #829): another may leave
            // these tests out and engage a form before its core details are finished.
            eligibility(SW.coreDetailsDone, CDF.coreDetailsComplete, "%{@t(\"${SF.acmeWf}.${SW.auditReview}.${SW.coreDetailsDone}\")}")
            eligibility(SW.coreDetailsClean, CDF.coreDetailsValid, "Some of the form's entries no longer pass their checks.")
            // The workflow's own cfact (issue #784): an audit whose findings are still open means the site is under
            // audit. Its own, so it stays on the workflow's state entry rather than in the form's set.
            function(computeCFactsFromData {
                trait = SC.siteAudit
                valuePath = SC.findings
                map(SC.findingsOpen, SC.underAudit)
            })
            // Not while a review is pending -- which this very workflow causes: both its tasks are review work, so while
            // either is its call to action the `review` keyword puts `needsReview` on the form (issue #1596). A
            // workflow's own singletons never count against its own eligibility, so an engaged review stays eligible for
            // itself; it is its peers (the follow-up below) that the pending review holds off.
            eligibility(SW.noOpenReview, "~${WSC.needsReview}", "A review of this form is already waiting.")
            task(SW.recordAudit, "Record the audit") {
                // A reviewer's step, so the form waits on a review from the moment it enters the workflow (issue #1596).
                keyword(CTAK.review)
                trait(SC.siteAudit)
                save(SW.saveAudit, "Save the audit", WfSaveKind.edit)
                // Recorded by a reviewer, not by the form's owner (issue #856): the same label that makes the approval
                // step theirs, granted on this task too, and the rule the save endpoint enforces. The owner sees the
                // step read-only.
                function(userHasLabel { label = SC.reviewerLabel })
                saveWhen(WFC.reviewer)
            }
            // The approval step (issue #787): once the audit is recorded, a reviewer approves it -- review work too, which
            // an approval task carries without saying so. Approving records who and when, and gives the workflow the
            // `acmeAuditApproved` cfact...
            task(SW.approveAudit, "Approve the audit") {
                approval(SC.auditApproved, "Read the recorded audit, then approve it.", "Approve the audit")
                // ...and a reviewer is whoever carries acme's `reviewer` label (issue #786): the `kdr:reviewer` cfact
                // on this task's view, which the approve endpoint asks for too.
                function(userHasLabel { label = SC.reviewerLabel })
                // How the step shows, per viewer and per moment (issue #788) -- tried in order, the first that
                // applies winning. "Approved" comes first: once approved the step is no longer the CTA, so the
                // "not yet your turn" branch would otherwise claim it.
                display {
                    whenCfacts(SC.auditApproved) { text($$"The form has been approved by ${approvedByName}.") }
                    whenCfacts("~${WFC.isCta}") {
                        text("Previous data entry must be completed before review.")
                        disabled = true
                    }
                    whenCfacts(WFC.reviewer) { defaultRendering() }
                    otherwise { text("You must wait for a reviewer to approve this form.") }
                }
            }
            // An approved audit review is finished: the ordinary form-fact rule turns the approval's cfact into the
            // form's Finished status -- no special case for approvals.
            formFact(WSC.finished, SC.auditApproved)
            // The audit is the reviewers' while the form is in the review (issue #857): nobody else may change it by any
            // path -- the raw editor and the patch endpoint included -- except a client administrator who overrides
            // the lock with a reason, which the review's trail records.
            lock(SC.siteAudit, writableVia = SW.recordAudit, overrideWhen = CFACTS.hasAdminLevel)
        }

        // Default parameters from source code (issue #1386): a lifetime long since begun, so the follow-up runs as it
        // always has, and its page shows the windows as the source code's until somebody sets its own.
        workflowParams(SW.siteFollowUp) { lifetime(start = "2020-01-01T00:00:00Z") }

        // A second normal workflow (issue #784): a follow-up visit, held off while any review is pending. What
        // shows one workflow's singleton (`auditReview`'s `needsReview`) gating another.
        workflow(SW.siteFollowUp, WfEntry.normal) {
            label = "Site follow-up"
            eligibility(SW.noOpenReview, "~${WSC.needsReview}", "Wait for the pending review of this form to finish.")
            // Two tasks, in the order the work is done, so the CTA (issue #785) -- the earliest task not both
            // complete and valid -- can be seen moving from the first to the second.
            task(SW.confirmContact, "Confirm who to contact on site") {
                trait(SC.userInfo)
                save(SW.saveContact, "Save the contact", WfSaveKind.edit)
            }
            // Its own trait (issue #856), not the audit's: a follow-up that collected `acmeSiteAudit` rewrote the audit
            // the review had recorded and approved -- and could bring Needs Review back on a finished form.
            task(SW.recordFollowUp, "Record the follow-up") {
                trait(SC.siteFollowUpTrait)
                // Recorded by whoever makes the visit -- a site lead, by acme's `siteLead` label (issue #856) -- not by
                // the form's owner, who only confirms the contact above. `userHasLabel` grants the framework's one
                // viewer fact, named `kdr:reviewer` whatever the label, so "may save" reads "carries siteLead" here.
                function(userHasLabel { label = SC.siteLeadLabel })
                saveWhen(WFC.reviewer)
                save(SW.saveFollowUp, "Save the follow-up", WfSaveKind.edit)
            }
            // The follow-up is the site lead's by every path, as the audit is the reviewers' (issue #857): the rule
            // above only governs this task's save, and the raw editor would otherwise let the owner write it.
            lock(SC.siteFollowUpTrait, writableVia = SW.recordFollowUp, overrideWhen = CFACTS.hasAdminLevel)
        }

        // --- a trait of its own -------------------------------------------------------------------------
        //
        // Supported by having been declared, without appearing in `includedTraits`: a client does not include
        // itself. Global has never heard of it, so a global reader carries one of these on the default branch.
        trait(
            SC.siteAuditEntry,
            SC.siteAudit,
            setOf(GedraDataType.formDoc),
            "An audit acme runs on one of its sites.",
        ) {
            // What the pages head it, and what a lock refusal calls it -- rather than the humanized "Acme site audit".
            title = "Site audit"
            property(SC.auditor, "Who carried out the audit.", required = true)
            property(SC.findings, "What they found.") { longText = true }
        }

        // What a site follow-up visit records (issue #856) -- its own trait, so a follow-up never touches the audit.
        trait(
            SC.siteFollowUpEntry,
            SC.siteFollowUpTrait,
            setOf(GedraDataType.formDoc),
            "A follow-up visit acme makes to one of its sites.",
        ) {
            title = "Site follow-up"
            property(SC.followUpBy, "Who made the follow-up visit.", required = true)
            property(SC.followUpOutcome, "What the follow-up found.") { longText = true }
        }

        // The supplied-defaults demo trait (issue #711): the form owner's name and email, both prefilled by the
        // core details workflow's `profile` task. Its `g-layout` sets each field's `defaultMode` -- `name` filled (low value:
        // shown, marked, confirm) and `email` offered (high value: a deliberate click to accept) -- which is
        // what the frontend reads to present the two differently. It also overrides the prefill-summary wording
        // (issue #710) to prove a client can reword that line; `${'$'}{count}` is resolved on the frontend.
        trait(
            SC.userInfoEntry,
            SC.userInfo,
            setOf(GedraDataType.formDoc),
            "The form owner's contact details, offered as defaults.",
        ) {
            title = "Contact details"
            property(SC.userName, "The owner's name.")
            property(SC.userEmail, "The owner's email address.")
            layout {
                field(SC.userName, label = "Name", defaultMode = SLDM.filled)
                field(SC.userEmail, label = "Email", defaultMode = SLDM.offer)
                string(LAYSTR.prefillSummary, $$"We filled ${count} detail(s) in from your account — save to keep them.")
            }
        }

        // --- trait-usage rules (issues #537, #538) ------------------------------------------------------
        //
        // The first thing acme's config changes about a page other than its own form: its forms *list* shows
        // an "Auditor" column, pulled from the site-audit trait's `auditor` field. Declaring any usage of its
        // own **overrides** the global default `name` column (`GedraConfigCollector.usagesFor`), so acme -- which
        // omits `name` -- shows Auditor and not a blank Name column. globex declares its own too (Name, plus a
        // Year over the yearly trait, #674); the global default is what a client declaring *no* usage inherits.
        // Two clients, two different column sets.
        //
        // Both are also **searchable** (issue #538), and between them they exercise every search kind: Auditor
        // is a `string`, searchable exact and -- with `substring` -- by a contains parameter, since a name is
        // the sort of thing half-remembered; Year is a `number` pulled from the expense report, searchable as a
        // `>=`/`<=` range. So acme's forms list can be filtered by who audited a site or by reporting year.
        traitUsage(SC.siteAudit, "Auditor", $$"${auditor}", substring = true)
        traitUsage(ST.expenseReport, "Year", $$"${year}", UsageKind.number)

        // --- a named report (issue #981) ------------------------------------------------------------------
        //
        // Every source a report path reads, over one form: acme's own trait, a global trait with a field computed on
        // read (the expense total), where the form stands in a normal workflow, the form's status, and its owner. Run
        // grouped, it is a row per auditor with the forms counted and their totals summed.
        report(SC.auditOverview, "Audit overview") {
            description = "Each site audit beside the expense report it covers, where its review stands, and who owns it."
            column("auditor", "Auditor", "${ReportSource.form.name}.${SC.siteAudit}.${SC.auditor}")
            column("findings", "Findings", "${ReportSource.form.name}.${SC.siteAudit}.${SC.findings}")
            column("year", "Year", "${ReportSource.form.name}.${ST.expenseReport}.${ST.year}", rollup = ReportCombine.max)
            column("total", "Total", "${ReportSource.form.name}.${ST.expenseReport}.${ST.totalAmount}", rollup = ReportCombine.sum)
            column("review", "Review", "${ReportSource.workflow.name}.${SW.auditReview}.${RWF.category}")
            column("status", "Status", "${ReportSource.meta.name}.${RMETA.formStatus}")
            column("owner", "Owner", "${ReportSource.user.name}.${RUSR.email}")
            column("ownerName", "Owner's name", "${ReportSource.user.name}.${RUSR.name}")
            groupBy = listOf("auditor")
            // Snapshotted nightly (issue #1035), so the History view has a series of audits per auditor.
            history = true
            // Opened as a pie of each auditor's share of the audits (issue #1771): a count adds up to the whole.
            chart(ReportChartKind.pie)
        }

        // The aggregation example: built to be read grouped. One row per reporting year -- how many forms, what they
        // claimed in all, how many items and at what average price, and when an audit of one was last touched. Forms
        // with no expense report are left out, so every group is a year. A column has one rollup, so each column
        // reads a field of its own: read ungrouped, a row is still a form's own three figures, not one shown thrice.
        report(SC.expensesByYear, "Expenses by year") {
            description = "Expense reports by reporting year: how many, what they claim, their items and prices, and the latest audit activity."
            val expense = "${ReportSource.form.name}.${ST.expenseReport}"
            column("year", "Year", "$expense.${ST.year}")
            column("total", "Total claimed", "$expense.${ST.totalAmount}", rollup = ReportCombine.sum)
            column("items", "Items claimed", "$expense.${ST.itemCount}", rollup = ReportCombine.sum)
            column("itemPrice", "Item price", "$expense.${ST.perItemAmount}", rollup = ReportCombine.avg)
            column(
                "lastAudited", "Last audit activity",
                "${ReportSource.form.name}.${SC.siteAudit}.${RPT.envMark}${RENV.updatedAt}", rollup = ReportCombine.max,
            )
            groupBy = listOf("year")
            excludeEmpty = listOf("year")
            // Snapshotted nightly (issue #1035): the yearly totals over time are what the History view charts.
            history = true
            // Opened as a bar per year of what was claimed (issue #1771).
            chart(ReportChartKind.bar, measure = "total")
        }

        // The straight-up example: a listing, one row per form, with nothing to group by and nothing rolled up --
        // when each form was made, whose it is, and where it stands.
        report(SC.formRoster, "Form roster") {
            description = "Every form: when it was created, who owns it, its status, and who audited the site."
            column("created", "Created", "${ReportSource.meta.name}.${RMETA.createdAt}")
            column("ownerName", "Owner", "${ReportSource.user.name}.${RUSR.name}")
            column("owner", "Email", "${ReportSource.user.name}.${RUSR.email}")
            column("status", "Status", "${ReportSource.meta.name}.${RMETA.formStatus}")
            column("auditor", "Auditor", "${ReportSource.form.name}.${SC.siteAudit}.${SC.auditor}")
            column("review", "Review", "${ReportSource.workflow.name}.${SW.auditReview}.${RWF.category}")
        }
    }

/**
 * A client that takes everything and builds beside it.
 *
 * The counterpart acme needs to be interesting: `SiteAddress` means one thing here and another for acme, and
 * a single client could not show that. It also shows that an **extension** is not an alteration -- a new name
 * constrains nothing, so `RichAddress` may add a field where acme's narrowing may not.
 */
private fun globexClient(cxt: KdrCxt): GedraConfig =
    gedraConfig(cxt, "${SC.globex}Client", SC.globexNamespace, SC.globex) {
        defineCustomer(CustomerDef(customerId = SC.globex, name = "Globex Corporation", rootClientId = SC.globex))
        defineClient(
            ClientDef(
                clientId = SC.globex,
                name = "Globex",
                description = "Takes every global trait, and extends a type rather than narrowing one.",
                usageType = ClientUsageType.dev,
                audience = ClientAudience.customer,
                enabledEnvironments = setOf(ENV.unit, ENV.local, ENV.dev),
                includedTraits = listOf(CLD.allGlobal),
                customerId = SC.globex,
                // A place, not an offset (issue #1958): its moments read "CT", and say "Central Time (Chicago)".
                timeZone = "America/Chicago",
            ),
        )

        // Globex signs its own mails (issue #773) and, unlike acme, rewords nothing else -- the one-line
        // overlay a client that only wants its name on the mails would write.
        fragmentOverlay(AFRAG.mail) {
            namespace(MCOPY.common) {
                key(MCOPY.footer, "Sent on behalf of Globex Corporation.")
            }
        }

        // --- a creation workflow (issue #533) --------------------------------------------------------------
        //
        // The plain fixture: asks for the form's name and nothing else, with literal labels -- no fragment
        // file, because a label with no template blocks is already a template. Same id as acme's, in a
        // different scope, which the per-client registries keep apart.
        workflow(SW.createForm, WfEntry.creation) {
            task(SW.identify, "Name the form") {
                trait(GT.name)
                save(SW.create, "Create form")
            }
        }

        // --- extending ------------------------------------------------------------------------------------
        //
        // A name of its own, so nothing existing changes meaning and the narrowing rules do not apply: this
        // adds a property, which an alteration could not. What it does *not* do is change `SiteAddress`, so a
        // trait referring to that still gets the global one here.
        type(SC.richAddress) {
            type = SCT.kObject
            description = "An address with a memorable locator beside it."
            property(ST.country, "Country the site is in.", required = true) {
                for (c in ST.countries) option(c)
            }
            property(ST.postcode, "Postal code, as written locally.")
            property(SC.what3words, "A three-word locator for the exact spot.")
        }

        // --- trait-usage rules (issues #537, #538, #674) ------------------------------------------------
        //
        // globex takes every global trait, so it is the sample's home for the `yearly` trait -- the multi-entry
        // one (issue #487), a record per year. Declaring a usage here is what makes its data a column, a search
        // parameter, and (issue #666) a sort key; without a rule a stored field is invisible to all three, which
        // is what #674 was filed about. The `yearly` usage reads `year` as a `number`, searchable as a `>=`/`<=`
        // range and sorted numerically -- so globex's list can be sliced by reporting year.
        //
        // Two constraints shape this, both deliberate. Declaring any usage overrides the inherited global `name`
        // column wholesale (`GedraConfigCollector.usagesFor`), so `name` is re-declared here to keep globex's Name
        // column -- globex now shows Name and Year rather than Name alone. And a usage is keyed by its trait id
        // everywhere (the display map, the search predicate, the sort, the frontend column key), so a trait gets
        // **one** column: `year` and `note` cannot both be columns of the `yearly` trait without a per-usage key,
        // which is the model change #674's second part is about. The column also reflects the *first* stored
        // `yearly` entry, since a display expression reads one entry (`computeDisplayValues`).
        traitUsage(GT.name, "Name", $$"${name}", substring = true)
        traitUsage(ST.yearly, "Year", $$"${year}", UsageKind.number)

        // --- a named report over a keyed trait (issue #981) -----------------------------------------------
        //
        // What a usage cannot do -- one column per trait, from its first entry -- a report does: the keyed `yearly`
        // trait read whole three ways (every year, how many, the latest) and one year's note picked by its key.
        report(SC.yearlyNotes, "Yearly records") {
            description = "The years each form has a record for, and what was noted for 2024."
            val years = "${ReportSource.form.name}.${ST.yearly}[${RPT.all}].${ST.year}"
            column("years", "Years", years, combine = ReportCombine.list)
            column("yearCount", "Years recorded", years, combine = ReportCombine.count, rollup = ReportCombine.sum)
            column("latest", "Latest year", years, combine = ReportCombine.max, rollup = ReportCombine.max)
            column("note2024", "2024 note", "${ReportSource.form.name}.${ST.yearly}[2024].${ST.note}")
        }
    }
