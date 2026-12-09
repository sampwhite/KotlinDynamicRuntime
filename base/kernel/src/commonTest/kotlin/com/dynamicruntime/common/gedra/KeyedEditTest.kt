package com.dynamicruntime.common.gedra

import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The keyed-edit core a data patch and a config patch share (issue #909, phase D): the three actions, and the
 * addressing rule. In `commonTest`, so it holds on the JVM and under Kotlin/JS alike.
 */
class KeyedEditTest {
    private val stored = mapOf("year" to 2024L, "note" to "old", "kept" to true)

    @Test
    fun eachActionDoesWhatItsNameSays() {
        val supplied = mapOf<String, Any?>("year" to 2024L, "note" to "new")
        assertEquals(KeyedEdit.Remove, GedraEditAction.deleteOrNoOp.applyTo(stored, emptyMap()))
        assertEquals(KeyedEdit.NoOp, GedraEditAction.deleteOrNoOp.applyTo(null, emptyMap()))
        assertEquals(supplied, assertIs<KeyedEdit.Put>(GedraEditAction.addOrReplace.applyTo(stored, supplied)).data)
        // A merge folds the supplied keys over the stored ones and keeps the rest.
        assertEquals(
            mapOf("year" to 2024L, "note" to "new", "kept" to true),
            assertIs<KeyedEdit.Put>(GedraEditAction.addOrMerge.applyTo(stored, supplied)).data,
        )
        // Against no entry, both adds create it from what was supplied.
        assertEquals(supplied, assertIs<KeyedEdit.Put>(GedraEditAction.addOrMerge.applyTo(null, supplied)).data)
    }

    @Test
    fun aMergeThatOwnsFieldsClearsTheOnesItLeavesOutAndKeepsTheRest() {
        // A form showing `note` and `extra` (issue #1071): it sent no `note`, so the answer was left empty; `kept` is
        // another form's, and stays.
        val owned = setOf("note", "extra")
        assertEquals(
            mapOf("year" to 2024L, "kept" to true, "extra" to 5L),
            assertIs<KeyedEdit.Put>(GedraEditAction.addOrMerge.applyTo(stored, mapOf("extra" to 5L), owned)).data,
        )
        // Owning fields changes nothing about a replace.
        assertEquals(mapOf("extra" to 5L), assertIs<KeyedEdit.Put>(GedraEditAction.addOrReplace.applyTo(stored, mapOf("extra" to 5L), owned)).data)
    }

    @Test
    fun anEditNamesItsEntryByEveryKeyField() {
        val pk = listOf("year", "region")
        assertEquals(listOf("region"), missingKeyFields(pk, mapOf("year" to 2024L)))
        assertEquals(pk, missingKeyFields(pk, null))
        assertTrue(missingKeyFields(emptyList(), null).isEmpty())
        // Key values compare as `canonicalKey` does, so 2024 and 2024.0 name the same entry.
        assertTrue(addressesEntry(listOf("year"), stored, mapOf("year" to 2024.0)))
        assertFalse(addressesEntry(listOf("year"), stored, mapOf("year" to 2025L)))
        // No key: the one entry there is.
        assertTrue(addressesEntry(emptyList(), stored, emptyMap()))
    }

    /** On both platforms (issue #2060): in Kotlin/JS a fraction passes `is Int`, and was once cut to the whole below it. */
    @Test
    fun aNumberKeysByItsValueAndKeepsItsFraction() {
        for (year in listOf<Any>(2024, 2024L, 2024.0)) assertEquals("2024", canonicalKey(year))
        assertEquals("2.5", canonicalKey(2.5))
        assertFalse(addressesEntry(listOf("size"), mapOf("size" to 2.5), mapOf("size" to 2)))
        // One apart, and the same number as a double.
        assertEquals("9007199254740993", canonicalKey(9_007_199_254_740_993L))
        // 2^63, one past the greatest `Long`, is a key of its own.
        assertNotEquals(canonicalKey(Long.MAX_VALUE), canonicalKey(2.0.pow(63)))
    }
}
