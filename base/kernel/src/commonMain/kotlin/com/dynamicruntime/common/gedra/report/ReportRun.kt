package com.dynamicruntime.common.gedra.report

import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.util.formatDay
import kotlinx.datetime.LocalDate
import com.dynamicruntime.common.util.serverTimeZone
import kotlinx.datetime.TimeZone

/** The field names of a report run's and a report listing's wire forms (issue #981). */
@Suppress("ConstPropertyName")
object RRUN {
    // --- the run's inputs ---
    const val reportId = "reportId"
    const val client = "client"
    const val aggregate = "aggregate"
    const val groupBy = "groupBy"
    const val excludeEmpty = "excludeEmpty"

    // --- a row ---
    const val gedraId = "gedraId"
    const val values = "values"
    const val group = "group"
    const val count = "count"

    // --- the run's summary ---
    const val label = "label"
    const val mode = "mode"
    const val columns = "columns"
    const val scanned = "scanned"
    const val excluded = "excluded"

    // --- a column, as a listing or a summary describes it ---
    const val columnId = "columnId"
    const val path = "path"
    const val kind = "kind"
    const val combine = "combine"
    const val rollup = "rollup"
    const val multiValued = "multiValued"
    /** A text column's choices (issue #1438): its field's options, each a [value] and a [label], which the page names a value by. */
    const val choices = "choices"
    const val value = "value"

    // --- a report, as the listing describes it ---
    const val description = "description"
    const val configName = "configName"
    const val origin = "origin"
    const val template = "template"
    const val issues = "issues"
    /** Whether the nightly job stores snapshots of the report (issue #1033). */
    const val history = "history"
    /** The chart the report's grouped run opens on (issue #1771), as its definition declares it (`RDEF.chart`). */
    const val chart = "chart"
}

/** The field names of a report **snapshot** on the wire (issue #1033): a grouped run kept as it was. */
@Suppress("ConstPropertyName")
object RHIS {
    const val snapshotId = "snapshotId"
    const val takenAt = "takenAt"
    const val trigger = "trigger"
    const val launchName = "launchName"
    /** The run's rows: `{group, count, values}` per group, as the run endpoint pages them. */
    const val rows = "rows"
    /** Whether the rows were cut at the stored limit. */
    const val truncated = "truncated"
    /** Whether the snapshot was taken under the report's definition as it is bound now -- the same grouping and columns. */
    const val sameDefinition = "sameDefinition"
    /** On the history listing's summary: how many snapshots the report has for the client. */
    const val numSnapshots = "numSnapshots"
}

/** What took a snapshot (issue #1033): the nightly job, someone pressing the button, or a simulation making demo data. */
@Suppress("EnumEntryName")
enum class ReportSnapshotTrigger {
    /** The nightly report-history job. */
    scheduled,

    /** Someone asked for it, through the snapshot endpoint. */
    manual,

    /**
     * A simulation stored it as demo data (issue #1036), possibly dated in the past. Told apart so a series on a test
     * instance never reads as the nightly job having run.
     */
    simulated,
}

/** How a report is run (issue #981): one row per form, or one per group of forms. */
@Suppress("EnumEntryName")
enum class ReportMode {
    detail,
    aggregate,
}

/**
 * Whether this subject is left out of a run because a column of [excludeEmpty] has no value for it (issue #981) -- the
 * columns that must have one. Empty is [isEmptyReportValue]'s: no value, a blank, an empty list. A count of zero is
 * a value, so a count column never excludes.
 */
fun ReportSubject.isExcludedBy(excludeEmpty: List<BoundColumn>): Boolean =
    excludeEmpty.any { isEmptyReportValue(it.valueOf(this)) }

/**
 * This column's value for [subject], by its own combine -- each date in the form the column declares when
 * [exactDates] is asked (issue #1086; see [BoundPath.valueOf]), crossing between a day and a moment in [zone].
 */
fun BoundColumn.valueOf(subject: ReportSubject, exactDates: Boolean = false, zone: TimeZone = serverTimeZone): Any? =
    path.valueOf(subject, combine, exactDates, zone)

/**
 * Each of [columns]' value for [subject], by column id, in column order: a detail row's `values`. With [exactDates],
 * what a row of the report's generated type holds ([reportRowDefs]).
 */
fun detailValues(
    subject: ReportSubject, columns: List<BoundColumn>, exactDates: Boolean = false, zone: TimeZone = serverTimeZone,
): Map<String, Any?> = columns.associate { it.columnId to it.valueOf(subject, exactDates, zone) }

/**
 * One group of an aggregate run (issue #981): the [key] -- the grouped-by columns' values, in [groupBy] order, null
 * for a form with none -- how many forms are in it, and the rollups of the columns that declare one, by column id.
 */
