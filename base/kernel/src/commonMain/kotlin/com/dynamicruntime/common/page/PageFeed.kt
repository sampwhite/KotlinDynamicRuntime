package com.dynamicruntime.common.page

import com.dynamicruntime.common.schema.JsonMappable
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchTypesBuilder
import com.dynamicruntime.common.util.parseDateOrNull
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toOptStr

/**
 * The words of a page feed (issue #2093): a list a component supplies by name and a page draws with a `feed` widget
 * fence ([PageWidgets.feed]). Each name matches its value.
 */
@Suppress("ConstPropertyName")
object FEED {
    /** The endpoint that answers every feed, the one its [source] names, for whoever is signed in. */
    const val path = "/gedra/pageFeed"

    // The widget's parameters. [source] is the endpoint's too.
    const val source = "source"
    const val limit = "limit"
    const val emptyText = "emptyText"

    // An entry's fields ([FeedEntry]).
    const val id = "id"
    const val title = "title"
    const val subtitle = "subtitle"
    const val imageUrl = "imageUrl"
    const val date = "date"
    const val badges = "badges"
    const val link = "link"
    const val group = "group"
    const val links = "links"

    // A further link's fields ([FeedLink]); its address is a [link].
    const val label = "label"

    /** How many entries a fence that gives no [limit] draws, and the most one may ask for. */
    const val defaultLimit = 20
    const val maxLimit = 100

    /** The most further [links] an entry may carry (issue #2115), so a list stays a list. */
    const val maxLinks = 3

    /** Where a link of a feed's may lead on this host: the application's pages, and a member site's. */
    val linkRoots: List<String> = listOf("/wa/", "/cp/")

    /** The schema namespace of the endpoint and its entry type. */
    const val namespace = "kdr.feed"
}

/**
 * One entry of a page feed (issue #2093), in the one shape every feed has, so the app draws a component's list without
 * knowing what it is a list of. Only [id] and [title] are needed. [date] is a day (`2026-12-19`), shown as that day
 * everywhere, or a moment (`2026-12-19T17:00:00Z`), shown in the client's time zone. Entries sharing a [group] are drawn
 * under it as a heading. [link] is held to [isFeedLink], and [imageUrl] to [isFeedUrl]. [links] lead elsewhere than the
 * title, each held to [isFeedLink] too (issue #2115): an entry whose title leads to where a thing is may also lead to the
 * form behind it. An optional field given blank is one not given, since a service a feed passes on often says "none" that
 * way.
 */
