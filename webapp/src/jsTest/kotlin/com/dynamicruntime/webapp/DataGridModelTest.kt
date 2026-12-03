package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.table.CSVT
import com.dynamicruntime.common.table.Csv
import com.dynamicruntime.common.table.readTable
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The data grid's model (issue #1884), and what the read-only table shows: pure, under Node. */
class DataGridModelTest {
    private val line: SchType = parseSchemaTypes(
        mapOf(
            "ns.Line" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "day" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.date, SCH.title to "Day"),
                    "category" to mapOf(
                        SCH.type to SCT.string, SCH.title to "Category",
                        SCH.options to listOf(mapOf(SCH.value to "meal", SCH.label to "Meal"), mapOf(SCH.value to "taxi", SCH.label to "Taxi")),
                    ),
                    "amount" to mapOf(SCH.type to SCT.number, SCH.minimum to 0, SCH.title to "Amount"),
                    "receipt" to mapOf(SCH.type to SCT.boolean, SCH.title to "Receipt"),
                ),
                SCH.required to listOf("day", "amount"),
                SCH.primaryKey to listOf("day", "amount"),
            ),
        ),
    ).getValue("ns.Line")

    private fun grid(text: String? = "amount,day,category\r\n12.50,2026-11-02,meal\r\n30,2026-11-03,taxi\r\n", maxRows: Int = 5): GridState =
        loadGrid(line, maxRows, text?.let { Csv.parse(it) }, if (text == null) null else "gd.df.c.1")

    private fun GridState.cells(): List<List<String>> = rows.map { it.cells }

    @Test
    fun loadsAFileIntoTheFieldsColumns() {
        val g = grid()
        assertEquals(listOf("day", "category", "amount", "receipt"), g.columns.map { it.name })
        assertEquals(listOf(listOf("2026-11-02", "meal", "12.50", ""), listOf("2026-11-03", "taxi", "30", "")), g.cells())
        assertEquals(GridCell(0, 0), g.active)
        assertFalse(g.dirty)
        assertEquals("gd.df.c.1", g.baseFileId)
        assertTrue(g.rows.all { it.problems.isEmpty() })
        // A field with no file yet is an empty grid, with no cursor until it has a row.
        val empty = grid(null)
        assertEquals(0, empty.rows.size)
        assertNull(empty.active)
    }

    @Test
    fun movesAndSelects() {
        val g = grid()
        assertEquals(GridCell(1, 1), g.move(1, 1).active)
        // Held to the grid.
        assertEquals(GridCell(1, 3), g.move(9, 9).active)
        assertEquals(GridCell(0, 0), g.move(-1, -1).active)
        val stretched = g.extend(1, 2)
        assertEquals(GridBlock(0, 0, 1, 2), stretched.selection)
        // A move collapses it.
        assertEquals(GridBlock(1, 3, 1, 3), stretched.move(0, 1).selection)
        assertEquals(GridBlock(0, 1, 1, 2), g.moveTo(GridCell(1, 2)).extendTo(GridCell(0, 1)).selection)
    }

    @Test
    fun anEditIsCommittedAsStoredAndChecked() {
        val g = grid().moveTo(GridCell(0, 1)).startEdit("Taxi")
        assertEquals(GridEdit(GridCell(0, 1), "Taxi", typed = true), g.editing)
        val done = g.commitEdit(dRow = 1)
        // A choice's label is stored as its value; the cursor moves down.
        assertEquals("taxi", done.text(GridCell(0, 1)))
        assertEquals(GridCell(1, 1), done.active)
        assertNull(done.editing)
        assertTrue(done.dirty)
        // A bad value is kept as typed, and its row says what is wrong.
        val bad = done.moveTo(GridCell(1, 2)).startEdit().editText("abc").commitEdit()
        assertEquals("abc", bad.text(GridCell(1, 2)))
        assertEquals(mapOf(2 to "'abc' is not a number."), bad.rows[1].problems)
        assertEquals("Row 2, Amount: 'abc' is not a number.", bad.problems().single().message)
        // The validator's own rules too: a bound, and a required column emptied.
        val negative = grid().moveTo(GridCell(0, 2)).startEdit("-4").commitEdit()
        assertTrue(negative.rows[0].problems.containsKey(2))
        val cleared = grid().moveTo(GridCell(0, 0)).clear()
        assertTrue(cleared.rows[0].problems.containsKey(0))
    }

    @Test
    fun anEditCanBeAbandoned() {
        val g = grid().startEdit("x").cancelEdit()
        assertEquals("2026-11-02", g.text(GridCell(0, 0)))
        assertFalse(g.dirty)
        // Committing what was there changes nothing.
        assertFalse(grid().startEdit().commitEdit().dirty)
    }

    @Test
    fun enterOnTheLastRowAddsOneWhileTheGridMayHoldIt() {
        val g = grid(maxRows = 3).moveTo(GridCell(1, 0)).startEdit("2026-11-04").commitEdit(dRow = 1, addRowAtEnd = true)
        assertEquals(3, g.rows.size)
        assertEquals(GridCell(2, 0), g.active)
        val full = g.startEdit("2026-11-05").commitEdit(dRow = 1, addRowAtEnd = true)
        assertEquals(3, full.rows.size)
        assertEquals(GridCell(2, 0), full.active)
    }

    @Test
    fun clearsTheSelectedBlock() {
        val g = grid().extend(1, 1).clear()
        assertEquals(listOf(listOf("", "", "12.50", ""), listOf("", "", "30", "")), g.cells())
        assertTrue(g.dirty)
    }

    @Test
    fun addsAndRemovesRows() {
        val g = grid().addRow()
        assertEquals(3, g.rows.size)
        assertEquals(GridCell(1, 0), g.active)
        assertEquals(listOf("", "", "", ""), g.rows[1].cells)
        // Row ids stay with their rows.
        assertEquals(listOf(0, 2, 1), g.rows.map { it.id })
        val removed = g.moveTo(GridCell(0, 0)).extend(1, 0).removeRows()
        assertEquals(listOf(1), removed.rows.map { it.id })
        assertEquals(GridCell(0, 0), removed.active)
        assertNull(removed.removeRows().active)
        // At most the field's rows.
        assertEquals(2, grid(maxRows = 2).addRow().rows.size)
    }

    @Test
    fun pastesASpreadsheetsCells() {
        val tsv = "Day\tCategory\tAmount\n2026-11-05\tMeal\t7.25\n2026-11-06\ttaxi\t3\n2026-11-07\t\t1\textra\n"
        val outcome = grid(maxRows = 4).moveTo(GridCell(1, 0)).paste(tsv)
        assertEquals(0, outcome.droppedRows)
        val g = outcome.state
        // The header row skipped, rows added up to the field's limit, columns past the grid dropped.
        assertEquals(
            listOf(
                listOf("2026-11-02", "meal", "12.50", ""),
                listOf("2026-11-05", "meal", "7.25", ""),
                listOf("2026-11-06", "taxi", "3", ""),
                listOf("2026-11-07", "", "1", "extra"),
            ),
            g.cells(),
        )
        assertTrue(g.dirty)
        assertEquals(GridBlock(1, 0, 3, 3), g.selection)
        assertEquals("'extra' is not yes or no (true or false).", g.rows[3].problems[3])
        // A single value fills the cursor's cell.
        assertEquals("99", grid().moveTo(GridCell(1, 2)).paste("99").state.text(GridCell(1, 2)))
        // A quote mark a spreadsheet did not quote is pasted as typed, beside a cell it quoted for its line break.
        val quoted = grid().moveTo(GridCell(1, 0)).paste("2026-11-09\t\"meal\nlate\"\t5\" x\n2026-11-10\ttaxi\t=HYPERLINK(\"x\")\n")
        assertNull(quoted.refusal)
        assertEquals(listOf("2026-11-09", "meal\nlate", "5\" x", ""), quoted.state.cells()[1])
        assertEquals(listOf("2026-11-10", "taxi", "=HYPERLINK(\"x\")", ""), quoted.state.cells()[2])
        // Text the codec refuses pastes nothing, and says why.
        val same = grid()
        val refused = same.moveTo(GridCell(1, 0)).paste("2026-11-09\tmeal\u000B\t5\n")
        assertEquals(same.cells(), refused.state.cells())
        assertTrue(refused.refusal.orEmpty().startsWith("Nothing was pasted. Line 1: a control character"), refused.refusal)
        // Nothing at all changes nothing.
        assertEquals(same.cells(), same.paste("").state.cells())
    }

    @Test
    fun aPastePastTheFieldsRowsSaysHowManyDidNotFit() {
        val outcome = grid(maxRows = 3).moveTo(GridCell(1, 0)).paste("2026-11-05\tmeal\t1\n2026-11-06\tmeal\t2\n2026-11-07\tmeal\t3\n")
        assertEquals(3, outcome.state.rows.size)
        assertEquals(1, outcome.droppedRows)
        assertEquals(GridBlock(1, 0, 2, 2), outcome.state.selection)
    }

    @Test
    fun aRowKeepsItsTypedValues() {
        val g = grid()
        assertEquals(mapOf("day" to LocalDate(2026, 11, 2), "category" to "meal", "amount" to 12.5), g.rows[0].typed)
        // A cell with a problem, the validator's included, is not among them.
        assertEquals(mapOf("day" to LocalDate(2026, 11, 2), "category" to "meal"), g.moveTo(GridCell(0, 2)).startEdit("-1").commitEdit().rows[0].typed)
        assertEquals(mapOf("category" to "meal", "amount" to 12.5), g.moveTo(GridCell(0, 0)).startEdit("May 2").commitEdit().rows[0].typed.minus("day"))
    }

    @Test
    fun copiesTheBlockAsASpreadsheetTakesIt() {
        assertEquals("2026-11-02\tmeal\r\n2026-11-03\ttaxi\r\n", grid().extend(1, 1).copyText())
        val copied = grid().extend(1, 1).copyText()
        assertEquals(listOf(listOf("2026-11-02", "meal"), listOf("2026-11-03", "taxi")), Csv.parse(copied, CSVT.tab, header = false).rows)
    }

    @Test
    fun sumsUpEachColumnAsASaveWould() {
        val g = grid()
        assertEquals(mapOf("day" to 2L, "category" to 2L, "amount" to 42.5, "receipt" to 0L), g.summaries())
        assertEquals(LocalDate(2026, 11, 3), g.summaries(mapOf("day" to ReportCombine.max))["day"])
        // A combine the column does not allow falls back to its default.
        assertEquals(2L, g.summaries(mapOf("category" to ReportCombine.sum))["category"])
        // A cell with a problem counts for nothing.
        val bad = g.moveTo(GridCell(1, 2)).startEdit("abc").commitEdit()
        assertEquals(12.5, bad.summaries()["amount"])
    }

    @Test
    fun aRepeatedKeyIsAProblem() {
        val g = grid().moveTo(GridCell(1, 0)).startEdit("2026-11-02").commitEdit().moveTo(GridCell(1, 2)).startEdit("12.5").commitEdit()
        assertEquals(listOf("Row 2 repeats row 1's Day, Amount, which tell rows apart."), g.problems().map { it.message })
    }

    @Test
    fun writesWhatASaveStores() {
        val text = grid().addRow().moveTo(GridCell(1, 0)).paste("2026-11-09\ttaxi\t4\tyes").state.csvText()
        val read = readTable(line, text)
        assertTrue(read.ok, read.problems.toString())
        assertEquals(3, read.rows.size)
        assertEquals(true, read.rows[1]["receipt"])
    }

    @Test
    fun aTableShowsChoicesAndYesOrNoInWords() {
        val columns = grid().columns.associateBy { it.name }
        assertEquals("Meal", tableCellText("meal", columns.getValue("category")))
        assertEquals("Yes", tableCellText("true", columns.getValue("receipt")))
        // Any spelling a save reads as a yes or a no.
        assertEquals("Yes", tableCellText("Y", columns.getValue("receipt")))
        assertEquals("No", tableCellText("0", columns.getValue("receipt")))
        assertEquals("maybe", tableCellText("maybe", columns.getValue("receipt")))
        assertEquals("12.50", tableCellText("12.50", columns.getValue("amount")))
        assertEquals("Sum 42.5", tableSummaryText(columns.getValue("amount"), 42.5))
        assertEquals("Sum 30", tableSummaryText(columns.getValue("amount"), 30.0))
        assertEquals("Count 2", tableSummaryText(columns.getValue("day"), 2L))
        assertEquals("", tableSummaryText(columns.getValue("amount"), null))
        assertEquals("1 row", tableRowCountText(1))
        assertEquals("3 rows", tableRowCountText(3))
    }

    @Test
    fun theKeysMoveSelectAndEdit() {
        val g = grid()
        assertEquals(GridCell(1, 0), g.onGridKey("ArrowDown", shift = false, ctrl = false)?.active)
        assertEquals(GridBlock(0, 0, 0, 1), g.onGridKey("ArrowRight", shift = true, ctrl = false)?.selection)
        assertEquals(GridCell(0, 3), g.onGridKey("End", shift = false, ctrl = false)?.active)
        assertEquals(GridCell(1, 3), g.onGridKey("End", shift = false, ctrl = true)?.active)
        assertEquals(GridCell(1, 0), g.onGridKey("PageDown", shift = false, ctrl = false)?.active)
        assertEquals(GridCell(0, 0), g.move(1, 2).onGridKey("Home", shift = false, ctrl = true)?.active)
        assertEquals(GridEdit(GridCell(0, 0), "2026-11-02"), g.onGridKey("F2", shift = false, ctrl = false)?.editing)
        // A character typed replaces the cell.
        assertEquals("7", g.moveTo(GridCell(0, 2)).onGridKey("7", shift = false, ctrl = false)?.editing?.text)
        assertEquals("", g.onGridKey("Delete", shift = false, ctrl = false)?.text(GridCell(0, 0)))
        // Space turns a yes or no.
        assertEquals("true", g.moveTo(GridCell(0, 3)).onGridKey(" ", shift = false, ctrl = false)?.text(GridCell(0, 3)))
        assertEquals("false", g.moveTo(GridCell(0, 3)).toggleBoolean().toggleBoolean().text(GridCell(0, 3)))
        // Tab, and a key with Ctrl, are left to the browser.
        assertNull(g.onGridKey("Tab", shift = false, ctrl = false))
        assertNull(g.onGridKey("c", shift = false, ctrl = true))
    }

    @Test
    fun theEditorsKeysCommitMoveOrDrop() {
        val g = grid().moveTo(GridCell(0, 2)).startEdit("5")
        assertEquals(GridCell(1, 2), g.onEditorKey("Enter", shift = false)?.active)
        assertEquals(GridCell(0, 3), g.onEditorKey("Tab", shift = false)?.active)
        assertEquals(GridCell(0, 1), g.onEditorKey("Tab", shift = true)?.active)
        assertEquals("12.50", g.onEditorKey("Escape", shift = false)?.text(GridCell(0, 2)))
        assertEquals("5", g.onEditorKey("Enter", shift = false)?.text(GridCell(0, 2)))
        assertNull(g.onEditorKey("a", shift = false))
    }

    @Test
    fun aSaveRebasesTheGrid() {
        val changed = grid().moveTo(GridCell(0, 2)).startEdit("5").commitEdit()
        val saved = changed.savedAs("gd.df.c.9")
        assertFalse(saved.dirty)
        assertEquals("gd.df.c.9", saved.baseFileId)
        // Rows typed while the save went up stay unsaved on the new base.
        val typedMeanwhile = changed.moveTo(GridCell(1, 2)).startEdit("6").commitEdit()
        val rebased = typedMeanwhile.rebasedOn("gd.df.c.9", changed.rows)
        assertTrue(rebased.dirty)
        assertEquals("gd.df.c.9", rebased.baseFileId)
        // So do rows undone while it went up (issue #1954): the rows as loaded were not unsaved, but are against the new file.
        val undoneMeanwhile = grid().moveTo(GridCell(0, 2)).rebasedOn("gd.df.c.9", changed.rows)
        assertTrue(undoneMeanwhile.dirty)
        // Rows that are the ones sent are not.
        assertFalse(changed.copy(dirty = false).rebasedOn("gd.df.c.9", changed.rows).dirty)
        assertEquals("Count", combineLabel(ReportCombine.count))
        assertEquals("42.5", summaryValueText(42.5))
        assertEquals("30", summaryValueText(30.0))
        assertEquals("2 pasted rows did not fit: this field holds at most 5 rows.", pasteDroppedText(2, 5))
        assertNull(pasteDroppedText(0, 5))
        assertEquals("3 rows · at most 5", gridRowCountText(3, 5))
    }

    @Test
    fun aClickElsewhereCommitsTheOpenEdit() {
        val editing = grid().moveTo(GridCell(1, 2)).startEdit().editText("45")
        val clicked = editing.clickCell(GridCell(0, 1), shift = false)
        assertEquals("45", clicked.text(GridCell(1, 2)))
        assertNull(clicked.editing)
        assertEquals(GridCell(0, 1), clicked.active)
        assertTrue(clicked.dirty)
        // A double click elsewhere commits too, then edits there.
        val opened = editing.openCell(GridCell(0, 0))
        assertEquals("45", opened.text(GridCell(1, 2)))
        assertEquals(GridEdit(GridCell(0, 0), "2026-11-02"), opened.editing)
        assertEquals(GridBlock(0, 0, 1, 2), editing.clickCell(GridCell(0, 0), shift = true).selection)
    }

    @Test
    fun anOpenEditThatChangedACellIsUnsaved() {
        val g = grid()
        assertFalse(g.unsaved)
        assertFalse(g.startEdit().unsaved)
        assertTrue(g.startEdit().editText("2026-11-09").unsaved)
        assertTrue(g.startEdit("x").committed().dirty)
        assertTrue(g.committed() === g)
    }

    @Test
    fun aDayIsTypedOrPicked() {
        // Opened by a key typed, a day is typed as text; opened any other way, it is picked from a calendar.
        assertTrue(grid().onGridKey("2", shift = false, ctrl = false)?.editing?.typed == true)
        assertFalse(grid().onGridKey("Enter", shift = false, ctrl = false)?.editing?.typed == true)
        assertFalse(grid().openCell(GridCell(1, 0)).editing?.typed == true)
        // A day picked is stored in the CSV's spelling, and one typed with anything after it is a problem.
        assertEquals("2026-11-09", grid().startEdit().editText("2026-11-09").commitEdit().text(GridCell(0, 0)))
        val bad = grid().startEdit("2026-11-03l").commitEdit()
        assertEquals("2026-11-03l", bad.text(GridCell(0, 0)))
        assertEquals("'2026-11-03l' is not a day (yyyy-MM-dd).", bad.rows[0].problems[0])
        assertTrue(bad.problems().any { it.message.startsWith("Row 1, Day:") })
    }

    private fun sortable(): GridState = grid(
        "day,category,amount\r\n2026-11-03,taxi,10\r\n2026-11-01,meal,9\r\n,,\r\n2026-11-02,taxi,100\r\n2026-11-04,meal,x\r\n",
    )

    private fun GridState.column(col: Int) = rows.map { it.cells[col] }

    @Test
    fun aSortOrdersRowsByTheirValues() {
        val g = sortable()
        // Numbers by value; the empty cell and the bad one last, whichever way.
        assertEquals(listOf("9", "10", "100", "", "x"), g.sortBy(2, descending = false).column(2))
        assertEquals(listOf("100", "10", "9", "", "x"), g.sortBy(2, descending = true).column(2))
        // Days in time.
        assertEquals(listOf("2026-11-01", "2026-11-02", "2026-11-03", "2026-11-04", ""), g.sortBy(0, descending = false).column(0))
        // A choice by its label; equal ones keep their order, so a sort by day then by category groups by category.
        val byDayThenCategory = g.sortBy(0, descending = false).sortBy(1, descending = false)
        assertEquals(listOf("meal", "meal", "taxi", "taxi", ""), byDayThenCategory.column(1))
        assertEquals(listOf("2026-11-01", "2026-11-04", "2026-11-02", "2026-11-03", ""), byDayThenCategory.column(0))
    }

    @Test
    fun aSortIsAChangeOnlyWhenTheOrderMoves() {
        val g = sortable()
        assertTrue(g.sortBy(0, descending = false).dirty)
        val ordered = grid("day,amount\r\n2026-11-01,1\r\n2026-11-02,2\r\n")
        assertFalse(ordered.sortBy(0, descending = false).dirty)
        assertTrue(ordered.sortBy(0, descending = true).dirty)
        // An open edit is committed first.
        assertEquals("5", g.moveTo(GridCell(0, 2)).startEdit("5").sortBy(2, descending = false).column(2).first())
        assertEquals(GridSort(1, false), nextSort(null, 1))
        assertEquals(GridSort(1, true), nextSort(GridSort(1, false), 1))
        assertEquals(GridSort(2, false), nextSort(GridSort(1, true), 2))
    }

    /** A quote's items (issue #1952): an amount worked out from a quantity and a unit price. */
    private val item: SchType = parseSchemaTypes(
        mapOf(
            "ns.Item" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "description" to mapOf(SCH.type to SCT.string, SCH.title to "Description"),
                    "quantity" to mapOf(SCH.type to SCT.integer, SCH.title to "Quantity"),
                    "unitPrice" to mapOf(SCH.type to SCT.number, SCH.title to "Unit price"),
                    "amount" to mapOf(SCH.type to SCT.number, SCH.title to "Amount", SCH.computed to "quantity * unitPrice"),
                ),
            ),
        ),
    ).getValue("ns.Item")

    @Test
    fun aComputedCellFollowsItsRowAndIsNeverTypedInto() {
        val loaded = loadGrid(item, 10, Csv.parse("description,quantity,unitPrice,amount\r\nPaper,3,1.10,999\r\n"), "gd.df.c.1")
        // The file's amount is worked out again, never trusted.
        assertEquals("3.3", loaded.text(GridCell(0, 3)))
        assertEquals(3.3, loaded.rows[0].typed["amount"])
        // Changing an input changes it.
        val more = loaded.setCells(mapOf(GridCell(0, 1) to "4"))
        assertEquals("4.4", more.text(GridCell(0, 3)))
        // It cannot be edited, cleared, pasted into, or typed over.
        val at = more.moveTo(GridCell(0, 3))
        assertNull(at.startEdit().editing)
        assertNull(at.onGridKey("5", shift = false, ctrl = false)?.editing)
        assertEquals("4.4", at.clear().text(GridCell(0, 3)))
        assertEquals("4.4", at.paste("12").state.text(GridCell(0, 3)))
        // A paste across it fills the inputs and works it out.
        val pasted = more.moveTo(GridCell(0, 0)).paste("Pens\t2\t0.5\t777")
        assertEquals(listOf("Pens", "2", "0.5", "1"), pasted.state.rows[0].cells)
        // An empty input leaves it waiting on it, which is no problem; the CSV a save stores holds it.
        val waiting = pasted.state.setCells(mapOf(GridCell(0, 2) to ""))
        assertEquals("", waiting.text(GridCell(0, 3)))
        assertEquals(listOf("Unit price"), waiting.rows[0].waiting[3])
        assertTrue(waiting.rows[0].problems.isEmpty())
        assertTrue(pasted.state.csvText().contains("Pens,2,0.5,1"), pasted.state.csvText())
    }

    @Test
    fun anEditTriedOnAComputedCellIsRefusedWithWhy() {
        val g = loadGrid(item, 10, Csv.parse("description,quantity,unitPrice,amount\r\nPaper,3,1.10,\r\n"), "gd.df.c.1")
        val why = "Amount is worked out from Quantity and Unit price: change those instead."
        assertEquals(why, computedColumnMessage(g.columns[3], g.columns))
        // Each key that would edit, toggle, or clear it is refused, at the cell, with why.
        val at = g.moveTo(GridCell(0, 3))
        for (key in listOf("Enter", "F2", " ", "5", "Delete", "Backspace")) {
            val refused = at.refusalOfKey(key, ctrl = false)
            assertEquals(GridCell(0, 3), refused?.cell, key)
            assertEquals(why, refused?.message)
        }
        // A move, a shortcut, or an open edit is not an edit tried.
        assertNull(at.refusalOfKey("ArrowLeft", ctrl = false))
        assertNull(at.refusalOfKey("c", ctrl = true))
        // A cell a person types into refuses nothing; a clear reaching one of those is no refusal either.
        assertNull(g.moveTo(GridCell(0, 1)).refusalOfKey("5", ctrl = false))
        assertNull(g.moveTo(GridCell(0, 2)).extendTo(GridCell(0, 3)).refusalOfKey("Delete", ctrl = false))
        // A double-click alike.
        assertEquals(why, g.refusalAt(GridCell(0, 3))?.message)
        assertNull(g.refusalAt(GridCell(0, 0)))
        // A paste that falls on it says so; one that leaves it blank does not.
        val pasted = g.moveTo(GridCell(0, 0)).paste("Pens\t2\t0.5\t777")
        assertEquals(listOf("Amount"), pasted.skippedComputed)
        assertEquals("Amount is worked out, so its pasted values were skipped.", pasteSkippedText(pasted.skippedComputed))
        assertEquals(emptyList<String>(), g.moveTo(GridCell(0, 0)).paste("Pens\t2\t0.5\t").skippedComputed)
        assertNull(pasteSkippedText(emptyList()))
        assertEquals(
            "Amount and Tax are worked out, so their pasted values were skipped.",
            pasteSkippedText(listOf("Amount", "Tax")),
        )
    }

    @Test
    fun aListOfObjectsLoadsAndSavesAsTheFormsOwnData() {
        val items = listOf(
            mapOf("day" to "2026-11-02", "category" to "meal", "amount" to 12.5, "receipt" to true),
            mapOf("day" to "2026-11-03", "amount" to 30L),
        )
        // Each item a row, each field its column's cell (issue #1953); nothing unsaved, and no file.
        val g = loadGridFromList(line, 100, items)
        assertEquals(listOf(listOf("2026-11-02", "meal", "12.5", "true"), listOf("2026-11-03", "", "30", "")), g.cells())
        assertFalse(g.dirty)
        assertNull(g.baseFileId)
        assertEquals(100, g.maxRows)
        // Unchanged, the rows are the list they came from.
        assertEquals(items, g.listValue())
        // Edited: a choice stored by its value, an empty cell left out, and a cell that does not read kept as its text,
        // so the form's validator names it too.
        val edited = g.setCells(mapOf(GridCell(1, 1) to "Taxi", GridCell(1, 2) to "abc", GridCell(0, 3) to ""))
        assertEquals(mapOf("day" to "2026-11-03", "category" to "taxi", "amount" to "abc"), edited.listValue()[1])
        assertEquals(setOf("day", "category", "amount"), edited.listValue()[0].keys)
        // A number the validator refuses is still a number.
        assertEquals(-5L, g.setCells(mapOf(GridCell(0, 2) to "-5")).listValue()[0]["amount"])
        // A field of the wrong type in the form is shown as it is, and marked.
        val wrong = loadGridFromList(line, 100, listOf(mapOf("day" to "2026-11-02", "amount" to "lots")))
        assertEquals("lots", wrong.text(GridCell(0, 2)))
        assertTrue(2 in wrong.rows[0].problems)
    }

    @Test
    fun theFormsFailuresBelowAListArePlacedInItsCells() {
        val items = listOf(mapOf("day" to "2026-11-02", "amount" to "lots"), mapOf("day" to "2026-11-03", "amount" to 4L))
        val g = loadGridFromList(line, 100, items)
        val failures = listOf(
            // The grid marks this one already: left out.
            SchFailure("lines[0].amount", SchFailCode.badValue, "is not a number"),
            // One only the server knows: placed in its row and column.
            SchFailure("lines[1].day", SchFailCode.badValue, "is taken", userMessage = "That day is already claimed."),
            // About a whole row the grid has nothing against.
            SchFailure("lines[1]", SchFailCode.badValue, "is not allowed"),
            // A key repeated across rows, which the grid says itself.
            SchFailure("lines[1]", SchFailCode.duplicateItem, "repeats a key"),
            // Not below the list.
            SchFailure("lines", SchFailCode.badValue, "has too many"),
            SchFailure("other[0].day", SchFailCode.badValue, "elsewhere"),
        )
        val placed = g.placedFailures("lines", failures)
        assertEquals(listOf("Row 2, Day: That day is already claimed.", "Row 2: is not allowed"), placed.map { it.message })
        assertEquals(listOf(GridCell(1, 0), GridCell(1, 0)), placed.map { it.cell })
    }

    /** [change] made to this grid, recorded in [history] as the grid records a person's change (issue #1954). */
    private class Recorded(val state: GridState, val history: GridHistory = GridHistory()) {
        fun then(change: (GridState) -> GridState): Recorded {
            val next = change(state)
            return Recorded(next, history.record(state, next))
        }

        fun undo(): Recorded? = history.undo(state)?.let { Recorded(it.state, it.history) }

        fun redo(): Recorded? = history.redo(state)?.let { Recorded(it.state, it.history) }
    }

    @Test
    fun onlyAChangeToTheRowsIsKeptToTakeBack() {
        val start = Recorded(grid())
        // Moving, selecting, and typing in an open editor change nothing to take back.
        val moved = start.then { it.move(1, 0) }.then { it.extend(0, 1) }.then { it.moveTo(GridCell(0, 2)).startEdit("4") }
        assertFalse(moved.history.canUndo)
        // An edit committed with no change to its cell is no change either.
        assertFalse(start.then { it.startEdit().commitEdit() }.history.canUndo)
        // Every kind of change is.
        val changes: List<(GridState) -> GridState> = listOf(
            { it.moveTo(GridCell(0, 2)).startEdit("4").commitEdit() },
            { it.extend(1, 1).clear() },
            { it.paste("2026-11-09\tmeal\t7").state },
            { it.moveTo(GridCell(0, 3)).toggleBoolean() },
            { it.addRow() },
            { it.removeRows() },
            { it.sortBy(2, descending = true) },
        )
        for (change in changes) assertEquals(1, start.then(change).history.past.size)
    }

    @Test
    fun undoTakesBackEachChangeWithItsCursorAndRedoMakesItAgain() {
        val loaded = grid()
        // A click is a move, kept nowhere; the edit after it is the change.
        val edited = Recorded(loaded).then { it.moveTo(GridCell(1, 2)) }.then { it.startEdit("31").commitEdit(dRow = -1) }
        val three = "2026-11-05\ttaxi\t8\n2026-11-06\tmeal\t9\n2026-11-07\tmeal\t10"
        val pasted = edited.then { it.moveTo(GridCell(0, 0)) }.then { it.paste(three).state }
        assertEquals(3, pasted.state.rows.size)

        // Back before the paste, with the cursor where the paste began.
        val beforePaste = pasted.undo()!!
        assertEquals(edited.state.cells(), beforePaste.state.cells())
        assertEquals(GridCell(0, 0), beforePaste.state.active)
        // Back before the edit: the cursor on the cell edited, no editor open, and nothing unsaved -- the grid as loaded.
        val beforeEdit = beforePaste.undo()!!
        assertEquals(loaded.cells(), beforeEdit.state.cells())
        assertEquals(GridCell(1, 2), beforeEdit.state.active)
        assertNull(beforeEdit.state.editing)
        assertFalse(beforeEdit.state.unsaved)
        assertNull(beforeEdit.undo())

        // Redo makes each again, in order.
        val again = beforeEdit.redo()!!.redo()!!
        assertEquals(pasted.state.cells(), again.state.cells())
        assertNull(again.redo())
        // A new change after an undo ends what could be redone.
        val other = beforePaste.then { it.addRow() }
        assertFalse(other.history.canRedo)
        assertEquals(2, other.history.past.size)
    }

    @Test
    fun theHistoryKeepsTheLastChangesUpToItsLimit() {
        var r = Recorded(grid())
        repeat(GRIDK.historyLimit + 10) { n -> r = r.then { it.moveTo(GridCell(0, 2)).startEdit("$n").commitEdit() } }
        assertEquals(GRIDK.historyLimit, r.history.past.size)
        var undone = 0
        while (true) r = r.undo()?.also { undone++ } ?: break
        assertEquals(GRIDK.historyLimit, undone)
        // The oldest kept is the grid before the eleventh change, the first ten's states dropped.
        assertEquals("9", r.state.text(GridCell(0, 2)))
        assertEquals(GRIDK.historyLimit, r.history.future.size)
    }

    @Test
    fun aListUndoneToItsLoadedRowsIsTheFormsListAgain() {
        val items = listOf(mapOf("day" to "2026-11-02", "amount" to 12.5))
        val loaded = loadGridFromList(line, 100, items)
        val changed = Recorded(loaded).then { it.addRow() }
            .then { it.setCells(mapOf(GridCell(1, 0) to "2026-11-03", GridCell(1, 2) to "4")) }
        assertEquals(2, changed.state.listValue().size)
        val back = changed.undo()!!.undo()!!
        assertEquals(items, back.state.listValue())
        assertFalse(back.state.dirty)
    }

    @Test
    fun theUndoKeysAreCtrlZAndRedosCtrlShiftZOrCtrlY() {
        assertEquals(GridHistoryMove.undo, historyMoveOf("z", shift = false, ctrl = true))
        assertEquals(GridHistoryMove.redo, historyMoveOf("Z", shift = true, ctrl = true))
        assertEquals(GridHistoryMove.redo, historyMoveOf("y", shift = false, ctrl = true))
        assertNull(historyMoveOf("y", shift = true, ctrl = true))
        // Without Ctrl (or Command), a z is a z typed into the cell.
        assertNull(historyMoveOf("z", shift = false, ctrl = false))
        assertNull(grid().onGridKey("z", shift = false, ctrl = true))
    }

    @Test
    fun aSortsArrowComesAndGoesWithItsRows() {
        // The header asks ascending, then the other way; the arrow is the grid's own, whether or not the rows moved.
        val asc = sortable().sortByHeader(2)
        assertEquals(GridSort(2, false), asc.sort)
        assertEquals(GridSort(2, true), asc.sortByHeader(2).sort)
        val ordered = grid("day,amount\r\n2026-11-01,1\r\n2026-11-02,2\r\n")
        assertEquals(GridSort(0, false), ordered.sortByHeader(0).sort)
        assertNull(ordered.sort)

        // Undo takes the arrow back with the order, and redo brings both again.
        val sorted = Recorded(sortable()).then { it.sortByHeader(2) }
        val undone = sorted.undo()!!
        assertNull(undone.state.sort)
        val redone = undone.redo()!!
        assertEquals(GridSort(2, false), redone.state.sort)
        assertEquals(sorted.state.cells(), redone.state.cells())
        // An edit after a sort keeps its arrow, as it always has, and undoing the edit leaves the arrow there.
        val edited = sorted.then { it.moveTo(GridCell(0, 0)).startEdit("2026-11-09").commitEdit() }
        assertEquals(GridSort(2, false), edited.state.sort)
        assertEquals(GridSort(2, false), edited.undo()!!.state.sort)
        // A save keeps it.
        assertEquals(GridSort(2, false), sorted.state.savedAs("gd.df.c.9").sort)
    }

    /** [text] read as a picked file is: its bytes, decoded strictly, then parsed with its header. */
    private fun file(text: String) = Csv.parseBytes(text.encodeToByteArray())

    @Test
    fun aFileReplacesTheGridsRowsMatchedByItsHeader() {
        // Columns in another order, one left out, and a choice given by its label: matched by name, stored as typed.
        val load = grid().loadFile(file("amount,category,day\r\n7,Taxi,2026-11-09\r\n8,meal,2026-11-10\r\n"), GridLoadMode.replace)
        assertNull(load.refusal)
        assertEquals(0, load.droppedRows)
        val g = load.state
        assertEquals(listOf(listOf("2026-11-09", "taxi", "7", ""), listOf("2026-11-10", "meal", "8", "")), g.cells())
        assertTrue(g.dirty)
        assertEquals("gd.df.c.1", g.baseFileId)
        // The cursor and selection cover what was loaded; new rows get new ids.
        assertEquals(GridBlock(0, 0, 1, 3), g.selection)
        assertEquals(listOf(2, 3), g.rows.map { it.id })
        // A sort's arrow goes: the rows are the file's order now.
        assertNull(grid().sortByHeader(2).loadFile(file("day,amount\r\n2026-11-09,1\r\n"), GridLoadMode.replace).state.sort)
    }

    @Test
    fun aFileAppendedFollowsTheRowsUpToTheFieldsLimit() {
        val text = "day,amount\r\n2026-11-04,1\r\n2026-11-05,2\r\n2026-11-06,3\r\n2026-11-07,4\r\n"
        val load = grid().loadFile(file(text), GridLoadMode.append)
        // Two rows already, five at most: three of the file's four fit.
        assertEquals(5, load.state.rows.size)
        assertEquals(1, load.droppedRows)
        assertEquals(listOf("2026-11-02", "2026-11-03", "2026-11-04", "2026-11-05", "2026-11-06"), load.state.rows.map { it.cells[0] })
        assertEquals(GridBlock(2, 0, 4, 3), load.state.selection)
        assertEquals(
            "Loaded 3 rows from lines.csv. 1 row of the file did not fit: this field holds at most 5 rows.",
            loadDoneText("lines.csv", 3, 1, 5),
        )
        // A full grid takes none, and says so.
        val full = grid(maxRows = 2).loadFile(file(text), GridLoadMode.append)
        assertEquals(2, full.state.rows.size)
        assertEquals(4, full.droppedRows)
        assertFalse(full.state.dirty)
        // Replace holds to the limit too.
        assertEquals(2, grid(maxRows = 2).loadFile(file(text), GridLoadMode.replace).droppedRows)
    }

    @Test
    fun aFilesRowsThatDoNotFitTheirColumnsAreLoadedMarked() {
        val g = grid().loadFile(file("day,amount,receipt\r\nsoon,-1,maybe\r\n"), GridLoadMode.replace).state
        assertEquals(listOf("soon", "", "-1", "maybe"), g.rows.single().cells)
        assertEquals(setOf(0, 3), g.rows.single().problems.keys)
        assertTrue(g.problems().isNotEmpty())
    }

    @Test
    fun aFileTheGridCannotReadLoadsNothingAndSaysWhy() {
        val g = grid()
        fun refusal(parsed: com.dynamicruntime.common.table.CsvParsed) = g.loadFile(parsed, GridLoadMode.replace).also {
            assertTrue(it.state === g)
        }.refusal.orEmpty()
        // A column the table does not have, and a required one left out: the words a save would refuse it with.
        assertTrue("'note'" in refusal(file("day,amount,note\r\n2026-11-09,1,x\r\n")))
        assertTrue("has no 'amount'" in refusal(file("day\r\n2026-11-09\r\n")))
        // Not UTF-8: an upload's message.
        val latin1 = byteArrayOf(0x64, 0x61, 0x79, 0x0d, 0x0a, 0xe9.toByte(), 0x0d, 0x0a)
        assertEquals("Nothing was loaded. ${Csv.notUtf8Message}", refusal(Csv.parseBytes(latin1)))
        // Not a table the codec reads: a ragged row.
        assertTrue(refusal(file("day,amount\r\n2026-11-09\r\n")).startsWith("Nothing was loaded. "))
        // Too large to be a table's file, or this field's, whose own limit may be lower.
        assertNull(csvFileSizeProblem(1024))
        assertTrue(csvFileSizeProblem(5L * 1024 * 1024)!!.contains("at most 4 MB"))
        assertTrue(csvFileSizeProblem(2L * 1024 * 1024, limit = 1024L * 1024)!!.contains("at most 1 MB"))
        // A file with many problems says the first two, and how many more.
        val ragged = "day,amount\r\n" + (1..6).joinToString("") { "2026-11-0$it\r\n" }
        val many = refusal(file(ragged))
        assertTrue(many.endsWith(" There are 4 more problems like these."), many)
    }

    @Test
    fun aFileLongerThanATableHoldsLoadsAsFarAsItFits() {
        // More rows than a table's file holds: read as far as the codec reads, then loaded as far as the field holds.
        val text = "day,amount\r\n" + (1..CSVT.maxRows + 5).joinToString("") { "2026-11-02,$it\r\n" }
        val parsed = file(text)
        assertTrue(parsed.cutShort)
        assertEquals("more than ${CSVT.maxRows} rows", fileRowCountText(parsed))
        val load = grid().loadFile(parsed, GridLoadMode.replace)
        assertNull(load.refusal)
        assertTrue(load.cut)
        assertEquals(5, load.state.rows.size)
        assertTrue(loadDoneText("big.csv", 5, load.droppedRows, 5, load.cut).endsWith("the rest were not loaded."))
    }

    @Test
    fun aLoadIsAChangeUndoTakesBack() {
        val start = Recorded(grid())
        val loaded = start.then { it.loadFile(file("day,amount\r\n2026-11-09,1\r\n"), GridLoadMode.replace).state }
        assertEquals(1, loaded.state.rows.size)
        val back = loaded.undo()!!
        assertEquals(grid().cells(), back.state.cells())
        assertFalse(back.state.dirty)
        // An empty file loaded into an empty grid changes nothing.
        val empty = grid(null)
        assertTrue(empty.loadFile(file("day,amount\r\n"), GridLoadMode.replace).state === empty)
        // Replacing rows with an empty file empties the grid.
        val emptied = grid().loadFile(file("day,amount\r\n"), GridLoadMode.replace).state
        assertEquals(0, emptied.rows.size)
        assertNull(emptied.active)
        assertTrue(emptied.dirty)
    }

    /** Visits (issue #1958): when each was, a moment, and for how long. */
    private val visit: SchType = parseSchemaTypes(
        mapOf(
            "ns.Visit" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "at" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.dateTime, SCH.title to "When"),
                    "hours" to mapOf(SCH.type to SCT.number, SCH.title to "Hours"),
                ),
            ),
        ),
    ).getValue("ns.Visit")

    private val chicago = "America/Chicago"

    private fun visits(text: String, zone: String = chicago) = loadGrid(visit, 10, Csv.parse(text), "gd.df.c.9", zone)

    @Test
    fun anEditorOpenedAndClosedWithoutAChangeKeepsItsMomentEvenInARepeatedHour() {
        // On the night Chicago's clocks fall back, 06:30Z and 07:30Z both read 01:30. The later one, and one with
        // milliseconds the wall clock drops, are kept as they are when their editor is closed unchanged.
        val g = visits("at,hours\r\n2026-11-01T07:30:00Z,1\r\n2026-11-01T07:30:00.123Z,2\r\n")
        assertEquals("2026-11-01T01:30:00", pickerWallOf("2026-11-01T07:30:00Z", chicago))
        assertEquals("2026-11-01T01:30:00", pickerWallOf("2026-11-01T06:30:00Z", chicago))
        // The picker's wall clock chosen again, or its box left as it shows: unchanged, and nothing unsaved.
        val picked = g.moveTo(GridCell(0, 0)).startEdit().editText("2026-11-01T01:30:00").commitEdit()
        assertEquals("2026-11-01T07:30:00Z", picked.text(GridCell(0, 0)))
        assertFalse(picked.dirty)
        val left = g.moveTo(GridCell(1, 0)).startEdit().editText("2026-11-01 01:30").commitEdit()
        assertEquals("2026-11-01T07:30:00.123Z", left.text(GridCell(1, 0)))
        assertFalse(left.dirty)
        // Seconds the picker's box does not show are kept too, when the box is left as it shows -- to the minute.
        val withSeconds = visits("at,hours\r\n2026-11-02T15:00:30Z,1\r\n")
        val boxLeft = withSeconds.moveTo(GridCell(0, 0)).startEdit().editText("2026-11-02 09:00").commitEdit()
        assertEquals("2026-11-02T15:00:30Z", boxLeft.text(GridCell(0, 0)))
        assertFalse(boxLeft.dirty)
        // Given its seconds, a different second is a change.
        assertEquals("2026-11-02T15:00:10Z", withSeconds.setCells(mapOf(GridCell(0, 0) to "2026-11-02T09:00:10")).text(GridCell(0, 0)))
        // A wall clock changed is read in the zone: a time the clocks pass twice is the earlier moment.
        val moved = g.moveTo(GridCell(0, 0)).startEdit().editText("2026-11-01T01:45:00").commitEdit()
        assertEquals("2026-11-01T06:45:00Z", moved.text(GridCell(0, 0)))
        assertTrue(moved.dirty)
    }

    @Test
    fun aBareDateAndTimeIsReadInTheClientsZoneAndAZonedOneAsItSays() {
        val g = visits("at,hours\r\n")
        // Typed or pasted without a zone: read in Chicago's, stored in UTC. With one: as it says.
        val pasted = g.paste("2026-11-02 09:00\t2\n2026-11-02T09:00:00-05:00\t3\n2026-11-02T09:00Z\t4").state
        assertEquals(listOf("2026-11-02T15:00:00Z", "2026-11-02T14:00:00Z", "2026-11-02T09:00:00Z"), pasted.rows.map { it.cells[0] })
        assertTrue(pasted.rows.all { it.problems.isEmpty() })
        // A file loaded into the grid alike.
        val loaded = g.loadFile(Csv.parse("at,hours\r\n2026-07-04 12:00,1\r\n"), GridLoadMode.replace).state
        assertEquals("2026-07-04T17:00:00Z", loaded.text(GridCell(0, 0)))
        // With no zone to read it in, a bare one stays as typed, marked.
        val noZone = visits("at,hours\r\n", zone = "").paste("2026-11-02 09:00\t1").state
        assertEquals("2026-11-02 09:00", noZone.text(GridCell(0, 0)))
        assertTrue(0 in noZone.rows.single().problems)
        // Saved as the stored text; a moment's least and greatest are moments, shown in a zone.
        val saved = "at,hours\r\n2026-11-02T15:00:00Z,2\r\n2026-11-02T14:00:00Z,3\r\n2026-11-02T09:00:00Z,4\r\n"
        assertEquals(saved, pasted.csvText().removePrefix("\uFEFF"))
        val latest = pasted.summaries(mapOf("at" to ReportCombine.max))["at"]
        assertEquals("2026-11-02T15:00:00Z", latest.toString())
        assertEquals(formatTimestamp("2026-11-02T15:00:00Z"), summaryValueText(latest))
        assertEquals(formatTimestamp("2026-11-02T15:00:00Z"), tableCellText("2026-11-02T15:00:00Z", pasted.columns[0]))
        assertEquals("2026-11-02 09:00", tableCellText("2026-11-02 09:00", pasted.columns[0]))
        // Sorted in time.
        assertEquals(listOf("4", "3", "2"), pasted.sortBy(0, descending = false).rows.map { it.cells[1] })
        // A cell's tooltip tells the repeated hour's two 1:30s apart: daylight, then standard, each with its offset and UTC.
        assertEquals(
            "Central Daylight Time (GMT-5) · 2026-11-01 06:30 UTC",
            momentDetailText(kotlin.time.Instant.parse("2026-11-01T06:30:00Z"), chicago),
        )
        assertEquals(
            "Central Standard Time (GMT-6) · 2026-11-01 07:30 UTC",
            momentDetailText(kotlin.time.Instant.parse("2026-11-01T07:30:00Z"), chicago),
        )
        // A zone that is only an offset has no other name.
        assertEquals("GMT-8 · 2026-11-01 07:30 UTC", momentDetailText(kotlin.time.Instant.parse("2026-11-01T07:30:00Z"), "Etc/GMT+8"))
        // A zone Intl does not know has nothing to say, rather than failing the cell.
        assertNull(momentDetailText(kotlin.time.Instant.parse("2026-11-01T07:30:00Z"), "America/Chicgo"))
        // Wall clocks as the grid reads them: a space or a T, seconds or not; a zoned one is none.
        assertEquals("2026-11-02T09:00:00", localWallOrNull(" 2026-11-02 09:00 "))
        assertEquals("2026-11-02T09:00:05", localWallOrNull("2026-11-02T09:00:05"))
        assertNull(localWallOrNull("2026-11-02T09:00Z"))
        assertNull(localWallOrNull("2026-11-02"))
    }

    @Test
    fun aListsDownloadIsItsRowsAsATableFileWritesThemMadeSafeForASpreadsheet() {
        // A list (issue #1953) has no file, so its download is written from its rows: a header of the field names, a day
        // in its own spelling, and a cell that would run as a formula guarded, as a table field's download is.
        val items = listOf(
            mapOf("day" to "2026-11-02", "amount" to 12.5, "category" to "meal"),
            mapOf("day" to "2026-11-03", "amount" to 4L),
        )
        val g = loadGridFromList(line, 100, items)
        val copy = listSpreadsheetCopy(g)
        assertEquals("day,category,amount,receipt\r\n2026-11-02,meal,12.5,\r\n2026-11-03,,4,\r\n", copy)
        val formula = listSpreadsheetCopy(loadGridFromList(item, 10, listOf(mapOf("description" to "=1+1"))))
        assertEquals(Csv.spreadsheetSafe("=1+1"), Csv.parse(formula, header = false).rows[1][0])
        assertEquals("days.csv", listCsvName("days"))
        assertEquals("table.csv", listCsvName(null))
    }

    private val german = NumberMarks(',', '.')
    private val english = NumberMarks('.', ',')
    private val french = NumberMarks(',', '\u202F')

    /** A grid read by a browser whose locale writes numbers with [marks] (issue #1959). */
    private fun marked(marks: NumberMarks?, text: String = "amount,day,category\r\n12.50,2026-11-02,meal\r\n") =
        loadGrid(line, 10, Csv.parse(text), "gd.df.c.1", numberMarks = marks)

    @Test
    fun aNumberInALocalesSpellingIsReadAsTheNumberItIs() {
        // Issue #1959: German, French, and English spellings, stored in the plain one.
        assertEquals("1234.56", localeNumberText("1.234,56", german))
        assertEquals("1234", localeNumberText("1.234", german))
        assertEquals("12.5", localeNumberText("12,5", german))
        assertEquals("-1234567.5", localeNumberText("\u22121.234.567,5", german))
        assertEquals("1234.56", localeNumberText("1 234,56", french))
        assertEquals("1234.56", localeNumberText("1\u00A0234,56", french))
        assertEquals("1234.56", localeNumberText("1\u202F234,56", french))
        assertEquals("1234.56", localeNumberText("1,234.56", english))
        assertEquals("1234", localeNumberText("1,234", english))
        // What the plain reading reads alike is left to it: an English decimal, a German one not grouped in threes.
        assertNull(localeNumberText("12.5", english))
        assertNull(localeNumberText("1234", german))
        assertNull(localeNumberText("1.5", german))
        // Grouped wrongly, or with more than the locale writes: no number.
        assertNull(localeNumberText("1,23", english))
        assertNull(localeNumberText("1.23,4", german))
        assertNull(localeNumberText("1.234,", german))
        assertNull(localeNumberText("€1.234", german))
        assertNull(localeNumberText("1e3", english))
        // The marks a locale writes, from Intl.
        assertEquals(german, numberMarksOf("de-DE"))
        assertEquals(english, numberMarksOf("en-US"))
        assertEquals(',', numberMarksOf("fr-FR")?.decimal)
        assertTrue(numberMarksOf("fr-FR")?.group?.let { it == '\u202F' || it == '\u00A0' || it == ' ' } == true)
    }

    @Test
    fun aPasteOrATypedCellReadsTheLocalesMarksAndOtherwiseOnlyThePlainSpelling() {
        val de = marked(german).moveTo(GridCell(0, 2))
        // Pasted from a German spreadsheet: one thousand two hundred thirty-four and a half, stored plainly.
        assertEquals("1234.5", de.paste("1.234,5").state.text(GridCell(0, 2)))
        assertTrue(de.paste("1.234,5").state.rows[0].problems.isEmpty())
        // Typed alike.
        assertEquals("1234", de.startEdit("1").editText("1.234").commitEdit().text(GridCell(0, 2)))
        // Without a locale, the ambiguous English 1,234 is refused, as before.
        val plain = marked(null).moveTo(GridCell(0, 2)).paste("1,234").state
        assertEquals("1,234", plain.text(GridCell(0, 2)))
        assertTrue(2 in plain.rows[0].problems)
        // With English marks, it is one thousand two hundred thirty-four.
        assertEquals("1234", marked(english).moveTo(GridCell(0, 2)).paste("1,234").state.text(GridCell(0, 2)))
    }

    @Test
    fun theGridsOwnNumbersStayPlainInAGermanBrowser() {
        // A plain 1.234 the grid holds -- copied and pasted back, loaded from a file, or its editor closed unchanged --
        // is never read as a German thousand.
        val de = marked(german, "amount,day\r\n1.234,2026-11-02\r\n")
        val copied = de.moveTo(GridCell(0, 2)).copyText()
        assertEquals("1.234", de.moveTo(GridCell(0, 2)).paste(copied, plainNumbers = true).state.text(GridCell(0, 2)))
        assertEquals("1.234", de.loadFile(Csv.parse("amount,day\r\n1.234,2026-11-03\r\n"), GridLoadMode.replace).state.text(GridCell(0, 2)))
        val reopened = de.moveTo(GridCell(0, 2)).startEdit().commitEdit()
        assertEquals("1.234", reopened.text(GridCell(0, 2)))
        assertFalse(reopened.dirty)
        // An editor opened on the shown text edits its plain spelling: a digit changed is a decimal, not a thousand.
        assertEquals("1.235", de.moveTo(GridCell(0, 2)).startEdit().editText("1.235").commitEdit().text(GridCell(0, 2)))
        // One begun by typing a key is new text, read in the locale's marks.
        assertEquals("1235", de.moveTo(GridCell(0, 2)).startEdit("1").editText("1.235").commitEdit().text(GridCell(0, 2)))
    }

    @Test
    fun fillDownCopiesEachColumnsTopCellDownTheSelectionAndFillRightAcross() {
        // Issue #1960: a category and a day set down a run of lines in one change.
        val g = grid("day,category,amount\r\n2026-11-02,meal,1\r\n2026-11-03,,2\r\n,taxi,3\r\n", maxRows = 10)
        val filled = g.moveTo(GridCell(0, 0)).extend(2, 1).fillDown()
        assertEquals(listOf("2026-11-02", "2026-11-02", "2026-11-02"), filled.column(0))
        assertEquals(listOf("meal", "meal", "meal"), filled.column(1))
        // Only the selected columns, and the selection stays where it was.
        assertEquals(listOf("1", "2", "3"), filled.column(2))
        assertEquals(GridBlock(0, 0, 2, 1), filled.selection)
        assertTrue(filled.dirty)
        // One change, which undo takes back whole.
        val recorded = Recorded(g.moveTo(GridCell(0, 0)).extend(2, 1)).then { it.fillDown() }
        assertEquals(1, recorded.history.past.size)
        assertEquals(g.cells(), recorded.undo()!!.state.cells())
        // A selection of one row takes each cell from the row above, as a spreadsheet does: the cursor's cell alone,
        // or a row of cells. On the first row there is none, and nothing is filled.
        assertEquals("meal", g.moveTo(GridCell(1, 1)).fillDown().text(GridCell(1, 1)))
        val rowAbove = g.moveTo(GridCell(2, 0)).extend(0, 1).fillDown()
        assertEquals(listOf("2026-11-03", ""), rowAbove.rows[2].cells.take(2))
        assertEquals("3", rowAbove.text(GridCell(2, 2)))
        assertTrue(g.moveTo(GridCell(0, 0)).extend(0, 2).fillDown().rows === g.rows)
        // Fill right: the leftmost cell of each selected row across it.
        val across = grid("day,amount\r\n2026-11-02,5\r\n", maxRows = 10).moveTo(GridCell(0, 2)).extend(0, 1).fillRight()
        assertEquals(listOf("2026-11-02", "", "5", "5"), across.rows[0].cells)
        // A selection of one column takes each cell from the column to its left; in the first column there is none.
        assertEquals("2026-11-02", g.moveTo(GridCell(0, 1)).fillRight().text(GridCell(0, 1)))
        assertTrue(g.moveTo(GridCell(0, 0)).extend(2, 0).fillRight().rows === g.rows)
        // The keys, Ctrl or Command; a bare d or r is typed into the cell.
        val keyed = g.moveTo(GridCell(0, 0)).extend(1, 0).onGridKey("d", shift = false, ctrl = true)!!
        assertEquals(listOf("2026-11-02", "2026-11-02"), keyed.column(0).take(2))
        assertEquals("d", g.moveTo(GridCell(0, 0)).onGridKey("d", shift = false, ctrl = false)!!.editing?.text)
        assertTrue(g.moveTo(GridCell(0, 0)).onGridKey("R", shift = false, ctrl = true) != null)
        // Shifted, they are the browser's: a hard reload, bookmarking every tab.
        assertNull(g.moveTo(GridCell(0, 0)).extend(1, 0).onGridKey("R", shift = true, ctrl = true))
        assertNull(g.moveTo(GridCell(0, 0)).extend(1, 0).onGridKey("D", shift = true, ctrl = true))
    }

    @Test
    fun anAltGrCharacterIsTypedIntoTheCellNotTakenForAShortcut() {
        // Windows reports AltGr as Ctrl and Alt: a German keyboard's AltGr+E is a euro sign, typed as any character is.
        assertFalse(gridChordCtrl(ctrlKey = true, metaKey = false, altKey = true))
        assertTrue(gridChordCtrl(ctrlKey = true, metaKey = false, altKey = false))
        assertTrue(gridChordCtrl(ctrlKey = false, metaKey = true, altKey = false))
        assertFalse(gridChordCtrl(ctrlKey = false, metaKey = false, altKey = true))
        val typed = grid().moveTo(GridCell(0, 1)).onGridKey("€", shift = false, ctrl = gridChordCtrl(true, false, true))
        assertEquals("€", typed?.editing?.text)
    }

    @Test
    fun fillDownSkipsAComputedColumnAndKeepsNumbersAsTheGridHoldsThem() {
        // A computed column (issue #1952) is never filled; the others are, and the computed cells follow them.
        val items = listOf(mapOf("description" to "Bolts", "quantity" to 2L, "unitPrice" to 1.5), mapOf("description" to "Nuts"))
        val quote = loadGridFromList(item, 10, items)
        val filled = quote.moveTo(GridCell(0, 1)).extend(1, 2).fillDown()
        assertEquals(listOf("2", "2"), filled.column(1))
        assertEquals(listOf("3", "3"), filled.column(3))
        // A number is copied as the grid holds it: a German browser does not make 1.234 a thousand.
        val text = "amount,day\r\n1.234,2026-11-02\r\n5,2026-11-03\r\n"
        val de = loadGrid(line, 10, Csv.parse(text), "gd.df.c.1", numberMarks = NumberMarks(',', '.'))
        assertEquals(listOf("1.234", "1.234"), de.moveTo(GridCell(0, 2)).extend(1, 0).fillDown().column(2))
    }

    @Test
    fun aRowsNumberSelectsTheWholeRowAndShiftTheRowsBetween() {
        // Issue #1989: one click selects a row, every column of it, the cursor on its first cell.
        val g = grid("day,category,amount\r\n2026-11-02,meal,1\r\n2026-11-03,taxi,2\r\n2026-11-04,hotel,3\r\n", maxRows = 10)
        val row = g.moveTo(GridCell(2, 2)).clickRowNumber(1, shift = false)
        assertEquals(GridBlock(1, 0, 1, g.columns.size - 1), row.selection)
        assertEquals(GridCell(1, 0), row.active)
        // Shift selects every row from the anchor's to the one clicked, whole: down, and back up past it.
        assertEquals(GridBlock(1, 0, 2, g.columns.size - 1), row.clickRowNumber(2, shift = true).selection)
        assertEquals(GridBlock(0, 0, 1, g.columns.size - 1), row.clickRowNumber(2, shift = true).clickRowNumber(0, shift = true).selection)
        // From a cell's selection, Shift takes its anchor's row.
        assertEquals(GridBlock(0, 0, 2, g.columns.size - 1), g.moveTo(GridCell(0, 1)).clickRowNumber(2, shift = true).selection)
        // So a row is filled from the one above, copied, or removed whole.
        assertEquals(listOf("2026-11-02", "meal", "1"), g.clickRowNumber(1, shift = false).fillDown().rows[1].cells.take(3))
        assertEquals("2026-11-03\ttaxi\t2\t\r\n", g.clickRowNumber(1, shift = false).copyText())
        assertEquals(listOf("2026-11-04"), g.clickRowNumber(0, shift = false).clickRowNumber(1, shift = true).removeRows().column(0))
        // An open edit is committed first; a number past the rows changes nothing.
        val edited = g.moveTo(GridCell(0, 1)).startEdit("lunch").clickRowNumber(2, shift = false)
        assertEquals("lunch", edited.text(GridCell(0, 1)))
        assertNull(edited.editing)
        assertTrue(g.clickRowNumber(9, shift = false).active == g.active)
    }

    @Test
    fun duplicatingCopiesTheSelectedRowsAsABlockAfterThemTheCopiesSelected() {
        // Issue #1961: rows 2 and 3 become 2, 3, 2, 3, the copies selected over the columns the selection had.
        val g = grid("day,category,amount\r\n2026-11-02,meal,1\r\n2026-11-03,taxi,2\r\n2026-11-04,hotel,3\r\n", maxRows = 10)
        val made = g.moveTo(GridCell(0, 1)).extendTo(GridCell(1, 2)).duplicateRows()
        assertEquals(0, made.droppedRows)
        val d = made.state
        assertEquals(listOf("2026-11-02", "2026-11-03", "2026-11-02", "2026-11-03", "2026-11-04"), d.column(0))
        assertEquals(GridBlock(2, 1, 3, 2), d.selection)
        assertEquals(GridCell(2, 1), d.active)
        assertTrue(d.dirty)
        // Each copy is a row of its own: a new id, its cells its source's.
        assertEquals(5, d.rows.map { it.id }.toSet().size)
        assertEquals(d.rows[0].cells, d.rows[2].cells)
        // One change, which undo takes back whole.
        val recorded = Recorded(g.moveTo(GridCell(0, 1)).extendTo(GridCell(1, 2))).then { it.duplicateRows().state }
        assertEquals(1, recorded.history.past.size)
        assertEquals(g.cells(), recorded.undo()!!.state.cells())
        // The copies repeat the key (day and amount), which the problem list marks, as a typed repeat.
        assertTrue(d.problems().any { it.message == "Row 3 repeats row 1's Day, Amount, which tell rows apart." })
        // A row selected by its number is copied whole, below itself, the cursor on the copy's first cell.
        val one = g.clickRowNumber(2, shift = false).duplicateRows().state
        assertEquals(listOf("2026-11-04", "2026-11-04"), one.column(0).takeLast(2))
        assertEquals(GridCell(3, 0), one.active)
        // A sorted grid: one row's copy sits beside its equal, so the arrow stays; a block's copies leave the order, so
        // the arrow goes.
        val sorted = g.sortBy(0, descending = false)
        assertEquals(GridSort(0, false), sorted.clickRowNumber(1, shift = false).duplicateRows().state.sort)
        assertNull(sorted.clickRowNumber(0, shift = false).clickRowNumber(1, shift = true).duplicateRows().state.sort)
    }

    @Test
    fun duplicatingIsHeldToTheFieldsRowLimitAndSaysWhatDidNotFit() {
        val g = grid("day,category,amount\r\n2026-11-02,meal,1\r\n2026-11-03,taxi,2\r\n2026-11-04,hotel,3\r\n", maxRows = 4)
        // Room for one more: the first copy goes in, the rest are counted.
        val made = g.moveTo(GridCell(0, 0)).extendTo(GridCell(2, 0)).duplicateRows()
        assertEquals(4, made.state.rows.size)
        assertEquals(2, made.droppedRows)
        assertEquals("2026-11-02", made.state.text(GridCell(3, 0)))
        assertEquals("2 copies did not fit: this field holds at most 4 rows.", duplicateDroppedText(made.droppedRows, 4))
        assertEquals("1 copy did not fit: this field holds at most 4 rows.", duplicateDroppedText(1, 4))
        assertNull(duplicateDroppedText(0, 4))
        // Full, nothing changes; an open edit is still committed.
        val full = made.state.moveTo(GridCell(0, 1)).startEdit("lunch").duplicateRows()
        assertEquals(4, full.state.rows.size)
        assertEquals(1, full.droppedRows)
        assertEquals("lunch", full.state.text(GridCell(0, 1)))
        assertNull(full.state.editing)
    }

    @Test
    fun ctrlShiftDDuplicatesWhileCtrlDStillFillsAndShiftedRStaysTheBrowsers() {
        assertTrue(isDuplicateRowsKey("D", shift = true, ctrl = true))
        assertTrue(isDuplicateRowsKey("d", shift = true, ctrl = true))
        assertFalse(isDuplicateRowsKey("d", shift = false, ctrl = true))
        assertFalse(isDuplicateRowsKey("D", shift = true, ctrl = false))
        assertFalse(isDuplicateRowsKey("R", shift = true, ctrl = true))
        // onGridKey leaves Ctrl+Shift+D to the grid's own handler, which says what did not fit.
        val g = grid().moveTo(GridCell(1, 0))
        assertNull(g.onGridKey("D", shift = true, ctrl = true))
        assertNull(g.onGridKey("R", shift = true, ctrl = true))
    }

    @Test
    fun movingRowsShiftsTheSelectedBlockAPlaceTheSelectionWithIt() {
        // Issue #1962: lines put in the order a person wants, without a sort.
        val text = "day,category,amount\r\n2026-11-02,meal,1\r\n2026-11-03,taxi,2\r\n2026-11-04,hotel,3\r\n2026-11-05,fuel,4\r\n"
        val g = grid(text, maxRows = 10)
        // Rows 2 and 3 up a place: the row they pass closes up behind them, and the selection goes with them.
        val up = g.moveTo(GridCell(1, 1)).extendTo(GridCell(2, 2)).moveRows(-1)
        assertEquals(listOf("2026-11-03", "2026-11-04", "2026-11-02", "2026-11-05"), up.column(0))
        assertEquals(GridBlock(0, 1, 1, 2), up.selection)
        assertEquals(GridCell(1, 2), up.active)
        assertTrue(up.dirty)
        // And down: the rows are the same objects, moved, not new ones.
        val down = g.clickRowNumber(0, shift = false).moveRows(1)
        assertEquals(listOf("2026-11-03", "2026-11-02", "2026-11-04", "2026-11-05"), down.column(0))
        assertEquals(GridBlock(1, 0, 1, g.columns.size - 1), down.selection)
        assertTrue(down.rows[1] === g.rows[0])
        // Past either end nothing changes.
        assertTrue(g.clickRowNumber(0, shift = false).moveRows(-1).rows === g.rows)
        assertTrue(g.moveTo(GridCell(2, 0)).extendTo(GridCell(3, 0)).moveRows(1).rows === g.rows)
        // An open edit is committed first.
        val edited = g.moveTo(GridCell(1, 1)).startEdit("lunch").moveRows(-1)
        assertEquals("lunch", edited.text(GridCell(0, 1)))
        assertNull(edited.editing)
        // One change, which undo takes back.
        val recorded = Recorded(g.moveTo(GridCell(1, 0))).then { it.moveRows(1) }
        assertEquals(1, recorded.history.past.size)
        assertEquals(g.cells(), recorded.undo()!!.state.cells())
    }

    @Test
    fun movingRowsClearsTheSortArrowAndTheKeysAreAltWithAnArrow() {
        val g = grid("day,category,amount\r\n2026-11-02,meal,1\r\n2026-11-03,taxi,2\r\n2026-11-04,hotel,3\r\n", maxRows = 10)
        val sorted = g.sortBy(0, descending = false)
        assertEquals(GridSort(0, false), sorted.sort)
        assertNull(sorted.moveTo(GridCell(1, 0)).moveRows(1).sort)
        // A move past the end keeps it: the order is still the sort's.
        assertEquals(GridSort(0, false), sorted.moveTo(GridCell(2, 0)).moveRows(1).sort)
        // Alt+↑ and Alt+↓ move rows; Alt with Ctrl or ⌘ is not the move.
        val at = g.moveTo(GridCell(1, 0))
        fun altKey(key: String, ctrl: Boolean = false) = at.onGridKey(key, shift = false, ctrl = ctrl, alt = true)
        assertEquals(listOf("2026-11-03", "2026-11-02", "2026-11-04"), altKey("ArrowUp")!!.column(0))
        assertEquals(listOf("2026-11-02", "2026-11-04", "2026-11-03"), altKey("ArrowDown")!!.column(0))
        assertEquals(GridCell(0, 0), altKey("ArrowUp", ctrl = true)!!.active)
        assertTrue(altKey("ArrowUp", ctrl = true)!!.rows === g.rows)
        // Alt+← and Alt+→ are the browser's Back and Forward on Windows and Linux: left to it.
        assertNull(altKey("ArrowLeft"))
        assertNull(altKey("ArrowRight"))
        // Alt with another key is ignored.
        assertEquals(GridCell(1, g.columns.size - 1), altKey("End")!!.active)
        // Without Alt, the arrows move the cursor, as before.
        assertEquals(GridCell(0, 0), at.onGridKey("ArrowUp", shift = false, ctrl = false)!!.active)
    }

    /** Five lines, two of them taxis, for the quick filter's tests (issue #1964). */
    private fun claim(maxRows: Int = 10): GridState = grid(
        "day,category,amount\r\n2026-11-02,meal,1\r\n2026-11-03,taxi,2\r\n2026-11-04,meal,3\r\n2026-11-05,taxi,4\r\n2026-11-06,meal,5\r\n",
        maxRows = maxRows,
    )

    @Test
    fun aQuickFilterShowsTheRowsHoldingItsTextAsShownAndStaysPutThroughAnEdit() {
        val g = claim().moveTo(GridCell(0, 1))
        // Matched against a cell as the table shows it, case ignored: the choice's label "Taxi", not its value alone.
        val taxis = g.withFilter("TAX")
        assertEquals(listOf(1, 3), taxis.shownRows)
        assertEquals("TAX", taxis.filter)
        // The rows are as they were, and the cursor goes to the first shown row, in its column.
        assertTrue(taxis.rows === g.rows)
        assertEquals(GridCell(1, 1), taxis.active)
        // An edit that stops a row matching never hides it: the filter picked its rows when it was typed.
        val edited = taxis.setCells(mapOf(GridCell(1, 1) to "meal"))
        assertEquals(listOf(1, 3), edited.shownRows)
        // A new filter picks again; blank text shows every row, the cursor kept.
        assertEquals(listOf(3), edited.withFilter("taxi").shownRows)
        val cleared = taxis.withFilter("  ")
        assertNull(cleared.filtered)
        assertEquals(GridCell(1, 1), cleared.active)
        // Nothing matching: no row shown, and no cursor.
        val none = g.withFilter("hotel")
        assertEquals(emptyList(), none.shownRows)
        assertNull(none.active)
        assertNull(none.selection)
        assertEquals("2 of 5 rows shown · totals are of all 5", filterCountText(2, 5, filtering = true))
        assertNull(filterCountText(5, 5, filtering = false))
    }

    @Test
    fun underAFilterTheKeysMoveAmongTheShownRows() {
        val taxis = claim().withFilter("taxi")
        assertEquals(GridCell(3, 0), taxis.moveTo(GridCell(1, 0)).onGridKey("ArrowDown", shift = false, ctrl = false)!!.active)
        assertEquals(GridCell(3, 0), taxis.moveTo(GridCell(3, 0)).onGridKey("ArrowDown", shift = false, ctrl = false)!!.active)
        assertEquals(GridCell(1, 0), taxis.moveTo(GridCell(3, 0)).onGridKey("PageUp", shift = false, ctrl = false)!!.active)
        assertEquals(GridCell(1, 0), taxis.moveTo(GridCell(3, 2)).onGridKey("Home", shift = false, ctrl = true)!!.active)
        assertEquals(GridCell(3, taxis.columns.size - 1), taxis.moveTo(GridCell(1, 0)).onGridKey("End", shift = false, ctrl = true)!!.active)
        // Shift stretches the selection over the shown rows; the hidden row between is in the block, but reached by nothing.
        assertEquals(GridBlock(1, 0, 3, 0), taxis.moveTo(GridCell(1, 0)).extend(1, 0).selection)
        // Enter in an editor moves down to the next shown row.
        assertEquals(GridCell(3, 1), taxis.moveTo(GridCell(1, 1)).startEdit("x").onEditorKey("Enter", shift = false)!!.active)
    }

    @Test
    fun underAFilterRowChangesReachTheShownRowsOnly() {
        val taxis = claim().withFilter("taxi")
        val block = taxis.moveTo(GridCell(1, 0)).extendTo(GridCell(3, 2))
        // Clear: the hidden meal between keeps its cells.
        val cleared = block.clear()
        assertEquals(listOf("", "2026-11-04", ""), cleared.column(0).subList(1, 4))
        // Copy: the shown rows only.
        assertEquals("2026-11-03\ttaxi\t2\r\n2026-11-05\ttaxi\t4\r\n", block.copyText())
        // Fill down: from the first shown row into the other shown ones.
        assertEquals(listOf("2026-11-03", "2026-11-04", "2026-11-03"), block.fillDown().column(0).subList(1, 4))
        // One row: from the shown row above, not the hidden one.
        assertEquals("2026-11-03", taxis.moveTo(GridCell(3, 0)).fillDown().text(GridCell(3, 0)))
        // Remove: the hidden meal stays.
        val removed = block.removeRows()
        assertEquals(listOf("2026-11-02", "2026-11-04", "2026-11-06"), removed.column(0))
        assertEquals(emptyList(), removed.shownRows)
        // Duplicate: the shown rows' copies, after the last of them, shown and selected.
        val duplicated = block.duplicateRows().state
        assertEquals(listOf("2026-11-03", "2026-11-04", "2026-11-05", "2026-11-03", "2026-11-05"), duplicated.column(0).subList(1, 6))
        assertEquals(listOf(1, 3, 4, 5), duplicated.shownRows)
        assertEquals(GridBlock(4, 0, 5, 2), duplicated.selection)
        // Move: off while filtering.
        assertTrue(taxis.moveTo(GridCell(3, 0)).moveRows(-1).rows === taxis.rows)
        // A row added shows, though it matches nothing.
        val added = taxis.moveTo(GridCell(3, 0)).addRow()
        assertEquals(listOf(1, 3, 4), added.shownRows)
    }

    @Test
    fun underAFilterAPasteFillsTheShownRowsThenAddsRows() {
        val taxis = claim().withFilter("taxi").moveTo(GridCell(1, 2))
        val pasted = taxis.paste("10\n20\n30\n")
        // Rows 2 and 4 (the shown ones), then a new row for the line left over; the hidden meals untouched.
        assertEquals(listOf("1", "10", "3", "20", "5", "30"), pasted.state.column(2))
        assertEquals(listOf(1, 3, 5), pasted.state.shownRows)
        assertEquals(0, pasted.droppedRows)
        // The field's limit holds: no room for a new row, and the line left over is counted.
        val full = claim(maxRows = 5).withFilter("taxi").moveTo(GridCell(1, 2)).paste("10\n20\n30\n")
        assertEquals(1, full.droppedRows)
        assertEquals(listOf("1", "10", "3", "20", "5"), full.state.column(2))
    }

    @Test
    fun theFilterIsAViewNotAChangeUndoKeepsItAndALoadOrASaveClearsIt() {
        val g = claim()
        // Undo of a change made under the filter keeps the filter as it is now.
        val before = g.withFilter("taxi").moveTo(GridCell(1, 1))
        val recorded = Recorded(before).then { it.setCells(mapOf(GridCell(1, 1) to "meal")) }
        val undone = recorded.undo()!!.state.keepingFilterOf(recorded.state)
        assertEquals("taxi", undone.filter)
        assertEquals(listOf(1, 3), undone.shownRows)
        // An undo that returns the cursor to a row the filter hides shows that row: a change made before the filter was
        // set, on a meal, undone under a filter on taxis, leaves the cursor -- and the next key -- on a row that is seen.
        val unfiltered = Recorded(g.moveTo(GridCell(0, 2))).then { it.setCells(mapOf(GridCell(0, 2) to "9")) }
        val filteredNow = unfiltered.state.withFilter("taxi")
        assertEquals(listOf(1, 3), filteredNow.shownRows)
        val back = unfiltered.undo()!!.state.keepingFilterOf(filteredNow)
        assertEquals(GridCell(0, 2), back.active)
        assertEquals("1", back.text(GridCell(0, 2)))
        assertTrue(back.isShown(0))
        assertEquals(listOf(0, 1, 3), back.shownRows)
        // A filter set or changed is not recorded: there is nothing to undo.
        assertTrue(GridHistory().record(g, g.withFilter("taxi")).past.isEmpty())
        // Seeing a cell in a hidden row clears the filter; one in a shown row keeps it.
        assertNull(before.showing(GridCell(0, 0)).filtered)
        assertEquals(listOf(1, 3), before.showing(GridCell(3, 0)).shownRows)
        // A save's new base has no filter.
        assertNull(before.savedAs("gd.df.c.2").filtered)
        // Summaries are of every row, whatever is shown.
        assertEquals(g.summaries(), before.summaries())
    }

    @Test
    fun aChoiceColumnsHeaderNamesItsChoicesAndItsCellsArePickedFromAList() {
        // Issue #1965: the category's closed list, the receipt's yes or no, and an open list of suggestions.
        val open = parseSchemaTypes(
            mapOf(
                "ns.Open" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "vendor" to mapOf(
                            SCH.type to SCT.string, SCH.openOptions to true, SCH.title to "Vendor",
                            SCH.options to listOf(mapOf(SCH.value to "acme", SCH.label to "Acme"), mapOf(SCH.value to "zeta", SCH.label to "Zeta")),
                        ),
                        "note" to mapOf(SCH.type to SCT.string),
                    ),
                ),
            ),
        ).getValue("ns.Open")
        val columns = grid().columns
        val category = columns.first { it.name == "category" }
        assertEquals("Choices: Meal, Taxi", choicesTitle(category))
        assertTrue(category.picksFromList)
        assertTrue(columns.first { it.name == "receipt" }.picksFromList)
        assertNull(choicesTitle(columns.first { it.name == "amount" }))
        assertFalse(columns.first { it.name == "amount" }.picksFromList)
        val vendor = loadGridFromList(open, 10, emptyList()).columns.first { it.name == "vendor" }
        assertEquals("Suggestions: Acme, Zeta; or type your own", choicesTitle(vendor))
        assertTrue(vendor.picksFromList)
        assertFalse(vendor.closedChoices)
        // Its editor opens on the label the cell shows, not the stored value; once typed, on what was typed. Closed on the
        // label, it stores the cell unchanged, and nothing is unsaved.
        val vendorOptions = vendor.type.options!!
        assertEquals("Acme", openChoiceBoxText("acme", "acme", vendorOptions))
        assertEquals("acm", openChoiceBoxText("acm", "acme", vendorOptions))
        assertEquals("Globex", openChoiceBoxText("Globex", "Globex", vendorOptions))
        val stored = loadGridFromList(open, 10, listOf(mapOf("vendor" to "acme")))
        val reopened = stored.moveTo(GridCell(0, 0)).startEdit().editText("Acme").commitEdit()
        assertEquals("acme", reopened.text(GridCell(0, 0)))
        assertFalse(reopened.dirty)
        // An open choice keeps a value off its list, as typed.
        val typed = loadGridFromList(open, 10, listOf(mapOf("vendor" to "Globex"))).rows[0]
        assertEquals("Globex", typed.cells[0])
        assertTrue(typed.problems.isEmpty())
        // A long list is named in part, with how many more.
        val many = parseSchemaTypes(
            mapOf(
                "ns.Many" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "code" to mapOf(SCH.type to SCT.string, SCH.options to (1..25).map { mapOf(SCH.value to "c$it", SCH.label to "C$it") }),
                    ),
                ),
            ),
        ).getValue("ns.Many")
        val title = choicesTitle(loadGridFromList(many, 10, emptyList()).columns.single())!!
        assertTrue(title.startsWith("Choices: C1, C2, "))
        assertTrue(title.endsWith("C20, and 5 more"))
    }

    /** A list whose items may each carry several tags (issue #2011): a closed list of three, and an item's name. */
    private val taggedItem: SchType = parseSchemaTypes(
        mapOf(
            "ns.Tagged" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "item" to mapOf(SCH.type to SCT.string, SCH.title to "Item"),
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
                ),
                SCH.required to listOf("item"),
            ),
        ),
    ).getValue("ns.Tagged")

    @Test
    fun aCellOfSeveralChoicesShowsTheirLabelsAndTheFooterCountsEach() {
        // Issue #2011: a list grid's items, each a list of tags, read into cells and written back as lists.
        val items = listOf(
            mapOf("item" to "Lunch", "tags" to listOf("meal")),
            mapOf("item" to "Cab", "tags" to listOf("taxi", "misc")),
            mapOf("item" to "Dinner", "tags" to listOf("meal", "taxi")),
            mapOf("item" to "Pens"),
        )
        val g = loadGridFromList(taggedItem, 10, items)
        val tags = g.columns.first { it.name == "tags" }
        assertTrue(tags.multiple)
        assertEquals(listOf("meal", "taxi;misc", "meal;taxi", ""), g.column(1))
        assertEquals("Taxi, Other", tableCellText("taxi;misc", tags))
        assertEquals(items, g.listValue())
        // Typed or pasted with commas, labels, and spaces: stored as the values joined, read back as a list.
        val typed = g.setCells(mapOf(GridCell(3, 1) to "Other, Meal"))
        assertEquals("misc;meal", typed.text(GridCell(3, 1)))
        assertEquals(listOf("misc", "meal"), typed.listValue()[3]["tags"])
        // Off the list: the cell's problem.
        assertEquals("'hotel' is not one of the choices.", g.setCells(mapOf(GridCell(3, 1) to "meal;hotel")).rows[3].problems[1])
        // The footer: how many rows hold each, in the choices' order, by label.
        val counts = g.summaries()["tags"] as Map<*, *>
        assertEquals(mapOf("meal" to 2L, "taxi" to 2L, "misc" to 1L), counts)
        assertEquals("Meal 2 · Taxi 2 · Other 1", choiceCountsText(tags, counts))
        assertEquals("Meal 2 · Taxi 2 · Other 1", tableSummaryText(tags, counts))
        // A sort by it orders by the labels the cells show, an empty one last.
        assertEquals(listOf("Lunch", "Dinner", "Cab", "Pens"), g.sortBy(1, descending = false).column(0))
        // A quick filter (issue #1964) matches a choice's label.
        assertEquals(listOf(1), g.withFilter("other").shownRows)
        // An editor's picks: a value typed holding the separator is the values the cell will hold, each once.
        assertEquals(listOf("acme", "Smith", "Jones"), splitChoices(listOf("acme", "Smith; Jones", "acme", " ")))
    }
}
