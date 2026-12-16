package com.dynamicruntime.webapp

import com.dynamicruntime.common.page.FEED
import com.dynamicruntime.common.page.FeedEntry
import com.dynamicruntime.common.page.FeedLink
import com.dynamicruntime.common.page.PGW
import com.dynamicruntime.common.page.PageFenceSource
import com.dynamicruntime.common.page.readPageFence
import com.dynamicruntime.common.page.splitPageDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A page feed as the app lays it out (issue #2093). */
class PageFeedTest {
    private fun entry(id: String, group: String? = null) = FeedEntry(id, id, group = group)

    @Test
    fun entriesAreDrawnUnderTheirGroupsInTheFeedsOrder() {
        val entries = listOf(entry("a", "Soon"), entry("b", "Later"), entry("c", "Soon"), entry("d"))
        assertEquals(
            listOf("Soon" to listOf("a", "c"), "Later" to listOf("b"), null to listOf("d")),
            feedGroups(entries, 10).map { (group, members) -> group to members.map { it.id } },
        )
        // The limit is of entries, whatever groups they fall in.
        assertEquals(listOf("Soon" to listOf("a"), "Later" to listOf("b")), feedGroups(entries, 2).map { (g, m) -> g to m.map { it.id } })
        assertEquals(emptyList(), feedGroups(emptyList(), 10))
    }

    @Test
    fun aFenceWithNoLimitDrawsTheDefault() {
        fun limitOf(json: String): Int {
            val source = splitPageDocument("```${PGW.infoString}\n$json\n```").single() as PageFenceSource
            return feedLimitOf(readPageFence(source).getOrThrow())
        }
        assertEquals(FEED.defaultLimit, limitOf("""{"id": "x", "widget": "feed", "source": "a:b"}"""))
        assertEquals(3, limitOf("""{"id": "x", "widget": "feed", "source": "a:b", "limit": 3}"""))
        // Copy that skipped the checks is still held to the range.
        assertEquals(FEED.maxLimit, limitOf("""{"id": "x", "widget": "feed", "source": "a:b", "limit": 5000}"""))
    }

    @Test
    fun aReadIsShownOnlyToTheUserItWasMadeFor() {
        // Home stays open through a switch of user, so the earlier user's read is still held.
        val read = FeedRead("7", listOf(entry("a")), null)
        assertEquals(read, read.madeFor("7"))
        assertNull(read.madeFor("8"))
    }

    @Test
    fun aDayIsShownAsItIsAndAMomentInTheClientsZone() {
        assertTrue(isFeedDay("2026-12-19"))
        assertFalse(isFeedDay("2026-12-19T17:00:00Z"))
    }

    @Test
    fun furtherLinksAreDrawnInOrderAndOneLeavingTheAppOpensANewTab() {
        val entry = FeedEntry(
            "a", "Title",
            links = listOf(FeedLink("Edit", "/wa/forms/1/edit"), FeedLink("Gone", "/wa/gone"), FeedLink("Watch", "https://example.com/w")),
        )
        // The page's copy links resolve an address, and one resolving to nothing is not drawn.
        val drawn = feedFurtherLinks(entry) { if (it == "/wa/gone") "" else it }
        assertEquals(listOf("Edit", "Watch"), drawn.map { it.label })
        assertEquals(FeedFurtherLink("Watch", "https://example.com/w", "https://example.com/w"), drawn.last())
        assertTrue(feedFurtherLinks(entry("b")) { it }.isEmpty())
        assertFalse(feedLinkLeavesApp("/wa/forms"))
        assertTrue(feedLinkLeavesApp("https://example.com/w"))
    }
}
