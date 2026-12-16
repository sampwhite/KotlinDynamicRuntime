package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.parseSchemaTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A uniqueness key over several fields (issue #2128): what declares one, what is refused, and how its values compare. */
class UniqueKeyTest {
    private val props = mapOf(
        "title" to mapOf(SCH.type to SCT.string),
        "kind" to mapOf(SCH.type to SCT.string, SCH.options to listOf("movie", "series")),
        "year" to mapOf(SCH.type to SCT.integer),
        "genres" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.string)),
        "watched" to mapOf(SCH.type to SCT.boolean),
        "note" to mapOf(SCH.type to SCT.kObject),
        "made" to mapOf(SCH.type to SCT.string, SCH.derived to true),
    )

    private fun type(key: Any?, extra: Map<String, Any?> = emptyMap()) = parseSchemaTypes(
        mapOf("x.EntryData" to mapOf(SCH.type to SCT.kObject, SCH.properties to props, SCH.uniqueTogether to key) + extra),
    ).getValue("x.EntryData")

    private fun refusal(key: Any?, extra: Map<String, Any?> = emptyMap()): String =
        assertFailsWith<KdrException> { type(key, extra) }.message.orEmpty()

    private val key = SchUniqueKey(listOf("title", "kind", "year"), UNQ.owner)

    @Test
    fun aKeyIsDeclaredOnTheTypeAndNamedByItsFields() {
        val parsed = uniqueKeyOf(type(mapOf(UNQ.fields to listOf("title", "kind", "year"))))
        assertEquals(key, parsed)
        assertEquals("title+kind+year", parsed?.name)
        assertNull(uniqueKeyOf(type(null)))
        // A namespace whose name only begins like a nested step is no nesting.
        val named = parseSchemaTypes(
            mapOf(
                "client.itemsCatalog.EntryData" to mapOf(
                    SCH.type to SCT.kObject, SCH.properties to props, SCH.uniqueTogether to mapOf(UNQ.fields to listOf("title", "year")),
                ),
            ),
        ).getValue("client.itemsCatalog.EntryData")
        assertEquals(listOf("title", "year"), uniqueKeyOf(named)?.fields)
    }

    @Test
    fun aKeyIsTwoOrMoreComparableFieldsOfTheTypesOwn() {
        assertTrue("1 field" in refusal(mapOf(UNQ.fields to listOf("title"))))
        assertTrue("twice" in refusal(mapOf(UNQ.fields to listOf("title", "title"))))
        assertTrue("no such field" in refusal(mapOf(UNQ.fields to listOf("title", "rating"))))
        assertTrue("lists of strings" in refusal(mapOf(UNQ.fields to listOf("title", "note"))))
        assertTrue("derived" in refusal(mapOf(UNQ.fields to listOf("title", "made"))))
        assertTrue("scope" in refusal(mapOf(UNQ.fields to listOf("title", "year"), UNQ.scope to "everyone")))
        assertTrue(SCH.primaryKey in refusal(mapOf(UNQ.fields to listOf("title", "year")), mapOf(SCH.primaryKey to listOf("title"))))
        assertTrue(UNQ.fields in refusal("title"))
    }

    @Test
    fun partsIgnoreCaseAndPunctuationNumbersFormAndAListsOrder() {
        val one = uniqueKeyParts(key, mapOf("title" to "The Paper Lighthouse", "kind" to "series", "year" to 2026))
        assertEquals(one, uniqueKeyParts(key, mapOf("title" to "the paper-lighthouse ", "kind" to "Series", "year" to 2026.0)))
        assertNotEquals(one, uniqueKeyParts(key, mapOf("title" to "The Paper Lighthouse", "kind" to "series", "year" to 2025)))
        // An empty field is part of the key, so no year differs from a year.
        assertNotEquals(one, uniqueKeyParts(key, mapOf("title" to "The Paper Lighthouse", "kind" to "series")))
        assertNull(uniqueKeyParts(key, mapOf("title" to " ", "kind" to null)))
        val listKey = SchUniqueKey(listOf("genres", "watched"), UNQ.owner)
        assertEquals(
            uniqueKeyParts(listKey, mapOf("genres" to listOf("scifi", "drama"), "watched" to true)),
            uniqueKeyParts(listKey, mapOf("genres" to listOf("Drama", "scifi", "drama"), "watched" to true)),
        )
    }

    @Test
    fun aKeysValuesReadAsTheyWereWritten() {
        assertEquals("Paper Lighthouse · series · 2026", uniqueKeyText(key, mapOf("title" to " Paper Lighthouse", "kind" to "series", "year" to 2026.0)))
        assertEquals("Paper Lighthouse · — · —", uniqueKeyText(key, mapOf("title" to "Paper Lighthouse")))
        assertEquals("drama, scifi · true", uniqueKeyText(SchUniqueKey(listOf("genres", "watched"), UNQ.owner), mapOf("genres" to listOf("drama", "scifi"), "watched" to true)))
        assertNull(uniqueKeyText(key, emptyMap()))
    }
}
