package com.dynamicruntime.common.user

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.schema.NarrowingError
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.isUser
import com.dynamicruntime.common.schema.narrowingProblems
import com.dynamicruntime.common.schema.parseSchemaTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A field naming a user of the client (issue #1937): its format and labels as the parser reads them, what it refuses,
 * the users a value names found by its type, and a client's narrowing of who it may name.
 */
class UserFieldsTest {
    private val handler = mapOf(SCH.type to SCT.string, SCH.format to SFMT.user, SCH.userLabels to listOf("adjuster"))

    private fun parse(body: Map<String, Any?>) = parseSchemaTypes(mapOf("ns.T" to body)).getValue("ns.T")

    private val matter = parse(
        mapOf(
            SCH.type to SCT.kObject,
            SCH.properties to mapOf(
                "summary" to mapOf(SCH.type to SCT.string),
                "handler" to handler,
                "watchers" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.string, SCH.format to SFMT.user)),
            ),
        ),
    )

    @Test
    fun aUserFieldIsAStringWithItsLabels() {
        val field = matter.properties.getValue("handler").valueType
        assertTrue(field.isUser())
        assertEquals(listOf("adjuster"), field.userLabels)
        assertTrue(matter.properties.getValue("watchers").valueType.itemType!!.isUser())
        assertFalse(matter.properties.getValue("summary").valueType.isUser())
    }

    @Test
    fun theParserRefusesWhatAUserFieldCannotBe() {
        // Labels on anything but a user field, the format on anything but a string, labels that are no list of words.
        val stray = mapOf(SCH.type to SCT.string, SCH.userLabels to listOf("adjuster"))
        val numbered = mapOf(SCH.type to SCT.integer, SCH.format to SFMT.user)
        val blank = handler + (SCH.userLabels to listOf("adjuster", " "))
        val twice = handler + (SCH.userLabels to listOf("adjuster", "adjuster"))
        // Free text's keywords are refused on it, as on a file's id.
        val patterned = handler + (SCH.pattern to "^[0-9]+$")
        for (body in listOf(stray, numbered, blank, twice, patterned)) {
            assertFailsWith<KdrException> { parse(body) }
        }
    }

    @Test
    fun aListOfWritersIsADerivedListOfUsers() {
        val users = mapOf(SCH.type to SCT.string, SCH.format to SFMT.user)
        val writers = mapOf(SCH.type to SCT.array, SCH.derived to true, SCH.items to users, SCH.writers to true)
        val field = parse(writers)
        assertTrue(field.writers)
        assertTrue(field.itemType!!.isUser())
        // Off a list of users, without g-derived (the server fills it), or given any value but true, it is refused.
        val ofText = writers + (SCH.items to mapOf(SCH.type to SCT.string))
        val notDerived = writers - SCH.derived
        val single = users + (SCH.derived to true) + (SCH.writers to true)
        val off = writers + (SCH.writers to false)
        for (body in listOf(ofText, notDerived, single, off)) {
            assertFailsWith<KdrException> { parse(body) }
        }
    }

    @Test
    fun theUsersAValueNamesAreFoundByItsType() {
        val uses = UserFields.collect(
            matter, mapOf("summary" to "17", "handler" to "42", "watchers" to listOf("7", "", "nine")),
        )
        assertEquals(listOf("handler=42", "watchers[0]=7", "watchers[2]=nine"), uses.map { it.toString() })
        assertEquals(listOf(42L, 7L, null), uses.map { it.userId })
        assertEquals(listOf("adjuster"), uses.first().field.userLabels)
        assertTrue(UserFields.holdsUsers(matter))
        val plain = parse(mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("a" to mapOf(SCH.type to SCT.string))))
        assertFalse(UserFields.holdsUsers(plain))
    }

    @Test
    fun aClientMayRequireMoreLabelsNeverFewer() {
        val base = mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("handler" to handler))
        fun narrowedTo(vararg labels: String) =
            mapOf(SCH.properties to mapOf("handler" to handler + (SCH.userLabels to labels.toList())))
        assertTrue(narrowingProblems("t", base, narrowedTo("adjuster", "senior")).isEmpty())
        assertEquals(listOf(NarrowingError.dropsUserLabel), narrowingProblems("t", base, narrowedTo("senior")).map { it.code })
    }
}
