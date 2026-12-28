package com.dynamicruntime.webapp

import com.dynamicruntime.common.datafile.STF
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.table.TableSummaryUsage
import com.dynamicruntime.common.table.tableSummaryUsages
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A trait's stored summaries following the grid while its form is edited (issue #1956): pure, under Node. */
class LiveSummariesTest {
    private val types = parseSchemaTypes(
        mapOf(
            "ns.Line" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf("amount" to mapOf(SCH.type to SCT.number), "day" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.date)),
            ),
            "ns.Claim" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    // A table field: a CSV file whose rows are the grid's.
                    "lines" to mapOf(
                        SCH.type to SCT.string, SCH.format to SFMT.dataFile, SCH.fileKinds to listOf("csv"),
                        SCH.fileRows to mapOf(SCH.dRef to "ns.Line"),
                    ),
                    // A list of objects: its rows are the form's own values.
                    "items" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.dRef to "ns.Line")),
                    "total" to mapOf(SCH.type to SCT.number, SCH.derived to true),
                    "itemTotal" to mapOf(SCH.type to SCT.number, SCH.derived to true, SCH.maximum to 1000),
                    "note" to mapOf(SCH.type to SCT.string),
                ),
                SCH.onWrite to listOf(
                    mapOf("fn" to STF.fn, STF.target to "total", STF.table to "lines", STF.column to "amount", STF.combine to "sum"),
                    mapOf("fn" to STF.fn, STF.target to "itemTotal", STF.table to "items", STF.column to "amount", STF.combine to "sum"),
                ),
            ),
        ),
    )
    private val claim = types.getValue("ns.Claim")
    private fun usage(target: String) = claim.tableSummaryUsages().single { it.target == target }

    @Test
    fun aTableFieldsSummaryFollowsItsGridAndOtherwiseShowsWhatWasStored() {
        val values = mapOf("lines" to "gd.df.c.1", "total" to 99L)
        val rows = listOf(mapOf("amount" to 12.5, "day" to LocalDate(2026, 11, 2)), mapOf("amount" to 30L))
        assertEquals(42.5, liveSummaryValue(usage("total"), claim, values, rows))
        // No grid yet, or none on this page: the value as stored.
        assertEquals(99L, liveSummaryValue(usage("total"), claim, values, null))
        // A grid emptied of rows has no total, as a save stores none.
        assertNull(liveSummaryValue(usage("total"), claim, values, emptyList()))
    }

    @Test
    fun aTableWithNoFileAndNothingUnsavedShowsNoSummaryAsTheSaveStoresNone() {
        // A count of an empty table is 0 -- but a field that names no file, its empty grid untouched, uploads nothing on
        // Save, and a save stores no summary of no table.
        val count = TableSummaryUsage("count", "lines", null, ReportCombine.count)
        val withCount = parseSchemaTypes(
            mapOf(
                "ns.Line" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("amount" to mapOf(SCH.type to SCT.number))),
                "ns.C" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "lines" to mapOf(
                            SCH.type to SCT.string, SCH.format to SFMT.dataFile, SCH.fileKinds to listOf("csv"),
                            SCH.fileRows to mapOf(SCH.dRef to "ns.Line"),
                        ),
                        "count" to mapOf(SCH.type to SCT.integer, SCH.derived to true),
                    ),
                ),
            ),
        ).getValue("ns.C")
        assertNull(liveSummaryValue(count, withCount, emptyMap(), emptyList(), gridUnsaved = false))
        // Rows added and taken away again make an empty table the save uploads: a count of none.
        assertEquals(0L, liveSummaryValue(count, withCount, emptyMap(), emptyList(), gridUnsaved = true))
        // A field naming a file: its empty table counts none.
        assertEquals(0L, liveSummaryValue(count, withCount, mapOf("lines" to "gd.df.c.1"), emptyList()))
    }

    @Test
    fun aListsSummaryFollowsTheFormsOwnValues() {
        val values = mapOf("items" to listOf(mapOf("amount" to 2L), mapOf("amount" to 3.5), mapOf("day" to "2026-11-02")), "itemTotal" to 1L)
        assertEquals(5.5, liveSummaryValue(usage("itemTotal"), claim, values, null))
        assertNull(liveSummaryValue(usage("itemTotal"), claim, mapOf("itemTotal" to 1L), null))
        // Over the total's most: shown, since the save is refused for what it comes to (issue #2176).
        val over = mapOf("items" to listOf(mapOf("amount" to 900L), mapOf("amount" to 300L)), "itemTotal" to 1L)
        assertEquals(1200L, liveSummaryValue(usage("itemTotal"), claim, over, null))
    }

    @Test
    fun aStoredSummaryIsShownOnAFormBeingEditedThoughDerived() {
        val friendly = FormOpts(friendly = true)
        val editing = formFieldPlan(claim, emptyMap(), "", true, emptySet(), friendly).associateBy { it.name }
        assertEquals("total", editing.getValue("total").liveSummary?.target)
        assertNull(editing.getValue("total").hidden)
        assertNull(editing.getValue("itemTotal").hidden)
        // Read, it is what was stored, shown as a derived value is or not at all; the wire-documenting view is unchanged.
        val reading = formFieldPlan(claim, emptyMap(), "", false, emptySet(), friendly).associateBy { it.name }
        assertNull(reading.getValue("total").liveSummary)
        assertEquals(FieldHidden.derived, reading.getValue("total").hidden)
        assertNull(formFieldPlan(claim, emptyMap(), "", true, emptySet(), FormOpts()).single { it.name == "total" }.liveSummary)
    }

    @Test
    fun aMomentsSummaryIsShownAsTheStoredTextAMomentFieldReads() {
        // Issue #1958: the earliest start, as the form shows a stored moment, not as the kernel's own value.
        val types = parseSchemaTypes(
            mapOf(
                "ns.Day" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf("at" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.dateTime)),
                ),
                "ns.Sheet" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "days" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.dRef to "ns.Day")),
                        "first" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.dateTime, SCH.derived to true),
                    ),
                    SCH.onWrite to listOf(
                        mapOf("fn" to STF.fn, STF.target to "first", STF.table to "days", STF.column to "at", STF.combine to "min"),
                    ),
                ),
            ),
        )
        val sheet = types.getValue("ns.Sheet")
        val values = mapOf("days" to listOf(mapOf("at" to "2026-11-02T15:00:00.123Z"), mapOf("at" to "2026-11-03T09:00:00Z")))
        val first = liveSummaryValue(sheet.tableSummaryUsages().single(), sheet, values, null)
        assertEquals("2026-11-02T15:00:00.123Z", first)
    }
}
