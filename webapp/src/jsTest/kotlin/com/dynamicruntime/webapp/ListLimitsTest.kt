package com.dynamicruntime.webapp

import com.dynamicruntime.common.filekind.FKIND
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseSchemaTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a list field offers as it grows (issue #1938): a list of files uploads from its field, several files at once, held
 * to its maximum, and every list's Add is hidden at the maximum and named by the layout's `entryLabel`.
 */
class ListLimitsTest {
    /** The type of field `f` of a schema whose fields are [fields], parsed as a backend writes it. */
    private fun fieldType(fields: Map<String, Any?>, defs: Map<String, Any?> = emptyMap()): SchType =
        parseSchemaTypes(defs + mapOf("t.T" to mapOf(SCH.type to SCT.kObject, SCH.properties to fields)))
            .getValue("t.T").properties.getValue("f").valueType

    private val photo = mapOf(SCH.type to SCT.string, SCH.format to SFMT.dataFile, SCH.fileKinds to listOf(FKIND.png, FKIND.jpeg))

    /** A list of photographs, at most [max] when given -- the claims demo's evidence. */
    private fun photos(max: Int? = null): SchType =
        fieldType(mapOf("f" to buildMap {
            put(SCH.type, SCT.array)
            put(SCH.items, photo)
            max?.let { put(SCH.maxItems, it) }
        }))

    @Test
    fun aListOfFilesAndNothingElseUploadsFromItsField() {
        assertTrue(uploadsFromField(photos().itemType))
        // A list of text, or of tables, which a form edits as a grid, is a list as before.
        val texts = fieldType(mapOf("f" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.string))))
        assertFalse(uploadsFromField(texts.itemType))
        val tables = fieldType(
            mapOf(
                "f" to mapOf(
                    SCH.type to SCT.array,
                    SCH.items to mapOf(
                        SCH.type to SCT.string, SCH.format to SFMT.dataFile, SCH.fileKinds to listOf(FKIND.csv),
                        SCH.fileRows to mapOf(SCH.dRef to "t.Line"),
                    ),
                ),
            ),
            mapOf("t.Line" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("a" to mapOf(SCH.type to SCT.string)))),
        )
        assertFalse(uploadsFromField(tables.itemType))
        assertFalse(uploadsFromField(null))
        // Its picker says Upload…, then Upload another… once it holds a file.
        assertEquals("Upload…", fileListPickLabel(0))
        assertEquals("Upload another…", fileListPickLabel(1))
    }

    @Test
    fun severalFilesPickedAtOnceAreTakenAsTheListHasRoomForThem() {
        val max = listMax(photos(max = 4))
        assertEquals(4, max)
        assertNull(listMax(photos()))
        // Unbounded, every file picked is taken.
        val all = filesThatFit(6, listRoom(null, 2))
        assertEquals(6 to 0, all.taken to all.leftOut)
        assertNull(leftOutText(all.leftOut, null))
        // Holding 1 of 4, three of five fit, the first three picked; two are said to be left out.
        val some = filesThatFit(5, listRoom(max, 1))
        assertEquals(3 to 2, some.taken to some.leftOut)
        assertEquals("2 files were not added: this list holds at most 4.", leftOutText(some.leftOut, max))
        assertEquals("1 file was not added: this list holds at most 4.", leftOutText(1, max))
        // Full, none fit; a count past the maximum (data from before it was lowered) has no room, not a negative one.
        assertEquals(0, filesThatFit(2, listRoom(max, 4)).taken)
        assertEquals(0, listRoom(max, 6))
        assertNull(leftOutText(0, max))
    }

    @Test
    fun aListAtItsMaximumOffersNoMoreAndSaysItsCount() {
        assertTrue(listTakesMore(4, 3))
        assertFalse(listTakesMore(4, 4))
        assertFalse(listTakesMore(4, 5))
        assertTrue(listTakesMore(null, 100))
        // The count shows once there is an entry, and only against a maximum: the bound line says it before then.
        assertNull(listCountText(4, 0))
        assertEquals("3 of 4", listCountText(4, 3))
        assertEquals("4 of 4", listCountText(4, 4))
        assertNull(listCountText(null, 3))
    }

    @Test
    fun theAddButtonNamesTheNextEntryByTheLayoutsEntryLabel() {
        // The author wrote the noun: the next entry's number, counting from 1, after the two there are.
        assertEquals("Add Co-speaker 3", addButtonLabel($$"Co-speaker ${n}", 2))
        // Words with no number are taken as written.
        assertEquals("Add Co-speaker", addButtonLabel("Co-speaker", 0))
        // No layout label, or a blank one: the verb alone.
        assertEquals("+ Add", addButtonLabel(null, 2))
        assertEquals("+ Add", addButtonLabel(" ", 2))
    }
}
