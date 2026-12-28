package com.dynamicruntime.common.datafile

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.filekind.FKIND
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.SchWriteFault
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.schema.resolveWriteFunctions
import com.dynamicruntime.common.schema.schemaDefs
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * How a `summarizeTable` usage (issue #1883) is held to the type it is on: a table field, a column of its rows, a
 * combine the column allows, and a derived target whose type holds what the combine gives. Pure: parsed types and a
 * plain context, no node. Storing a summary on a save is `DataTableSummaryTest`'s.
 */
class SummarizeTableTest : StringSpec({
    val cxt = KdrCxt.mkSimpleCxt("summarizeTableTest")
    val creations = mapOf(STF.fn to SummarizeTableCreation)

    /** A claim with a table of lines, derived targets of several kinds, and [usages] as its `g-onWrite`. */
    fun dataType(vararg usages: Map<String, Any?>): SchType = parseSchemaTypes(
        schemaDefs(cxt, "t") {
            type("Line") {
                type = SCT.kObject
                property("day", "The day.") { dayOnlyDate() }
                property("note", "A note.")
                property("amount", "How much.") { type = SCT.number }
                property("count", "How many.") { type = SCT.integer }
                property("receipt", "Whether there is one.") { type = SCT.boolean }
                property("at", "When.") {
                    type = SCT.string
                    format = SFMT.dateTime
                }
                // Several choices to a cell (issue #2011).
                property("tags", "What it was for.") {
                    type = SCT.array
                    items {
                        type = SCT.string
                        option("meal")
                        option("taxi")
                    }
                }
            }
            type("Trip") {
                type = SCT.kObject
                property("stop", "Where.") {
                    type = SCT.kObject
                    property("city", "The city.")
                }
            }
            type("Claim") {
                type = SCT.kObject
                property("lines", "The lines.") { dataTable("Line") }
                // A list of objects with plain fields, edited as a grid (issue #1953), and one with a nested object.
                property("items", "The lines, in the form's own data.") {
                    type = SCT.array
                    items { ref("Line") }
                }
                property("trips", "Trips, each with a nested stop.") {
                    type = SCT.array
                    items { ref("Trip") }
                }
                property("photo", "A photo.") { dataFile(FKIND.png) }
                property("total", "Summed.") {
                    type = SCT.number
                    derived = true
                }
                property("limited", "Summed, with a limit.") {
                    type = SCT.number
                    derived = true
                    maximum = 700.5
                    errors { aboveMaximum($$"${label} comes to ${value}.") }
                }
                property("limitedByNote", "Summed for each note, with a limit.") {
                    mapOfValues {
                        type = SCT.number
                        maximum = 700.5
                    }
                    derived = true
                }
                property("whole", "Summed, whole.") {
                    type = SCT.integer
                    derived = true
                }
                property("lastDay", "The latest day.") {
                    dayOnlyDate()
                    derived = true
                }
                // A map of totals, and one of whole counts (issue #1957): where a grouped summary is stored.
                property("byNote", "Summed per note.") {
                    mapOfValues { type = SCT.number }
                    derived = true
                }
                property("countsByNote", "Counted per note.") {
                    mapOfValues { type = SCT.integer }
                    derived = true
                }
                property("firstAt", "The earliest moment.") {
                    type = SCT.string
                    format = SFMT.dateTime
                    derived = true
                }
                property("typed", "Not derived.") { type = SCT.number }
                onWrite(*usages)
            }
        },
    ).getValue("t.Claim")

    fun problems(vararg usages: Map<String, Any?>) = resolveWriteFunctions(cxt, creations, dataType(*usages)).mapNotNull { it.problem }

    "a summary fitting its table and its target resolves" {
        problems(
            summarizeTable("total", "lines", ReportCombine.sum, "amount"),
            summarizeTable("whole", "lines", ReportCombine.count),
            summarizeTable("lastDay", "lines", ReportCombine.max, "day", priority = 2),
        ).shouldBeEmpty()
        // A sum of whole numbers, and their least, are whole; a count of a column counts its cells.
        problems(summarizeTable("whole", "lines", ReportCombine.sum, "count")).shouldBeEmpty()
        problems(summarizeTable("whole", "lines", ReportCombine.count, "note")).shouldBeEmpty()
    }

    "it reads its table and writes its target, as the type's checks see it" {
        val function = resolveWriteFunctions(cxt, creations, dataType(summarizeTable("total", "lines", ReportCombine.sum, "amount")))
            .single().function!!
        function.reads shouldBe setOf("lines")
        function.writes shouldBe setOf("total")
    }

    "a list of objects with plain fields is summed up from the data itself (issue #1953)" {
        problems(
            summarizeTable("total", "items", ReportCombine.sum, "amount"),
            summarizeTable("lastDay", "items", ReportCombine.max, "day"),
        ).shouldBeEmpty()
        // A list whose items hold a nested object is no grid's, so no table's either.
        problems(summarizeTable("total", "trips", ReportCombine.count)).single() shouldContain "no table field 'trips'"
        val function = resolveWriteFunctions(cxt, creations, dataType(summarizeTable("total", "items", ReportCombine.sum, "amount")))
            .single().function!!
        function.reads shouldBe setOf("items")
        val items = listOf(mapOf("amount" to 1.5), mapOf("amount" to 2L), emptyMap<String, Any?>())
        function.onWrite(cxt, mapOf("items" to items, "total" to 99), null, mutableListOf())["total"] shouldBe 3.5
        // No list, or an empty one, is no total: the target is cleared rather than kept stale.
        function.onWrite(cxt, mapOf("total" to 99), null, mutableListOf()).containsKey("total") shouldBe false
        function.onWrite(cxt, mapOf("items" to emptyList<Any?>(), "total" to 99), null, mutableListOf()).containsKey("total") shouldBe false
    }

    "a summary its target does not take is a fault saying what it came to (issue #2176)" {
        fun faultOf(usage: Map<String, Any?>): SchWriteFault {
            val faults = mutableListOf<SchWriteFault>()
            val items = listOf("a" to 700.1, "b" to 700.2, "b" to 2L).map { (note, amount) -> mapOf("note" to note, "amount" to amount) }
            val function = resolveWriteFunctions(cxt, creations, dataType(usage)).single().function!!
            function.onWrite(cxt, mapOf("items" to items, usage[STF.target].toString() to 3), null, faults) shouldBe mapOf("items" to items)
            return faults.single()
        }
        val total = faultOf(summarizeTable("limited", "items", ReportCombine.sum, "amount"))
        (total.failure.path to total.failure.message) shouldBe ("limited" to "Works out to 1402.3. Value must be at most 700.5.")
        total.value shouldBe 1402.3
        // The author's own message can name the field.
        total.failure.userMessage shouldBe "Limited comes to 1402.3."
        // Of a summary for each group, the group at fault.
        val grouped = faultOf(summarizeTable("limitedByNote", "items", ReportCombine.sum, "amount", groupBy = "note"))
        (grouped.failure.path to grouped.failure.message) shouldBe ("limitedByNote.b" to "Works out to 702.2. Value must be at most 700.5.")
    }

    "the table must be a table field, and the column one of its rows'" {
        problems(summarizeTable("total", "photo", ReportCombine.count)).single() shouldContain "no table field 'photo'"
        problems(summarizeTable("total", "missing", ReportCombine.count)).single() shouldContain "no table field 'missing'"
        problems(summarizeTable("total", "lines", ReportCombine.sum, "tip")).single() shouldContain
            "no column 'tip'. Its columns are: day, note, amount, count, receipt, at, tags."
    }

    "the combine must be one the column allows" {
        problems(summarizeTable("total", "lines", ReportCombine.sum)).single() shouldContain "needs a column"
        problems(summarizeTable("total", "lines", ReportCombine.sum, "note")).single() shouldContain
            "does not sum up the string column 'note'"
        problems(summarizeTable("total", "lines", ReportCombine.max, "receipt")).single() shouldContain "boolean column"
        // A report's other rollups are not a column's.
        problems(mapOf("fn" to STF.fn, STF.target to "total", STF.table to "lines", STF.combine to "list")).single() shouldContain
            "combine: 'list' is not one of the choices"
    }

    "a summary may be grouped by a text column, into a map (issue #1957)" {
        problems(
            summarizeTable("byNote", "lines", ReportCombine.sum, "amount", groupBy = "note"),
            summarizeTable("countsByNote", "lines", ReportCombine.count, groupBy = "note"),
        ).shouldBeEmpty()
        // Grouped by a column the table has, of text or choices.
        problems(summarizeTable("byNote", "lines", ReportCombine.sum, "amount", groupBy = "tip")).single() shouldContain
            "no column 'tip' to group by"
        problems(summarizeTable("byNote", "lines", ReportCombine.sum, "amount", groupBy = "amount")).single() shouldContain
            "rows are grouped by a text or choice column"
        // Into a map whose values hold the summary; a plain field is no map, and a map of integers holds no decimals.
        problems(summarizeTable("total", "lines", ReportCombine.sum, "amount", groupBy = "note")).single() shouldContain "is not a map"
        problems(summarizeTable("countsByNote", "lines", ReportCombine.sum, "amount", groupBy = "note")).single() shouldContain
            "the values of 'countsByNote' cannot hold a 'sum'"
        // An ungrouped summary is not stored in a map.
        problems(summarizeTable("byNote", "lines", ReportCombine.sum, "amount")).single() shouldContain "cannot hold"

        val function = resolveWriteFunctions(
            cxt, creations, dataType(summarizeTable("byNote", "lines", ReportCombine.sum, "amount", groupBy = "note")),
        ).single().function!!
        val items = listOf(mapOf("note" to "b", "amount" to 1.5), mapOf("note" to "a", "amount" to 2L), mapOf("amount" to 9L))
        val grouped = resolveWriteFunctions(
            cxt, creations, dataType(summarizeTable("byNote", "items", ReportCombine.sum, "amount", groupBy = "note")),
        ).single().function!!
        // A text column's groups in alphabetical order; a row with no value there is in no group.
        grouped.onWrite(cxt, mapOf("items" to items), null, mutableListOf())["byNote"] shouldBe mapOf("a" to 2L, "b" to 1.5)
        function.reads shouldBe setOf("lines")
    }

    "a column of several choices is counted, in all or per choice by grouping by it (issue #2011)" {
        problems(
            summarizeTable("whole", "lines", ReportCombine.count, "tags"),
            summarizeTable("countsByNote", "lines", ReportCombine.count, groupBy = "tags"),
        ).shouldBeEmpty()
        // A count only: its choices are not added up or ordered.
        problems(summarizeTable("total", "lines", ReportCombine.max, "tags")).single() shouldContain
            "does not sum up the string column 'tags'"
        val grouped = resolveWriteFunctions(
            cxt, creations, dataType(summarizeTable("countsByNote", "items", ReportCombine.count, groupBy = "tags")),
        ).single().function!!
        // A row counted in the group of each of its choices, in the choices' order; a row with none in no group.
        val items = listOf(mapOf("tags" to listOf("taxi")), mapOf("tags" to listOf("meal", "taxi")), mapOf("amount" to 2L))
        grouped.onWrite(cxt, mapOf("items" to items), null, mutableListOf())["countsByNote"] shouldBe mapOf("meal" to 1L, "taxi" to 2L)
    }

    "a summary may be of the rows a condition picks (issue #1957)" {
        problems(summarizeTable("total", "lines", ReportCombine.sum, "amount", where = "receipt && amount > 10")).shouldBeEmpty()
        problems(summarizeTable("total", "lines", ReportCombine.sum, "amount", where = "amount >")).single() shouldContain
            "not an expression"
        problems(summarizeTable("total", "lines", ReportCombine.sum, "amount", where = "tip > 1")).single() shouldContain
            "reads 'tip', not a column of the table"
        problems(summarizeTable("total", "lines", ReportCombine.sum, "amount", where = "@t('a.b') == note")).single() shouldContain
            "pulls copy"
        val picked = resolveWriteFunctions(
            cxt, creations, dataType(summarizeTable("total", "items", ReportCombine.sum, "amount", where = "receipt")),
        ).single().function!!
        val items = listOf(
            mapOf("amount" to 1.5, "receipt" to true),
            mapOf("amount" to 2L, "receipt" to false),
            // No receipt said: the condition cannot read it, so the row is not picked.
            mapOf("amount" to 9L),
        )
        picked.onWrite(cxt, mapOf("items" to items), null, mutableListOf())["total"] shouldBe 1.5
        // None picked: no total.
        picked.onWrite(cxt, mapOf("items" to items.drop(1), "total" to 4), null, mutableListOf()).containsKey("total") shouldBe false
    }

    "the target must be derived and hold what the combine gives" {
        problems(summarizeTable("typed", "lines", ReportCombine.sum, "amount")).single() shouldContain "is not 'g-derived'"
        problems(summarizeTable("nothing", "lines", ReportCombine.count)).single() shouldContain "no property 'nothing'"
        // An average, or a sum of decimals, has a fraction an integer cannot hold.
        problems(summarizeTable("whole", "lines", ReportCombine.avg, "count")).single() shouldContain "needs a number"
        problems(summarizeTable("whole", "lines", ReportCombine.sum, "amount")).single() shouldContain "needs a number"
        problems(summarizeTable("total", "lines", ReportCombine.max, "day")).single() shouldContain "needs a day"
        problems(summarizeTable("lastDay", "lines", ReportCombine.max, "note")).single() shouldContain "needs a plain string"
        // A moment's least or greatest is a moment (issue #1958), which a day field would cut short; a day's is no moment.
        problems(summarizeTable("firstAt", "lines", ReportCombine.min, "at")).shouldBeEmpty()
        problems(summarizeTable("lastDay", "lines", ReportCombine.min, "at")).single() shouldContain "needs a date and time"
        problems(summarizeTable("firstAt", "lines", ReportCombine.min, "day")).single() shouldContain "needs a day"
    }
})
