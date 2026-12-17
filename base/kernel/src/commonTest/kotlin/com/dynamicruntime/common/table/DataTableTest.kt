package com.dynamicruntime.common.table

import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.gedra.report.ReportKind
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.gridListRowType
import com.dynamicruntime.common.schema.listRowLimit
import com.dynamicruntime.common.schema.parseSchemaTypes
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A CSV table read against its row type (issue #1882), on the JVM and in JS alike. */
class DataTableTest {
    private val line: SchType = parseSchemaTypes(
        mapOf(
            "ns.Line" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "day" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.date, SCH.title to "Day"),
                    "category" to mapOf(
                        SCH.type to SCT.string,
                        SCH.options to listOf(mapOf(SCH.value to "meal", SCH.label to "Meal"), mapOf(SCH.value to "taxi", SCH.label to "Taxi")),
                    ),
                    "note" to mapOf(SCH.type to SCT.string),
                    "amount" to mapOf(SCH.type to SCT.number, SCH.minimum to 0, SCH.title to "Amount"),
                    "count" to mapOf(SCH.type to SCT.integer),
                    "receipt" to mapOf(SCH.type to SCT.boolean),
                ),
                SCH.required to listOf("day", "amount"),
                SCH.primaryKey to listOf("day", "amount"),
            ),
        ),
    ).getValue("ns.Line")

    /** A quote's items (issue #1952): a line's amount, and a day after it, worked out from its other cells. */
    private val item: SchType = parseSchemaTypes(
        mapOf(
            "ns.Item" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "description" to mapOf(SCH.type to SCT.string, SCH.title to "Description"),
                    "quantity" to mapOf(SCH.type to SCT.integer, SCH.title to "Quantity"),
                    "unitPrice" to mapOf(SCH.type to SCT.number, SCH.title to "Unit price"),
                    "amount" to mapOf(
                        SCH.type to SCT.number, SCH.minimum to 0, SCH.title to "Amount", SCH.computed to "quantity * unitPrice",
                    ),
                    // One computed column from another, declared before it.
                    "withTax" to mapOf(SCH.type to SCT.number, SCH.title to "With tax", SCH.computed to "amount * 1.2"),
                    "boxes" to mapOf(SCH.type to SCT.integer, SCH.title to "Boxes", SCH.computed to "quantity * 0.25"),
                ),
                SCH.required to listOf("description"),
            ),
        ),
    ).getValue("ns.Item")

    private val columns = tableColumns(line).associateBy { it.name }
    private fun col(name: String) = columns.getValue(name)

    @Test
    fun columnsAreTheRowTypesProperties() {
        val all = tableColumns(line)
        assertEquals(listOf("day", "category", "note", "amount", "count", "receipt"), all.map { it.name })
        assertEquals("Amount", col("amount").label)
        assertEquals("note", col("note").label)
        assertEquals(listOf(true, false, false, true, false, false), all.map { it.required })
        assertEquals(
            listOf(ReportKind.date, ReportKind.string, ReportKind.string, ReportKind.number, ReportKind.number, ReportKind.boolean),
            all.map { it.kind },
        )
        assertTrue(col("amount").numeric && !col("amount").whole && col("count").whole)
        assertTrue(col("category").closedChoices && !col("note").closedChoices)
    }

    @Test
    fun computedColumnsAreWorkedOutFromTheRow() {
        val itemColumns = tableColumns(item)
        assertEquals(listOf(false, false, false, true, true, true), itemColumns.map { it.isComputed })
        val worked = computeRow(itemColumns, mapOf("description" to "Paper", "quantity" to 3L, "unitPrice" to 1.10))
        // 3 * 1.10 is 3.3, not floating point's 3.3000000000000003, and a computed column reads the one before it.
        assertEquals(3.3, worked.values["amount"])
        assertEquals("3.3", worked.texts["amount"])
        assertEquals(3.96, worked.values["withTax"])
        // A whole result is whole.
        assertEquals(2L, computeRow(itemColumns, mapOf("quantity" to 8L, "unitPrice" to 1L)).values["boxes"])
    }

    // A quote's line counts boxes of four, and somebody enters three. Three quarters of a box is no whole number, so the cell says
    // what it came to and why that will not do, and the form is not saved until the line is put right. A form's own computed
    // field, in the same place, is left empty instead.
    @Test
    fun aComputedCellItsColumnCannotHoldIsAProblem() {
        val worked = computeRow(tableColumns(item), mapOf("description" to "Paper", "quantity" to 3L, "unitPrice" to 1.10))
        assertEquals("works out to 0.75, which is not a whole number.", worked.problems["boxes"])
    }

    @Test
    fun aComputedCellWaitsOnAnInputNotFilledIn() {
        // An input not filled in leaves the cell empty, waiting on it -- no problem -- and what depends on it too.
        val partial = computeRow(tableColumns(item), mapOf("description" to "Paper", "quantity" to 4L))
        assertNull(partial.values["amount"])
        assertEquals(listOf("Unit price"), partial.waiting["amount"])
        assertTrue(partial.problems.isEmpty())
        assertNull(partial.values["withTax"])
    }

    @Test
    fun aNumberColumnDividesAsADecimalEvenWhenWhole() {
        // A cell keeps 10 whole; the language divides two whole numbers as whole numbers. A number column's value is a
        // decimal to the expression, so a unit price of 10 over 4 is 2.5, while two integer columns still divide whole.
        val split = parseSchemaTypes(
            mapOf(
                "ns.Split" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "total" to mapOf(SCH.type to SCT.number),
                        "quantity" to mapOf(SCH.type to SCT.integer),
                        "boxes" to mapOf(SCH.type to SCT.integer),
                        "unitPrice" to mapOf(SCH.type to SCT.number, SCH.computed to "total / quantity"),
                        "perBox" to mapOf(SCH.type to SCT.integer, SCH.computed to "quantity / boxes"),
                    ),
                ),
            ),
        ).getValue("ns.Split")
        val worked = computeRow(tableColumns(split), mapOf("total" to 10L, "quantity" to 4L, "boxes" to 3L))
        assertEquals(2.5, worked.values["unitPrice"])
        assertEquals(1L, worked.values["perBox"])
    }

    @Test
    fun aTableReadWorksOutItsComputedColumnsAndIgnoresTheFiles() {
        // The file's amounts are wrong, and ignored: a computed column is worked out on every read.
        val read = readTable(item, "description,quantity,unitPrice,amount\r\nPaper,4,1.10,999\r\nPens,8,0.5,\r\n")
        assertTrue(read.ok, "${read.problems}")
        assertEquals(listOf(4.4, 4L), read.rows.map { it["amount"] })
        // And summed as any number column, the summaries a save stores among them.
        val amount = tableColumns(item).first { it.name == "amount" }
        assertEquals(8.4, TableSummary.summarize(read.rows, amount, ReportCombine.sum))
        // A computed cell that cannot be worked out is named by row and column, as any cell's problem.
        val bad = readTable(item, "description,quantity,unitPrice\r\nPaper,3,1\r\n")
        assertEquals("Row 1, Boxes: works out to 0.75, which is not a whole number.", bad.problems.single().message)
        // And it does not hide the row's other problems: one read names them all.
        val both = readTable(item, "description,quantity,unitPrice\r\n,3,1\r\n")
        assertEquals(2, both.problems.size, "${both.problems}")
        assertTrue(both.problems.any { it.column == "boxes" } && both.problems.any { it.column == "description" })
        // A computed column's bounds hold as a typed one's.
        val negative = readTable(item, "description,quantity,unitPrice\r\nRefund,-4,5\r\n")
        assertTrue(negative.problems.single().message.startsWith("Row 1, Amount:"), negative.problems.single().message)
    }

    @Test
    fun numbersReadTheSameEverywhere() {
        assertEquals(12L, typedCell("12", col("amount")).value)
        assertEquals(12L, typedCell("12.0", col("amount")).value)
        assertEquals(0L, typedCell("-0", col("amount")).value)
        assertEquals(12.5, typedCell(" 12.5 ", col("amount")).value)
        assertEquals(1e21, typedCell("1e21", col("amount")).value)
        assertEquals("'7d' is not a number.", typedCell("7d", col("amount")).problem)
        assertEquals("'1,200' is not a number.", typedCell("1,200", col("amount")).problem)
        // A whole-number column takes a whole number written with a fraction, and nothing else.
        assertEquals(3L, typedCell("3.0", col("count")).value)
        assertEquals("'3.5' is not a whole number.", typedCell("3.5", col("count")).problem)
        // Whole, but too large to hold exactly, is said to be so.
        assertEquals("'1e21' is too large a whole number.", typedCell("1e21", col("count")).problem)
        assertEquals(
            "'12345678901234567890' is too large a whole number.",
            typedCell("12345678901234567890", col("count")).problem,
        )
        assertEquals(1.5e20, typedCell("150000000000000000000", col("amount")).value)
    }

    @Test
    fun otherKindsReadByTheirSpelling() {
        assertNull(typedCell("", col("amount")).value)
        assertNull(typedCell("  ", col("amount")).problem)
        assertEquals(LocalDate(2026, 11, 2), typedCell("2026-11-02", col("day")).value)
        assertEquals("'11/2/2026' is not a day (yyyy-MM-dd).", typedCell("11/2/2026", col("day")).problem)
        // A day with anything after it is not one.
        assertEquals("'2026-11-03l' is not a day (yyyy-MM-dd).", typedCell("2026-11-03l", col("day")).problem)
        assertEquals("'2026-11-3' is not a day (yyyy-MM-dd).", typedCell("2026-11-3", col("day")).problem)
        assertEquals(true, typedCell("yes", col("receipt")).value)
        assertEquals(false, typedCell("FALSE", col("receipt")).value)
        assertTrue(typedCell("maybe", col("receipt")).problem != null)
        // A choice by its value, else by its label, either ignoring case.
        assertEquals("taxi", typedCell("taxi", col("category")).value)
        assertEquals("meal", typedCell("Meal", col("category")).value)
        assertEquals("meal", typedCell("MEAL", col("category")).value)
        assertEquals("'hotel' is not one of the choices.", typedCell("hotel", col("category")).problem)
        // Free text is read without the spaces around it, as a form's field is.
        assertEquals("as typed", typedCell(" as typed ", col("note")).value)
    }

    @Test
    fun aColumnThatKeepsItsSpacesKeepsThem() {
        val kept = parseSchemaTypes(
            mapOf(
                "ns.Row" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf("code" to mapOf(SCH.type to SCT.string, SCH.outerWhitespace to "keep")),
                ),
            ),
        ).getValue("ns.Row")
        assertEquals(" A1 ", typedCell(" A1 ", tableColumns(kept).single()).value)
    }

    @Test
    fun storedTextNormalizesOnlyWhatHasASpelling() {
        assertEquals("meal", canonicalText("Meal", col("category")))
        assertEquals("true", canonicalText("Yes", col("receipt")))
        assertEquals("2026-11-02", canonicalText(" 2026-11-02 ", col("day")))
        // A number is kept as typed, never rounded through a format.
        assertEquals("12.50", canonicalText("12.50", col("amount")))
        assertEquals("0.1234567891", canonicalText("0.1234567891", col("amount")))
        assertEquals("abc", canonicalText("abc", col("amount")))
        assertEquals("", canonicalText("", col("amount")))
    }

    @Test
    fun readsATableWhoseHeaderIsInAnyOrder() {
        val read = readTable(line, "amount,day,category,receipt\r\n12.50,2026-11-02,Meal,yes\r\n30,2026-11-03,,\r\n")
        assertTrue(read.ok, read.problems.toString())
        assertEquals(listOf("amount", "day", "category", "receipt"), read.header)
        assertEquals(
            listOf(
                mapOf("amount" to 12.5, "day" to LocalDate(2026, 11, 2), "category" to "meal", "receipt" to true),
                mapOf("amount" to 30L, "day" to LocalDate(2026, 11, 3)),
            ),
            read.rows,
        )
    }

    @Test
    fun namesEachProblemByRowAndColumn() {
        val read = readTable(line, "day,amount,category\n2026-11-02,abc,meal\n2026-11-03,-4,meal\n,5,hotel\n")
        assertEquals(
            listOf(
                "Row 1, Amount: 'abc' is not a number.",
                "Row 2, Amount: ",
                "Row 3, category: 'hotel' is not one of the choices.",
            ),
            read.problems.map { if (it.message.startsWith("Row 2, Amount: ")) "Row 2, Amount: " else it.message },
        )
        assertEquals(listOf(1, 2, 3), read.problems.map { it.row })
        assertEquals(listOf("amount", "amount", "category"), read.problems.map { it.column })
        assertTrue(read.rows.isEmpty())
        // A required column left empty in a row.
        val missing = readTable(line, "day,amount\n,5\n").problems.single()
        assertEquals("day", missing.column)
        assertTrue(missing.message.startsWith("Row 1, Day: "), missing.message)
    }

    @Test
    fun theHeaderNamesTheColumns() {
        val unknown = readTable(line, "day,amount,tip\n2026-11-02,5,1\n").problems.single()
        assertTrue("'tip'" in unknown.message && "Its columns are: day, category" in unknown.message, unknown.message)
        assertTrue("no 'amount'" in readTable(line, "day\n2026-11-02\n").problems.single().message)
        // A header from the codec's own refusal is passed on.
        assertTrue("Line 2" in readTable(line, "day,amount\n2026-11-02\n").problems.single().message)
    }

    @Test
    fun aKeyDoesNotRepeat() {
        val read = readTable(line, "day,amount,note\n2026-11-02,5,a\n2026-11-03,5,b\n2026-11-02,5.0,c\n")
        assertEquals(listOf("Row 3 repeats row 1's Day, Amount, which tell rows apart."), read.problems.map { it.message })
    }

    @Test
    fun aTableHoldsAtMostItsRows() {
        val text = "day,amount\n" + (1..4).joinToString("") { "2026-11-0$it,$it\n" }
        assertTrue(readTable(line, text, maxRows = 4).ok)
        val over = readTable(line, text, maxRows = 3).problems.single()
        assertEquals("The table has 4 rows; this field holds at most 3.", over.message)
    }

    @Test
    fun reportsAtMostItsLimitOfProblems() {
        val text = "day,amount\n" + (1..50).joinToString("") { "2026-11-02,x$it\n" }
        assertEquals(DTAB.maxProblems, readTable(line, text).problems.size)
    }

    @Test
    fun writesATableItReadsBack() {
        val text = writeTable(line, listOf(listOf("2026-11-02", "meal", "a, \"b\"", "12.50", "", "true")))
        assertTrue(text.startsWith("${CSVT.bom}day,category,note,amount,count,receipt\r\n"))
        val read = readTable(line, text)
        assertTrue(read.ok, read.problems.toString())
        assertEquals("a, \"b\"", read.rows.single()["note"])
        assertTrue(checkTable(line, text).isEmpty())
    }

    @Test
    fun aListsFieldsAreACellsTextAndBack() {
        // As a grid edits a list of objects (issue #1953): each field as its column's cell, a number never rounded.
        assertEquals("", cellTextOf(null, columns.getValue("amount")))
        assertEquals("2026-11-02", cellTextOf("2026-11-02", columns.getValue("day")))
        assertEquals("2026-11-02", cellTextOf(LocalDate(2026, 11, 2), columns.getValue("day")))
        assertEquals("meal", cellTextOf("Meal", columns.getValue("category")))
        assertEquals("true", cellTextOf(true, columns.getValue("receipt")))
        assertEquals("3", cellTextOf(3L, columns.getValue("count")))
        assertEquals("3", cellTextOf(3.0, columns.getValue("amount")))
        assertEquals("12.3456789012", cellTextOf(12.3456789012, columns.getValue("amount")))
        // A value of the wrong type is shown as it is, for the grid to mark.
        assertEquals("abc", cellTextOf("abc", columns.getValue("amount")))
        // And back: a day as its text, anything else as it is.
        assertEquals("2026-11-02", jsonValueOf(LocalDate(2026, 11, 2)))
        assertEquals(3.5, jsonValueOf(3.5))
    }

    @Test
    fun aListOfObjectsWithPlainFieldsIsAGrid() {
        val types = parseSchemaTypes(
            mapOf(
                "ns.Line" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("note" to mapOf(SCH.type to SCT.string))),
                "ns.Nested" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "inner" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("x" to mapOf(SCH.type to SCT.string))),
                    ),
                ),
                "ns.Holder" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "lines" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.dRef to "ns.Line"), SCH.maxItems to 12),
                        "nested" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.dRef to "ns.Nested")),
                        "words" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.string)),
                        "open" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.kObject)),
                    ),
                ),
            ),
        )
        val holder = types.getValue("ns.Holder").properties
        val lines = holder.getValue("lines").valueType
        assertEquals("note", lines.gridListRowType()?.properties?.keys?.single())
        assertEquals(12, lines.listRowLimit())
        // A nested object, a list of plain values, and an object declaring no fields keep their own controls.
        assertNull(holder.getValue("nested").valueType.gridListRowType())
        assertNull(holder.getValue("words").valueType.gridListRowType())
        assertNull(holder.getValue("open").valueType.gridListRowType())
        // With no maxItems, the most a grid is built to draw.
        assertEquals(DTAB.defaultMaxRows, holder.getValue("words").valueType.listRowLimit())
    }

    @Test
    fun aMomentColumnStoresUtcWithItsZoneAndReadsOnlyOneThatSaysIt() {
        // Issue #1958: a date and time, stored in UTC, read only when its zone is written.
        val visit = parseSchemaTypes(
            mapOf(
                "ns.Visit" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "at" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.dateTime),
                        "hours" to mapOf(SCH.type to SCT.number),
                    ),
                ),
            ),
        ).getValue("ns.Visit")
        val at = tableColumns(visit).first()
        assertTrue(at.moment)
        assertEquals(ReportKind.date, at.kind)
        // With Z or an offset, to the minute or finer; stored in UTC, its fraction only when it has one.
        assertEquals("2026-11-01T07:30:00Z", canonicalText("2026-11-01T07:30:00Z", at))
        assertEquals("2026-11-01T07:30:00Z", canonicalText(" 2026-11-01T07:30Z ", at))
        assertEquals("2026-11-01T07:30:00Z", canonicalText("2026-11-01T01:30:00-06:00", at))
        assertEquals("2026-11-01T07:30:00.123Z", canonicalText("2026-11-01T07:30:00.123Z", at))
        assertEquals("2026-11-01T07:30:00Z", canonicalText("2026-11-01T07:30:00.000Z", at))
        // A bare date and time says no zone, and a day is no moment: both refused, the text kept for the grid to mark.
        assertEquals(
            "'2026-11-01 01:30' is not a date and time with its zone (such as 2026-11-01T07:30:00Z).",
            typedCell("2026-11-01 01:30", at).problem,
        )
        assertTrue(typedCell("2026-11-01T01:30", at).problem != null)
        assertTrue(typedCell("2026-11-01", at).problem != null)
        // A fraction follows only seconds: one on the minutes is no moment.
        assertTrue(typedCell("2026-11-01T07:30.5Z", at).problem != null)
        assertEquals("2026-11-01 01:30", canonicalText("2026-11-01 01:30", at))
        // Read back from a list's JSON, and written to it, as the same text.
        val read = typedCell("2026-11-01T07:30:00Z", at).value
        assertEquals("2026-11-01T07:30:00Z", jsonValueOf(read))
        assertEquals("2026-11-01T07:30:00Z", cellTextOf(read, at))
        assertEquals("2026-11-01T07:30:00Z", cellTextOf("2026-11-01T07:30:00.000Z", at))
        // A table of them is read as a save reads one, and its least and greatest are moments.
        val table = readTable(visit, "at,hours\r\n2026-11-01T07:30:00Z,2\r\n2026-11-01T06:30:00Z,1\r\n")
        assertTrue(table.ok)
        fun moment(combine: ReportCombine) = momentCellText(TableSummary.summarize(table.rows, at, combine) as kotlin.time.Instant)
        assertEquals("2026-11-01T06:30:00Z", moment(ReportCombine.min))
        assertEquals("2026-11-01T07:30:00Z", moment(ReportCombine.max))
        // A bare time in a file uploaded whole is refused, naming its row.
        val bare = readTable(visit, "at,hours\r\n2026-11-01 01:30,2\r\n")
        assertTrue(bare.problems.single().message.startsWith("Row 1, at: '2026-11-01 01:30' is not a date and time with its zone"))
    }

    /** A claim line whose cell may hold several tags (issue #2011): a closed list, required, and an open one. */
    private val tagged: SchType = parseSchemaTypes(
        mapOf(
            "ns.Tagged" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "item" to mapOf(SCH.type to SCT.string),
                    "tags" to mapOf(
                        SCH.type to SCT.array,
                        SCH.title to "Tags",
                        SCH.items to mapOf(
                            SCH.type to SCT.string,
                            SCH.options to listOf(
                                mapOf(SCH.value to "meal", SCH.label to "Meal"),
                                mapOf(SCH.value to "taxi", SCH.label to "Taxi"),
                                mapOf(SCH.value to "misc", SCH.label to "Other"),
                            ),
                        ),
                    ),
                    "vendors" to mapOf(
                        SCH.type to SCT.array,
                        SCH.items to mapOf(
                            SCH.type to SCT.string, SCH.openOptions to true,
                            SCH.options to listOf(mapOf(SCH.value to "acme", SCH.label to "Acme")),
                        ),
                    ),
                ),
                SCH.required to listOf("item", "tags"),
            ),
        ),
    ).getValue("ns.Tagged")

    @Test
    fun aCellOfSeveralChoicesReadsAsTheListOfTheirValues() {
        val columns = tableColumns(tagged)
        val tags = columns.first { it.name == "tags" }
        assertTrue(tags.multiple)
        assertEquals(ReportKind.string, tags.kind)
        assertTrue(tags.closedChoices)
        assertEquals("Tags", tags.label)
        // Values joined by a semicolon, with or without spaces; a label reads as its value; a repeat is kept once.
        assertEquals(listOf("meal", "taxi"), typedCell("meal;taxi", tags).value)
        assertEquals(listOf("meal", "taxi"), typedCell(" Meal ; taxi ;meal; ", tags).value)
        assertEquals("meal;taxi", canonicalText("Meal; Taxi", tags))
        // Commas too, where every part is a choice: as a person types it, or a spreadsheet pastes it.
        assertEquals(listOf("taxi", "misc"), typedCell("Taxi, Other", tags).value)
        // Off a closed list: the cell's problem; an empty cell, or only separators, no value.
        assertEquals("'hotel' is not one of the choices.", typedCell("meal;hotel", tags).problem)
        assertNull(typedCell("", tags).value)
        assertNull(typedCell(" ; ;", tags).value)
        // An open list keeps a value off it, as written, and a comma inside one when not every part is a choice.
        val vendors = columns.first { it.name == "vendors" }
        assertEquals(listOf("acme", "Smith, Jones"), typedCell("Acme;Smith, Jones", vendors).value)
        assertEquals(listOf("Smith, Jones"), typedCell("Smith, Jones", vendors).value)
        // A list grid's item value is written in its cell the same way.
        assertEquals("meal;taxi", cellTextOf(listOf("meal", "Taxi"), tags))
    }

    @Test
    fun aTableWithAColumnOfSeveralChoicesIsReadCheckedAndSummedUp() {
        val text = "item,tags,vendors\r\nLunch,meal,acme\r\nCab,taxi;misc,\r\nDinner,Meal; Taxi,Globex\r\n"
        val read = readTable(tagged, text)
        assertTrue(read.ok, read.problems.toString())
        assertEquals(listOf("taxi", "misc"), read.rows[1]["tags"])
        assertEquals(listOf("Globex"), read.rows[2]["vendors"])
        // Required: at least one choice, as an empty cell of any column is no value.
        val empty = readTable(tagged, "item,tags\r\nLunch,\r\n")
        // (The validator's wording is its own; the row and the column are what matter here.)
        assertEquals(1, empty.problems.single().row)
        assertEquals("tags", empty.problems.single().column)
        val offList = readTable(tagged, "item,tags\r\nLunch,hotel\r\n")
        assertEquals("Row 1, Tags: 'hotel' is not one of the choices.", offList.problems.single().message)
        // Summed up: a count of the rows holding any, and a count per choice, a row counted in each of its choices.
        val columns = tableColumns(tagged)
        val tags = columns.first { it.name == "tags" }
        assertEquals(3L, TableSummary.summarize(read.rows, tags, ReportCombine.count))
        assertNull(TableSummary.summarize(read.rows, tags, ReportCombine.min))
        assertTrue(!TableSummary.allows(tags, ReportCombine.max))
        assertEquals(mapOf("meal" to 2L, "taxi" to 2L, "misc" to 1L), TableSummary.perChoice(read.rows, tags, columns))
        // And a stored summary grouped by it: the cab's row counted under taxi and misc both.
        assertEquals(
            mapOf("meal" to 2L, "taxi" to 2L, "misc" to 1L),
            TableSummarySpec(null, ReportCombine.count, columns, groupBy = tags).of(read.rows),
        )
        // Written back as stored: the values joined, and the cell unquoted, since the separator is not the CSV's comma.
        assertEquals(
            "item,tags,vendors\r\nCab,taxi;misc,\r\n",
            writeTable(tagged, listOf(listOf("Cab", "taxi;misc", ""))).removePrefix("\uFEFF"),
        )
    }
}
