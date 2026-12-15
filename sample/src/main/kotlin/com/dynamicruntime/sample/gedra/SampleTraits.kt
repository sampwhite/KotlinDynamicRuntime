package com.dynamicruntime.sample.gedra

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.datafile.summarizeTable
import com.dynamicruntime.common.filekind.FKIND
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraCreateCheck
import com.dynamicruntime.common.gedra.GedraCreation
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraPrepForSaveFn
import com.dynamicruntime.common.gedra.GedraStateContext
import com.dynamicruntime.common.gedra.GedraStateDeriver
import com.dynamicruntime.common.gedra.StateTraitClass
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.traitDataTypeName
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SLLA
import com.dynamicruntime.common.schema.SchLayoutBuilder
import com.dynamicruntime.common.schema.layout
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.toLocalDateTime
import com.dynamicruntime.common.schema.computeValue

/** The sample traits' names, kept beside the config that declares them. */
@Suppress("ConstPropertyName")
object ST {
    /** The bundle: `gc.cd.global.sampleTraits`. */
    const val sampleTraits = "sampleTraits"

    /** The namespace the sample's own definitions live in. */
    const val namespace = "sample.traits"

    // --- the expense trait, which exercises a derived value ---
    const val expenseReport = "sample:expenseReport"
    const val expenseReportEntry = "ExpenseReportEntry"
    const val hasExpenses = "hasExpenses"
    const val year = "year"
    const val perItemAmount = "perItemAmount"
    const val itemCount = "itemCount"
    const val totalAmount = "totalAmount"
    const val reviewerNote = "reviewerNote"

    // --- the questionnaire trait, which exercises a merge ---
    const val questionnaire = "sample:questionnaire"
    const val questionnaireEntry = "QuestionnaireEntry"
    const val topic = "topic"
    const val notes = "notes"
    const val hasIssue = "hasIssue"
    const val explanation = "explanation"


    // --- the approval trait, which exercises a conditional inside `data` ---
    /**
     * A named **interior** type, referenced by [siteVisit]'s data rather than declared inline (issue #379).
     *
     * Pulled out on purpose. An overlay applies at two levels and no deeper, so there is no way to address
     * part of a type -- which means a structure a client may want to narrow has to *be* a type, reachable by
     * `$ref`, before anyone can narrow it. This is that case under test, and the reason the codebase names
     * interior types at all.
     */
    const val siteAddress = "SiteAddress"
    const val country = "country"
    const val postcode = "postcode"
    const val siteVisit = "sample:siteVisit"
    const val siteVisitEntry = "SiteVisitEntry"
    const val visitedOn = "visitedOn"
    const val address = "address"
    const val purpose = "purpose"

    /**
     * Suggested purposes for a site visit -- an **open** list (issue #418), against [countries] beside it.
     *
     * Both in one sample on purpose, because the difference is the whole of what the keyword means. A country
     * list can claim to be complete, so it bounds the value and a client may narrow it. A list of purposes
     * cannot: whatever is written here, the next visit is for something else, and a field that refused it
     * would be wrong rather than strict.
     */
    val purposes: List<String> = listOf("inspection", "maintenance", "delivery", "survey")

    /** The countries the global schema admits; a client may offer fewer, and one does. */
    val countries: List<String> = listOf("gb", "ie", "fr", "de")

    const val managerApproval = "sample:managerApproval"
    const val approvalEntry = "ApprovalEntry"
    const val approved = "approved"
    const val decidedBy = "decidedBy"
    const val rejectionReason = "rejectionReason"

    // --- the site media trait, which exercises files in a form's data (issue #1838) ---
    const val siteMedia = "sample:siteMedia"
    const val siteMediaEntry = "SiteMediaEntry"
    const val caption = "caption"
    const val photo = "photo"
    const val video = "video"
    const val report = "report"

    /** The largest photograph [siteMedia] takes: below an image's own 20 MB, so the field's limit is the one met. */
    const val photoMaxBytes = 5L * 1024 * 1024

    // --- the expense claim, which exercises a table field and its summaries (issue #1886) ---
    const val expenseClaim = "sample:expenseClaim"
    const val expenseClaimEntry = "ExpenseClaimEntry"

    /** One line of a claim: the row type of its table, whose properties are the table's columns. */
    const val expenseLine = "ExpenseLine"
    const val spentOn = "spentOn"
    const val category = "category"
    const val description = "description"
    const val amount = "amount"
    const val receipt = "receipt"
    const val lines = "lines"
    const val lineCount = "lineCount"
    // Its total is [totalAmount], the expense trait's name for one.
    const val lastSpentOn = "lastSpentOn"

