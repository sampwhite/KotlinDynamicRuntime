package com.dynamicruntime.common.table

import com.dynamicruntime.common.datafile.STF
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.gedra.report.ReportKind
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.parseSchemaTypes
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A table's column functions (issue #1883), on the JVM and in JS alike. */
class TableSummaryTest {
    private val columns = tableColumns(
        parseSchemaTypes(
            mapOf(
                "ns.Line" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "day" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.date),
                        "note" to mapOf(SCH.type to SCT.string),
                        "amount" to mapOf(SCH.type to SCT.number),
                        "count" to mapOf(SCH.type to SCT.integer),
                        "receipt" to mapOf(SCH.type to SCT.boolean),
                    ),
                ),
            ),
        ).getValue("ns.Line"),
    ).associateBy { it.name }

    private fun col(name: String) = columns.getValue(name)

    private val rows = listOf(
        mapOf("day" to LocalDate(2026, 11, 3), "note" to "taxi", "amount" to 12.5, "count" to 2L, "receipt" to true),
        mapOf("day" to LocalDate(2026, 11, 1), "amount" to 30L, "count" to 3L),
        mapOf("note" to " ", "receipt" to false),
    )

    @Test
    fun eachCombineSumsUpAColumn() {
        assertEquals(42.5, TableSummary.summarize(rows, col("amount"), ReportCombine.sum))
        assertEquals(21.25, TableSummary.summarize(rows, col("amount"), ReportCombine.avg))
        assertEquals(12.5, TableSummary.summarize(rows, col("amount"), ReportCombine.min))
        assertEquals(30L, TableSummary.summarize(rows, col("amount"), ReportCombine.max))
        assertEquals(LocalDate(2026, 11, 3), TableSummary.summarize(rows, col("day"), ReportCombine.max))
        assertEquals(LocalDate(2026, 11, 1), TableSummary.summarize(rows, col("day"), ReportCombine.min))
        assertEquals("taxi", TableSummary.summarize(rows, col("note"), ReportCombine.max))
    }

    @Test
    fun aCountCountsFilledInCellsOrRows() {
        // A blank cell is empty; false is a value.
        assertEquals(1L, TableSummary.summarize(rows, col("note"), ReportCombine.count))
        assertEquals(2L, TableSummary.summarize(rows, col("receipt"), ReportCombine.count))
        assertEquals(3L, TableSummary.summarize(rows, null, ReportCombine.count))
        assertEquals(0L, TableSummary.summarize(emptyList(), null, ReportCombine.count))
        assertEquals(0L, TableSummary.summarize(emptyList(), col("amount"), ReportCombine.count))
    }

    @Test
    fun wholeNumbersStayWholeAndOverflowFallsBack() {
        assertEquals(5L, TableSummary.summarize(rows, col("count"), ReportCombine.sum))
        // An average that comes out whole is whole.
        assertEquals(2L, TableSummary.summarize(listOf(mapOf("count" to 1L), mapOf("count" to 3L)), col("count"), ReportCombine.avg))
        val big = listOf(mapOf("count" to Long.MAX_VALUE), mapOf("count" to 10L))
        assertTrue(TableSummary.summarize(big, col("count"), ReportCombine.sum) is Double)
    }

    @Test
    fun decimalsAreRoundedToTheirPlaces() {
        val amount = col("amount")
        fun sum(vararg values: Double) = TableSummary.summarize(values.map { mapOf("amount" to it) }, amount, ReportCombine.sum)
        assertEquals(0.3, sum(0.1, 0.2))
        assertEquals(12.75, sum(12.5, 0.25))
        // Whole after rounding is whole.
        assertEquals(1L, sum(0.7, 0.3))
        // An average keeps its own places, without the noise.
        assertEquals(0.3333333333, TableSummary.summarize(listOf(mapOf("amount" to 1L), mapOf("amount" to 0L), mapOf("amount" to 0L)), amount, ReportCombine.avg))
        // An exponent says nothing of places: left as computed.
        assertEquals(1e-20 + 1.5, sum(1e-20, 1.5))
    }

    @Test
    fun nothingToCombineIsNoValue() {
        assertNull(TableSummary.summarize(emptyList(), col("amount"), ReportCombine.sum))
        assertNull(TableSummary.summarize(listOf(mapOf("note" to "x")), col("amount"), ReportCombine.max))
    }

    @Test
    fun aCombineMustFitItsColumn() {
        assertFalse(TableSummary.allows(col("note"), ReportCombine.sum))
        assertFalse(TableSummary.allows(col("receipt"), ReportCombine.max))
        assertFalse(TableSummary.allows(null, ReportCombine.sum))
        assertFalse(TableSummary.allows(col("amount"), ReportCombine.first))
        assertTrue(TableSummary.allows(col("day"), ReportCombine.min))
        assertNull(TableSummary.summarize(rows, col("note"), ReportCombine.sum))
        assertEquals(ReportKind.number, TableSummary.resultKind(col("note"), ReportCombine.count))
        assertEquals(ReportKind.date, TableSummary.resultKind(col("day"), ReportCombine.max))
        assertEquals(ReportCombine.sum, TableSummary.defaultFor(col("amount")))
        assertEquals(ReportCombine.count, TableSummary.defaultFor(col("day")))
    }

    @Test
    fun aTableReadIsSummedUpAsItsRowsAre() {
        val line = parseSchemaTypes(
            mapOf(
                "ns.L" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf("amount" to mapOf(SCH.type to SCT.number)),
                ),
            ),
        ).getValue("ns.L")
        val read = readTable(line, "amount\r\n1.10\r\n2.20\r\n\r\n")
        assertTrue(read.ok, read.problems.toString())
        // Rounded to the cells' most decimal places, so the noise of binary floating point is not stored.
        assertEquals(3.3, TableSummary.summarize(read.rows, tableColumns(line).single(), ReportCombine.sum))
        assertEquals(1.65, TableSummary.summarize(read.rows, tableColumns(line).single(), ReportCombine.avg))
        assertEquals(3L, TableSummary.summarize(read.rows, null, ReportCombine.count))
    }

    /** A claim (issue #1956): its lines, and the summaries its `g-onWrite` stores of them. */
    private val claim = parseSchemaTypes(
        mapOf(
            "ns.ClaimLine" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "day" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.date),
                    "amount" to mapOf(SCH.type to SCT.number),
                ),
            ),
            "ns.Claim" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "lines" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.dRef to "ns.ClaimLine")),
                    "count" to mapOf(SCH.type to SCT.integer, SCH.derived to true),
                    "total" to mapOf(SCH.type to SCT.number, SCH.derived to true),
                    "last" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.date, SCH.derived to true),
                ),
                SCH.onWrite to listOf(
                    mapOf("fn" to STF.fn, STF.target to "count", STF.table to "lines", STF.combine to "count"),
                    mapOf("fn" to STF.fn, STF.target to "total", STF.table to "lines", STF.column to "amount", STF.combine to "sum"),
                    mapOf("fn" to STF.fn, STF.target to "last", STF.table to "lines", STF.column to "day", STF.combine to "max"),
                    mapOf("fn" to "computeValue", "target" to "other"),
                    mapOf("fn" to STF.fn, STF.target to "broken", STF.table to "lines", STF.combine to "list"),
                ),
            ),
        ),
    )

    @Test
    fun aTypesStoredSummariesAreReadFromItsOnWriteAndWorkedOutAsASaveDoes() {
        val type = claim.getValue("ns.Claim")
        val usages = type.tableSummaryUsages()
        // Only the summarizeTable usages whose settings read: not another function, nor one with an unknown combine.
        assertEquals(listOf("count", "total", "last"), usages.map { it.target })
        assertEquals(listOf(null, "amount", "day"), usages.map { it.column })
        val rowType = claim.getValue("ns.ClaimLine")
        val rows = listOf(
            mapOf("day" to LocalDate(2026, 11, 2), "amount" to 12.5),
            mapOf("day" to LocalDate(2026, 11, 5), "amount" to 30L),
        )
        fun stored(target: String, rows: List<Map<String, Any?>>) =
            usages.single { it.target == target }.valueOf(rows, rowType, type.properties.getValue(target).valueType)
        assertEquals(2L, stored("count", rows))
        assertEquals(42.5, stored("total", rows))
        // A day stored as a day field stores it: in its own spelling.
        assertEquals("2026-11-05", stored("last", rows).toString())
        // No rows: a count of none, and no total -- what a save stores as no value.
        assertEquals(0L, stored("count", emptyList()))
        assertNull(stored("total", emptyList()))
        // A column the row type lacks has nothing to store.
        val missing = TableSummaryUsage("total", "lines", "price", ReportCombine.sum)
        assertNull(missing.valueOf(rows, rowType, type.properties.getValue("total").valueType))
    }

    @Test
    fun aSummaryGroupedByAColumnIsAMapInItsChoicesOrderOfTheRowsAConditionPicks() {
        // Issue #1957: a total per category, and of only the lines with a receipt.
        val line = parseSchemaTypes(
            mapOf(
                "ns.L" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "category" to mapOf(
                            SCH.type to SCT.string,
                            SCH.options to listOf(mapOf(SCH.value to "travel"), mapOf(SCH.value to "meals"), mapOf(SCH.value to "other")),
                        ),
                        "amount" to mapOf(SCH.type to SCT.number),
                        "receipt" to mapOf(SCH.type to SCT.boolean),
                        "day" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.date),
                    ),
                ),
            ),
        ).getValue("ns.L")
        val rows = listOf(
            mapOf("category" to "meals", "amount" to 12.25, "receipt" to true, "day" to LocalDate(2026, 11, 2)),
            mapOf("category" to "travel", "amount" to 42.5, "receipt" to true, "day" to LocalDate(2026, 11, 3)),
            mapOf("category" to "meals", "amount" to 7L, "receipt" to false),
            mapOf("amount" to 3L),
        )
        fun spec(groupBy: String? = null, where: String? = null, combine: ReportCombine = ReportCombine.sum, column: String? = "amount") =
            TableSummaryUsage("t", "lines", column, combine, groupBy, where).specFor(line)!!
        // Grouped: in the choices' order, a row with no category in none.
        assertEquals(mapOf("travel" to 42.5, "meals" to 19.25), spec(groupBy = "category").of(rows))
        assertEquals(listOf("travel", "meals"), (spec(groupBy = "category").of(rows) as Map<*, *>).keys.toList())
        val counted = spec(groupBy = "category", combine = ReportCombine.count, column = null)
        assertEquals(mapOf("travel" to 1L, "meals" to 2L), counted.of(rows))
        // Picked: a row the condition cannot read (no receipt said) is not picked.
        assertEquals(54.75, spec(where = "receipt").of(rows))
        assertEquals(42.5, spec(where = "receipt && amount > 20").of(rows))
        // A day reads as its text, as a computed column reads it.
        assertEquals(12.25, spec(where = "day == '2026-11-02'").of(rows))
        // Both: per category, of the receipted lines; none picked is no value.
        assertEquals(mapOf("travel" to 42.5, "meals" to 12.25), spec(groupBy = "category", where = "receipt").of(rows))
        assertNull(spec(where = "amount > 100").of(rows))
        assertNull(spec(groupBy = "category", where = "amount > 100").of(rows))
        // A row missing a value the condition reads is no fault; a condition that cannot work for a row is, and is said.
        val faults = mutableListOf<String>()
        assertEquals(54.75, spec(where = "receipt").of(rows, faults))
        assertEquals(emptyList(), faults)
        assertNull(spec(where = "amount > 'ten'").of(rows, faults))
        assertEquals(4, faults.size)
        // Text groups in alphabetical order, whatever their case.
        val textType = parseSchemaTypes(mapOf("ns.T" to mapOf(SCH.type to SCT.string))).getValue("ns.T")
        val text = TableSummarySpec(null, ReportCombine.count, emptyList(), TableColumn("p", "P", textType, false, ReportKind.string))
        val projects = listOf(mapOf("p" to "Zephyr"), mapOf("p" to "apollo"), mapOf("p" to "beta"))
        assertEquals(listOf("apollo", "beta", "Zephyr"), (text.of(projects) as Map<*, *>).keys.toList())
        // A usage naming what the row type lacks, or a condition that does not parse, has no spec.
        assertNull(TableSummaryUsage("t", "lines", "amount", ReportCombine.sum, groupBy = "tip").specFor(line))
        assertNull(TableSummaryUsage("t", "lines", "amount", ReportCombine.sum, where = "amount >").specFor(line))
    }
}
