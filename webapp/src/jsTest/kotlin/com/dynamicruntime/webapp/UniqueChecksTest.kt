package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.UNQ
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseSchemaTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What a form asks of a unique field as it is left (issue #1851). */
class UniqueChecksTest {
    private val budget: SchType = parseSchemaTypes(
        mapOf(
            "c.Budget" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "title" to mapOf(
                        SCH.type to SCT.string, SCH.unique to UNQ.owner,
                        SCH.errors to mapOf("noLetterOrDigit" to "Say something."),
                    ),
                    "code" to mapOf(
                        SCH.type to SCT.string, SCH.unique to UNQ.owner,
                        SCH.errors to mapOf("valueTaken" to $$"You have a ${field} '${value}'."),
                    ),
                    "note" to mapOf(SCH.type to SCT.string),
                ),
            ),
        ),
    ).getValue("c.Budget")

    private fun fieldType(field: String): SchType = budget.properties.getValue(field).valueType

    private val typeOf: (String) -> SchType? = { if (it == "budget") budget else null }

    @Test
    fun onlyAUniqueFieldHoldingSomethingToCompareIsAskedAbout() {
        val data = mapOf("title" to "Q3 Budget", "note" to "n")
        assertEquals(UniqueAsk("budget", "title", fieldType("title"), "Q3 Budget"), uniqueAskOf("budget", budget, "title", data))
        assertNull(uniqueAskOf("budget", budget, "note", data))
        assertNull(uniqueAskOf("budget", budget, "title", emptyMap()))
        assertNull(uniqueAskOf("budget", budget, "title", mapOf("title" to " !!! ")))
    }

    @Test
    fun theEntryAtAPathIsTheOneAskedAbout() {
        val entries = listOf(
            mapOf(GE.traitId to "other", GE.data to mapOf("title" to "x")),
            mapOf(GE.traitId to "budget", GE.data to mapOf("title" to "Q3")),
        )
        val ask = UniqueAsk("budget", "title", fieldType("title"), "Q3")
        assertEquals(ask, uniqueAskInEntries(mapOf(GDF.entries to entries), "${GDF.entries}[1].data.title", typeOf))
        // A patch's edits are entries too.
        assertEquals(ask, uniqueAskInEntries(mapOf(GPF.edits to entries), "${GPF.edits}[1].data.title", typeOf))
        for (path in listOf("entries[0].data.title", "entries[5].data.title", "entries[1].data.title.deep", "entries[1].traitId", "user")) {
            assertNull(uniqueAskInEntries(mapOf(GDF.entries to entries), path, typeOf), path)
        }
    }

    @Test
    fun anAnswerIsShownOnlyForTheOwnerAndTheValueItWasAbout() {
        val answers = mapOf(
            UniqueAsked("mine", "title", "Q3") to "Taken.",
            UniqueAsked("mine", "note", "n") to null,
            UniqueAsked("theirs", "title", "Q4") to "Theirs.",
        )
        fun shown(owner: String, title: String) =
            takenFailures(answers, owner) { if (it == "title") UniqueAsk("budget", it, fieldType("title"), title) else null }.map { it.message }
        assertEquals(listOf("Taken."), shown("mine", "Q3"))
        assertEquals(emptyList(), shown("mine", "Q4"))
        assertEquals(emptyList(), shown("theirs", "Q3"))
        assertEquals(listOf("Theirs."), shown("theirs", "Q4"))
    }

    @Test
    fun aTakenValueIsItsOwnCodeWhichTheSchemaMayReword() {
        fun shown(field: String) = takenFailures(mapOf(UniqueAsked("me", "budget/$field", "K1") to "Taken."), "me") {
            UniqueAsk("budget", field, fieldType(field), "K1")
        }.single()
        assertEquals(SchFailCode.valueTaken, shown("title").code)
        // A message for text with nothing to compare is not one for a taken value.
        assertNull(shown("title").userMessage)
        assertEquals("You have a code 'K1'.", shown("code").userMessage)
        assertEquals("budget/code", shown("code").path)
    }

    @Test
    fun aTakenValueIsShownBesideWhatTheFormHasFound() {
        val taken = listOf(SchFailure("title", SchFailCode.valueTaken, "Taken."))
        val missing = listOf(SchFailure("note", SchFailCode.missingRequired, "Missing."))
        assertEquals(missing + taken, withServerFailures(missing, taken, emptyList()))
        assertEquals(taken, withServerFailures(null, taken, emptyList()))
        // A save refused for that value among others says it once.
        assertEquals(taken, withServerFailures(null, taken, taken.map { it.copy(message = "Again.") }))
        // A form not checked yet stays unchecked, rather than drawing a clean result.
        assertNull(withServerFailures(null, emptyList(), emptyList()))
    }

    private val entry: SchType = parseSchemaTypes(
        mapOf(
            "c.Entry" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "title" to mapOf(SCH.type to SCT.string),
                    "year" to mapOf(SCH.type to SCT.integer),
                    "note" to mapOf(SCH.type to SCT.string),
                ),
                SCH.uniqueTogether to mapOf(UNQ.fields to listOf("title", "year")),
            ),
        ),
    ).getValue("c.Entry")

    @Test
    fun aFieldOfAKeyAsksAboutTheKeysValuesTogether() {
        // Issue #2128: leaving either field asks about both, read as a person would read them.
        val data = mapOf("title" to "Orbit Garden", "year" to 2026, "note" to "n")
        val ask = uniqueAskOf("entry", entry, "year", data)
        assertEquals("Orbit Garden · 2026", ask?.value)
        assertEquals(mapOf<String, Any?>("title" to "Orbit Garden", "year" to 2026), ask?.values)
        assertEquals(ask?.values, uniqueAskOf("entry", entry, "title", data)?.values)
        // A field in no key, and a key with nothing in it, ask nothing.
        assertNull(uniqueAskOf("entry", entry, "note", data))
        assertNull(uniqueAskOf("entry", entry, "title", mapOf("note" to "n")))
    }

    @Test
    fun aFieldUniqueItselfAndInAKeyAsksBoth() {
        val both = parseSchemaTypes(
            mapOf(
                "c.Both" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "title" to mapOf(SCH.type to SCT.string, SCH.unique to UNQ.owner),
                        "year" to mapOf(SCH.type to SCT.integer),
                    ),
                    SCH.uniqueTogether to mapOf(UNQ.fields to listOf("title", "year")),
                ),
            ),
        ).getValue("c.Both")
        val ask = uniqueAskOf("both", both, "title", mapOf("title" to "Q3", "year" to 2026))
        assertEquals(listOf("Q3", "Q3 · 2026"), ask?.asks?.map { it.value })
        assertEquals("Q3 · 2026", ask?.holding("Q3 · 2026")?.value)
        // A key's refusal placed under the title finds the key's ask there.
        val found = refusedAnswers(
            listOf(RefusedFailure("both", "title", SchFailCode.valueTaken.name, "Taken together.", value = "Q3 · 2026")),
            "o", { _, field -> "entries[0].data.$field" }, { ask },
        )
        assertEquals(mapOf(UniqueAsked("o", "entries[0].data.title", "Q3 · 2026") to "Taken together."), found)
    }

    @Test
    fun aKeysRefusalIsNotShownAgainUnderItsOtherFields() {
        val placed = setOf(UniqueAsked("o", "entries[0].data.title", "Q3 · 2026"))
        val answers = mapOf(
            UniqueAsked("o", "entries[0].data.year", "Q3 · 2026") to "Taken together.",
            UniqueAsked("o", "entries[0].data.code", "X1") to "Taken.",
        )
        assertEquals(setOf(UniqueAsked("o", "entries[0].data.code", "X1")), withoutRepeats(answers, placed).keys)
    }
}