    /** A claim's total per category (issue #1957): a map from each category its lines name to their amounts' total. */
    const val totalByCategory = "totalByCategory"

    /** A claim's total of the lines with a receipt (issue #1957): the rows a condition picks. */
    const val receiptedTotal = "receiptedTotal"

    /** What a line may be for. */
    val expenseCategories: List<Pair<String, String>> =
        listOf("travel" to "Travel", "meals" to "Meals", "lodging" to "Lodging", "supplies" to "Supplies", "other" to "Other")

    /** The most lines a claim holds: a claim's, not a ledger's. */
    const val claimMaxLines = 200

    // --- the quote, which exercises a computed column (issue #1952): each item's amount worked out across its row ---
    const val quote = "sample:quote"
    const val quoteEntry = "QuoteEntry"

    /** One item of a quote: the row type of its table, its amount computed from its quantity and unit price. */
    const val quoteItem = "QuoteItem"
    const val quantity = "quantity"
    const val unitPrice = "unitPrice"
    const val items = "items"
    // An item's amount is [amount], the quote's count [itemCount], and its total [totalAmount]: names the claim and the
    // expense trait already give them.

    /** The most items a quote holds. */
    const val quoteMaxItems = 100

    // --- the timesheet, which exercises a list edited as a grid (issue #1953): its days are the form's own data ---
    const val timesheet = "sample:timesheet"
    const val timesheetEntry = "TimesheetEntry"

    /** One day of a timesheet: the item type of its list, whose fields are the grid's columns. */
    const val timesheetDay = "TimesheetDay"
    const val workedOn = "workedOn"
    const val task = "task"
    const val hours = "hours"
    const val billable = "billable"
    const val days = "days"
    const val dayCount = "dayCount"
    const val totalHours = "totalHours"
    const val lastWorkedOn = "lastWorkedOn"

    /** When a day's work started, a moment (issue #1958): a column stored in UTC and shown in the client's zone. */
    const val startedAt = "startedAt"

    /** The earliest a timesheet's work started: a moment's least, stored as a moment. */
    const val firstStartedAt = "firstStartedAt"

    /** What a day's work may be. */
    val timesheetTasks: List<Pair<String, String>> =
        listOf("design" to "Design", "build" to "Build", "review" to "Review", "meetings" to "Meetings")

    /** The most days a timesheet holds: a month's. */
    const val timesheetMaxDays = 31

    // --- the yearly trait, which exercises a primary key (issue #487): several entries told apart by `year` ---
    const val yearly = "sample:yearly"
    const val yearlyEntry = "YearlyEntry"
    const val note = "note"

    // --- a state trait (issue #597): derived, keyed by year -- the phase-B declaration; the derivation is phase D ---
    const val traitPresenceByYear = "sample:traitPresenceByYear"
    const val traitPresenceByYearEntry = "TraitPresenceByYearEntry"
    const val presentTraits = "presentTraits"

    // --- a cross-kind state trait (issue #597): an id from a third-party sync, applies to more than one kind ---
    const val externalId = "sample:externalId"
    const val externalIdEntry = "ExternalIdEntry"
    const val externalSource = "externalSource"
    const val externalRef = "externalRef"

    // --- phase D (issue #599): the demo state derivation's opt-in feature, and a demo cfact for the bridge ---
    /** Test/demo feature name a client lists in `testFeatures` to run the `traitPresenceByYear` derivation. */
    const val captureTraitPresenceByYear = "captureTraitPresenceByYear"

    /** Test/demo feature name a client lists in `testFeatures` to hold its owners to one expense report a year (issue #2114). */
    const val oneExpenseReportPerYear = "oneExpenseReportPerYear"

    /** A demo cfact a form's stored state can assert, exercising the state→cfact bridge (issue #599). */
    const val sampleFormReady = "sample:sampleFormReady"
}

/** The expense report's data type, by its qualified name: what a workflow alters to change its form. */
val expenseReportDataType: String = "${ST.namespace}.${traitDataTypeName(ST.expenseReportEntry)}"

/**
 * The alteration a sample workflow gives the expense report's form (issue #1948): the gate's question must be answered
 * there, though the data does not require it. A form that lists the trait as optional leaves this out.
 */
fun expenseAnswerRequired(): Map<String, Any?> = mapOf(
    SCH.layout to SchLayoutBuilder(null, comment = "This form asks whether there are expenses, and needs an answer.")
        .apply { field(ST.hasExpenses, required = true) }.build(),
)

