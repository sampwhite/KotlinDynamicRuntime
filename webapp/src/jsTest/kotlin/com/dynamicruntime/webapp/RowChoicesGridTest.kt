package com.dynamicruntime.webapp

import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.table.Csv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A grid whose column's choices follow another column of the row (issue #2169): a reading log's chapter by its section,
 * both numbers. Each row shows, filters by, and is typed with its own section's chapters; chapters sort as numbers.
 */
class RowChoicesGridTest {
    private val reading: SchType = parseSchemaTypes(
        mapOf(
            "ns.Reading" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "section" to mapOf(SCH.type to SCT.integer, SCH.title to "Section"),
                    "chapter" to mapOf(
                        SCH.type to SCT.integer,
                        SCH.title to "Chapter",
                        SCH.optionsBy to "section",
                        SCH.openOptions to true,
                        SCH.options to listOf(
                            mapOf(SCH.value to 1L, SCH.label to "1 · Opening", SCH.optionOf to 1L),
                            mapOf(SCH.value to 10L, SCH.label to "10 · Close", SCH.optionOf to 1L),
                            mapOf(SCH.value to 1L, SCH.label to "1 · Return", SCH.optionOf to 2L),
                        ),
                    ),
                ),
            ),
        ),
    ).getValue("ns.Reading")

    private fun grid() = loadGrid(reading, 10, Csv.parse("section,chapter\r\n1,10\r\n2,1\r\n1,1\r\n1,9\r\n"), "gd.df.c.1")

    @Test
    fun eachRowNamesItsCellBySectionsChapter() {
        val g = grid()
        val chapter = g.columns[1]
        val shown = g.rows.map { tableCellText(it.cells[1], chapter, chapter.choicesInRow(g.columns, it.cells)) }
        assertEquals(listOf("10 · Close", "1 · Return", "1 · Opening", "9"), shown)
        // The quick filter finds a row by the label it shows, not by another row's.
        assertEquals(listOf(true, false, false, false), g.rows.map { rowMatchesFilter(it.cells, g.columns, "close") })
        assertEquals(listOf(false, true, false, false), g.rows.map { rowMatchesFilter(it.cells, g.columns, "return") })
    }

    @Test
    fun aRowIsTypedByItsOwnLabelsAndChaptersSortAsNumbers() {
        // A label typed in the second row is its section's chapter: stored as the number.
        val g = loadGrid(reading, 10, Csv.parse("section,chapter\r\n2,1 · return\r\n"), "gd.df.c.1")
        assertEquals(1L, g.rows.single().typed["chapter"])
        assertTrue(g.rows.single().problems.isEmpty())
        // By the number, so 10 comes after 9.
        val sorted = grid().sortBy(1, descending = false)
        assertEquals(listOf("1", "1", "9", "10"), sorted.rows.map { it.cells[1] })
    }

    @Test
    fun aLabelIsReadAsItsOwnRowsAlone() {
        val g = loadGrid(reading, 10, Csv.parse("section,chapter\r\n,\r\n1,\r\n"), "gd.df.c.1")
        fun shown(s: GridState, row: Int) =
            tableCellText(s.rows[row].cells[1], s.columns[1], s.columns[1].choicesInRow(s.columns, s.rows[row].cells))
        // With no section, a chapter's number is shown as the number, and a section's label is refused rather than guessed.
        assertEquals("1", shown(g.setCells(mapOf(GridCell(0, 1) to "1")), 0))
        assertTrue(g.setCells(mapOf(GridCell(0, 1) to "1 · Return")).rows[0].problems.isNotEmpty())
        assertTrue(g.setCells(mapOf(GridCell(1, 1) to "1 · Return")).rows[1].problems.isNotEmpty())
        // Pasted beside its section, whichever cell comes first, it is that section's.
        val pasted = g.setCells(linkedMapOf(GridCell(0, 1) to "1 · Return", GridCell(0, 0) to "2"))
        assertEquals(listOf("2", "1"), pasted.rows[0].cells)
        assertEquals("1 · Return", shown(pasted, 0))
        // So is a file's, its chapter before its section.
        val loaded = g.loadFile(Csv.parse("chapter,section\r\n1 · Return,2\r\n"), GridLoadMode.replace).state
        assertEquals(listOf("2", "1"), loaded.rows.single().cells)
    }

    @Test
    fun aFormsFieldsFollowTheirObjectsSection() {
        val tags = parseSchemaTypes(
            mapOf(
                "ns.Note" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "section" to mapOf(SCH.type to SCT.integer),
                        "tags" to mapOf(
                            SCH.type to SCT.array,
                            SCH.items to mapOf(
                                SCH.type to SCT.string,
                                SCH.optionsBy to "section",
                                SCH.options to listOf(
                                    mapOf(SCH.value to "a", SCH.label to "Alpha", SCH.optionOf to 1L),
                                    mapOf(SCH.value to "a", SCH.label to "Apple", SCH.optionOf to 2L),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        ).getValue("ns.Note").properties.getValue("tags").valueType
        // A list of choices offers, and names its values by, its object's section's.
        val inTwo = siblingChoices(tags, mapOf("section" to 2L))
        assertEquals(listOf("Apple"), inTwo.orEmpty().map { it.label })
        assertEquals("Apple", friendlyValueText(tags, listOf("a"), choices = inTwo))
        // With no section, none of a section's; a field following nothing, its own list.
        assertEquals(emptyList(), siblingChoices(tags, emptyMap()))
        assertEquals(null, siblingChoices(reading.properties.getValue("section").valueType, mapOf("chapter" to 1L)))
        val chapter = reading.properties.getValue("chapter").valueType
        assertEquals(listOf("1 · Return"), siblingChoices(chapter, mapOf("section" to 2L)).orEmpty().map { it.label })
        assertEquals("1 · Return", friendlyValueText(chapter, 1L, choices = siblingChoices(chapter, mapOf("section" to 2L))))
    }

    @Test
    fun theHeaderSaysTheChoicesFollowTheSection() {
        val g = grid()
        assertEquals("Suggestions: those of the row's Section; or type your own", choicesTitle(g.columns[1], g.columns))
    }
}
