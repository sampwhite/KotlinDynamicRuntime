package com.dynamicruntime.kdn

import com.dynamicruntime.common.content.PageFeedSource
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.page.FEED
import com.dynamicruntime.common.page.FeedEntry
import com.dynamicruntime.common.page.FeedLink
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.user.TestUser
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** Page feeds (issue #2093): lists a component registers, answered by one endpoint as each caller sees them. */
class PageFeedEndpointTest : StringSpec({
    fun component(vararg feeds: PageFeedSource) = object : ComponentDefinition {
        override val providerName = "feedTest"
        override val ownerRoot = "feedtest"
        override fun addSchema(cxt: KdrCxt, collector: SchemaCollector) = feeds.forEach { collector.addFeedSource(it) }
    }

    val mine = PageFeedSource("feedtest:mine", "One entry, naming its caller.") { cxt, _ ->
        listOf(FeedEntry("me", "User ${cxt.userProfile.userId}", badges = listOf("You")))
    }
    val many = PageFeedSource("feedtest:many", "More than is ever asked for, whatever the limit.") { _, _ ->
        (1..150).map { FeedEntry("e$it", "Entry $it") }
    }
    val mixed = PageFeedSource("feedtest:mixed", "Sound entries among unsound ones.") { _, _ ->
        listOf(
            FeedEntry("script", "Bad link", link = "javascript:alert(1)"),
            FeedEntry("good", "Good", link = "https://example.com/good", date = "2026-12-19"),
            FeedEntry("host", "Another host", imageUrl = "//example.com/x.png"),
            // Further links (issue #2115): one with no label, and one to a repository file, make their entries unsound.
            FeedEntry("unlabeled", "No label", links = listOf(FeedLink(" ", "/wa/forms"))),
            FeedEntry("linked", "Linked", links = listOf(FeedLink("Edit", "/wa/forms"))),
            FeedEntry("doc", "Doc link", links = listOf(FeedLink("Read", "/wa/forms"), FeedLink("Doc", "/docs/x.md"))),
        )
    }
    val cxt = Startup.mkTestBootCxt("pageFeeds", "pageFeedsTest", additionalComponents = listOf(component(mine, many, mixed)))
    val ada = TestUser.create(cxt, "ada@feeds2093.test")
    val bob = TestUser.create(cxt, "bob@feeds2093.test")

    fun feed(user: TestUser, name: String, limit: Int? = null) =
        user.getItems(FEED.path, mapOf(FEED.source to name) + (limit?.let { mapOf(EP.limit to it) } ?: emptyMap()))

    "a feed answers as its source sees the caller" {
        feed(ada, "feedtest:mine") shouldBe listOf(mapOf("id" to "me", "title" to "User ${ada.userId}", "badges" to listOf("You")))
        feed(bob, "feedtest:mine").single()[FEED.title] shouldBe "User ${bob.userId}"
    }

    "a feed is held to the limit asked for, and to the most one may ask for" {
        feed(ada, "feedtest:many", 3).map { it[FEED.id] } shouldBe listOf("e1", "e2", "e3")
        feed(ada, "feedtest:many", 5000).size shouldBe FEED.maxLimit
    }

    "an unsound entry is left out, and the rest of the feed still answers" {
        val sound = feed(ada, "feedtest:mixed")
        sound.map { it[FEED.id] } shouldBe listOf("good", "linked")
        sound.last()[FEED.links] shouldBe listOf(mapOf(FEED.label to "Edit", FEED.link to "/wa/forms"))
    }

    "a feed nothing supplies is not found, and a caller who is not signed in is refused" {
        ada.client.sendJsonGetRequest(FEED.path, mapOf(FEED.source to "feedtest:none"))[EP.status] shouldBe EXC.notFound
        TestHttpClient(cxt.instanceConfig).sendJsonGetRequest(FEED.path, mapOf(FEED.source to "feedtest:mine"))[EP.status] shouldBe
            EXC.authNeeded
    }

    "the boot refuses two feeds of one name, and a name outside the component's own root" {
        shouldThrow<KdrException> { Startup.mkTestBootCxt("feedsTwice", "feedsTwice", additionalComponents = listOf(component(mine, mine))) }
            .message.orEmpty() shouldContain "Two page feeds are registered under 'feedtest:mine'"
        val bare = PageFeedSource("mine", "No root.") { _, _ -> emptyList() }
        shouldThrow<KdrException> { Startup.mkTestBootCxt("feedsBare", "feedsBare", additionalComponents = listOf(component(bare))) }
            .message.orEmpty() shouldContain "registers the page feed 'mine'"
    }
})