/**
 * Traits that exist to be exercised, not to be shipped (issues #292, #301).
 *
 * They live in the `sample` component, which loads only in developer environments, so nothing here reaches a
 * real deployment — and they are contributed the same way a real trait is, through
 * `ComponentDefinition.gedraConfigs`, which is what makes them a genuine test of the path rather than a
 * fixture pretending to be one.
 *
 * Two of them, deliberately, because **one trait does not test a union.** With a single branch there is
 * nothing for a discriminator to select between, no way for a failure to be attributed to the wrong branch,
 * and no payload carrying several shapes at once. The manufactured `FormDocEntry` union picks these up
 * alongside core's `name`, so the fixture drives a union with three branches and a default.
 *
 * Between them, they carry every schema construct an entry can: a discriminated branch, a conditional inside
 * `data`, a derived value, and bounds. The conditional is the one worth having on purpose — pushing a trait's
 * fields under `data` moved conditionals one level deeper, and the form had a bug of exactly that shape in
 * #253.
 *
 * Their namespace is their own. Core's (`kdr.core`) belongs to the runtime's real definitions, and a sample
 * writing into it would be the namespace-ownership rule being broken by the first thing to test it.
 */
fun sampleTraits(cxt: KdrCxt): GedraConfig = gedraConfig(cxt, ST.sampleTraits, ST.namespace) {
    trait(
        ST.expenseReportEntry,
        ST.expenseReport,
        setOf(GedraDataType.formDoc),
        "An expense report for one reporting year.",
    ) {
        title = "Expense report"
        // A gated trait (issue #1948): the yes/no question first, and the report itself only on yes. Neither is required by
        // the data, so an untouched trait passes as `{}` and a form may list it as optional. A form that must have an
        // answer asks for one in its layout ([expenseAnswerRequired]); `year` is required whenever the answer is yes.
        property(ST.hasExpenses, "Whether there are expenses to report for a year.") { type = SCT.boolean }
        property(ST.year, "Reporting year this report covers; given exactly when there are expenses.") {
            type = SCT.integer
            minimum = 2000
            maximum = 2100
            // A `g-errors` message with ${'$'}{…} substitution (issue #589): the validator resolves it against
            // the failure's params -- the declared bound and the offending value -- so the `400` envelope and a
            // form's client-side validation get one resolved copy. Distinct from the layout `hint` below, which
            // the *friendly* form renders and which a wire-documenting surface ignores; this wording is the
            // schema's own, shown wherever the field is validated (the endpoint form included).
            errors {
                belowMinimum($$"We keep reports back to ${min}; ${value} is earlier than that.")
                aboveMaximum($$"Reports run no later than ${max}; ${value} is beyond that.")
            }
        }
        property(ST.perItemAmount, "Amount claimed for one item.") { type = SCT.number }
        property(ST.itemCount, "How many items are claimed.") { type = SCT.integer }
        // Admin-entered (issue #569): a `g-visibleWhen` gate the frontend evaluates, so an *editable* form draws the
        // field for an administrator and hides it from an ordinary caller -- on the creation-workflow form (acme
        // collects this trait) as on the endpoint form. Optional, because the gate is refused on a required
        // property. Enforced on every write (issue #830): a non-administrator's create, patch or save keeps the
        // stored note and is refused if it changes it. Reads are not gated -- a read-only view shows the note to
        // anyone who can see the form, and the API returns it to them. The description says what a reader can rely on.
        property(
            ST.reviewerNote,
            "A reviewer's note on the report. Only an administrator may write it; anyone who can see the form can " +
                "read it.",
        ) {
            visibleWhen = CFACTS.hasAdminLevel
        }
        // Derived: the caller does not supply it, the form draws no control for it, and one echoed back is
        // dropped. The type's own `g-onWrite` function computes it on every write (issue #1501), and clears it
        // while either number is missing.
        property(ST.totalAmount, "Total claimed; computed from the two above, not supplied.") {
            type = SCT.number
            derived = true
        }
        onWrite(computeValue(ST.totalAmount, "${ST.perItemAmount} * ${ST.itemCount}"))
        presentWhen(ST.year, on = ST.hasExpenses, value = true)
        // A layout `hint` (issue #587) over the field's bounds context: `${'$'}{min}` / `${'$'}{max}` resolve to this
        // field's own minimum/maximum on the frontend, replacing the derived "range: 2000 to 2100". The boot
        // check confirms the placeholders name bounds the field actually declares.
        // Its introduction (issue #1534): a one-line icon floated at its left, the copy beside it.
        layout(
            description = "![Expense report](img:${SF.expenseIcon}){.float-left .icon width=20}What you spent in one year, item by item.",
        ) {
            field(ST.hasExpenses, label = "Do you have expenses to report?")
            field(ST.year, label = "Reporting year", hint = $$"Any year from ${min} to ${max}.")
        }
    }

    // A merge sends a fragment -- a page updates a few keys of a large entry. That fragment is now accepted on
    // the way in (an edit's data is validated as a fragment, `g-optionalContents`, issue #487), so a required
    // field no longer makes `addOrMerge` unreachable; completeness is settled against the merged result. This
    // trait is still **everything optional** on purpose, because that is what real merge targets look like:
    // their requiredness is a soft rule the workflow owns, not a per-page schema check (see "Changing a gedra: the
    // patch" in `docs/design/gedra/entry.md`). The questionnaire is the case it is named for: one entry holding a long
    // body of answers, of which a page updates a few.
    trait(
        ST.questionnaireEntry,
        ST.questionnaire,
        setOf(GedraDataType.formDoc),
        "A body of answers, updated a page at a time.",
    ) {
        property(ST.topic, "What this questionnaire is about.")
        property(ST.notes, "Anything the answerer wanted to add.") { longText = true }
        property(ST.hasIssue, "Whether the answerer flagged a problem.") { type = SCT.boolean }
        property(ST.explanation, "What the problem is.") { longText = true }
        // A conditional over two *optional* fields, which is what makes it possible to send a fragment that is
        // valid alone and invalid once merged: `{hasIssue: false}` says nothing wrong by itself, and says
        // something wrong when it lands on a stored explanation.
        presentWhen(ST.explanation, on = ST.hasIssue, value = true)
        // The type's `g-layout` (issue #585): friendly copy for the form, kept out of the served schema and
        // delivered beside it. Names every field, `notes` included, so acme -- whose overlay drops `notes` --
        // inherits this layout **pruned** to the three properties it kept. The friendly form renders it.
        layout(
            fragmentFileId = SF.formHelp,
            label = "%{@t(\"questionnaire.heading\")}",
            description = "%{@t(\"questionnaire.intro\")}",
        ) {
            // The block `label` is the type's **name** (issues #605, #1534), and its `description` the introduction
            // under it: backend fragment pulls, resolved at delivery. The workflow form shows the name as the section's
            // heading, in place of the schema title (the served schema's title untouched), and the introduction under it.
            // `topic`'s description is a backend fragment pull too: `%{@t("questionnaire.topicHelp")}` resolves
            // against SF.formHelp server-side at delivery, so only the finished copy reaches the page.
            // The error override (issue #588): the form's own wording for an invalid topic, resolved on the
            // frontend over the failure's params -- the offending `${'$'}{value}` and the `${'$'}{options}` list --
            // shadowing the framework's "not a valid option" message. Base `topic` offers no options, so this
            // only fires for a client that adds them (acme does); the copy is inert but valid on the base.
            field(ST.topic, label = "Topic", description = "%{@t(\"questionnaire.topicHelp\")}") {
                invalidOption($$"""We don't cover the topic "${value}" here. Choose one of: ${options}.""")
            }
            field(ST.notes, label = "Anything else?")
            field(ST.hasIssue, label = "Did you hit a problem?")
            field(ST.explanation, label = "What went wrong", hint = "Only asked when a problem is flagged.")
        }
    }

    trait(
        ST.approvalEntry,
        ST.managerApproval,
        setOf(GedraDataType.formDoc),
        "A manager's decision on what was submitted.",
    ) {
        title = "Manager approval"
        property(ST.approved, "Whether it was approved.", required = true) { type = SCT.boolean }
        property(ST.decidedBy, "Who decided.")
        property(ST.rejectionReason, "Why it was rejected.") { longText = true }
        // A reason is required when the decision is a rejection and inadmissible when it is not -- now one
        // level down, inside `data`, which is the arrangement worth having under test.
        presentWhen(ST.rejectionReason, on = ST.approved, value = false)
    }

    // A named type, so that a client can narrow it (issue #379). Everything else here declares its properties
    // inline, which leaves nothing for an overlay to target: an overlay reaches a type's own keys and its
    // property set, and stops. A structure worth narrowing separately has to be a type of its own.
    type(ST.siteAddress) {
        type = SCT.kObject
        description = "Where a visit happened."
        property(ST.country, "Country the site is in.", required = true) {
            for (c in ST.countries) option(c)
        }
        property(ST.postcode, "Postal code, as written locally.")
    }

    trait(
        ST.siteVisitEntry,
        ST.siteVisit,
        setOf(GedraDataType.formDoc),
        "A visit to a site, whose address is a type in its own right.",
    ) {
        title = "Site visit"
        property(ST.visitedOn, "When the visit happened.") { dayOnlyDate() }
        property(ST.purpose, "Why the visit happened; the suggestions are not the whole list.") {
            for (p in ST.purposes) option(p)
            openOptions()
        }
        // The `$ref` that makes interior alteration possible: a client narrowing `SiteAddress` narrows this
        // without the trait being edited, or knowing.
        property(ST.address, "Where the visit happened.", required = true) { ref(ST.siteAddress) }
    }

    // Files in a form's data (issue #1838): each field names a data file uploaded through `/files/upload/...` by its id,
    // and declares the kinds it takes. A photograph is held below its kind's own largest, so a refusal for size is the
    // field's; the video and the report take their kinds' own. Global, so a client taking every global trait (globex)
    // carries it, and no client's chosen list is changed.
    trait(
        ST.siteMediaEntry,
        ST.siteMedia,
        setOf(GedraDataType.formDoc),
        "Photographs, a video, and a report from a site, each an uploaded file.",
    ) {
        title = "Site media"
        property(ST.caption, "What the files show.")
        property(ST.photo, "A photograph of the site: PNG, JPEG, or WebP, up to 5 MB.") {
            dataFile(FKIND.png, FKIND.jpeg, FKIND.webp, maxSize = ST.photoMaxBytes)
        }
        property(ST.video, "A video of the site: MP4 (H.264) or WebM.") { dataFile(FKIND.mp4, FKIND.webm) }
        property(ST.report, "A written report, as a PDF.") { dataFile(FKIND.pdf) }
    }

    // A table field and its summaries (issue #1886): a claim's lines are a CSV table, edited in the form as a grid, whose
    // columns are `ExpenseLine`'s properties; its count, total, and latest day are stored in the trait's own derived
    // fields on each save, by the same code the grid's footer runs. Global, so globex carries it, as it does site media.
    // Theme: #DTABL.
    type(ST.expenseLine) {
        type = SCT.kObject
        description = "One line of an expense claim: what was spent, on what day, and whether there is a receipt."
        property(ST.spentOn, "The day it was spent.", required = true) {
            title = "Day"
            dayOnlyDate()
        }
        property(ST.category, "What it was for.") {
            title = "Category"
            for ((value, label) in ST.expenseCategories) option(value, label)
        }
        property(ST.description, "What it was, in a few words.") { title = "Description" }
        property(ST.amount, "How much, in the claim's currency.", required = true) {
            title = "Amount"
            type = SCT.number
            minimum = 0
        }
        property(ST.receipt, "Whether there is a receipt for it.") {
            title = "Receipt"
            type = SCT.boolean
        }
    }

    trait(
        ST.expenseClaimEntry,
        ST.expenseClaim,
        setOf(GedraDataType.formDoc),
        "An expense claim: its lines, a table, and their count, total, and latest day, worked out on each save.",
    ) {
        title = "Expense claim"
        property(ST.lines, "What was spent, a line each: typed or pasted into the grid.") {
            title = "Lines"
            dataTable(ST.expenseLine, maxRows = ST.claimMaxLines)
        }
        property(ST.lineCount, "How many lines the claim has.") {
            title = "Lines claimed"
            type = SCT.integer
            derived = true
        }
        property(ST.totalAmount, "The lines' amounts added up.") {
            title = "Total"
            type = SCT.number
            derived = true
        }
        property(ST.lastSpentOn, "The latest day a line was spent on.") {
            title = "Last spent"
            dayOnlyDate()
            derived = true
        }
        // A summary grouped by a column, and one of the rows a condition picks (issue #1957).
        property(ST.totalByCategory, "The lines' amounts added up for each category they name.") {
            title = "Total by category"
            mapOfValues { type = SCT.number }
            derived = true
        }
        property(ST.receiptedTotal, "The amounts of the lines with a receipt, added up.") {
            title = "Total with receipts"
            type = SCT.number
            derived = true
        }
        onWrite(
            summarizeTable(ST.lineCount, ST.lines, ReportCombine.count),
            summarizeTable(ST.totalAmount, ST.lines, ReportCombine.sum, ST.amount),
            summarizeTable(ST.lastSpentOn, ST.lines, ReportCombine.max, ST.spentOn),
            summarizeTable(ST.totalByCategory, ST.lines, ReportCombine.sum, ST.amount, groupBy = ST.category),
            summarizeTable(ST.receiptedTotal, ST.lines, ReportCombine.sum, ST.amount, where = ST.receipt),
        )
    }

    // A computed column (issue #1952): a quote's items are a CSV table, each item's amount worked out across its row from
    // its quantity and unit price -- shown read-only in the grid, worked out again by every read, and never typed -- and
    // the quote's total stored from those amounts on each save. Global, so globex carries it, as it does the claim.
    // Theme: #DTABL.
    type(ST.quoteItem) {
        type = SCT.kObject
        description = "One item of a quote: what it is, how many, at what price each, and so how much."
        property(ST.description, "What it is.", required = true) { title = "Description" }
        property(ST.quantity, "How many.") {
            title = "Quantity"
            type = SCT.integer
            minimum = 0
        }
        property(ST.unitPrice, "The price of one, in the quote's currency.") {
            title = "Unit price"
            type = SCT.number
            minimum = 0
        }
        property(ST.amount, "How much the item comes to: its quantity times its unit price.") {
            title = "Amount"
            type = SCT.number
            computed = "${ST.quantity} * ${ST.unitPrice}"
        }
    }

    trait(
        ST.quoteEntry,
        ST.quote,
        setOf(GedraDataType.formDoc),
        "A quote: its items, a table whose amounts are worked out from quantities and prices, and their count and total.",
    ) {
        title = "Quote"
        property(ST.items, "What is quoted, an item each: typed or pasted into the grid.") {
            title = "Items"
            dataTable(ST.quoteItem, maxRows = ST.quoteMaxItems)
        }
        property(ST.itemCount, "How many items the quote has.") {
            title = "Items quoted"
            type = SCT.integer
            derived = true
        }
        property(ST.totalAmount, "The items' amounts added up.") {
            title = "Total"
            type = SCT.number
            derived = true
        }
        onWrite(
            summarizeTable(ST.itemCount, ST.items, ReportCombine.count),
            summarizeTable(ST.totalAmount, ST.items, ReportCombine.sum, ST.amount),
        )
    }

    // A list edited as a grid (issue #1953): a timesheet's days are a list of objects with plain fields, so the form edits
    // them as a grid whose rows are the form's own data -- no file, saved and reset with the rest of the form -- and the
    // timesheet's totals are stored from them on each save, by the same function a table field's are. Global, so globex
    // carries it. Theme: #DTABL.
    type(ST.timesheetDay) {
        type = SCT.kObject
        description = "One day of a timesheet: when, on what, for how long, and whether it is billed."
        property(ST.workedOn, "The day worked.", required = true) {
            title = "Day"
            dayOnlyDate()
        }
        property(ST.task, "What the day's work was.", required = true) {
            title = "Task"
            for ((value, label) in ST.timesheetTasks) option(value, label)
        }
        property(ST.hours, "How many hours.", required = true) {
            title = "Hours"
            type = SCT.number
            minimum = 0
            maximum = 24
        }
        property(ST.billable, "Whether the hours are billed.") {
            title = "Billable"
            type = SCT.boolean
        }
        // A moment (issue #1958): stored in UTC, shown and entered in the client's zone.
        property(ST.startedAt, "When the day's work started.") {
            title = "Started"
            type = SCT.string
            format = SFMT.dateTime
        }
    }

    trait(
        ST.timesheetEntry,
        ST.timesheet,
        setOf(GedraDataType.formDoc),
        "A timesheet: the days worked, a row each, and how many days and hours they come to.",
    ) {
        title = "Timesheet"
        property(ST.days, "The days worked, a row each: typed or pasted into the grid.") {
            title = "Days"
            type = SCT.array
            maxItems = ST.timesheetMaxDays
            items { ref(ST.timesheetDay) }
        }
        property(ST.dayCount, "How many days the timesheet has.") {
            title = "Days worked"
            type = SCT.integer
            derived = true
        }
        property(ST.totalHours, "The days' hours added up.") {
            title = "Total hours"
            type = SCT.number
            derived = true
        }
        property(ST.lastWorkedOn, "The latest day worked.") {
            title = "Last worked"
            dayOnlyDate()
            derived = true
        }
        property(ST.firstStartedAt, "The earliest the timesheet's work started.") {
            title = "First started"
            type = SCT.string
            format = SFMT.dateTime
            derived = true
        }
        // The form edits the days as a grid only because its layout asks: a list is drawn entry by entry otherwise.
        layout(comment = "The days are a grid: a row each, typed or pasted from a spreadsheet.") {
            field(ST.days, listAs = SLLA.grid)
        }
        onWrite(
            summarizeTable(ST.dayCount, ST.days, ReportCombine.count),
            summarizeTable(ST.totalHours, ST.days, ReportCombine.sum, ST.hours),
            summarizeTable(ST.lastWorkedOn, ST.days, ReportCombine.max, ST.workedOn),
            summarizeTable(ST.firstStartedAt, ST.days, ReportCombine.min, ST.startedAt),
        )
    }

    // A trait with a **primary key** (issue #487), and the one that exercises several entries of one trait: a
    // formDoc may carry one `yearly` entry per year, told apart by `year`. The key is numeric, which is the
    // case the issue names -- a primary key is not always a string. Every other trait here is single-instance.
    trait(
        ST.yearlyEntry,
        ST.yearly,
        setOf(GedraDataType.formDoc),
        "One record per year, keyed by the year.",
    ) {
        title = "Yearly record"
        primaryKey(ST.year)
        property(ST.year, "The year this record is for; the entry's primary key.", required = true) {
            type = SCT.integer
            minimum = 2000
            maximum = 2100
        }
        property(ST.note, "Anything recorded for the year.") { longText = true }
    }

    // A **state** trait (issue #597), and the one that exercises the state union the way `yearly` exercises the
    // data one: a *derived* projection, keyed by `year`, recording which of a form's traits have data that year.
    // Keyed by `year` on purpose -- it is the proof that a state trait keys by whatever dimension it names, not
    // always `workflowId`. Only the schema lives here; the derivation that computes it is phase D (#599).
    stateTrait(
        ST.traitPresenceByYearEntry,
        ST.traitPresenceByYear,
        setOf(GedraDataType.formDoc),
        StateTraitClass.derived,
        "Per year, which of the form's traits have data -- a derived projection of the form's own data.",
    ) {
        primaryKey(ST.year)
        property(ST.year, "The year this record is for; the entry's primary key.", required = true) {
            type = SCT.integer
            minimum = 2000
            maximum = 2100
        }
        property(ST.presentTraits, "The trait ids that have data for this year.") {
            type = SCT.array
            items { type = SCT.string }
        }
    }

    // A **cross-kind** state trait (issue #597): the id a third-party store hands back when a gedra is synced to
    // it, keyed by the source so one gedra can be synced to several. It applies to more than one gedra kind --
    // whatever was synced -- which is the case that makes state a single `StateEntry` union rather than one per
    // kind: the id's shape has nothing to do with whether it is a formDoc or a wfData underneath. `asserted`:
    // an external fact a batch must never recompute away.
    stateTrait(
        ST.externalIdEntry,
        ST.externalId,
        setOf(GedraDataType.formDoc, GedraDataType.wfData),
        StateTraitClass.asserted,
        "The id a third-party store returned for this gedra, keyed by the source.",
    ) {
        primaryKey(ST.externalSource)
        property(ST.externalSource, "Which third-party store; the entry's primary key.", required = true) {
            maxLength = 64
        }
        property(ST.externalRef, "The id that store uses for this gedra.", required = true) { maxLength = 256 }
    }

    // A demo cfact (issue #599) declared globally, so a form's `cfacts` state may assert it and the state→cfact
    // bridge (`GedraDataService.assembleFormCfacts`) can union it into what an eligibility expression sees.
    // Nothing computes it as a request source; a form's stored state is what makes it present, which is the
    // whole point of the bridge. The real producers of a form's `cfacts` are the state derivers -- the survey's
    // (issue #657) and the per-workflow one (issue #784).
    cfact(ST.sampleFormReady, "sampleState", "The sample form has recorded that it is ready -- a demo form-state cfact.",
        scope = CScope.form)
}

