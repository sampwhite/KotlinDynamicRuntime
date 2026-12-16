package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.page.FEED
import com.dynamicruntime.common.page.FeedEntry
import com.dynamicruntime.common.page.PageFence
import com.dynamicruntime.common.util.toJsonListOfMaps
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import react.ChildrenBuilder
import react.FC
import react.Key
import react.Props
import react.dom.html.ReactHTML.a
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.h3
import react.dom.html.ReactHTML.img
import react.dom.html.ReactHTML.li
import react.dom.html.ReactHTML.p
import react.dom.html.ReactHTML.span
import react.dom.html.ReactHTML.ul
import react.useEffect
import react.useRef
import react.useState
import web.cssom.ClassName
import web.window.WindowTarget
import web.window._blank
import kotlin.time.Instant

/** Coroutine scope for reading page feeds. */
private val feedScope = MainScope()

/** The most entries [fence], a `feed` fence, draws: its `limit`, held to the range the checks hold it to. Pure. */
fun feedLimitOf(fence: PageFence): Int =
    ((fence.params[FEED.limit] as? Number)?.toInt() ?: FEED.defaultLimit).coerceIn(1, FEED.maxLimit)

/**
 * A feed's [entries] under their headings (issue #2093): the first [limit], each group where its first entry is and
 * holding every entry that names it, in the feed's order. Entries with no group are one too, under no heading (null).
 * Pure, covered under `jsNodeTest`.
 */
fun feedGroups(entries: List<FeedEntry>, limit: Int): List<Pair<String?, List<FeedEntry>>> =
    entries.take(limit).groupBy { it.group }.toList()

/** Whether an entry's [date] is a day alone, shown as it is, rather than a moment read in the client's time zone. Pure. */
fun isFeedDay(date: String): Boolean = 'T' !in date

/** Whether a feed's [link] leaves the application, and so opens in a new tab: any but a path on this host. Pure. */
fun feedLinkLeavesApp(link: String): Boolean = !link.startsWith("/")

/** A further link of an entry's as drawn: its [label], the [link] as the feed gave it, and the [address] the page writes. */
data class FeedFurtherLink(val label: String, val link: String, val address: String)

/**
 * The further links of [entry] to draw (issue #2115), in the feed's order: each with the address the page's copy links
 * resolve it to, and none that resolves to nothing. Pure, covered under `jsNodeTest`.
 */
fun feedFurtherLinks(entry: FeedEntry, copyLinks: (String) -> String): List<FeedFurtherLink> =
    entry.links.mapNotNull { link -> copyLinks(link.link).ifEmpty { null }?.let { FeedFurtherLink(link.label, link.link, it) } }

/**
 * What a feed's last read gave (issue #2093), and the user it was made as: its [entries], or the [error] that stands in
 * for them. A page that stays open through a switch of user still holds the earlier user's read, which is not the next
 * one's to see ([madeFor]).
 */
class FeedRead(val userId: String, val entries: List<FeedEntry>, val error: DisplayError?) {
    /** This read, when it was made as [userId]; null when it was somebody else's. Pure, covered under `jsNodeTest`. */
    fun madeFor(userId: String): FeedRead? = takeIf { it.userId == userId }
}

external interface PageFeedProps : Props {
    /** The feed's name, and the most entries to draw. */
    var source: String
    var limit: Int

    /** What to say when the feed is empty; absent, an empty feed draws nothing. */
    var emptyText: String?

    /** The fence's copy, drawn above the feed once there is something to show. */
    var heading: String?

    /** Who the page is drawn for: the feed is read again for another, and never shows one user what another was read. */
    var userId: String

    /** The refresh generation the page's config was read at: the feed is read again when it changes ([useCardRead]). */
    var configAt: Int
    var copyLinks: (String) -> String
}

/**
 * A list a component supplies (issue #2093), as a `feed` fence draws it. A feed that cannot be read says so in its own
 * place, instead of any entries an earlier read gave, and the rest of the page is drawn all the same.
 */