class ReportGroup(val key: List<Any?>, val count: Int, val rollups: Map<String, Any?>)

/**
 * [subjects] grouped by the values of [groupBy] (issue #981), each group's rollups computed, the groups in key order
 * ([compareReportKeys]: values in order, nulls last) -- a total order, which a cursor over the groups needs. With no
 * [groupBy] the whole set is one group, under the empty key, so an aggregate run without grouping is a total row.
 *
 * A rollup combines the column's value from each form of the group that has one: a `sum` of the forms' totals, the
 * `count` of forms with a value, the `max` of their dates. Two forms are in one group when their keys are equal as
 * report values ([reportValueKey]) -- `2` and `2.0` are one year. With [exactDates] (issue #1086) a day and a
 * timestamp within it are one group too, since each is brought to the column's form before it is a key -- and a
 * rollup's values before they are rolled up.
 */
fun aggregateReport(
    subjects: List<ReportSubject>,
    groupBy: List<BoundColumn>,
    rolled: List<BoundColumn>,
    exactDates: Boolean = false,
    zone: TimeZone = serverTimeZone,
): List<ReportGroup> {
    class Acc(val key: List<Any?>) {
        var count = 0
        val values: Map<String, MutableList<Any>> = rolled.associate { it.columnId to mutableListOf() }
    }
    // Keyed by each value's identity as a report value, then ordered once at the end.
    val groups = LinkedHashMap<List<String>, Acc>()
    for (subject in subjects) {
        val key = groupBy.map { it.valueOf(subject, exactDates, zone) }
        val acc = groups.getOrPut(key.map(::reportValueKey)) { Acc(key) }
        acc.count++
        for (column in rolled) {
            column.valueOf(subject, exactDates, zone)?.takeUnless { isEmptyReportValue(it) }?.let { acc.values.getValue(column.columnId).add(it) }
        }
    }
    return groups.values.sortedWith { a, b -> compareReportKeys(a.key, b.key) }.map { acc ->
        ReportGroup(
            acc.key, acc.count,
            rolled.associate { c -> c.columnId to combineReportValues(acc.values.getValue(c.columnId), c.kind, c.column.rollup!!) },
        )
    }
}

/**
 * A report value as its wire form (issue #981): a day as its `yyyy-MM-dd` text -- a `LocalDate` has no JSON form of
 * its own -- a list element by element, and anything else as it is (an `Instant` is written as ISO text by the
 * JSON formatter). [depth] bounds the walk, as a value's nesting is bounded by its path.
 */
fun reportWireValue(value: Any?, depth: Int = 0): Any? = when (value) {
    is LocalDate -> value.formatDay()
    is List<*> -> if (depth > RPT.maxFields) null else value.map { reportWireValue(it, depth + 1) }
    else -> value
}

/**
 * A column as a listing or a run's summary describes it (issue #981): what it reads, and how it was bound. Each choice's
 * label goes through [copy] (issue #1600), since a search keyword's report label is a template pulling the client's
 * copy; a field's label is plain text, which the backend's pass leaves as it is. [copy] has no default, so every caller
 * decides: the client's copy for anything a page or a snapshot shows, the identity only where the text is a key.
 *
 * A field whose choices are drawn from a source ([BoundPath.choicesSource], a form's type) has them from [sourced]
 * (issue #1949), which asks the client's source as the forms list does, after the choices of any place it ends that
 * lists its own; with none given, it shows its stored values.
 *
 * Theme: #TPLPS.
 */
fun BoundColumn.describe(
    sourced: (source: String, field: String) -> List<SchOption> = { _, _ -> emptyList() },
    copy: (String) -> String,
): Map<String, Any?> = buildMap {
    put(RRUN.columnId, columnId)
    put(RRUN.label, column.label)
    put(RRUN.path, column.path)
    put(RRUN.kind, kind.name)
    put(RRUN.combine, combine.name)
    column.rollup?.let { put(RRUN.rollup, it.name) }
    put(RRUN.multiValued, path.multiValued)
    // Only while the column's value is still the field's text: a count or a sum is not a choice.
    if (kind == ReportKind.string) {
        val source = path.choicesSource
        val field = (path.path as? FormPath)?.fields?.lastOrNull()
        val drawn = if (source != null && field != null) sourced(source, field) else emptyList()
        // A place that lists its options is named by them, a value both have by the listed label.
        val choices = path.choices + drawn.filter { d -> path.choices.none { it.value == d.value } }
        if (choices.isNotEmpty()) put(RRUN.choices, choices.map { mapOf(RRUN.value to it.value, RRUN.label to copy(it.label)) })
    }
}