/**
 * The demo state derivation (issue #599): reads a formDoc's data entries and records, per year, which trait ids
 * carry data that year -- filling the `traitPresenceByYear` state trait. The design's end-to-end vehicle: a
 * *derived*, non-workflow state keyed by a dimension (`year`) that is not `workflowId`, computed on create and
 * import and read back through the states cache.
 *
 * Gated by [ST.captureTraitPresenceByYear]: it runs only on a test instance for a client that lists that
 * feature (acme does), so it neither reaches production nor surprises a client that did not ask for it.
 */
/**
 * A trait save-time **validation** (issue #728): an expense report's reporting year may not be in the future,
 * refused before the write. The demonstrating half of the trait-function mechanism -- a check that JSON Schema
 * cannot express, because it turns on the runtime clock (`cxt.instanceNow()`) rather than a static bound, unlike
 * the trait's own `minimum`/`maximum` of 2000..2100.
 *
 * Deliberately a **single-field** rule, so it is safe on a merge fragment: it fires only when `year` is in the
 * data the caller sent, so a merge editing some other field never trips it on a year it did not touch (see
 * [GedraPrepForSaveFn] on why a save-time function must be fragment-safe). It returns the data unchanged -- a
 * pure validation -- and throws `KdrException.mkInput` to reject, which surfaces to the caller as a 400.
 *
 * Ungated: a real rule for every client that carries the trait.
 */
