package com.dynamicruntime.common.user

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.parseSchemaTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A user field's labels as templates (issue #1937): `region-${region}` resolved against the trait entry's data, what
 * cannot be resolved, the expansion the boot checks against the labels a client suggests, and the parser's refusal of a
 * template that does not parse.
 */
class UserFieldLabelsTest {
    private val regional = listOf("adjuster", $$"region-${region}")

    @Test
    fun aTemplatedLabelIsResolvedAgainstTheEntrysData() {
        assertEquals(listOf("adjuster", "region-northwest"), UserFieldLabels.resolve(regional, mapOf("region" to "northwest")))
        // A nested path reads through objects.
        val nested = mapOf("where" to mapOf("team" to "b"))
        assertEquals(listOf("team-b"), UserFieldLabels.resolve(listOf($$"team-${where.team}"), nested))
        // Labels as written need no data.
        assertEquals(listOf("adjuster"), UserFieldLabels.resolve(listOf("adjuster"), null))
    }

    @Test
    fun aTemplateReadingNothingCannotBeResolved() {
        assertNull(UserFieldLabels.resolve(regional, emptyMap<String, Any?>()))
        assertNull(UserFieldLabels.resolve(regional, null))
        assertNull(UserFieldLabels.resolve(listOf($$"${region}"), mapOf("region" to " ")))
    }

    @Test
    fun theBootExpandsATemplateOverTheChoicesItReads() {
        assertEquals(setOf("region"), UserFieldLabels.paths(regional))
        assertEquals(
            setOf("adjuster", "region-northwest", "region-southwest"),
            UserFieldLabels.expand(regional, mapOf("region" to listOf("northwest", "southwest"))),
        )
        // Two paths: every combination.
        val both = listOf($$"${tier}-${region}")
        val choices = mapOf("tier" to listOf("a", "b"), "region" to listOf("n", "s"))
        assertEquals(setOf("a-n", "a-s", "b-n", "b-s"), UserFieldLabels.expand(both, choices))
        // A path with no closed list cannot be expanded, nor can too many combinations.
        assertNull(UserFieldLabels.expand(regional, emptyMap()))
        val many = (1..UserFieldLabels.maxExpansions).map { "v$it" }
        assertNull(UserFieldLabels.expand(both, mapOf("tier" to many, "region" to listOf("n", "s"))))
    }

    @Test
    fun eachLabelATemplateComesToSaysWhatItIsRequiredUnder() {
        val byLabel = UserFieldLabels.expandByLabel(regional, mapOf("region" to listOf("northwest", "southwest")))
        assertEquals(
            mapOf(
                "adjuster" to emptyList(),
                "region-northwest" to listOf(mapOf("region" to "northwest")),
                "region-southwest" to listOf(mapOf("region" to "southwest")),
            ),
            byLabel,
        )
        // A label also written as it is is required whatever the data; a template's path alone is its condition.
        val alsoWritten = listOf($$"${tier}", "a", $$"${tier}-x")
        assertEquals(
            mapOf("a" to emptyList(), "b" to listOf(mapOf("tier" to "b")), "a-x" to listOf(mapOf("tier" to "a")),
                "b-x" to listOf(mapOf("tier" to "b"))),
            UserFieldLabels.expandByLabel(alsoWritten, mapOf("tier" to listOf("a", "b"))),
        )
        assertNull(UserFieldLabels.expandByLabel(regional, emptyMap()))
    }

    @Test
    fun theParserRefusesATemplateThatDoesNotParse() {
        val body = mapOf(SCH.type to SCT.string, SCH.format to SFMT.user, SCH.userLabels to listOf($$"region-${region"))
        val e = assertFailsWith<KdrException> { parseSchemaTypes(mapOf("ns.T" to body)) }
        assertTrue("not a template that parses" in e.message.orEmpty(), e.message)
        // One that parses is kept as written, for each form to resolve.
        val good = mapOf(SCH.type to SCT.string, SCH.format to SFMT.user, SCH.userLabels to regional)
        assertEquals(regional, parseSchemaTypes(mapOf("ns.T" to good)).getValue("ns.T").userLabels)
    }
}
