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

external interface PageFeedProps : Props {
    /** The feed's name, and the most entries to draw. */
    var source: String
    var limit: Int

    /** What to say when the feed is empty; absent, an empty feed draws nothing. */
    var emptyText: String?

    /** The fence's copy, drawn above the feed once there is something to show. */
    var heading: String?

    /** The refresh generation the page's config was read at: the feed is read again when it changes ([useCardRead]). */
    var configAt: Int
    var copyLinks: (String) -> String
}

/**
 * A list a component supplies (issue #2093), as a `feed` fence draws it. A feed that cannot be read says so in its own
 * place, in front of any entries from an earlier read -- which may have been another caller's -- and the rest of the
 * page is drawn all the same.
 */
val PageFeed = FC<PageFeedProps> { props ->
    var entries by useState<List<FeedEntry>?>(null)
    var error by useState<DisplayError?>(null)
    // Only the latest read lands, so one overtaken by a session change never shows the earlier caller's list.
    val latest = useRef(0)
    val now = useRelativeClock()
    useEffect(props.configAt, props.source, props.limit) {
        val token = (latest.current ?: 0) + 1
        latest.current = token
        feedScope.launch {
            try {
                val query = queryString(mapOf(FEED.source to props.source, EP.limit to props.limit))
                val loaded = Http.getApi(FEED.path + query)[EP.items].toJsonListOfMaps().mapNotNull { FeedEntry.from(it) }
                if (latest.current != token) return@launch
                entries = loaded
                error = null
            } catch (e: Throwable) {
                if (latest.current == token) error = userFacingError(e)
            }
        }
    }
    val failed = error
    val shown = entries
    val empty = props.emptyText?.takeIf { it.isNotBlank() }
    if (failed == null && (shown == null || shown.isEmpty() && empty == null)) return@FC
    props.heading?.let { Markdown { source = it; linkResolver = props.copyLinks } }
    when {
        failed != null -> errorText("Couldn't load this list.", failed)
        shown.isNullOrEmpty() -> p { className = ClassName("type-hint"); +empty.orEmpty() }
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

/** One entry of a feed: its picture, its title (a link where it has one) and labels, its line, and its date. */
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
                a {
                    href = address
                    if (entry.link?.startsWith("/") == false) {
                        target = WindowTarget._blank
                        asDynamic()["rel"] = "noopener noreferrer"
                    }
                    +entry.title
                }
            }
            for (badge in entry.badges) span { className = ClassName("page-feed-badge"); +badge }
        }
        entry.subtitle?.let { p { className = ClassName("page-feed-subtitle"); +it } }
    }
    entry.date?.let { date ->
        div {
            className = ClassName("page-feed-date")
            if (isFeedDay(date)) +date else RelativeTime { iso = date; this.now = now }
        }
    }
}
