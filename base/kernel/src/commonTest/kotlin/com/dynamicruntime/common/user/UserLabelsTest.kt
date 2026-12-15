package com.dynamicruntime.common.user

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The label rule the backend stores by and the admin console edits by (issue #786), on JVM and JS alike. */
class UserLabelsTest {
    @Test
    fun labelsAreTrimmedDedupedAndKeepTheirCase() {
        assertEquals(
            listOf("reviewer", "siteLead", "Reviewer"),
            normalizeUserLabels(listOf("  reviewer ", "siteLead", "reviewer", "", "   ", "Reviewer")),
        )
    }

    @Test
    fun anEditorOffersTheSuggestionsThenWhatTheUserAlreadyCarries() {
        // An off-list label the user carries stays offered, so it can be seen and removed.
        assertEquals(
            listOf("reviewer", "siteLead", "adHoc"),
            userLabelChoices(listOf("reviewer", "siteLead"), listOf("adHoc", "reviewer")),
        )
    }

    @Test
    fun theLabelsInUseFollowTheClientsOwnAndAreOfferedOnceIgnoringCase() {
        // Issue #1481: the client's spelling wins over a user's, and two users' spellings collapse to the first.
        assertEquals(
            listOf("Reviewer", "siteLead", "adHoc"),
            mergeLabelSuggestions(listOf("Reviewer", "siteLead"), listOf("adHoc", "ADHOC", "reviewer", " siteLead ")),
        )
    }

    @Test
    fun aClientsSuggestionsAreHeldToTheSameRule() {
        fun client(labels: List<String>) = ClientDef(
            clientId = "labels", name = "Labels", usageType = ClientUsageType.dev, audience = ClientAudience.internal,
            enabledEnvironments = setOf(ENV.unit), userLabels = labels,
        )
        assertEquals(listOf("reviewer", "siteLead"), client(listOf("reviewer", "siteLead")).userLabels)
        // Refused where it is written, naming the offending entries -- rather than surfacing later as a workflow's
        // literal `reviewer` failing the suggestion check, blaming the workflow for the client's typo.
        val e = assertFailsWith<KdrException> { client(listOf(" reviewer", "siteLead", "siteLead", "")) }
        val message = e.message.orEmpty()
        assertTrue(message.contains("' reviewer'") && message.contains("'siteLead'") && message.contains("''"), message)
    }
    @Test
    fun labelNotesAreWrittenOnePerLineAndReadBack() {
        val text = "reviewer: Approves plans\n\nno colon here\n  siteLead :  Runs a site: and its follow-ups \n: no label\nempty:"
        val notes = labelNotesOfText(text)
        // The label before the first colon; a later colon is the note's own.
        assertEquals(mapOf("reviewer" to "Approves plans", "siteLead" to "Runs a site: and its follow-ups"), notes)
        assertEquals(notes, labelNotesOfText(labelNotesText(notes)))
    }

    @Test
    fun aClientsLabelNoteNamesALabelItSuggestsAndSaysSomething() {
        fun client(notes: Map<String, String>) = ClientDef(
            clientId = "notes", name = "Notes", usageType = ClientUsageType.dev, audience = ClientAudience.internal,
            enabledEnvironments = setOf(ENV.unit), userLabels = listOf("reviewer"), userLabelNotes = notes,
        )
        assertEquals("Approves plans", client(mapOf("reviewer" to "Approves plans")).userLabelNotes["reviewer"])
        val unsuggested = assertFailsWith<KdrException> { client(mapOf("siteLead" to "Runs a site")) }
        assertTrue(unsuggested.message.orEmpty().contains("'siteLead'"), unsuggested.message)
        val blank = assertFailsWith<KdrException> { client(mapOf("reviewer" to "  ")) }
        assertTrue(blank.message.orEmpty().contains("blank"), blank.message)
    }
}

/** What a label does, said the one way (issues #1658, #1661), on JVM and JS alike. */
class UserLabelUsesTest {
    private val approves = UserLabelUse(UserLabelUseKind.approves, "plan", "Plan", "approve", "Approve it", "kdr:reviewer")
    private val saves = UserLabelUse(UserLabelUseKind.saves, "visit", "Site visit", "followUp", "Record the follow-up", "kdr:reviewer")
    private val sees = UserLabelUse(UserLabelUseKind.sees, "plan", "Plan")
    private val shows = UserLabelUse(UserLabelUseKind.tests, "plan", "Plan", "arrange", "Arrange", "kdr:reviewer")
    private val assigned = UserLabelUse(
        UserLabelUseKind.assigned, "settle", "Settlement", "assess", "Assess the claim", condition = "Region is Southwest",
    )

    private val reads = UserLabelUse(UserLabelUseKind.reads, cfact = "isReviewer", subject = "Score")
    private val gives = UserLabelUse(UserLabelUseKind.gives, cfact = "isReviewer")

    @Test
    fun aUseRoundTripsAndAnUnknownKindIsSkipped() {
        val back = UserLabelUse.fromJson(saves.toJsonMap())!!
        assertEquals(saves.toJsonMap(), back.toJsonMap())
        assertEquals("Saves “Record the follow-up” in “Site visit”", back.sentence)
        assertEquals(null, UserLabelUse.fromJson(saves.toJsonMap() + (ULU.kind to "somethingNewer")))
        // A task with no label is named by its id.
        assertEquals("Changes what “arrange” in “Plan” shows", UserLabelUse(UserLabelUseKind.tests, "plan", "Plan", "arrange").sentence)
    }

    @Test
    fun anAssignmentSaysTheFormsItHoldsFor() {
        val back = UserLabelUse.fromJson(assigned.toJsonMap())!!
        assertEquals(assigned.toJsonMap(), back.toJsonMap())
        assertEquals("Can be assigned “Assess the claim” in “Settlement” while Region is Southwest", back.sentence)
        assertEquals("be assigned “Assess the claim” in “Settlement” while Region is Southwest", back.withheld)
        val always = UserLabelUse(UserLabelUseKind.assigned, "settle", "Settlement", "assess", "Assess the claim")
        assertEquals("Can be assigned “Assess the claim” in “Settlement”", always.sentence)
    }

    /** The uses a client's own fact makes (issue #2082), those outside any workflow among them. */
    @Test
    fun aLabelFactsUsesRoundTripAndAreWorded() {
        fun check(use: UserLabelUse, sentence: String, withheld: String?) {
            val back = UserLabelUse.fromJson(use.toJsonMap())!!
            assertEquals(use.toJsonMap(), back.toJsonMap())
            assertEquals(sentence, back.sentence)
            assertEquals(withheld, back.withheld)
        }
        check(
            UserLabelUse(UserLabelUseKind.overrides, "plan", "Plan", cfact = "isReviewer", subject = "Score"),
            "Overrides the lock on “Score” in “Plan”", "override the lock on “Score” in “Plan”",
        )
        check(
            UserLabelUse(UserLabelUseKind.setsType, cfact = "isReviewer", subject = "Audit"),
            "Sets a form's type to “Audit”", "set a form's type to “Audit”",
        )
        check(reads, "Sees “Score” on a form", "see “Score” on a form")
        check(
            UserLabelUse(UserLabelUseKind.menu, cfact = "isReviewer", subject = "Reports"), "Is offered “Reports” in the menu", null,
        )
        check(gives, "Gives the fact “isReviewer”, which the client's rules can test", null)
        assertEquals(null, gives.toJsonMap()[ULU.workflowId])
        // Something else can allow it too, so lacking the label rules nothing out.
        check(
            UserLabelUse(UserLabelUseKind.reads, cfact = "isReviewer", subject = "Score", otherWays = true),
            "Sees “Score” on a form", null,
        )
        // Another label can: it is still withheld from somebody with none.
        check(either("legal"), "Approves “Decide” in “Plan”", "approve “Decide” in “Plan”")
        assertEquals(listOf("legal"), UserLabelUse.fromJson(either("legal").toJsonMap())!!.otherLabels)
        check(
            UserLabelUse(UserLabelUseKind.blocks, "plan", "Plan", "decide", "Decide", cfact = "isAuditor"),
            "Can keep a holder from saving or approving “Decide” in “Plan”", null,
        )
    }

    /** An approval either of two labels allows, as one's use naming the [other]. */
    private fun either(other: String) =
        UserLabelUse(UserLabelUseKind.approves, "plan", "Plan", "decide", "Decide", cfact = "isReviewer", otherLabels = listOf(other))

    @Test
    fun workEitherOfTwoLabelsAllowsGoesUndoneOnlyWhenNobodyCarriesEither() {
        fun warnings(legalCarriers: Int) = nobodyCarriesWarnings(
            listOf(
                UserLabelDetail("reviewer", listOf(either("legal")), carriers = 0),
                UserLabelDetail("legal", listOf(either("reviewer")), carriers = legalCarriers),
            ),
        )
        assertEquals(
            listOf(
                "Nobody carries “reviewer”, so nobody can approve “Decide” in “Plan”.",
                "Nobody carries “legal”, so nobody can approve “Decide” in “Plan”.",
            ),
            warnings(legalCarriers = 0),
        )
        assertEquals(emptyList(), warnings(legalCarriers = 1))
        // One the answer does not list: whether anybody carries it is not known, so nothing is claimed.
        assertEquals(emptyList(), nobodyCarriesWarnings(listOf(UserLabelDetail("reviewer", listOf(either("legal")), carriers = 0))))
    }

    @Test
    fun nobodyCarryingALabelSaysWhatGoesUndone() {
        val details = listOf(
            UserLabelDetail("reviewer", listOf(approves, sees, shows), carriers = 0),
            UserLabelDetail("siteLead", listOf(saves), carriers = 0),
            UserLabelDetail("carried", listOf(approves), carriers = 2),
            UserLabelDetail("idle", listOf(shows), carriers = 0),
            UserLabelDetail("region-southwest", listOf(assigned), carriers = 0),
            UserLabelDetail("judge", listOf(reads, gives), carriers = 0),
        )
        assertEquals(
            listOf(
                "Nobody carries “reviewer”, so nobody can approve “Approve it” in “Plan”, and only the client's " +
                    "administrators can see “Plan”.",
                "Nobody carries “siteLead”, so nobody can save “Record the follow-up” in “Site visit”.",
                "Nobody carries “region-southwest”, so nobody can be assigned “Assess the claim” in “Settlement” while " +
                    "Region is Southwest.",
                "Nobody carries “judge”, so only the client's administrators can see “Score” on a form.",
            ),
            nobodyCarriesWarnings(details),
        )
    }

    @Test
    fun aListIsJoinedAsASentenceListsItWithTheSerialComma() {
        assertEquals("", joinedWithAnd(emptyList()))
        assertEquals("Region", joinedWithAnd(listOf("Region")))
        assertEquals("Region and Line", joinedWithAnd(listOf("Region", "Line")))
        assertEquals("Region, Line, and Tier", joinedWithAnd(listOf("Region", "Line", "Tier")))
        assertEquals("a, b, or c", joinedWithOr(listOf("a", "b", "c")))
    }
}
