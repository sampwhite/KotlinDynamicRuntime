package com.dynamicruntime.common.content

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.LogGedra
import com.dynamicruntime.common.page.FEED
import com.dynamicruntime.common.page.FeedEntry
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.util.getReqStr
import com.dynamicruntime.common.util.toOptLong

/**
 * A list a component supplies for pages to draw (issue #2093), registered with `SchemaCollector.addFeedSource` and named
 * by a `feed` widget fence.
 *
 * **[entries] decides what its caller sees.** It is handed the context of whoever is signed in, of any client, and the
 * most entries wanted, and answers in the order they are drawn. Any signed-in caller may ask for any feed by name,
 * whether or not a page of theirs names it, so a feed that is one client's answers nobody else: an empty list.
 */
class PageFeedSource(
    /** The feed's name, under its component's owner root: `sample:siteVisits`. */
    val name: String,
    /** What the feed lists, for a reader of the code. */
    val description: String,
    val entries: (cxt: KdrCxt, limit: Int) -> List<FeedEntry>,
)

/**
 * The endpoint behind every page feed (issue #2093). An entry that is not sound ([FeedEntry.problem]) is left out and
 * logged, rather than failing the list it is in: what a feed passes on is often another service's.
 */
fun pageFeedSchema(cxt: KdrCxt): SchModule = schemaModule(cxt, FEED.namespace) {
    FeedEntry.defineInfoType(this)
    listEndpoint(
        FEED.path,
        "The entries of a page feed, a list a component supplies for pages to draw, as the caller sees it. Empty when " +
            "the feed has nothing for them.",
        outputRef = FeedEntry.infoTypeName,
        hasNumAvailable = false,
        inputFields = { field(FEED.source, "The feed's name, as a page's feed widget gives it.", required = true) },
    ) { c, request ->
        val name = request.getReqStr(FEED.source)
        val source = SchemaService.get(c).feedSources[name]
            ?: throw KdrException("There is no page feed named '$name'.", code = EXC.notFound)
        val limit = (request[EP.limit].toOptLong()?.toInt() ?: FEED.defaultLimit).coerceIn(1, FEED.maxLimit)
        source.entries(c, limit).filter { entry ->
            val problem = entry.problem()
            if (problem != null) LogGedra.warn(c) { "Page feed '$name' leaves out its entry '${entry.id}': $problem." }
            problem == null
        }.take(limit).map { it.toJsonMap() }
    }
}
