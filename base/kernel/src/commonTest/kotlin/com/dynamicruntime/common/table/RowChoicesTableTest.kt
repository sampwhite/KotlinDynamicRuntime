package com.dynamicruntime.common.table

import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseSchemaTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A table whose column's choices follow another column of the row (issue #2169): a reading log's chapter by its section,
 * both numbers. Each row is offered, and names its cells by, its own section's chapters.
 */
class RowChoicesTableTest {
    private val reading: SchType = parseSchemaTypes(
        mapOf(
            "ns.Reading" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "section" to mapOf(SCH.type to SCT.integer, SCH.title to "Section", SCH.options to listOf(1L, mapOf(SCH.value to 2L, SCH.label to "Two"))),
                    "chapter" to mapOf(
                        SCH.type to SCT.integer,
                        SCH.title to "Chapter",
                        SCH.optionsBy to "section",
                        SCH.openOptions to true,
                        SCH.options to listOf(
                            mapOf(SCH.value to 1L, SCH.label to "1 · Opening", SCH.optionOf to 1L),
                            mapOf(SCH.value to 2L, SCH.label to "2 · Middle", SCH.optionOf to 1L),
                            mapOf(SCH.value to 1L, SCH.label to "1 · Return", SCH.optionOf to 2L),
                        ),
                    ),
                    "note" to mapOf(SCH.type to SCT.string),
                ),
            ),
        ),
    ).getValue("ns.Reading")

    private val columns = tableColumns(reading)
    private val chapter = columns.first { it.name == "chapter" }
    private val section = columns.first { it.name == "section" }

    @Test
    fun eachRowIsOfferedItsSectionsChapters() {
        assertEquals(listOf("1 · Opening", "2 · Middle"), chapter.choicesInRow(columns, listOf("1", "", "")).orEmpty().map { it.label })
        assertEquals(listOf("1 · Return"), chapter.choicesInRow(columns, listOf("2", "1", "")).orEmpty().map { it.label })
        // A section given by its label, as a file may, is that section.
        assertEquals(listOf("1 · Return"), chapter.choicesInRow(columns, listOf("two", "", "")).orEmpty().map { it.label })
        // A row with no section yet is offered no section's chapters, and a column following nothing its whole list.
        assertEquals(emptyList(), chapter.choicesInRow(columns, listOf("", "", "")))
        assertEquals(2, section.choicesInRow(columns, listOf("2", "", "")).orEmpty().size)
        assertNull(columns.first { it.name == "note" }.choicesInRow(columns, listOf("1", "1", "x")))
    }

    @Test
    fun aCellReadsAsItsRowsChoiceByNumberOrByLabel() {
        val inSectionTwo = chapter.choicesInRow(columns, listOf("2", "", ""))
        // By its number, or by the label its row gives it: either way the number is stored.
        assertEquals(1L, typedCell("1", chapter, inSectionTwo).value)
        assertEquals(1L, typedCell("1 · return", chapter, inSectionTwo).value)
        assertEquals("1", canonicalText("1 · Return", chapter, inSectionTwo))
        // Another section's label is none of this row's, which would name its number differently; its number is still one.
        assertEquals("'2 · Middle' is not a number.", typedCell("2 · Middle", chapter, inSectionTwo).problem)
        assertEquals(2L, typedCell("2", chapter, inSectionTwo).value)
        // An open list takes a number it does not offer, and refuses what is neither a number nor a choice.
        assertEquals(7L, typedCell("7", chapter, inSectionTwo).value)
        assertEquals("'Prologue' is not a number.", typedCell("Prologue", chapter, inSectionTwo).problem)
        // A closed number list refuses a number it does not hold, and names a label that is none.
        assertEquals("'3' is not one of the choices.", typedCell("3", section).problem)
        assertEquals("'Three' is not one of the choices.", typedCell("Three", section).problem)
        assertEquals(2L, typedCell("2", section).value)
    }

    @Test
    fun aFileReadsEachRowsLabelsByItsSection() {
        val read = readTable(reading, "section,chapter,note\r\n1,2 · Middle,a\r\n2,1 · Return,b\r\n2,4,c\r\n")
        assertEquals(emptyList(), read.problems.map { it.message })
        assertEquals(listOf(2L, 1L, 4L), read.rows.map { it["chapter"] })
        // The section by its label too, after the chapter; and a label with no section is refused, not guessed.
        assertEquals(1L, readTable(reading, "chapter,section\r\n1 · Return,Two\r\n").rows.single()["chapter"])
        assertEquals(1, readTable(reading, "section,chapter\r\n,1 · Return\r\n").problems.size)
    }

    private fun choice(value: String, label: String, of: String? = null) =
        listOfNotNull(SCH.value to value, SCH.label to label, of?.let { SCH.optionOf to it }).toMap()

    /** A shelf mark three deep: a section by its volume, a chapter by its section, declared deepest first; and tags by volume. */
    private val shelf: List<TableColumn> = tableColumns(
        parseSchemaTypes(
            mapOf(
                "ns.Shelf" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "chapter" to mapOf(
                            SCH.type to SCT.string, SCH.optionsBy to "section",
                            SCH.options to listOf(choice("a", "Alpha", "s1"), choice("a", "Apple", "s2"), choice("b", "Beta", "s2")),
                        ),
                        "section" to mapOf(
                            SCH.type to SCT.string, SCH.optionsBy to "volume",
                            SCH.options to listOf(choice("s1", "Intro", "1"), choice("s2", "Intro", "2")),
                        ),
                        "volume" to mapOf(SCH.type to SCT.integer),
                        "tags" to mapOf(
                            SCH.type to SCT.array,
                            SCH.items to mapOf(
                                SCH.type to SCT.string, SCH.optionsBy to "volume",
                                SCH.options to listOf(choice("x", "Old", "1"), choice("x", "New", "2"), choice("y", "Rare", "2")),
                            ),
                        ),
                    ),
                ),
            ),
        ).getValue("ns.Shelf"),
    )

    @Test
    fun aSectionWrittenAsANumberOrALabelIsThatSection() {
        // "2.0" is the number 2, whatever its spelling, for a column with no choices of its own to spell it by.
        val tags = shelf.first { it.name == "tags" }
        assertEquals(listOf("New", "Rare"), tags.choicesInRow(shelf, listOf("", "", "2.0", "")).orEmpty().map { it.label })
        // Three deep, "Intro" is the volume's own, so the chapters are that section's and no other's.
        val chapter = shelf.first { it.name == "chapter" }
        assertEquals(listOf("Apple", "Beta"), chapter.choicesInRow(shelf, listOf("", "Intro", "2", "")).orEmpty().map { it.label })
        assertEquals(listOf("Alpha"), chapter.choicesInRow(shelf, listOf("", "intro", "1", "")).orEmpty().map { it.label })
        assertEquals(emptyList(), chapter.choicesInRow(shelf, listOf("", "Intro", "", "")))
        // Each is set after what it follows.
        assertEquals(listOf(2, 1, 0, 1), shelf.map { it.followDepth(shelf) })
    }

    @Test
    fun textAndSeveralChoicesReadTheirOwnRowsLabels() {
        val chapter = shelf.first { it.name == "chapter" }
        val inSectionOne = chapter.choicesInRow(shelf, listOf("", "s1", "1", ""))
        assertEquals("a", typedCell("alpha", chapter, inSectionOne).value)
        // Another section's label is refused by a closed list; any choice's value is still one.
        assertEquals("'Apple' is not one of the choices.", typedCell("Apple", chapter, inSectionOne).problem)
        assertEquals("b", typedCell("b", chapter, inSectionOne).value)
        val tags = shelf.first { it.name == "tags" }
        val inVolumeTwo = tags.choicesInRow(shelf, listOf("", "", "2", ""))
        assertEquals(listOf("x", "y"), typedCell("New, Rare", tags, inVolumeTwo).value)
        assertEquals("'Old' is not one of the choices.", typedCell("New;Old", tags, inVolumeTwo).problem)
        // What a cell holds already, against a label that waits on its section.
        assertEquals(listOf(true, true, false), listOf("x;y", "x", "x;New").map { tags.holdsValues(it) })
        assertEquals(listOf(true, false), listOf("1", "one").map { shelf[2].holdsValues(it) })
    }
}
