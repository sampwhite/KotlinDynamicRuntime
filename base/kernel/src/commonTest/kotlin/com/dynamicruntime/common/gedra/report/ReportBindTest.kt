package com.dynamicruntime.common.gedra.report

import com.dynamicruntime.common.context.LiteCxt
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.CTAK
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.util.Parsed
import com.dynamicruntime.common.util.ProblemCode
import com.dynamicruntime.common.util.toJsonListOfMaps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Binding a report to a scope (issue #980): each check over a scope built by hand -- traits, compiled types and
 * workflows, no boot -- refusing with one problem, and a report that holds up binding every column.
 */
class ReportBindTest {
    private val cxt = LiteCxt()
    private val ns = "rpt.test"

    private val config = gedraConfig(cxt, "reports", ns) {
        trait("AuditEntry", "audit", setOf(GedraDataType.formDoc), "A site audit.") {
            property("auditor", "Who audited.")
            property("grade", "How it did.") { option("pass", "Passed"); option("fail", "Failed") }
            property("region", "Where.") { optionsSource("regions") }
            property("visitedOn", "The visit.") { dayOnlyDate() }
            property("loggedAt", "When it was logged.") { dateTime() }
            property("revisits", "Later visits.") { type = SCT.array; items { dayOnlyDate() } }
            property("score", "A score.") { type = SCT.integer }
            property("passed", "Whether it passed.") { type = SCT.boolean }
            property("tags", "Tags.") { type = SCT.array; items { type = SCT.string } }
            property("findings", "Findings.") {
                type = SCT.array
                items {
                    type = SCT.kObject
                    property("severity", "How bad.")
                    property("cost", "What it costs.") { type = SCT.number }
                }
            }
            property("contact", "Who to call.") { ref("Contact") }
            property("payment", "How it was paid.") { ref("Payment") }
        }
        type("Contact") {
            type = SCT.kObject
            property("email", "An email.")
        }
        trait("YearlyEntry", "yearly", setOf(GedraDataType.formDoc), "One year.") {
            primaryKey("year")
            property("year", "The year.", required = true) { type = SCT.integer }
            property("note", "A note.")
        }
        trait("QuarterlyEntry", "quarterly", setOf(GedraDataType.formDoc), "One quarter.") {
            primaryKey("year", "quarter")
            property("year", "The year.", required = true) { type = SCT.integer }
            property("quarter", "The quarter.", required = true)
            property("amount", "An amount.") { type = SCT.number }
        }
        trait("ProfileEntry", "profile", setOf(GedraDataType.userData), "A user's profile.") {
            property("bio", "A bio.")
        }
        workflow("intake", WfEntry.creation) {
            task("start", "Start") { trait("audit"); save("s", "Create") }
        }
        workflow("review", WfEntry.normal) {
            task("collect", "Collect") { trait("audit"); save("s", "Save", WfSaveKind.edit) }
            task("signoff", "Sign off") { approval("signedOff", "Approve?", "Approve") }
        }
    }

    // A discriminated union, written raw: the entry's `payment` is a card or cash, each with its own fields.
    private val unionDefs = mapOf(
        "$ns.Payment" to mapOf(
            SCH.type to SCT.kObject,
            SCH.oneOf to listOf(mapOf(SCH.dRef to $$"#/$defs/$$ns.Card"), mapOf(SCH.dRef to $$"#/$defs/$$ns.Cash")),
            SCH.discriminator to mapOf(SCH.propertyName to "kind"),
        ),
        // Both declare `total` as a number; they disagree on `settled`, a flag on a card and a count on cash.
        // Both date `paidOn` by the day; `clearedOn` is a day on a card and a moment on cash (issue #1086).
        // Both declare a `till`: a card lists its choices, and cash draws its own from a source (issue #1949).
        "$ns.Card" to with(
            dated(
                branch("card", "last4" to SCT.string, "total" to SCT.number, "settled" to SCT.boolean),
                "paidOn" to SFMT.date, "clearedOn" to SFMT.date,
            ),
            "till" to mapOf(SCH.type to SCT.string, SCH.options to listOf(mapOf("value" to "front", SCH.label to "Front desk"))),
        ),
        "$ns.Cash" to with(
            dated(
                branch("cash", "tendered" to SCT.number, "total" to SCT.number, "settled" to SCT.integer),
                "paidOn" to SFMT.date, "clearedOn" to SFMT.dateTime,
            ),
            "till" to mapOf(SCH.type to SCT.string, SCH.optionsSource to "tills"),
        ),
    )

    /** [type] with a date property per [fields] entry, of the format given. */
    private fun dated(type: Map<String, Any?>, vararg fields: Pair<String, String>): Map<String, Any?> =
        type + (SCH.properties to (type[SCH.properties] as Map<*, *>) + fields.associate { (name, format) ->
            name to mapOf(SCH.type to SCT.string, SCH.format to format)
        })

    /** [type] with [property] added to its properties. */
    private fun with(type: Map<String, Any?>, property: Pair<String, Map<String, Any?>>): Map<String, Any?> =
        type + (SCH.properties to (type[SCH.properties] as Map<*, *>) + property)

    private fun branch(kind: String, vararg fields: Pair<String, String>) = mapOf(
        SCH.type to SCT.kObject,
        SCH.properties to mapOf("kind" to mapOf(SCH.type to SCT.string, SCH.const to kind)) +
            fields.associate { (name, type) -> name to mapOf(SCH.type to type) },
    )

    private val scope = ReportScope(
        formTraits = config.traits.filterValues { GedraDataType.formDoc in it.appliesTo },
        types = parseSchemaTypes(config.defs + unionDefs),
        workflows = config.workflows,
    )

    private fun report(
        vararg columns: ReportColumn,
        groupBy: List<String> = emptyList(),
        excludeEmpty: List<String> = emptyList(),
        label: String = "A report",
        chart: ReportChart? = null,
    ) = ClientReport("sites", label, columns.toList(), groupBy = groupBy, excludeEmpty = excludeEmpty, chart = chart)

    private fun col(id: String, path: String, kind: ReportKind? = null, combine: ReportCombine? = null, rollup: ReportCombine? = null) =
        ReportColumn(id, id.replaceFirstChar { it.uppercase() }, path, kind, combine, rollup)

    private fun bound(path: String): BoundPath = assertIs<Parsed.Ok<BoundPath>>(bindReportPath(path, scope)).value

    @Test
    fun aKeywordPathOffersEachKeywordByItsReportLabel() {
        // Shown by its report label (issue #1600), a template the backend resolves in the client's copy.
        for (path in listOf("workflow.review.${RWF.ctaKeyword}", "meta.${RMETA.ctaKeywords}")) {
            assertEquals(CTAK.keywords.map { it.name to it.copy.reportLabel }, bound(path).choices.map { it.value to it.label }, path)
        }
        assertEquals(emptyList(), bound("workflow.review.${RWF.ctaTask}").choices)
        assertEquals(emptyList(), bound("meta.${RMETA.cfacts}").choices)
    }

    /** The one problem binding [path] reports: its code, and that its message names [mentions]. */
    private fun refusal(path: String, code: ProblemCode, mentions: String) {
        val problem = assertIs<Parsed.Failed>(bindReportPath(path, scope)).problems.single()
        assertEquals(code, problem.code, problem.message)
        assertTrue(mentions in problem.message, problem.message)
    }

    private fun reportRefusal(report: ClientReport, code: ProblemCode, mentions: String) {
        val problem = assertIs<Parsed.Failed>(bindReport(report, scope)).problems.single()
        assertEquals(code, problem.code, problem.message)
        assertTrue(mentions in problem.message, problem.message)
    }

    @Test
    fun aReportThatHoldsUpBindsEveryColumn() {
        val r = bindReport(
            report(
                col("auditor", "form.audit.auditor"),
                col("years", "form.yearly[*].year", combine = ReportCombine.count, rollup = ReportCombine.sum),
                col("status", "meta.formStatus"),
                groupBy = listOf("auditor"),
                excludeEmpty = listOf("years"),
            ),
            scope,
        )
        val columns = assertIs<Parsed.Ok<BoundReport>>(r).value.columns
        assertEquals(listOf("auditor", "years", "status"), columns.map { it.columnId })
        assertEquals(ReportCombine.first, columns[0].combine)
        assertEquals(ReportKind.number, columns[1].kind)
    }

    @Test
    fun formPathsBindToTheKindAndMultiplicityTheSchemaSays() {
        bound("form.audit.auditor").let { assertEquals(ReportKind.string, it.kind); assertFalse(it.multiValued) }
        assertEquals(ReportKind.date, bound("form.audit.visitedOn").kind)
        assertEquals(ReportKind.number, bound("form.audit.score").kind)
        assertEquals(ReportKind.boolean, bound("form.audit.passed").kind)
        // An array of values, and a field under an array of objects, are several.
        bound("form.audit.tags").let { assertEquals(ReportKind.string, it.kind); assertTrue(it.multiValued) }
        bound("form.audit.findings.cost").let { assertEquals(ReportKind.number, it.kind); assertTrue(it.multiValued) }
        // A `$ref` is followed, and a union's field is found in the branch that declares it.
        assertEquals(ReportKind.string, bound("form.audit.contact.email").kind)
        assertEquals(ReportKind.number, bound("form.audit.payment.tendered").kind)
        // Every branch declaring a field is consulted: agreeing, its kind; disagreeing, text, so no branch's values
        // are read as another's kind and shown blank.
        assertEquals(ReportKind.number, bound("form.audit.payment.total").kind)
        assertEquals(ReportKind.string, bound("form.audit.payment.settled").kind)
        // An envelope field has the vocabulary's kind.
        assertEquals(ReportKind.date, bound("form.audit.@updatedAt").kind)
    }

    // The labels a page shows a choice by (issue #1438): a text field's options, carried to the column's description.
    @Test
    fun aTextFieldThatOffersChoicesBindsThemAndTheColumnDescribesThem() {
        assertEquals(listOf("pass" to "Passed", "fail" to "Failed"), bound("form.audit.grade").choices.map { it.value to it.label })
        assertTrue(bound("form.audit.auditor").choices.isEmpty())
        val columns = assertIs<Parsed.Ok<BoundReport>>(bindReport(report(col("grade", "form.audit.grade"), col("auditor", "form.audit.auditor")), scope))
            .value.columns
        val described = columns.first().describe { it }[RRUN.choices].toJsonListOfMaps()
        assertEquals(listOf(mapOf(RRUN.value to "pass", RRUN.label to "Passed"), mapOf(RRUN.value to "fail", RRUN.label to "Failed")), described)
        assertFalse(columns.last().describe { it }.containsKey(RRUN.choices))
    }

    // A field whose choices are drawn from a source (issue #1949): bound with the source, and described with the choices
    // the caller asks it for, by the field's name -- none when it asks for none.
    @Test
    fun aFieldWhoseChoicesAreSourcedIsDescribedWithWhatItsSourceGives() {
        assertEquals("regions", bound("form.audit.region").choicesSource)
        assertNull(bound("form.audit.grade").choicesSource)
        assertNull(bound("form.audit.auditor").choicesSource)
        val column = assertIs<Parsed.Ok<BoundReport>>(bindReport(report(col("region", "form.audit.region")), scope)).value.columns.single()
        assertFalse(column.describe { it }.containsKey(RRUN.choices))
        val asked = mutableListOf<Pair<String, String>>()
        val described = column.describe({ source, field ->
            asked.add(source to field)
            listOf(SchOption("west", "The West"))
        }) { it }[RRUN.choices].toJsonListOfMaps()
        assertEquals(listOf("regions" to "region"), asked)
        assertEquals(listOf(mapOf(RRUN.value to "west", RRUN.label to "The West")), described)
        // A count is not a choice.
        val counted = assertIs<Parsed.Ok<BoundReport>>(
            bindReport(report(col("region", "form.audit.region", combine = ReportCombine.count)), scope),
        ).value.columns.single()
        assertFalse(counted.describe({ _, _ -> listOf(SchOption("west", "The West")) }) { it }.containsKey(RRUN.choices))
        // A field one place lists the choices of and another draws them for: both, a value both have by the listed label.
        assertEquals("tills", bound("form.audit.payment.till").choicesSource)
        val till = assertIs<Parsed.Ok<BoundReport>>(bindReport(report(col("till", "form.audit.payment.till")), scope))
            .value.columns.single()
        val tills = till.describe({ _, _ -> listOf(SchOption("front", "Front"), SchOption("back", "Back office")) }) { it }
        assertEquals(
            listOf("front" to "Front desk", "back" to "Back office"),
            tills[RRUN.choices].toJsonListOfMaps().map { it[RRUN.value] to it[RRUN.label] },
        )
    }

    // Which form a date takes where a path reads it (issue #1086): what a typed run brings each value to.
    @Test
    fun aDateIsADayOnlyWhereTheSchemaDeclaresOneEverywhereThePathEnds() {
        assertTrue(bound("form.audit.visitedOn").dayOnly)
        // An array of days is several days.
        bound("form.audit.revisits").let { assertTrue(it.dayOnly); assertTrue(it.multiValued) }
        // A timestamp field is one; so are an entry's own dates and a form's, which no schema declares.
        bound("form.audit.loggedAt").let { assertEquals(ReportKind.date, it.kind); assertFalse(it.dayOnly) }
        assertFalse(bound("form.audit.@updatedAt").dayOnly)
        assertFalse(bound("meta.createdAt").dayOnly)
        // What is not a date is not a day.
        assertFalse(bound("form.audit.auditor").dayOnly)
        // In a union, a day when every branch declaring the field says so; one branch saying a moment and the
        // column promises neither form.
        assertTrue(bound("form.audit.payment.paidOn").dayOnly)
        bound("form.audit.payment.clearedOn").let { assertEquals(ReportKind.date, it.kind); assertFalse(it.dayOnly) }
    }

    @Test
    fun aColumnIsADayOnlyWhenItsValueIsADateTheSchemaDeclaresOne() {
        fun column(c: ReportColumn) = assertIs<Parsed.Ok<BoundReport>>(bindReport(report(c), scope)).value.columns.single()
        assertTrue(column(col("v", "form.audit.visitedOn")).dayOnly)
        assertTrue(column(col("v", "form.audit.visitedOn", kind = ReportKind.date)).dayOnly)
        // Declared text, it is read as text.
        column(col("v", "form.audit.visitedOn", kind = ReportKind.string)).let {
            assertEquals(ReportKind.string, it.kind)
            assertFalse(it.dayOnly)
            // And its path no longer says "a day": that is a fact about a date, and this reads none.
            assertFalse(it.path.dayOnly)
        }
        // A text field read as dates: the schema says nothing of the form its values take.
        column(col("a", "form.audit.auditor", kind = ReportKind.date)).let {
            assertEquals(ReportKind.date, it.kind)
            assertFalse(it.dayOnly)
        }
        // The earliest of several days is a day; how many there are is a number.
        assertTrue(column(col("first", "form.audit.revisits", combine = ReportCombine.min)).dayOnly)
        assertFalse(column(col("n", "form.audit.revisits", combine = ReportCombine.count)).dayOnly)
    }

    @Test
    fun aKeyedTraitsSelectorDecidesHowManyEntriesAPathReads() {
        bound("form.yearly[2024].note").let { assertEquals(listOf("year"), it.pkFields); assertFalse(it.multiValued) }
        assertTrue(bound("form.yearly[*].note").multiValued)
        assertFalse(bound("form.quarterly[2024,Q1].amount").multiValued)
        // A named selector leaving a key field open reads every entry it matches.
        assertTrue(bound("form.quarterly[year=2024].amount").multiValued)
        assertFalse(bound("form.quarterly[quarter=Q1,year=2024].amount").multiValued)
    }

    @Test
    fun aFormPathMustNameATraitTheFormsCanCarry() {
        refusal("form.nothing.x", ReportBindProblem.unknownTrait, "'nothing'")
        // A trait that exists, but not on forms.
        refusal("form.profile.bio", ReportBindProblem.unknownTrait, "'profile'")
    }

    @Test
    fun aSelectorMustFitTheTraitsKey() {
        refusal("form.audit[1].auditor", ReportBindProblem.selector, "not keyed")
        refusal("form.yearly.note", ReportBindProblem.selector, "keyed by year")
        refusal("form.quarterly[2024].amount", ReportBindProblem.selector, "gives 1 value")
        refusal("form.quarterly[month=2].amount", ReportBindProblem.selector, "'month' is not a key field")
        // Each key value reads as its field's kind: the year is a number, the quarter text.
        refusal("form.yearly[last].note", ReportBindProblem.selector, "not a number")
        refusal("form.quarterly[year=soon].amount", ReportBindProblem.selector, "'soon'")
    }

    @Test
    fun theFieldPathMustExistAndEndAtAValue() {
        refusal("form.audit.inspector", ReportBindProblem.unknownField, "no field 'inspector'")
        refusal("form.audit.contact.phone", ReportBindProblem.unknownField, "'contact' has no field 'phone'")
        refusal("form.audit.payment.cheque", ReportBindProblem.unknownField, "'payment' has no field 'cheque'")
        refusal("form.audit.contact", ReportBindProblem.notScalar, "'contact' is an object")
        refusal("form.audit.findings", ReportBindProblem.notScalar, "'findings' is an object")
    }

    @Test
    fun aWorkflowPathMustNameAWorkflowAndAnApprovalTaskTheScopeHas() {
        assertEquals(ReportKind.string, bound("workflow.review.category").kind)
        assertEquals(ReportKind.boolean, bound("workflow.review.approval[signoff].approved").kind)
        refusal("workflow.elsewhere.category", ReportBindProblem.unknownWorkflow, "'elsewhere'")
        refusal("workflow.review.approval[later].approved", ReportBindProblem.unknownWorkflow, "no task 'later'")
        refusal("workflow.review.approval[collect].approved", ReportBindProblem.unknownWorkflow, "not an approval task")
        // A creation workflow has no place on a form to report.
        refusal("workflow.intake.category", ReportBindProblem.unknownWorkflow, "is a creation workflow")
    }

    @Test
    fun userAndMetaPathsBindFromTheirVocabulary() {
        bound("user.labels").let { assertEquals(ReportKind.string, it.kind); assertTrue(it.multiValued) }
        assertEquals(ReportKind.date, bound("meta.createdAt").kind)
        // The parser's own refusal comes through unchanged.
        refusal("user.shoeSize", ReportPathProblem.unknownAttribute, "'shoeSize'")
    }

    @Test
    fun theReportsShapeIsChecked() {
        reportRefusal(report(), ReportBindProblem.shape, "no columns")
        reportRefusal(report(col("a", "user.email"), label = " "), ReportBindProblem.shape, "no label")
        reportRefusal(report(col("a", "user.email"), col("a", "user.name")), ReportBindProblem.shape, "'a' is used twice")
        reportRefusal(report(ReportColumn("a", "", "user.email")), ReportBindProblem.shape, "'a' has no label")
        reportRefusal(report(col("a", "user.email"), groupBy = listOf("b")), ReportBindProblem.shape, "groupBy names 'b'")
        reportRefusal(report(col("a", "user.email"), excludeEmpty = listOf("a", "a")), ReportBindProblem.shape, "twice")
    }

    @Test
    fun aColumnsPathProblemNamesTheColumnAndThePath() {
        reportRefusal(
            report(col("ok", "user.email"), col("who", "form.audit.inspector")),
            ReportBindProblem.unknownField,
            "Column 'who' reads 'form.audit.inspector'",
        )
        // A path that does not parse is reported with the parser's code.
        reportRefusal(report(col("bad", "nowhere.x")), ReportPathProblem.unknownSource, "Column 'bad'")
    }

    @Test
    fun aDeclaredKindMustBeOneTheValueReadsAs() {
        // Anything reads as text, and text as anything the author says it holds.
        assertIs<Parsed.Ok<BoundReport>>(bindReport(report(col("s", "form.audit.score", ReportKind.string)), scope))
        assertIs<Parsed.Ok<BoundReport>>(bindReport(report(col("y", "form.audit.auditor", ReportKind.number)), scope))
        reportRefusal(report(col("p", "form.audit.passed", ReportKind.number)), ReportBindProblem.kindMismatch, "declared number")
    }

    @Test
    fun combineAndRollupMustSuitTheKind() {
        reportRefusal(report(col("a", "form.audit.tags", combine = ReportCombine.sum)), ReportBindProblem.badCombine, "combines by sum")
        reportRefusal(report(col("a", "form.audit.auditor", rollup = ReportCombine.avg)), ReportBindProblem.badCombine, "rolls up by avg")
        // A list rolls up only by count.
        reportRefusal(report(col("a", "form.audit.tags", rollup = ReportCombine.max)), ReportBindProblem.badCombine, "only by count")
        assertIs<Parsed.Ok<BoundReport>>(bindReport(report(col("a", "form.audit.tags", rollup = ReportCombine.count)), scope))
        // A count rolls up as the number it is.
        assertIs<Parsed.Ok<BoundReport>>(
            bindReport(report(col("a", "form.audit.tags", combine = ReportCombine.count, rollup = ReportCombine.sum)), scope),
        )
    }

    @Test
    fun aGroupedByColumnMustHaveOneValue() {
        reportRefusal(report(col("tags", "form.audit.tags"), groupBy = listOf("tags")), ReportBindProblem.groupByList, "'tags'")
        assertIs<Parsed.Ok<BoundReport>>(
            bindReport(report(col("tags", "form.audit.tags", combine = ReportCombine.first), groupBy = listOf("tags")), scope),
        )
    }

    // Issue #1771: a chart draws the groups of the report's own grouped run, measured by a number per group.
    @Test
    fun aChartMustDrawGroupsOfANumberThatForAPieAddsUp() {
        val auditor = col("auditor", "form.audit.auditor")
        val score = col("score", "form.audit.score", rollup = ReportCombine.sum)
        val average = col("average", "form.audit.score", rollup = ReportCombine.avg)
        val latest = col("latest", "form.audit.visitedOn", rollup = ReportCombine.max)
        val visits = col("visits", "form.audit.revisits", rollup = ReportCombine.count)
        val plain = col("plain", "form.audit.score")
        val listed = col("listed", "form.audit.score", rollup = ReportCombine.list)
        fun charted(kind: ReportChartKind, measure: String?, groupBy: List<String> = listOf("auditor")) =
            report(auditor, score, average, latest, visits, plain, listed, groupBy = groupBy, chart = ReportChart(kind, measure))

        // The count, a sum, and a count of a list's values all draw either way; an average draws only as bars.
        for (measure in listOf(null, "score", "visits")) {
            for (kind in ReportChartKind.entries) assertIs<Parsed.Ok<BoundReport>>(bindReport(charted(kind, measure), scope))
        }
        assertIs<Parsed.Ok<BoundReport>>(bindReport(charted(ReportChartKind.bar, "average"), scope))

        reportRefusal(charted(ReportChartKind.bar, null, groupBy = emptyList()), ReportBindProblem.chart, "groups by nothing")
        reportRefusal(charted(ReportChartKind.bar, "nope"), ReportBindProblem.chart, "not one of its columns")
        reportRefusal(charted(ReportChartKind.bar, "auditor"), ReportBindProblem.chart, "which it groups by")
        // And it says which rollups would draw it: a number per group, and for a pie, one that adds up (issue #1894).
        reportRefusal(charted(ReportChartKind.bar, "plain"), ReportBindProblem.chart, "has no rollup")
        reportRefusal(charted(ReportChartKind.bar, "plain"), ReportBindProblem.chart, "rollup: first, count, sum, min, max, or avg.")
        // A list per group draws nothing, though its values are numbers.
        reportRefusal(charted(ReportChartKind.bar, "listed"), ReportBindProblem.chart, "to a list, not a number")
        reportRefusal(charted(ReportChartKind.pie, "plain"), ReportBindProblem.chart, "rollup: count or sum.")
        reportRefusal(charted(ReportChartKind.bar, "latest"), ReportBindProblem.chart, "to a date, not a number")
        reportRefusal(charted(ReportChartKind.pie, "average"), ReportBindProblem.chart, "rolls up by avg")
    }
}