data class FeedEntry(
    /** What the entry is of, unique in its feed. */
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val imageUrl: String? = null,
    val date: String? = null,
    /** Short labels drawn beside the title. */
    val badges: List<String> = emptyList(),
    /** Where the title leads. */
    val link: String? = null,
    val group: String? = null,
    /** Further links, drawn small under the subtitle in this order: [FEED.maxLinks] at most. */
    val links: List<FeedLink> = emptyList(),
) : JsonMappable {
    override fun toJsonMap(): Map<String, Any?> = linkedMapOf<String, Any?>(FEED.id to id, FEED.title to title).apply {
        subtitle.given()?.let { put(FEED.subtitle, it) }
        imageUrl.given()?.let { put(FEED.imageUrl, it) }
        date.given()?.let { put(FEED.date, it) }
        badges.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { put(FEED.badges, it) }
        link.given()?.let { put(FEED.link, it) }
        group.given()?.let { put(FEED.group, it) }
        links.takeIf { it.isNotEmpty() }?.let { put(FEED.links, it.map(FeedLink::toJsonMap)) }
    }

    /** What is wrong with this entry, or null: a blank [id] or [title], a [date] that is none, or an address a feed may not give. */
    fun problem(): String? = when {
        id.isBlank() -> "it has no ${FEED.id}"
        title.isBlank() -> "it has no ${FEED.title}"
        date.given()?.let { it.parseDateOrNull() == null } == true -> "its ${FEED.date}, '$date', is neither a day nor a moment"
        imageUrl.given()?.let { !isFeedUrl(it) } == true -> "its ${FEED.imageUrl}, '$imageUrl', is neither https nor a path on this host"
        link.given()?.let { !isFeedLink(it) } == true ->
            "its ${FEED.link}, '$link', is neither https nor a page under ${FEED.linkRoots.joinToString(" or ")}"
        links.size > FEED.maxLinks -> "it has ${links.size} ${FEED.links}, more than ${FEED.maxLinks}"
        else -> links.firstNotNullOfOrNull { it.problem() }
    }

    /** This optional field, or null for one given blank. */
    private fun String?.given(): String? = this?.takeIf { it.isNotBlank() }

    companion object {
        const val infoTypeName = "PageFeedEntry"

        /** An entry off the wire, or null for one with no id or title. */
        fun from(info: Map<String, Any?>): FeedEntry? {
            return FeedEntry(
                id = info[FEED.id].toOptStr() ?: return null,
                title = info[FEED.title].toOptStr() ?: return null,
                subtitle = info[FEED.subtitle].toOptStr(),
                imageUrl = info[FEED.imageUrl].toOptStr(),
                date = info[FEED.date].toOptStr(),
                badges = info[FEED.badges].toJsonListOfStrings(),
                link = info[FEED.link].toOptStr(),
                group = info[FEED.group].toOptStr(),
                links = info[FEED.links].toJsonListOfMaps().map(FeedLink::from),
            )
        }

        /** Defines [infoTypeName] on [builder], kept beside the serialization. */
        fun defineInfoType(builder: SchTypesBuilder) {
            builder.type(infoTypeName) {
                type = SCT.kObject
                property(FEED.id, "What the entry is of, unique in its feed.", required = true)
                property(FEED.title, "The entry's name.", required = true)
                property(FEED.subtitle, "A line under the title.")
                property(FEED.imageUrl, "A picture: an https address, or a path on this host.")
                property(FEED.date, "A day (yyyy-MM-dd), shown as that day, or a moment, shown in the client's time zone.")
                property(FEED.badges, "Short labels drawn beside the title.") {
                    type = SCT.array
                    items { type = SCT.string }
                }
                property(FEED.link, "Where the title leads: an https address, or a page here, under ${FEED.linkRoots.joinToString(" or ")}.")
                property(FEED.group, "The heading the entry is drawn under, with the others that share it.")
                property(FEED.links, "Further links, drawn small under the subtitle in order, ${FEED.maxLinks} at most.") {
                    type = SCT.array
                    items {
                        type = SCT.kObject
                        property(FEED.label, "What the link says.", required = true)
                        property(FEED.link, "Where it leads, held to the rule the title's ${FEED.link} is.", required = true)
                    }
                }
            }
        }
    }
}

/**
 * A link of a [FeedEntry]'s beside its title's (issue #2115): what it says, and where it leads, held to [isFeedLink] as the
 * title's is. A link with no [label], or a [link] a feed may not give, makes its entry unsound.
 */
data class FeedLink(val label: String, val link: String) : JsonMappable {
    override fun toJsonMap(): Map<String, Any?> = linkedMapOf(FEED.label to label, FEED.link to link)

    /** What is wrong with this link, or null. */
    fun problem(): String? = when {
        label.isBlank() -> "one of its links, to '$link', has no ${FEED.label}"
        !isFeedLink(link) -> "its link '$label', to '$link', is neither https nor a page under ${FEED.linkRoots.joinToString(" or ")}"
        else -> null
    }

    companion object {
        /** A link off the wire: a missing field reads as blank, which [problem] refuses. */
        fun from(info: Map<String, Any?>): FeedLink =
            FeedLink(info[FEED.label].toOptStr().orEmpty(), info[FEED.link].toOptStr().orEmpty())
    }
}

/**
 * Whether [url] is an address a feed may draw a picture from (issue #2093): `https`, or a path on this host. Feeds often pass on what another service says, so nothing that runs a script (`javascript:`), nothing
 * unencrypted, and no path a browser reads as another host (`//host`, and `/\host`, which it reads the same way).
 */
fun isFeedUrl(url: String): Boolean {
    if (url.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return false
    if (url.startsWith("/")) return !url.startsWith("//")
    return url.startsWith("https://", ignoreCase = true) && url.length > "https://".length
}

/**
 * Whether [url] is one a feed may send a reader to (issue #2093): an address [isFeedUrl] allows which, on this host, is a
 * page under one of [FEED.linkRoots]. Any other path is no page of the application's: the app reads one in copy as a file
 * of its source repository.
 */
fun isFeedLink(url: String): Boolean =
    isFeedUrl(url) && (!url.startsWith("/") || FEED.linkRoots.any { url.startsWith(it) })
