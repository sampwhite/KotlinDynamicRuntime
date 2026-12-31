package com.dynamicruntime.webapp

import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.childPath
import com.dynamicruntime.common.schema.gridListRowType
import com.dynamicruntime.common.schema.isDataTable
import com.dynamicruntime.common.table.TableSummaryUsage
import com.dynamicruntime.common.table.jsonValueOf
import com.dynamicruntime.common.table.valueOf
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import kotlinx.coroutines.awaitCancellation
import react.ChildrenBuilder
import react.FC
import react.Props
import react.use
import react.useEffect
import react.useState

/*
 * A trait's **stored summaries following the grid** (issue #1956). A `summarizeTable` usage in a trait's `g-onWrite`
 * stores a summary of a table -- a claim's line count, its total, its last day -- in a derived field when the form is
 * saved. While the form is edited, the field shows that summary as the grid now has it, worked out in the page by the
 * kernel's code a save runs ([valueOf]: `TableSummary.summarize`, then the target's type), so it changes as the rows do
 * and matches what the save stores. It is shown, never sent: the save works it out again, and the field stays
 * read-only, as a derived field is.
 *
 * The usages are the served schema's ([SchType.onWrite], read by `tableSummaryUsages`); the rows a table field's grid's,
 * through the page's [TableDrafts] ([TableDrafts.rowsOf]), and a list's the form's own values.
 *
 * Theme: #DTABL.
 */

/**
 * What [usage]'s target shows on a form being edited, in an object of [type] holding [values]: the summary of the rows
 * of its table -- a table field's from its grid, [gridRows] (null when there is no grid, or it has not read its file
 * yet), a list's from [values] -- or, with no rows to work from, the value the field holds, as it was stored. Null when
 * the summary has none, which a save stores as no value, and for a table field that names no file and whose grid has
 * nothing unsaved ([gridUnsaved] false): its Save uploads no file, and a save stores no summary of no table -- not even
 * a count of none, which an uploaded empty table gets.
 */
fun liveSummaryValue(
    usage: TableSummaryUsage,
    type: SchType,
    values: Map<String, Any?>,
    gridRows: List<Map<String, Any?>>?,
    gridUnsaved: Boolean = false,
): Any? {
    val stored = values[usage.target]
    val field = type.properties[usage.table]?.valueType ?: return stored
    val target = type.properties[usage.target]?.valueType ?: return stored
    val rowType = field.fileRowType ?: field.gridListRowType() ?: return stored
    val rows = if (field.isDataTable()) {
        val rows = gridRows ?: return stored
        if (values[usage.table].toOptStr().isNullOrBlank() && !gridUnsaved) return null
        rows
    } else {
        values[usage.table].toJsonListOrEmpty().map { it.toJsonMapOrEmpty() }
    }
    return storedForm(usage.valueOf(rows, rowType, target))
}

/**
 * [value], a summary as the kernel works it out, as the stored form reads back: a moment (issue #1958) as its ISO text
 * and a day as its own, also in a grouped summary's map -- so the field shows it as it shows the value once saved, a
 * moment in the client's zone rather than as the kernel's own text.
 */
internal fun storedForm(value: Any?): Any? = when (value) {
    is Map<*, *> -> value.entries.associate { (k, v) -> k.toString() to jsonValueOf(v) }
    else -> jsonValueOf(value)
}

external interface LiveSummaryFieldProps : Props {
    /** The summary the field shows. */
    var usage: TableSummaryUsage

    /** The object the field and its table are properties of, and its values. */
    var objectType: SchType
    var values: Map<String, Any?>

    /** The object's path in the form's values: its table field's is beside the field's. */
    var path: String

    /** Draws the field, read-only, holding the value given. */
    var draw: (ChildrenBuilder, Any?) -> Unit
}

/**
 * A stored summary's field on a form being edited ([liveSummaryValue]), drawn again whenever its table's grid changes
 * its rows ([TableDrafts.watchRows]) -- a list's rows are the form's values, which draw it again themselves.
 */
val LiveSummaryField = FC<LiveSummaryFieldProps> { props ->
    val drafts = use(TableDraftsContext)
    val scope = use(TableDraftsScopeContext)
    val tablePath = childPath(props.path, props.usage.table)
    val redraw = useState(0).component2()
    useEffect(drafts, scope, tablePath) {
        val stop = drafts?.watchRows(TableDraftKey(scope, tablePath)) { redraw { it + 1 } } ?: return@useEffect
        try {
            awaitCancellation()
        } finally {
            stop()
        }
    }
    val key = TableDraftKey(scope, tablePath)
    val rows = drafts?.rowsOf(key)
    props.draw(this, liveSummaryValue(props.usage, props.objectType, props.values, rows, drafts?.unsavedAt(key) == true))
}