object ExpenseReportPrepForSaveFn : GedraPrepForSaveFn {
    override val appliesTo: Set<GedraDataType> = setOf(GedraDataType.formDoc)
    override val traitId: String = ST.expenseReport

    override fun prepForSave(cxt: KdrCxt, data: Map<String, Any?>): Map<String, Any?> {
        val year = data[ST.year].toOptLong() ?: return data
        // The latest year that is "now" anywhere on Earth: the new year first arrives at UTC+14 (Kiribati), so a
        // reporting year is only in the future when it is future for everyone. Reading the server's own zone
        // would wrongly refuse a filer east of it for the first hours of January -- the kind of thing a static
        // schema bound cannot get wrong because it never asks the clock, and this rule must.
        val latestCurrentYear = cxt.instanceNow().toLocalDateTime(UtcOffset(hours = 14).asTimeZone()).year
        if (year > latestCurrentYear) {
            throw KdrException.mkInput(
                "A reporting year cannot be in the future; $year is later than the current year $latestCurrentYear.",
            )
        }
        return data
    }
}

/**
 * The sample's create check (issue #2114): an owner files one expense report for a reporting year, so a second one for the
 * same year is refused at Create, on every path that makes a form, with a message naming the year. It reads the owner's
 * other forms, which an edit guard could not do for a form that does not exist yet, and an import's earlier documents.
 *
 * Gated by [ST.oneExpenseReportPerYear]: it runs only on a test instance for a client that lists that name in
 * `testFeatures`, so no other client, acme's tests among them, is touched.
 */
