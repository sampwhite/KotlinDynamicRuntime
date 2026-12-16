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
    fun aBlankOptionalFieldIsOneNotGiven() {
        // As an outside service writes "none": the entry stands, without the field.
        val blank = FeedEntry("a", "Title", "", " ", "", listOf("", "New"), "", "")
        assertNull(blank.problem())
        assertEquals(mapOf("id" to "a", "title" to "Title", "badges" to listOf("New")), blank.toJsonMap())
        assertEquals(mapOf<String, Any?>("id" to "a", "title" to "Title"), FeedEntry("a", "Title", badges = listOf(" ")).toJsonMap())
    }

    @Test
    fun aLinkLeadsToHttpsOrAPageHere() {
        for (url in listOf("https://example.com/a", "/wa/forms", "/wa/page/siteVisits", "/cp/apply.html")) assertTrue(isFeedLink(url), url)
        // A path that is no page of the application's, which the app would read as a file of its source repository.
        for (url in listOf("/forms", "/wa", "/st/report.pdf", "/docs/x.md", "//example.com", "javascript:alert(1)")) {
            assertFalse(isFeedLink(url), url)
            assertTrue("link" in FeedEntry("a", "Title", link = url).problem().orEmpty(), url)
        }
    }

    @Test
    fun aPictureComesFromHttpsOrThisHost() {
        for (url in listOf("https://example.com", "HTTPS://example.com/a?b=c", "/wa/forms", "/st/x.png")) assertTrue(isFeedUrl(url), url)
        val refused = listOf(
            "", "https://", "http://example.com", "javascript:alert(1)", "data:text/html,x", "wa/forms",
            "//example.com", "/\\example.com", "\\\\example.com", "https://exa mple.com", "java\tscript:alert(1)",
        )
        for (url in refused) assertFalse(isFeedUrl(url), url)
    }

    @Test
    fun furtherLinksAreHeldToTheTitlesRuleAndKeptInOrder() {
        val links = listOf(FeedLink("Edit", "/wa/forms/gd.fd.acme.1/edit"), FeedLink("Watch", "https://example.com/w"))
        val entry = FeedEntry("a", "Title", links = links)
        assertNull(entry.problem())
        assertEquals(
            listOf(mapOf("label" to "Edit", "link" to "/wa/forms/gd.fd.acme.1/edit"), mapOf("label" to "Watch", "link" to "https://example.com/w")),
            entry.toJsonMap()["links"],
        )
        assertEquals(entry, FeedEntry.from(entry.toJsonMap()))
        // None given, none written.
        assertFalse("links" in FeedEntry("a", "Title").toJsonMap())
        // A link the title could not have, one with no label, and one too many each make the entry unsound.
        assertTrue("/docs/x.md" in FeedEntry("a", "Title", links = listOf(FeedLink("Doc", "/docs/x.md"))).problem().orEmpty())
        assertTrue("label" in FeedEntry("a", "Title", links = listOf(FeedLink(" ", "/wa/forms"))).problem().orEmpty())
        assertTrue("label" in FeedEntry.from(mapOf("id" to "a", "title" to "T", "links" to listOf(mapOf("link" to "/wa/forms"))))!!.problem().orEmpty())
        val many = List(FEED.maxLinks + 1) { FeedLink("L$it", "/wa/forms") }
        assertTrue("more than ${FEED.maxLinks}" in FeedEntry("a", "Title", links = many).problem().orEmpty())
        assertNull(FeedEntry("a", "Title", links = many.take(FEED.maxLinks)).problem())
    }
}