val PageFeed = FC<PageFeedProps> { props ->
    var read by useState<FeedRead?>(null)
    // Only the latest read lands: one overtaken by a refresh or a session change is dropped when it answers.
    val latest = useRef(0)
    val now = useRelativeClock()
    useEffect(props.configAt, props.userId, props.source, props.limit) {
        val token = (latest.current ?: 0) + 1
        latest.current = token
        val userId = props.userId
        feedScope.launch {
            val answer = try {
                val query = queryString(mapOf(FEED.source to props.source, EP.limit to props.limit))
                FeedRead(userId, Http.getApi(FEED.path + query)[EP.items].toJsonListOfMaps().mapNotNull { FeedEntry.from(it) }, null)
            } catch (e: Throwable) {
                FeedRead(userId, emptyList(), userFacingError(e))
            }
            if (latest.current == token) read = answer
        }
    }
    val current = read?.madeFor(props.userId) ?: return@FC
    val failed = current.error
    val shown = current.entries
    val empty = props.emptyText?.takeIf { it.isNotBlank() }
    if (failed == null && shown.isEmpty() && empty == null) return@FC
    props.heading?.let { Markdown { source = it; linkResolver = props.copyLinks } }
    when {
        failed != null -> errorText("Couldn't load this list.", failed)
        shown.isEmpty() -> p { className = ClassName("type-hint"); +empty.orEmpty() }
        else -> for ((group, members) in feedGroups(shown, props.limit)) {
            div {
                key = "group:${group.orEmpty()}".unsafeCast<Key>()
                className = ClassName("page-feed-group")
                group?.let { h3 { +it } }
                ul {
                    className = ClassName("page-feed")
                    for ((index, entry) in members.withIndex()) li {
                        key = "$index:${entry.id}".unsafeCast<Key>()
                        feedEntry(entry, now, props.copyLinks)
                    }
                }
            }
        }
    }
}

/** A link of a feed's, to [address] as the page writes [link]: one leaving the application opens in a new tab. */
private fun ChildrenBuilder.feedAnchor(link: String, address: String, text: String) {
    a {
        href = address
        if (feedLinkLeavesApp(link)) {
            target = WindowTarget._blank
            asDynamic()["rel"] = "noopener noreferrer"
        }
        +text
    }
}

/** One entry of a feed: its picture, its title (a link where it has one) and labels, its line, its further links, and its date. */
private fun ChildrenBuilder.feedEntry(entry: FeedEntry, now: Instant, copyLinks: (String) -> String) {
    entry.imageUrl?.let { address ->
        img {
            className = ClassName("page-feed-image")
            src = address
            // Decorative: the title beside it names the entry.
            alt = ""
            asDynamic()["loading"] = "lazy"
            // Another site's picture: it is not told which page drew it.
            asDynamic()["referrerPolicy"] = "no-referrer"
        }
    }
    div {
        className = ClassName("page-feed-body")
        div {
            className = ClassName("page-feed-title")
            val address = entry.link?.let(copyLinks)?.ifEmpty { null }
            if (address == null) {
                span { +entry.title }
            } else {
                feedAnchor(entry.link.orEmpty(), address, entry.title)
            }
            for (badge in entry.badges) span { className = ClassName("page-feed-badge"); +badge }
        }
        entry.subtitle?.let { p { className = ClassName("page-feed-subtitle"); +it } }
        // Its further links (issue #2115), in the order given.
        val further = feedFurtherLinks(entry, copyLinks)
        if (further.isNotEmpty()) {
            div {
                className = ClassName("page-feed-links")
                for (link in further) feedAnchor(link.link, link.address, link.label)
            }
        }
    }
    entry.date?.let { date ->
        div {
            className = ClassName("page-feed-date")
            if (isFeedDay(date)) +date else RelativeTime { iso = date; this.now = now }
        }
    }
}
