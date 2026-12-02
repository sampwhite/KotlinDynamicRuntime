package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.parseSchemaTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A field naming a user of the client (issue #1937): how it draws, how it names a user, and what its picker asks. */
class UserFieldTest {
    private val field = parseSchemaTypes(
        mapOf("ns.T" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.user, SCH.userLabels to listOf("adjuster"))),
    ).getValue("ns.T")

    @Test
    fun aUserFieldIsItsOwnControlAndReadOnlyWhenRead() {
        assertEquals(ControlKind.User, controlKind(field, required = false, editable = true))
        assertEquals(ControlKind.ReadOnly, controlKind(field, required = true, editable = false))
    }

    @Test
    fun onlyAnEditorOrAnAdministratorSetsOneOrChangesAListOfThem() {
        val member = ShellFacts(userId = 7)
        val editor = ShellFacts(userId = 6, reach = CallerReach(editsClient = true))
        val admin = ShellFacts(userId = 5, reach = CallerReach(managesUsers = true))
        assertFalse(maySetUsers(member))
        assertTrue(maySetUsers(editor))
        assertTrue(maySetUsers(admin))
        // Before the shell has said who the caller is, the field is drawn as the picker; the save judges a change.
        assertTrue(maySetUsers(ShellFacts()))
        // A member's list of users neither grows nor shrinks; any other list does.
        val userList = mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.string, SCH.format to SFMT.user))
        val users = parseSchemaTypes(mapOf("ns.L" to userList)).getValue("ns.L").itemType
        val words = parseSchemaTypes(mapOf("ns.W" to mapOf(SCH.type to SCT.string))).getValue("ns.W")
        assertFalse(listChangeable(users, FormOpts(setsUsers = maySetUsers(member))))
        assertTrue(listChangeable(users, FormOpts(setsUsers = maySetUsers(editor))))
        assertTrue(listChangeable(words, FormOpts(setsUsers = false)))
    }

    @Test
    fun aUserIsShownByNameAndNeverByAnAddressTheReaderMayNotSee() {
        assertEquals("Ada Adjuster", userNameText("42", UserNameView("Ada Adjuster", active = true)))
        assertEquals("(name not shown)", userNameText("43", UserNameView(null, active = true)))
        assertEquals("Gil Gone (no longer active)", userNameText("44", UserNameView("Gil Gone", active = false)))
        assertEquals("Unknown user · 45", userNameText("45", null))
    }

    @Test
    fun theAssignedToColumnNamesEachEngagedWorkflowsAssigneeOnce() {
        fun engaged(id: String) = mapOf(GE.traitId to WFS.workflowEngagement, GE.data to mapOf(WFD.workflowId to id, WFS.engaged to true))
        fun state(id: String, assignee: Long?) = mapOf(
            GE.traitId to WFS.workflowState,
            GE.data to buildMap { put(WFD.workflowId, id); assignee?.let { put(WFS.ctaAssignee, it) } },
        )
        val names = mapOf("42" to UserNameView("Ada Adjuster", true), "44" to UserNameView("Gil Gone", false))
        val states = listOf(engaged("a"), engaged("b"), engaged("c"), state("a", 42), state("b", 44), state("c", 42), state("d", 99))
        // Workflow d is not engaged, so its stale assignee is no one's to show.
        assertEquals("Ada Adjuster, Gil Gone (no longer active)", assigneeNamesText(states, names::get))
        assertEquals("—", assigneeNamesText(listOf(engaged("a"), state("a", null)), names::get))
    }

    @Test
    fun theCacheReadsAFormsUsers() {
        UserNameCache.rememberAll(
            mapOf(
                "501" to mapOf(GDF.shownName to "Ada Adjuster", GDF.active to true),
                "502" to mapOf(GDF.shownName to null, GDF.active to false),
            ),
        )
        assertEquals(UserNameView("Ada Adjuster", true), UserNameCache.get("501"))
        assertEquals(UserNameView(null, false), UserNameCache.get("502"))
    }

    @Test
    fun theCacheIsEmptiedForAnotherSession() {
        UserNameCache.heldFor(SessionSeen(true, 1))
        UserNameCache.remember("601", UserNameView("bare@acme.test", true))
        UserNameCache.heldFor(SessionSeen(true, 1))
        assertEquals(UserNameView("bare@acme.test", true), UserNameCache.get("601"))
        // Another user, as a switch made in another tab shows it: what the last one was shown goes.
        UserNameCache.heldFor(SessionSeen(true, 2))
        assertNull(UserNameCache.get("601"))
        UserNameCache.remember("601", UserNameView(null, true))
        UserNameCache.clear()
        assertNull(UserNameCache.get("601"))
    }

    @Test
    fun thePickerAsksForTheFieldsLabelsAndWhatWasTyped() {
        assertEquals(
            mapOf(GDF.labels to "adjuster,senior", EI.q to "ad", EP.limit to maxUserCandidates),
            userCandidatesArgs(listOf("adjuster", "senior"), " ad "),
        )
        assertEquals(mapOf<String, Any?>(EP.limit to maxUserCandidates), userCandidatesArgs(emptyList(), ""))
        // Another client's form asks for its users.
        assertEquals("acme", userCandidatesArgs(emptyList(), "", client = "acme")[EI.client])
        val answer = mapOf(
            EP.items to listOf(mapOf(GDF.userId to "42", GDF.shownName to "Ada Adjuster"), mapOf(GDF.shownName to "no id")),
        )
        assertEquals(listOf(UserCandidate("42", "Ada Adjuster")), userCandidatesFrom(answer))
    }
}
