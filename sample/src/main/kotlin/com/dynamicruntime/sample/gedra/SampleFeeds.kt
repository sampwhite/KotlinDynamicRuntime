package com.dynamicruntime.sample.gedra

import com.dynamicruntime.common.content.PageFeedSource
import com.dynamicruntime.common.page.FeedEntry
import com.dynamicruntime.common.page.FeedLink
import com.dynamicruntime.common.util.addDays
import com.dynamicruntime.common.util.formatDayPart

/**
 * Acme's planned site visits (issue #2093), the worked example of a list a component puts on a page: made up, dated from
 * today so they are always ahead, and acme's alone. Any signed-in caller may ask for a feed, so one that is a client's
 * answers everybody else with an empty list.
 */
fun plannedVisitsFeed(): PageFeedSource = PageFeedSource(
    SF.plannedVisits, "Acme's planned site visits, for its site-visits page.",
) { cxt, _ ->
    if (cxt.client != SC.acme) return@PageFeedSource emptyList()
    fun inDays(days: Int): String = cxt.now().addDays(days).formatDayPart()
    listOf(
        FeedEntry("north-yard", "North Yard", "Roof and drainage", date = inDays(2), badges = listOf("Audit"), group = "Soon"),
        FeedEntry("river-plant", "River Plant", "Follow-up on the loading dock", date = inDays(5), group = "Soon"),
        // Its title leads to the forms, and a further link to a new one (issue #2115): another page, since a link to the
        // page the feed is drawn on would take its reader nowhere.
        FeedEntry(
            "hill-depot", "Hill Depot", "First visit", date = inDays(16), link = "/wa/forms", badges = listOf("New site"),
            group = "Later", links = listOf(FeedLink("New form", "/wa/forms/new")),
        ),
    )
}
