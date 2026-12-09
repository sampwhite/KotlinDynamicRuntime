package com.dynamicruntime.webapp

import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.UserProfile
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.uiblock.UiPages
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.user.UserChoice
import com.dynamicruntime.common.user.guestAddressOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A guest in the webapp (issue #1995): what the shell config says of one, the bar chip's words, the guest ID's check
 * before it is sent, and Profile's account panel. Theme: #GUEST.
 */
class GuestAccountTest {
    private fun shellOf(state: Map<String, Any?>) =
        shellFactsOf(homeConfigFrom(UiConfig(FragmentRef("home", "b1"), emptyMap(), emptyMap(), state)))

    @Test
    fun theShellConfigSaysWhoIsAGuestAndWhenTheirAccountEnds() {
        val guest = shellOf(mapOf(HFLD.guestId to "ada", HFLD.guestExpiresAt to "2027-01-01T18:00:00Z")).guest
        assertEquals(GuestFacts("ada", "2027-01-01T18:00:00Z"), guest)
        // Anyone else, and an older node, says nothing.
        assertNull(shellOf(emptyMap()).guest)
        assertNull(shellOf(mapOf(HFLD.guestId to "")).guest)
        // An ID with no date is still a guest's, said without one.
        assertEquals(GuestFacts("ada", null), shellOf(mapOf(HFLD.guestId to "ada")).guest)
    }

    @Test
    fun theChipSaysTheAccountIsTemporaryWhenItEndsAndWhatAGuestCantDo() {
        val text = guestNoteText(GuestFacts("ada", "2027-01-01T18:00:00Z")) { "Jan 1, 2027, 10:00 AM PT" }
        assertTrue(text.contains("temporary guest account, ada"), text)
        assertTrue(text.contains("ends on Jan 1, 2027, 10:00 AM PT"), text)
        assertTrue(text.contains("can't invite people, create API keys, or upload files"), text)
        // Never that it is deleted: nothing deletes a guest (#1994 was closed).
        assertTrue(!text.contains("delete"), text)
        assertTrue(!guestNoteText(GuestFacts("ada", null)).contains("ends on"))
    }

    @Test
    fun aGuestIdIsCheckedByTheServersRuleBeforeItIsSent() {
        assertNull(guestIdProblem(""))
        assertNull(guestIdProblem("Ada_Lovelace-1"))
        // Too short, but typing on makes it one: not wrong yet, while the person types.
        assertNull(guestIdProblem("a"))
        assertNull(guestIdProblem("ab"))
        // A character no guest ID has is wrong at once, however short; so is one too long.
        assertEquals(guestIdRule, guestIdProblem("a b"))
        assertEquals(guestIdRule, guestIdProblem("a."))
        assertNotNull(guestIdProblem("ada lovelace"))
        assertNotNull(guestIdProblem("a".repeat(41)))
        // In the copy's words when given.
        assertEquals("Pick another.", guestIdProblem("a@", "Pick another."))
    }

    @Test
    fun theGuestPageIsOneACardMayOpen() {
        assertEquals("guest", UiPages.forName(HMENU.pageGuest)?.path)
    }

    @Test
    fun profileShowsAGuestByItsIdAndWhenItEndsNeverItsPlaceholderAddress() {
        val address = guestAddressOf("ada")
        val profile = UserProfile(
            authId = "a7", userId = 7, client = CL.public, roles = setOf(ROLE.user, ROLE.admin), publicName = "Guest ada", name = "Guest ada",
        )
        val users = listOf(UserChoice(7, CL.public, PERSONA.member, isCurrent = true))
        val facts = profileAccountFacts(
            profile, address, users, ShellFacts(guest = GuestFacts("ada", "2027-01-01T18:00:00Z")),
            moment = { "Jan 1, 2027" },
        ).associate { it.key to it.value }
        assertEquals("ada", facts[PRFA.guestId])
        assertEquals("Jan 1, 2027", facts[PRFA.guestEnds])
        assertNull(facts[PRFA.email])
        assertNull(facts[PRFA.emailProven])
        assertTrue(facts.values.none { it.contains(address) })
        // The structure line is headed by the guest's name too.
        assertEquals("Guest ada", profileStructure(address, users, profile).person)
    }

    @Test
    fun aPickedGuestIdIsReadableAndAlwaysPassesTheRule() {
        val random = kotlin.random.Random(2041)
        repeat(200) {
            val id = pickGuestId(random)
            assertEquals(id, com.dynamicruntime.common.user.guestIdOf(id), id)
            assertTrue(Regex("[a-z]+-[a-z]+-[0-9]{4}").matches(id), id)
        }
    }

    @Test
    fun aGuestIsToldOnceWhetherTheAccountIsNewOrTheirsAgain() {
        assertTrue(guestWelcomeText(made = true, guestId = "ada").startsWith("New guest account made: ada."))
        // Back in: and, should they not have used it before, that it is somebody else's.
        val back = guestWelcomeText(made = false, guestId = "test")
        assertTrue(back.startsWith("Welcome back, test."), back)
        assertTrue("somebody else's account" in back, back)
        // Taken once: the page it lands on shows it, and no later one does.
        GuestWelcome.leave("hello")
        assertEquals("hello", GuestWelcome.take())
        assertNull(GuestWelcome.take())
    }

    @Test
    fun aGuestIsRemindedOfTheIdBeforeLoggingOut() {
        assertTrue("calm-otter-4821" in guestLogoutText("calm-otter-4821"))
    }

    @Test
    fun theChipSaysWhenTheAccountEndsInItsLastDays() {
        val now = kotlin.time.Instant.parse("2027-01-01T12:00:00Z")
        fun at(hours: Long) = now + kotlin.time.Duration.parse("${hours}h")
        assertEquals("Guest", guestChipLabel(null, now))
        assertEquals("Guest", guestChipLabel(at(GUESTK.endingDays * 24L), now))
        assertEquals("Guest · ends in 2 days", guestChipLabel(at(60), now))
        assertEquals("Guest · ends tomorrow", guestChipLabel(at(30), now))
        assertEquals("Guest · ends today", guestChipLabel(at(5), now))
    }
}
