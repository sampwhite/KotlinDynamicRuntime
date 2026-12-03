package com.dynamicruntime.embed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a member site's page reads (issue #2007): the visitor's forms, reshaped for a page, and the site's copy. */
class EmbedSiteTest {
    private val row = mapOf(
        "gedraId" to "g.formDoc.grantsdemo.abc",
        "gedraKind" to "formDoc",
        "client" to "grantsdemo",
        "userId" to 7L,
        "entries" to listOf(
            mapOf("traitId" to "kdr:name", "data" to mapOf("name" to "Community garden")),
            mapOf("traitId" to "request", "data" to mapOf("amount" to 1200)),
        ),
        "createdAt" to "2026-12-03T10:00:00Z",
        "updatedAt" to "2026-12-03T11:00:00Z",
        "displayValues" to listOf(
            mapOf("columnId" to "project", "traitId" to "kdr:name", "label" to "Project", "value" to "Community garden", "kind" to "text"),
            mapOf("columnId" to "amount", "traitId" to "request", "label" to "Amount", "value" to "1200", "kind" to "text"),
        ),
    )

    @Test
    fun aFormIsItsIdItsTraitsByIdAndItsColumns() {
        val form = EmbedForms.formOf(row)
        assertEquals("g.formDoc.grantsdemo.abc", form["id"])
        assertEquals("grantsdemo", form["client"])
        assertEquals(mapOf("kdr:name" to mapOf("name" to "Community garden"), "request" to mapOf("amount" to 1200)), form["traits"])
        assertEquals(
            listOf(mapOf("label" to "Project", "value" to "Community garden"), mapOf("label" to "Amount", "value" to "1200")),
            form["columns"],
        )
        assertEquals("2026-12-03T11:00:00Z", form["updatedAt"])
    }

    @Test
    fun aPageOfFormsSaysHowManyThereAreAndWhetherMoreFollow() {
        val page = EmbedForms.pageOf(mapOf("items" to listOf(row), "numAvailable" to 3, "hasMore" to true))
        assertEquals(1, (page["forms"] as List<*>).size)
        assertEquals(3, page["total"])
        assertEquals(true, page["hasMore"])
        // An empty listing is an empty page.
        val empty = EmbedForms.pageOf(mapOf("items" to emptyList<Any>()))
        assertEquals(emptyList<Any>(), empty["forms"])
        assertEquals(0, empty["total"])
        assertEquals(false, empty["hasMore"])
    }

    @Test
    fun oneFormIsReadFromTheItemOfItsEnvelope() {
        // Shaped as the form-doc endpoint answers, beside the listing's envelope keys a page must not read it from.
        val form = EmbedForms.itemOf(mapOf("requestUri" to "GET:/kda/gedra/grantsdemo/formDoc", "item" to row))
        assertEquals("g.formDoc.grantsdemo.abc", form["id"])
        assertEquals("2026-12-03T10:00:00Z", form["createdAt"])
        assertEquals(2, (form["columns"] as List<*>).size)
    }

    @Test
    fun aFormAskedForWithItsStateSaysWhichApprovalsItHasBeenGiven() {
        // A review the form is in, whose commit was given, and an earlier commit from before the form was put back in.
        val engagement = mapOf(
            "traitId" to "kdr:workflowEngagement",
            "data" to mapOf(
                "workflowId" to "review", "engaged" to true, "lastEngagedAt" to "2026-12-03T12:00:00Z",
                "events" to listOf(
                    mapOf("kind" to "approved", "note" to "old"),
                    mapOf("kind" to "engaged"),
                    mapOf("kind" to "approved", "note" to "commit"),
                ),
            ),
        )
        fun approval(task: String, at: String) = mapOf(
            "traitId" to "kdr:workflowApproval",
            "data" to mapOf("workflowId" to "review", "taskId" to task, "approvedAt" to at),
        )
        val states = listOf(engagement, approval("old", "2026-12-03T11:00:00Z"), approval("commit", "2026-12-03T13:00:00Z"))
        val form = EmbedForms.formOf(row + mapOf("states" to states))
        assertEquals(listOf(mapOf("workflow" to "review", "task" to "commit", "approvedAt" to "2026-12-03T13:00:00Z")), form["approvals"])
        // Not asked for, there is nothing to say.
        assertNull(EmbedForms.formOf(row)["approvals"])
        // The state read's envelope, for one form.
        val one = EmbedForms.itemOf(mapOf("item" to row), mapOf("results" to mapOf("gedraId" to "x", "states" to states)))
        assertEquals(1, (one["approvals"] as List<*>).size)
    }

    @Test
    fun aCopyAddressNamesANamespaceAndAKey() {
        assertEquals("welcome" to "intro", EmbedCopy.keyOf("welcome.intro"))
        // The key is everything after the first dot.
        assertEquals("welcome" to "intro.more", EmbedCopy.keyOf("welcome.intro.more"))
        assertNull(EmbedCopy.keyOf("welcome"))
        assertNull(EmbedCopy.keyOf(".intro"))
        assertNull(EmbedCopy.keyOf("welcome."))
    }

    @Test
    fun aKeyWithNoWordsLeavesThePagesOwn() {
        val copy = mapOf("welcome" to mapOf("title" to "Riverbend grants", "note" to "  "))
        assertEquals("Riverbend grants", EmbedCopy.wordsOf(copy, "welcome.title"))
        assertNull(EmbedCopy.wordsOf(copy, "welcome.note"))
        assertNull(EmbedCopy.wordsOf(copy, "welcome.missing"))
        assertNull(EmbedCopy.wordsOf(copy, "other.title"))
    }

    @Test
    fun anElementShowsCopyAsItsKindHoldsIt() {
        assertEquals(CopyMode.Text, EmbedCopy.modeOf("title"))
        assertEquals(CopyMode.Block, EmbedCopy.modeOf("DIV"))
        assertEquals(CopyMode.Inline, EmbedCopy.modeOf("H1"))
        assertEquals(CopyMode.Inline, EmbedCopy.modeOf("a"))
        assertEquals("Apply now", EmbedCopy.render("**Apply** now", CopyMode.Text))
        assertEquals("<strong>Apply</strong> now", EmbedCopy.render("**Apply** now", CopyMode.Inline))
        assertTrue(EmbedCopy.render("One.\n\nTwo.", CopyMode.Block).contains("<p>Two.</p>"))
    }
}
