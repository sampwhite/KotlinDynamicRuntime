package com.dynamicruntime.common.schema

import com.dynamicruntime.common.exception.KdrException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Choices on a number field, and choices that follow another field of the same object (issue #2169): a chapter's by its
 * section. Parsed, validated, and offered the same on the JVM and in JS.
 */
class SchRowChoicesTest {
    private fun chapters(chapter: Map<String, Any?>, extra: Map<String, Any?> = emptyMap()): SchType = parseSchemaTypes(
        mapOf(
            "ns.Reading" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "section" to mapOf(SCH.type to SCT.integer, SCH.options to listOf(1L, mapOf(SCH.value to 2L, SCH.label to "Two"))),
                    "chapter" to chapter,
                ) + extra,
            ),
        ),
    ).getValue("ns.Reading")

    private val chapter = mapOf(
        SCH.type to SCT.integer,
        SCH.optionsBy to "section",
        SCH.options to listOf(
            mapOf(SCH.value to 1L, SCH.label to "1 · Opening", SCH.optionOf to 1L),
            mapOf(SCH.value to 2L, SCH.label to "2 · Middle", SCH.optionOf to 1L),
            mapOf(SCH.value to "1", SCH.label to "1 · Return", SCH.optionOf to "2"),
            mapOf(SCH.value to 9.0, SCH.label to "9 · Notes"),
        ),
    )

    private fun type(name: String, of: SchType = chapters(chapter)) = of.properties.getValue(name).valueType

    @Test
    fun aNumberFieldsChoicesAreNumbersSpelledOneWay() {
        val section = type("section")
        assertEquals(listOf("1" to "1", "2" to "Two"), section.options!!.map { it.value to it.label })
        // A whole number written as 9.0 is the choice 9, and a choice's sibling value is spelled the same way.
        assertEquals(listOf("1", "2", "1", "9"), type("chapter").options!!.map { it.value })
        assertEquals(listOf("1", "1", "2", null), type("chapter").options!!.map { it.of })
        // A number field's choice that is no number of its kind is refused, naming it.
        for (bad in listOf("x", 2.5)) {
            val message = assertFailsWith<KdrException> { chapters(mapOf(SCH.type to SCT.integer, SCH.options to listOf(1L, bad))) }.message.orEmpty()
            assertTrue("entry 2" in message && "whole number" in message, message)
        }
        // A number field that is not whole takes any number.
        val ratio = chapters(mapOf(SCH.type to SCT.number, SCH.options to listOf(0.5, 2L)))
        assertEquals(listOf("0.5", "2"), type("chapter", ratio).options!!.map { it.value })
    }

    @Test
    fun aClosedNumberListIsCheckedAsNumbers() {
        val reading = chapters(chapter)
        fun codes(data: Map<String, Any?>) = validate(reading, data).map { it.code }
        assertEquals(emptyList(), codes(mapOf("section" to 2L, "chapter" to 9L)))
        assertEquals(listOf(SchFailCode.invalidOption), codes(mapOf("section" to 3L)))
        // Validation reads every choice, whichever a row is offered: chapter 2 belongs to section 1 alone.
        assertEquals(emptyList(), codes(mapOf("section" to 2L, "chapter" to 2L)))
        // Coerced from text, as a form sends it.
        assertEquals(emptyList(), coerceAndValidate(reading, mapOf("section" to "2", "chapter" to "1")).failures)
    }

    @Test
    fun aRowIsOfferedTheChoicesOfItsSiblingsValue() {
        val chapter = type("chapter")
        assertEquals("section", chapter.optionsBy)
        assertEquals(listOf("1 · Opening", "2 · Middle", "9 · Notes"), chapter.choicesFor(1L)!!.map { it.label })
        assertEquals(listOf("1 · Return", "9 · Notes"), chapter.choicesIn(mapOf("section" to "2"))!!.map { it.label })
        // A row whose sibling is empty is offered only the choices of every row: a 1 picked there would not say whose.
        assertEquals(listOf("9 · Notes"), chapter.choicesIn(emptyMap())!!.map { it.label })
        assertEquals(listOf("9 · Notes"), chapter.choicesFor(" ")!!.map { it.label })
        // The same value is named as each row's choice of it.
        assertEquals("1 · Return", choiceLabelOf(1L, chapter.choicesFor(2L)))
        assertEquals("1 · Opening", choiceLabelOf(1.0, chapter.choicesFor(1L)))
        assertNull(choiceLabelOf(3L, chapter.choicesFor(1L)))
        // A field following no sibling offers its whole list.
        assertEquals(2, type("section").choicesFor(5L)!!.size)
        // A choice writes its sibling value back as it was read.
        assertEquals(mapOf(SCH.label to "x", SCH.value to "1", SCH.optionOf to "2"), SchOption("1", "x", "2").toSchemaMap())
        assertEquals(mapOf(SCH.label to "x", SCH.value to "1"), SchOption("1", "x").toSchemaMap())
    }

    /** What the web app's form and a website's own both draw a field's choices by (issue #2198). */
    @Test
    fun aFormsFieldIsOfferedItsLayoutsChoicesOrItsSiblings() {
        val reading = chapters(chapter)
        val siblings = siblingValues(reading, mapOf("section" to "2.0"))
        assertEquals(listOf("1 · Return", "9 · Notes"), fieldChoices(type("chapter"), null, siblings, "1")!!.map { it.label })
        // A field that follows none keeps its own list, unless the form's layout restates it.
        assertNull(fieldChoices(type("section"), null, siblings, null))
        val entry = parseSchLayout(
            "Type 'Reading'",
            mapOf(SL.schemaFields to listOf(mapOf(SL.field to "section", SL.choices to listOf(mapOf(SL.value to "1"))))),
        ).fieldFor("section")
        assertEquals(listOf("1"), fieldChoices(type("section"), entry, siblings, null)!!.map { it.label })
        assertEquals(listOf("1", "Two (not offered on this form)"), fieldChoices(type("section"), entry, siblings, 2L)!!.map { it.label })
    }

    @Test
    fun followingAFieldNeedsChoicesAndASibling() {
        fun refusal(chapter: Map<String, Any?>) = assertFailsWith<KdrException> { chapters(chapter) }.message.orEmpty()
        assertTrue("no choices" in refusal(mapOf(SCH.type to SCT.integer, SCH.optionsBy to "section")))
        assertTrue("not another property" in refusal(chapter + (SCH.optionsBy to "volume")))
        assertTrue("not another property" in refusal(chapter + (SCH.optionsBy to "chapter")))
        // What is followed holds one value: not a list, nor an object, even by a reference; and no circle.
        fun followed(volume: Map<String, Any?>, more: Map<String, Any?> = emptyMap()) = parseSchemaTypes(
            mapOf(
                "ns.Volume" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("n" to mapOf(SCH.type to SCT.integer))),
                "ns.Reading" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf("chapter" to chapter + (SCH.optionsBy to "volume"), "volume" to volume) + more,
                ),
            ),
        )
        fun followedRefusal(volume: Map<String, Any?>, more: Map<String, Any?> = emptyMap()) =
            assertFailsWith<KdrException> { followed(volume, more) }.message.orEmpty()
        val several = mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.string))
        assertTrue("which is a list" in followedRefusal(several))
        assertTrue("which is an object" in followedRefusal(mapOf(SCH.dRef to $$"#/$defs/ns.Volume")))
        assertTrue("leads back" in followedRefusal(chapter + (SCH.optionsBy to "chapter")))
        // One that follows a third's is fine.
        assertEquals("shelf", followed(chapter + (SCH.optionsBy to "shelf"), mapOf("shelf" to mapOf(SCH.type to SCT.integer)))
            .getValue("ns.Reading").properties.getValue("volume").valueType.optionsBy)
        // A sourced list may follow a sibling too: its choices arrive when the schema is served.
        assertEquals("section", type("chapter", chapters(mapOf(SCH.type to SCT.integer, SCH.optionsSource to "x", SCH.optionsBy to "section"))).optionsBy)
        // So may a list of choices, by its items.
        val tags = mapOf(
            SCH.type to SCT.array,
            SCH.items to mapOf(SCH.type to SCT.string, SCH.optionsBy to "section", SCH.options to listOf(mapOf(SCH.value to "a", SCH.optionOf to 1L))),
        )
        assertEquals("section", type("chapter", chapters(tags)).itemType!!.optionsBy)
        assertTrue("not another property" in refusal(tags + (SCH.items to (tags.getValue(SCH.items) as Map<*, *> + (SCH.optionsBy to "none")))))
    }
}
