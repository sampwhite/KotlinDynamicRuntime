package com.dynamicruntime.common.page

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A page feed's entries (issue #2093): what one may hold, and the addresses it may send a reader to. */
class PageFeedTest {
    @Test
    fun anEntryReadsBackAsWritten() {
        val full = FeedEntry(
            "a", "Title", "Line", "https://example.com/a.jpg", "2026-12-19", listOf("New"), "/wa/forms", "Soon",
        )
        assertEquals(full, FeedEntry.from(full.toJsonMap()))
        val least = FeedEntry("a", "Title")
        assertEquals(mapOf<String, Any?>("id" to "a", "title" to "Title"), least.toJsonMap())
        assertEquals(least, FeedEntry.from(least.toJsonMap()))
        assertNull(FeedEntry.from(mapOf("id" to "a")))
    }

    @Test
    fun anUnsoundEntrySaysWhatIsWrong() {
        assertNull(FeedEntry("a", "Title", date = "2026-12-19", link = "https://example.com/x").problem())
        assertNull(FeedEntry("a", "Title", date = "2026-12-19T17:00:00Z").problem())
        assertTrue("no id" in FeedEntry(" ", "Title").problem().orEmpty())
        assertTrue("no title" in FeedEntry("a", "").problem().orEmpty())
        assertTrue("neither a day nor a moment" in FeedEntry("a", "Title", date = "next week").problem().orEmpty())
        assertTrue("link" in FeedEntry("a", "Title", link = "javascript:alert(1)").problem().orEmpty())
        assertTrue("imageUrl" in FeedEntry("a", "Title", imageUrl = "http://example.com/a.jpg").problem().orEmpty())
    }

    @Test
    fun aFeedLeadsOnlyToHttpsOrIntoTheApplication() {
        for (url in listOf("https://example.com", "HTTPS://example.com/a?b=c", "/wa/forms", "/st/x.png")) assertTrue(isFeedUrl(url), url)
        val refused = listOf(
            "", "https://", "http://example.com", "javascript:alert(1)", "data:text/html,x", "wa/forms",
            "//example.com", "/\\example.com", "\\\\example.com", "https://exa mple.com", "java\tscript:alert(1)",
        )
        for (url in refused) assertFalse(isFeedUrl(url), url)
    }
}
