package com.dynamicruntime.common.schema

import com.dynamicruntime.common.datafile.STF
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a page works out from what is typed (issue #2126), in the parts that need no save to compare with. */
class PageValuesTest {
    private fun computed(target: String, script: String) = mapOf(SFU.fn to CVF.fn, CVF.target to target, CVF.script to script, SFU.inPage to true)

    private fun whenTrue(property: String, field: String) = mapOf(
        SCH.kIf to mapOf(SCH.required to listOf(property), SCH.properties to mapOf(property to mapOf(SCH.const to true))),
        SCH.kThen to mapOf(SCH.required to listOf(field)),
        SCH.kElse to mapOf(SCH.not to mapOf(SCH.required to listOf(field))),
    )

    private val number = mapOf(SCH.type to SCT.number)
    private val yesNo = mapOf(SCH.type to SCT.boolean, SCH.derived to true)

    private fun type(properties: Map<String, Any?>, functions: List<Map<String, Any?>>, more: Map<String, Any?> = emptyMap()) =
        parseSchemaTypes(
            mapOf("t.Data" to mapOf(SCH.type to SCT.kObject, SCH.properties to properties, SCH.onWrite to functions) + more),
        ).getValue("t.Data")

    private val spend = type(
        mapOf("amount" to number, "large" to yesNo, "why" to mapOf(SCH.type to SCT.string)),
        listOf(computed("large", "amount > 100")), whenTrue("large", "why"),
    )

    @Test
    fun theConditionFollowsWhatIsTyped() {
        fun holds(typed: Any?) = pageValues(spend, mapOf("amount" to typed)).holds
        assertEquals(true, holds("500"))
        assertEquals(false, holds("50"))
        assertEquals(false, holds(""))
        // Text that is no number is no answer yet.
        assertEquals(false, holds("5oo"))
        assertEquals(false, pageValues(spend, emptyMap()).holds)
        // A value the form was seeded with, or was sent back, is not heard.
        assertEquals(false, pageValues(spend, mapOf("amount" to 50, "large" to true)).holds)
    }

    @Test
    fun aValueWhoseInputIsNotOnThePageIsNotKnown() {
        val hidden = pageValues(spend, mapOf("amount" to 500), onPage = { it != "amount" })
        assertNull(hidden.holds)
        assertFalse(hidden.covers("large"))
        // Nor is one no server marked.
        val unmarked = type(mapOf("amount" to number, "large" to yesNo), listOf(computed("large", "amount > 100") - SFU.inPage))
        assertFalse(pageValues(unmarked, mapOf("amount" to 500)).covers("large"))
        // Nor one of a kind this page has never heard of, though a newer server marked it.
        val unknown = type(mapOf("amount" to number, "large" to yesNo), listOf(mapOf(SFU.fn to "newKind", SFU.inPage to true)))
        assertFalse(pageValues(unknown, mapOf("amount" to 500)).covers("large"))
    }

    @Test
    fun aValueTheSaveWouldRefuseIsShownAndSettlesNothing() {
        val share = type(
            mapOf("a" to number, "b" to number, "share" to number + mapOf(SCH.derived to true, SCH.maximum to 1), "high" to yesNo),
            listOf(computed("share", "a / b"), computed("high", "share > 0.5")), whenTrue("high", "a"),
        )
        val over = pageValues(share, mapOf("a" to 6, "b" to 2))
        assertTrue(over.covers("share"))
        assertEquals<Any?>(3L, over.shown("share"))
        assertTrue(over.covers("high"))
        assertNull(over.shown("high"))
        assertNull(over.holds)
        assertNull(pageValues(share, mapOf("a" to 6, "b" to 0)).shown("share"))
    }

    /** Text in a `number` field converts to a decimal, and the save reads a whole one back from the JSON as a whole number. */
    @Test
    fun numbersAreTheOnesTheSaveReads() {
        val split = type(
            mapOf("a" to number, "b" to number, "share" to number + (SCH.derived to true)), listOf(computed("share", "a / b")),
        )
        fun share(a: Any?, b: Any?) = pageValues(split, mapOf("a" to a, "b" to b)).shown("share")
        assertEquals<Any?>(2L, share("5", "2"))
        assertEquals<Any?>(2L, share(5, 2))
        assertEquals<Any?>(2L, share(5.0, 2L))
        assertEquals<Any?>(2.75, share("5.5", "2"))
        // Typed, but nothing a save is sent.
        assertNull(share("Infinity", "2"))
    }

    /** Taking the field off would change the value that took it off: no answer, rather than one that flickers. */
    @Test
    fun aConditionOnAValueThatReadsTheFieldItDecidesIsLeftToTheSave() {
        val circular = type(
            mapOf("amount" to number, "large" to yesNo, "why" to number),
            listOf(computed("large", "(amount ?: 0) + (why ?: 0) > 100")), whenTrue("large", "why"),
        )
        val values = pageValues(circular, mapOf("amount" to 500))
        assertEquals<Any?>(true, values.shown("large"))
        assertNull(values.holds)
    }

    @Test
    fun aTableFieldsSummaryIsReadFromTheRowsThePageHas() {
        val rows = mapOf(
            SCH.type to SCT.string, SCH.format to SFMT.dataFile, SCH.fileKinds to listOf("csv"),
            SCH.fileRows to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("cost" to number)),
        )
        val sum = mapOf(
            SFU.fn to STF.fn, STF.target to "total", STF.table to "lines", STF.column to "cost", STF.combine to "sum", SFU.inPage to true,
        )
        val claim = type(
            mapOf("lines" to rows, "total" to number + (SCH.derived to true), "large" to yesNo, "why" to mapOf(SCH.type to SCT.string)),
            listOf(sum, computed("large", "total > 100")), whenTrue("large", "why"),
        )
        val stored = mapOf("lines" to "gd.df.c.1", "total" to 5)
        fun with(table: SchPageRows?) = pageValues(claim, stored, tableRows = { table })
        assertEquals(true, with(SchPageRows(listOf(mapOf("cost" to 60L), mapOf("cost" to 70L)))).holds)
        assertEquals(false, with(SchPageRows(listOf(mapOf("cost" to 60L)))).holds)
        // No table has no total, and one not read yet is not known.
        assertEquals(false, with(SchPageRows(null)).holds)
        assertNull(with(null).holds)
        assertFalse(with(null).covers("total"))
        assertEquals(setOf("lines"), claim.tablesDeciding())
        // A summary that decides nothing is drawn again by itself.
        assertEquals(emptySet(), type(mapOf("lines" to rows, "total" to number + (SCH.derived to true)), listOf(sum)).tablesDeciding())
    }
}
