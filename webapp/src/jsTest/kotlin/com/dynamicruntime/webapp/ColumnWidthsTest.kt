package com.dynamicruntime.webapp

import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.table.Csv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Resizable columns (issue #1963): the widths' key, how they are remembered, and the limits a width is held to. */
class ColumnWidthsTest {
    private val line: SchType = parseSchemaTypes(
        mapOf(
            "ns.Line" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "day" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.date, SCH.title to "Day"),
                    "category" to mapOf(SCH.type to SCT.string, SCH.title to "Category"),
                    "amount" to mapOf(SCH.type to SCT.number, SCH.title to "Amount"),
                    "receipt" to mapOf(SCH.type to SCT.boolean, SCH.title to "Receipt"),
                ),
            ),
        ),
    ).getValue("ns.Line")
    private val columns = loadGrid(line, 10, Csv.parse("day,amount\r\n2026-11-02,5\r\n"), null).columns

    @Test
    fun aTableOfTheSameColumnsSharesItsWidthsWhereverItIsDrawn() {
        assertEquals("kdr.tableColumns.day,category,amount,receipt", columnWidthsKey(columns))
        assertEquals(columnWidthsKey(columns), columnWidthsKey(columns.toList()))
        assertTrue(columnWidthsKey(columns.drop(1)) != columnWidthsKey(columns))
    }

    @Test
    fun widthsAreRememberedAsNameEqualsPixelsAndReadBackHeldToTheirLimits() {
        val widths = mapOf("day" to 120, "amount" to 90)
        assertEquals("day=120,amount=90", columnWidthsText(widths))
        assertEquals(widths, parseColumnWidths(columnWidthsText(widths)))
        // Held to the limits, and a damaged part costs its own column only.
        assertEquals(mapOf("day" to COLW.minWidth, "amount" to COLW.maxWidth), parseColumnWidths("day=3,amount=99999"))
        assertEquals(mapOf("amount" to 90), parseColumnWidths("day=wide,=40,category,amount=90,receipt=-5"))
        assertEquals(emptyMap(), parseColumnWidths(null))
        assertEquals(emptyMap(), parseColumnWidths(""))
    }

    @Test
    fun aWidthIsHeldToItsHeadersLabelAndTheLimits() {
        assertEquals(200, columnWidthFor(200))
        assertEquals(COLW.minWidth, columnWidthFor(10))
        assertEquals(COLW.maxWidth, columnWidthFor(5000))
        // A header's label holds its column wider than the least.
        assertEquals(140, columnWidthFor(100, min = 140))
        assertEquals(160, columnWidthFor(160, min = 140))
    }

    @Test
    fun aTableIsAsWideAsItsColumnsAddUpToAColumnWithoutAWidthTakingTheDefault() {
        assertEquals(120 + 100 + 90 + COLW.defaultWidth, columnsWidth(columns, mapOf("day" to 120, "category" to 100, "amount" to 90)))
        val set = ColumnWidths(columns, mapOf("day" to 120)) { _, _ -> }
        assertTrue(set.fixed)
        assertEquals(120 + 3 * COLW.defaultWidth, set.tableWidth)
        assertTrue(!ColumnWidths(columns, emptyMap()) { _, _ -> }.fixed)
    }
}
