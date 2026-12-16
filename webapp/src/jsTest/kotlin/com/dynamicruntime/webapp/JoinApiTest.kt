package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.JOIN
import com.dynamicruntime.common.user.PERSONA
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pure-logic coverage for the Join page (issue #1248): what the endpoint's answer reads as, and what the page says. */
class JoinApiTest {

    private val envelope = mapOf(
        EP.items to listOf(
            mapOf(
                JOIN.client to "confdemo",
                JOIN.clientName to "Conference demo",
                JOIN.description to "A conference's call for talks.",
                JOIN.roles to listOf(
                    mapOf(
                        JOIN.name to "organizer", JOIN.label to "Organizer", JOIN.persona to PERSONA.admin,
                        JOIN.summary to "Run it.", JOIN.nameSuffix to "Organizer",
                    ),
                    mapOf(JOIN.name to "speaker", JOIN.label to "Speaker", JOIN.persona to PERSONA.member, JOIN.summary to "Submit a talk."),
                    mapOf(
                        JOIN.name to "committee", JOIN.label to "Committee member", JOIN.persona to PERSONA.editor,
                        JOIN.summary to "Review.", JOIN.userId to 42, JOIN.nameSuffix to "Committee",
                    ),
                ),
            ),
            // One with no id is not a client; it is skipped rather than drawn.
            mapOf(JOIN.clientName to "Nameless"),
        ),
    )

    @Test
    fun theEndpointsAnswerReadsAsClientsWithTheirRoles() {
        val rows = parseJoinable(envelope)
        assertEquals(listOf("confdemo"), rows.map { it.client })
        val demo = rows.single()
        assertEquals("Conference demo", demo.name)
        assertEquals(listOf("organizer", "speaker", "committee"), demo.roles.map { it.name })
        assertNull(demo.roles[1].userId)
        assertEquals(42L, demo.roles[2].userId)
        assertTrue(demo.roles[0].isAdmin)
        assertTrue(demo.roles[2].isEditor && !demo.roles[2].isAdmin)
        assertTrue(!demo.roles[2].removed)
    }

    @Test
    fun aRoleWhoseUserWasRemovedSaysSo() {
        val removed = parseJoinable(
            mapOf(EP.items to listOf(mapOf(JOIN.client to "acme", JOIN.roles to listOf(mapOf(JOIN.name to "admin", JOIN.removed to true))))),
        ).single().roles.single()
        assertTrue(removed.removed)
        assertNull(removed.userId)
    }

    @Test
    fun aClientTheCallerJoinedSaysSoAndNeedsNoAcknowledgmentAgain() {
        val first = parseJoinable(envelope).single()
        assertTrue(!first.joined)
        assertTrue(!canJoin(first, acknowledged = false))
        assertTrue(canJoin(first, acknowledged = true))
        val joined = parseJoinable(mapOf(EP.items to listOf(mapOf(JOIN.client to "acme", JOIN.clientName to "Acme", JOIN.joined to true)))).single()
        assertTrue(joined.joined)
        assertTrue(canJoin(joined, acknowledged = false))
        assertTrue("Acme" in joinAcknowledgedBefore(joined))
    }

    @Test
    fun theDisclosureSaysWhatOtherVisitorsSee() {
        val text = joinDisclosure(parseJoinable(envelope).single()).joinToString(" ")
        assertTrue("shared demo space" in text, text)
        // By names, never addresses, and nobody mails anybody (issue #2039).
        assertTrue("by their names" in text, text)
        assertTrue("No visitor sees your email address" in text, text)
        assertTrue("name and email address" !in text, text)
        // Editors read the users too (issue #1455), and the committee member joins as one.
        assertTrue("An editor there can see them too." in text, text)
        assertTrue("deleted whenever this site's data is cleared" in text, text)
        // A client offering an administrator's role says the visitor, as one, can do the same.
        assertTrue("As one, you can do the same to theirs." in text, text)
    }

    @Test
    fun aClientOfferingAnEditorRoleButNoAdministratorSaysTheEditorSeesTheirUsers() {
        val editors = JoinableView("x", "X", null, listOf(JoinRoleView("committee", "Committee", PERSONA.editor, "", null)))
        val text = joinDisclosure(editors).joinToString(" ")
        assertTrue("As an editor, you can see theirs." in text, text)
        assertTrue("As one" !in text, text)
    }

    @Test
    fun aClientOfferingNoAdministratorRoleDoesNotSayTheVisitorIsOne() {
        val members = JoinableView("x", "X", null, listOf(JoinRoleView("speaker", "Speaker", PERSONA.member, "", null)))
        val text = joinDisclosure(members).joinToString(" ")
        assertTrue("As one" !in text, text)
    }

    @Test
    fun aRoleThatAddsToTheNameSaysTheNameTheOthersSee() {
        val demo = parseJoinable(envelope).single()
        val (_, speaker, committee) = demo.roles
        assertEquals("Pat (Committee)", joinedNameShown(committee, " Pat "))
        // Nothing to say for a role that adds nothing, or while no name is typed.
        assertNull(joinedNameShown(speaker, "Pat"))
        assertNull(joinedNameShown(committee, " "))
        // The name field's hint points to the roles only where one still to be joined adds something.
        assertTrue("Where a role below adds to it" in joinNameHint(demo))
        assertTrue("role" !in joinNameHint(JoinableView("x", "X", null, listOf(speaker, committee))))
    }

    @Test
    fun theJoinPageIsLinkedByItsClient() {
        assertEquals("/join/confdemo", joinHref("confdemo"))
    }
}