object OneExpenseReportPerYear : GedraCreateCheck {
    override val featureName: String = ST.oneExpenseReportPerYear

    override fun check(cxt: KdrCxt, creation: GedraCreation) {
        if (creation.kind != GedraDataType.formDoc) return
        val year = yearOf(creation.entries) ?: return
        val owners = GedraDataService.get(cxt).listGedras(
            cxt, GedraDataType.formDoc, ReadScope.ofClient(creation.client), Int.MAX_VALUE,
            rowFilter = { it.userId == creation.userId && yearOf(it.entries) == year },
        )
        if (owners.rows.isNotEmpty() || creation.earlierInImport.any { yearOf(it) == year }) {
            throw KdrException.mkInput("You already have an expense report for $year. Change that one rather than making another.")
        }
    }

    /** The reporting year of the expense report among [entries], if they hold one. */
    fun yearOf(entries: List<Map<String, Any?>>): Long? =
        entries.firstOrNull { it[GE.traitId] == ST.expenseReport }?.let { it[GE.data].toJsonMapOrEmpty()[ST.year].toOptLong() }
}

object TraitPresenceByYearDeriver : GedraStateDeriver {
    override val appliesTo: Set<GedraDataType> = setOf(GedraDataType.formDoc)
    override val featureName: String = ST.captureTraitPresenceByYear

    override fun derive(cxt: KdrCxt, state: GedraStateContext): List<Map<String, Any?>> {
        // Group trait ids by the `year` each entry's data carries -- expenseReport and yearly both have one; a
        // trait with no year simply contributes to no year. A sorted map + set keep the output deterministic.
        val byYear = sortedMapOf<Long, MutableSet<String>>()
        for (entry in state.row.entries) {
            val traitId = entry[GE.traitId].toOptStr() ?: continue
            val year = entry[GE.data].toJsonMapOrEmpty()[ST.year].toOptLong() ?: continue
            byYear.getOrPut(year) { sortedSetOf() }.add(traitId)
        }
        return byYear.map { (year, traits) ->
            mapOf(GE.traitId to ST.traitPresenceByYear, GE.data to mapOf(ST.year to year, ST.presentTraits to traits.toList()))
        }
    }
}
