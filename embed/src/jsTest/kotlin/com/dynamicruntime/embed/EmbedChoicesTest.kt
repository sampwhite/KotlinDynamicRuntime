package com.dynamicruntime.embed

import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The server's choices on a site's own controls (issue #2198): a reading log's section and chapter, the chapter's choices
 * following the section, as fields of the trait and of its rows, on a form that creates and on one that edits.
 */
class EmbedChoicesTest {
    private fun choice(value: Any, label: String, of: Any? = null) =
        mapOf(SCH.value to value, SCH.label to label) + (if (of == null) emptyMap() else mapOf(SCH.optionOf to of))

    private val section = mapOf(SCH.type to SCT.integer, SCH.options to listOf(choice(1L, "Part one"), choice(2L, "Part two")))
    private val chapter = mapOf(
        SCH.type to SCT.integer,
        SCH.openOptions to true,
        SCH.optionsBy to "section",
        SCH.options to listOf(
            choice(1L, "1 · Opening", 1L), choice(2L, "2 · Middle", 1L), choice(1L, "1 · Return", 2L), choice(9L, "9 · Notes"),
            // Of a section this visitor is not offered.
            choice(5L, "5 · Appendix", 3L),
        ),
    )

    private fun viewResults(stored: Map<String, Any?>? = null): Map<String, Any?> = mapOf(
        WVF.found to true,
        WFD.workflowId to "log",
        SCH.dDefs to mapOf(
            "t.Log" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "section" to section,
                    "chapter" to chapter,
                    "mood" to mapOf(SCH.type to SCT.string, SCH.options to listOf(choice("calm", "Calm"), choice("tense", "Tense"))),
                    "place" to mapOf(
                        SCH.type to SCT.string, SCH.openOptions to true, SCH.options to listOf(choice("home", "At home"), choice("train", "On a train")),
                    ),
                    "tags" to mapOf(
                        SCH.type to SCT.array,
                        SCH.items to mapOf(SCH.type to SCT.string, SCH.options to listOf(choice("a", "Alpha"), choice("b", "Beta"))),
                    ),
                    "note" to mapOf(SCH.type to SCT.string),
                    "rows" to mapOf(
                        SCH.type to SCT.array,
                        SCH.items to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("section" to section, "chapter" to chapter)),
                    ),
                ),
            ),
        ),
        WFD.tasks to listOf(
            mapOf(
                WFD.id to "log",
                WFD.traits to listOf(mapOf(WFD.traitId to "log", WFD.required to true, WVF.schemaRef to "#/\$defs/t.Log")),
                WFD.saves to listOf(mapOf(WFD.id to "add", WFD.kind to "create"), mapOf(WFD.id to "change", WFD.kind to "edit")),
                WVF.entries to listOfNotNull(stored?.let { mapOf(GE.traitId to "log", GE.data to it) }),
            ),
        ),
    )

    private val creates = planOf(embedViewOf(viewResults())!!, null, null, null)
    private fun edits(stored: Map<String, Any?>) = planOf(embedViewOf(viewResults(stored))!!, null, null, null, "gd.fd.reading.1")

    private fun select(field: String, value: String = "", drawn: Boolean = true, asks: Boolean = true, disabled: Boolean = false, byDefault: Boolean = false) =
        FormControl("log.$field", "select-one", value, disabled = disabled, asks = asks, answered = drawn, byDefault = byDefault)

    /** What the control at [at] among [controls] offers, each choice's value and label, and what it has selected. */
    private fun drawn(plan: EmbedPlan, controls: List<FormControl>, at: Int, filling: Map<String, Any?> = emptyMap()) =
        drawnChoices(plan, controls, filling)[at]?.let { d -> d.options.map { "${it.value}=${it.label}" } to d.selected }

    private val partOne = listOf("1=1 · Opening", "2=2 · Middle", "9=9 · Notes")
    private val partTwo = listOf("1=1 · Return", "9=9 · Notes")

    @Test
    fun aControlThatAsksIsGivenItsFieldsChoices() {
        val controls = listOf(
            select("mood", drawn = false),
            FormControl("log.place", "text", "", asks = true),
            FormControl("log.tags", "select-multiple", "", asks = true),
            // One that does not ask is the page's own, and is left as it is.
            select("mood", asks = false),
        )
        val drawn = drawnChoices(creates, controls)
        assertEquals(setOf(0, 1, 2), drawn.keys)
        assertEquals(listOf("calm=Calm", "tense=Tense") to emptyList(), drawn(creates, controls, 0))
        assertEquals(listOf("home=At home", "train=On a train") to emptyList(), drawn(creates, controls, 1))
        assertEquals(listOf("a=Alpha", "b=Beta") to emptyList(), drawn(creates, controls, 2))
        // An element of a list has its list's.
        assertEquals(listOf("a=Alpha", "b=Beta") to emptyList(), drawn(creates, listOf(select("tags[1]")), 0))
    }

    @Test
    fun choicesFollowTheFieldTheyBelongTo() {
        fun offered(section: FormControl) = drawn(creates, listOf(section, select("chapter")), 1)!!.first
        assertEquals(partOne, offered(select("section", "1")))
        assertEquals(partTwo, offered(select("section", "2")))
        // With no section, only the choices of every section.
        assertEquals(listOf("9=9 · Notes"), offered(select("section")))
        // A box's text is read as the number it is, and a disabled control still shows its value.
        assertEquals(partTwo, offered(FormControl("log.section", "text", "2.0")))
        assertEquals(partTwo, offered(select("section", "2", disabled = true)))
        // A radio group's checked one decides.
        val radios = listOf("1", "2").map { FormControl("log.section", "radio", it, checked = it == "2") }
        assertEquals(partTwo, drawn(creates, radios + select("chapter"), 2)!!.first)
    }

    @Test
    fun aRowFollowsItsOwnRow() {
        val rows = listOf(select("rows[0].section", "1"), select("rows[0].chapter"), select("rows[4].section", "2"), select("rows[4].chapter"))
        // The section beside the list is not a row's.
        val controls = rows + select("section", "2") + select("rows[7].chapter", drawn = false)
        assertEquals(partOne, drawn(creates, controls, 1)!!.first)
        assertEquals(partTwo, drawn(creates, controls, 3)!!.first)
        // A row the page has just added, with no section yet.
        assertEquals(listOf("9=9 · Notes"), drawn(creates, controls, 5)!!.first)
    }

    @Test
    fun aChoiceMadeIsKeptWhenItsFieldNoLongerOffersIt() {
        // Chapter 2 was picked in part one, then the section changed: kept, as the web app keeps it, named by its value.
        val moved = drawn(creates, listOf(select("section", "2"), select("chapter", "2")), 1)
        assertEquals((partTwo + "2=2") to listOf("2"), moved)
        assertEquals(partOne to listOf("2"), drawn(creates, listOf(select("section", "1"), select("chapter", "2")), 1))
        val tags = FormControl("log.tags", "select-multiple", "", selected = listOf("b", "z"), asks = true, answered = true)
        assertEquals(listOf("a=Alpha", "b=Beta", "z=z") to listOf("b", "z"), drawn(creates, listOf(tags), 0))
        // A box shows whatever it holds, so its suggestions are the field's alone.
        val box = FormControl("log.place", "text", "the park", asks = true, answered = true)
        assertEquals(listOf("home=At home", "train=On a train") to emptyList(), drawn(creates, listOf(box), 0))
    }

    @Test
    fun whatThePageWroteUntilThenIsNoAnswer() {
        assertEquals(listOf("calm=Calm", "tense=Tense") to emptyList(), drawn(creates, listOf(select("mood", "Loading", drawn = false)), 0))
        // One the field does offer, such as a page's own first choice, stays selected.
        assertEquals(listOf("tense"), drawn(creates, listOf(select("mood", "tense", drawn = false)), 0)!!.second)
        // But not one the browser alone started the select at.
        assertEquals(emptyList(), drawn(creates, listOf(select("mood", "calm", drawn = false, byDefault = true)), 0)!!.second)
    }

    @Test
    fun choicesDoNotFollowAValueTheDrawTakesAway() {
        // Section 3 is not offered, so its select is left blank, and the chapters are those of no section.
        val dropped = listOf(select("chapter", drawn = false), select("section", "3", drawn = false))
        assertEquals(emptyList(), drawn(creates, dropped, 1)!!.second)
        assertEquals(listOf("9=9 · Notes"), drawn(creates, dropped, 0)!!.first)
        val byDefault = listOf(select("section", "1", drawn = false, byDefault = true), select("chapter", "2", drawn = false))
        assertEquals(listOf("9=9 · Notes") to emptyList(), drawn(creates, byDefault, 1))
        // One that is an answer is kept, and is still followed.
        assertEquals(partTwo, drawn(creates, listOf(select("section", "2"), select("chapter", drawn = false)), 1)!!.first)
    }

    @Test
    fun aRowNumberedVeryHighIsDrawnAsAnyOther() {
        val row = "rows[1798500000]"
        assertEquals(partTwo, drawn(creates, listOf(select("$row.section", "2"), select("$row.chapter")), 1)!!.first)
    }

    @Test
    fun aFormThatEditsOneOffersWhatIsStored() {
        val data = mapOf("section" to 2L, "chapter" to 1L, "mood" to "glad", "rows" to listOf(mapOf("section" to 1L, "chapter" to 7L)))
        val plan = edits(data)
        val values = controlValuesOf(plan.current)
        val names = listOf("section", "chapter", "mood", "rows[0].section", "rows[0].chapter")
        val controls = names.map { select(it, drawn = false) }
        // Before the controls are filled, each is drawn for the values about to be put in them.
        assertEquals(partTwo to listOf("1"), drawn(plan, controls, 1, values))
        assertEquals(listOf("calm=Calm", "tense=Tense", "glad=glad") to listOf("glad"), drawn(plan, controls, 2, values))
        assertEquals((partOne + "7=7") to listOf("7"), drawn(plan, controls, 4, values))
        // So nothing stored is left that a control cannot show.
        val filled = controls.map { filledControl(it, values[it.name]) }
        assertTrue(unshownOf(filled, controlValuesOf(plan.stored)) { isListField(plan, it) }.isEmpty())
        // A section the page has no control for is the stored one; in a row, which is the page's whole, there is none.
        assertEquals(partTwo, drawn(plan, listOf(select("chapter")), 0)!!.first)
        assertEquals(listOf("9=9 · Notes"), drawn(plan, listOf(select("rows[0].chapter")), 0)!!.first)
    }

    @Test
    fun aControlThatCannotBeGivenChoicesIsNamed() {
        val controls = listOf(
            select("mood"),
            FormControl("log.note", "text", "", asks = true),
            FormControl("log.mood", "radio", "calm", asks = true),
            select("missing"),
            FormControl("newsletter", "select-one", "", asks = true),
            FormControl("log.note", "text", ""),
        )
        assertEquals(listOf("log.note", "log.mood", "log.missing", "newsletter"), undrawnNames(creates, controls))
    }
}
