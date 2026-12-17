package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.parseSchemaTypes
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
    fun aMergeThatOwnsAPartOfAnObjectLeavesTheRestOfIt() {
        val held = mapOf("note" to "old", "address" to mapOf("city" to "Oslo", "zip" to "0150"))
        fun merged(supplied: Map<String, Any?>, vararg owned: String, over: Map<String, Any?> = held) =
            assertIs<KeyedEdit.Put>(GedraEditAction.addOrMerge.applyTo(over, supplied, owned.toSet())).data
        fun address(vararg parts: Pair<String, Any?>) = mapOf("note" to "old", "address" to mapOf(*parts))

        // Only the part it owns is written, whatever else of the object it supplies.
        val supplied = mapOf("address" to mapOf("city" to "Bergen", "zip" to "stale"))
        assertEquals(address("city" to "Bergen", "zip" to "0150"), merged(supplied, "address.city"))
        // Not supplied, it is cleared, and an object left with nothing goes.
        assertEquals(address("zip" to "0150"), merged(emptyMap(), "address.city"))
        assertEquals(mapOf("note" to "old"), merged(emptyMap(), "address.city", "address.zip"))
        // Owned by name as well, it is the edit's whole.
        assertEquals(mapOf("note" to "old", "address" to supplied["address"]), merged(supplied, "address", "address.city"))
        // Nothing stored and nothing supplied stores nothing, and an empty object already there stays.
        assertEquals(mapOf("note" to "old"), merged(emptyMap(), "address.city", over = mapOf("note" to "old")))
        val empty = mapOf("address" to emptyMap<String, Any?>())
        assertEquals(empty, merged(emptyMap(), "address.city", over = empty))
        // What is not an object is kept as sent, for the check that refuses it.
        assertEquals(mapOf("note" to "old", "address" to "Oslo"), merged(mapOf("address" to "Oslo"), "address.city"))
        // A deeper path, with nothing there yet.
        val deep = mapOf("place" to mapOf("at" to mapOf("x" to 1L)))
        assertEquals(held + deep, merged(deep, "place.at.x"))
    }

    @Test
    fun thePartOfDataThatPathsNameIsKept() {
        val data = mapOf("note" to "a", "extra" to "b", "address" to mapOf("city" to "Oslo", "zip" to "0150"), "lines" to listOf(1L))
        assertEquals(mapOf("note" to "a", "lines" to listOf(1L)), keepPaths(data, setOf("note", "lines", "absent")))
        assertEquals(mapOf("address" to mapOf("zip" to "0150")), keepPaths(data, setOf("address.zip", "address.other")))
        assertEquals(emptyMap(), keepPaths(data, setOf("address.other", "addr")))
    }

    /** An object whose `why` is given only when `late` is yes. */
    private fun lateType(): Map<String, Any?> = mapOf(
        SCH.type to SCT.kObject,
        SCH.properties to mapOf(
            "late" to mapOf(SCH.type to SCT.boolean), "why" to mapOf(SCH.type to SCT.string), "note" to mapOf(SCH.type to SCT.string),
            "lines" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.string)),
        ),
        SCH.kIf to mapOf(SCH.required to listOf("late"), SCH.properties to mapOf("late" to mapOf(SCH.const to true))),
        SCH.kThen to mapOf(SCH.required to listOf("why")),
        SCH.kElse to mapOf(SCH.not to mapOf(SCH.required to listOf("why"))),
    )

    @Test
    fun aFieldAnEditKeepsIsDroppedWhenItsOwnAnswersRuleItOut() {
        val type = parseSchemaTypes(mapOf("t.Late" to lateType()))["t.Late"]!!
        val no = mapOf("late" to false, "why" to "Rain", "note" to "a")
        assertEquals(no - "why", withoutRuledOut(type, no, setOf("late")))
        // Not one the edit supplies, nor where the answer that decides is not the edit's, nor one still allowed.
        assertEquals(no, withoutRuledOut(type, no, setOf("late", "why")))
        assertEquals(no, withoutRuledOut(type, no, setOf("note")))
        assertEquals(no + ("late" to true), withoutRuledOut(type, no + ("late" to true), setOf("late")))
        // Within an object, by its own condition.
        val outer = mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("trip" to lateType()))
        val outerType = parseSchemaTypes(mapOf("t.Outer" to outer))["t.Outer"]!!
        assertEquals(mapOf("trip" to (no - "why")), withoutRuledOut(outerType, mapOf("trip" to no), setOf("trip.late")))
    }

    @Test
    fun aFieldOfTheBranchLeftBehindIsDropped() {
        fun branch(kind: String, field: String) = mapOf(
            SCH.type to SCT.kObject,
            SCH.properties to mapOf("kind" to mapOf(SCH.type to SCT.string, SCH.const to kind), field to mapOf(SCH.type to SCT.string)),
            SCH.required to listOf("kind"),
        )
        val union = mapOf(
            SCH.oneOf to listOf(branch("card", "number"), branch("cash", "till")),
            SCH.discriminator to mapOf(SCH.propertyName to "kind"),
        )
        val type = parseSchemaTypes(mapOf("t.Paid" to union))["t.Paid"]!!
        val switched = mapOf<String, Any?>("kind" to "cash", "number" to "12", "_seen" to 1L)
        assertEquals(switched - "number", withoutRuledOut(type, switched, setOf("kind")))
        assertEquals(switched, withoutRuledOut(type, switched, setOf("kind", "number")))
    }

    @Test
    fun aPathNamesAFieldOrAPartOfAnObjectAndNeverOfAList() {
        val outer = mapOf(
            SCH.type to SCT.kObject,
            SCH.properties to mapOf("trip" to lateType(), "name" to emptyMap<String, Any?>(), "open" to mapOf(SCH.type to SCT.kObject)),
        )
        val type = parseSchemaTypes(mapOf("t.Outer" to outer))["t.Outer"]!!
        for (path in listOf("trip", "name", "trip.late", "trip.lines", "open.any")) assertTrue(namesField(type, path), path)
        for (path in listOf("trap", "trip.lat", "trip.lines.item", "name.first", "")) assertFalse(namesField(type, path), path)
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
