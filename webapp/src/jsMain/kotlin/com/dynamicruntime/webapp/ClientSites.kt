package com.dynamicruntime.webapp

import com.dynamicruntime.common.home.PFRAG
import com.dynamicruntime.common.site.CSITE
import com.dynamicruntime.common.site.SiteSignIn
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toOptStr
import react.ChildrenBuilder
import react.Key
import react.dom.html.ReactHTML.a
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.h4
import react.dom.html.ReactHTML.p
import react.dom.html.ReactHTML.span
import web.cssom.ClassName

/*
 * A client's live member sites on its page (issue #2190), in the Definition panel's Websites group: what each is, where
 * it is, and who may use it. They are the client's own websites, apart from the application, which the page elsewhere
 * calls "this site" (`SiteLinkPreview.kt`), so here they are always "websites" or a site by name. Read only, since which
 * are live is the deployment's setting.
 */

/** One of a client's live member sites, as the definition's read answers it ([CSITE]). */
class ClientSiteView(
    val name: String,
    val description: String,
    /** Where the node serves its pages, or null when they are served elsewhere. */
    val address: String?,
    /** A [SiteSignIn] name. */
    val signIn: String,
    val shownToEveryone: Boolean,
    /** Whether the caller, as they are signed in now, is shown its pages; null when the site decides that itself. */
    val shownToCaller: Boolean?,
)

/** The sites as the definition's read answers them; one with no name is left out. Pure. */
fun clientSitesFrom(raw: Any?): List<ClientSiteView> = raw.toJsonListOfMaps().mapNotNull { m ->
    ClientSiteView(
        name = m[CSITE.name].toOptStr()?.ifBlank { null } ?: return@mapNotNull null,
        description = m[CSITE.description].toOptStr().orEmpty(),
        address = m[CSITE.address].toOptStr()?.ifBlank { null },
        signIn = m[CSITE.signIn].toOptStr().orEmpty(),
        shownToEveryone = m[CSITE.shownToEveryone] == true,
        shownToCaller = m[CSITE.shownToCaller] as? Boolean,
    )
}

/** Who signs in through [site], in words. Pure. */
fun siteSignInText(site: ClientSiteView): String = when (site.signIn) {
    SiteSignIn.anyone.name -> "Anyone. Somebody new registers there, and joins this client."
    SiteSignIn.existingUsers.name -> "Only people who already have a user in this client."
    SiteSignIn.nobody.name -> "Nobody. Its pages only show things."
    // A choice this build does not know, from a newer server.
    else -> site.signIn.ifEmpty { "—" }
}

/** Who is shown [site]'s pages, in words, or null for a site served elsewhere, which decides that itself. Pure. */
fun siteShownToText(site: ClientSiteView): String? = when {
    site.address == null -> null
    site.shownToEveryone -> "Everyone, whichever client they are signed in to."
    else -> "Anyone signed out, or signed in to this client."
}

/**
 * What a caller who would not be shown [site]'s pages is told before following its link: they are signed in to another
 * client, so they would get its placeholder. Null when they would be shown them, or the site decides itself. Pure.
 */
fun sitePlaceholderNote(site: ClientSiteView): String? =
    if (site.address == null || site.shownToCaller != false) null else
        "You are signed in to another client, so this website shows you a page saying so, until you switch to a user in " +
            "this client or sign out."

/** The Websites group: nothing at all for a client with no live site. */
internal fun ChildrenBuilder.clientSitesGroup(sites: List<ClientSiteView>, pageCopy: Copy) {
    if (sites.isEmpty()) return
    div {
        key = "websites".unsafeCast<Key>()
        className = ClassName("client-def-group client-sites")
        WhatIsThis {
            heading = "Websites"
            headingLevel = 3
            text = pageCopy.explanation(PFRAG.websitesNs)
        }
        p {
            className = ClassName("subtitle")
            +"Which websites are live is set by the deployment, so nothing on this page changes them."
        }
        for (site in sites) {
            div {
                key = site.name.unsafeCast<Key>()
                className = ClassName("client-site")
                h4 { +site.name }
                if (site.description.isNotEmpty()) readOnlyField("Description", site.description)
                siteAddressRow(site.address)
                readOnlyField("Who signs in", siteSignInText(site))
                siteShownToText(site)?.let { readOnlyField("Who sees it", it) }
                sitePlaceholderNote(site)?.let {
                    p {
                        className = ClassName("heads-up")
                        +it
                    }
                }
            }
        }
    }
}

/** The address as a link marked as leaving the application, as the menu's are, or that it is served elsewhere. */
private fun ChildrenBuilder.siteAddressRow(address: String?) {
    if (address == null) {
        readOnlyField("Address", "Its pages are served elsewhere, not by this server.")
        return
    }
    div {
        className = ClassName("row")
        span {
            className = ClassName("field-label")
            +"Address"
        }
        a {
            className = ClassName("wf-cell-link")
            asDynamic()["aria-label"] = "$address (leaves this app)"
            href = address
            +address
            span {
                className = ClassName("app-menu-external")
                asDynamic()["aria-hidden"] = true
                +" ↗"
            }
        }
    }
}
