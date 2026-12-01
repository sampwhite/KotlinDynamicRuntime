package com.dynamicruntime.common.datafile

/**
 * The `summarizeTable` function's name, its settings, and its schema names (issue #1883). Each name matches its value. In
 * the kernel (issue #1956), so the browser reads a type's usages -- its stored summaries, which a form shows following
 * the grid -- by the names the server builds them from.
 *
 * Theme: #DTABL.
 */
@Suppress("ConstPropertyName")
object STF {
    /** The `fn` discriminator this function is declared under. */
    const val fn = "summarizeTable"

    /** The property the summary is stored in -- one the type declares `g-derived`. */
    const val target = "target"

    /**
     * The field whose rows are summed up: a property of the same type holding a CSV table, or a list of objects edited as
     * a grid (issue #1953).
     */
    const val table = "table"

    /** The column summed up: a property of the table's row type. Absent, a count of the rows. */
    const val column = "column"

    /** How: one of `TableSummary.combines` -- count, sum, avg, min, or max. */
    const val combine = "combine"

    /** The schema namespace and type name for this function's settings. */
    const val namespace = "kdr.sfnts"
    const val initDataType = "SummarizeTable"
}
