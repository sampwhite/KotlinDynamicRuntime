package com.dynamicruntime.kdn.grantsdemo

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.content.ComponentImageDef
import com.dynamicruntime.common.content.componentImage
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.gedra.ClientJoin
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.home.HCARD
import com.dynamicruntime.common.home.homeCard
import com.dynamicruntime.common.site.MemberSites
import com.dynamicruntime.common.site.SiteDef
import com.dynamicruntime.common.site.SiteMember
import com.dynamicruntime.common.site.StaticSitePages
import com.dynamicruntime.common.uiblock.UIB
import com.dynamicruntime.common.uiblock.UiBlockSource
import com.dynamicruntime.common.uiblock.uiBlockOverlay
import com.dynamicruntime.common.user.PERSONA

/*
 * The grants demo's member site (issue #2007): the fund's applicants' own view of it, a few plain pages under `/cp/`
 * rather than the web application its staff and reviewers use. A visitor signs up or signs in by an emailed code, starts
 * an application, and follows their applications, all from pages that load `embed.js` and need no build step. The words
 * on them are the client's own copy, a fragment file its administrators can reword without code.
 *
 * Live where a deployment names it in `KDR_SITES`; the `reference` flavor does. The demo client must be on the node, as
 * the same flavor provisions it.
 */

/** The member site's names: the site, where its pages are, its copy, and how the home page points to it. */
@Suppress("ConstPropertyName")
object GrantsSite {
    /** The site's name, which its pages give (`data-kdr-site`) and `KDR_SITES` names. */
    const val name = "grants"

    /** The folder on the classpath holding the site's pages. */
    const val resourceDir = "grants-site"

    /**
     * The site's page a visitor signed in to the application in another client sees in place of each page (issue
     * #2023), in the site's look.
     */
    const val placeholderPage = "/elsewhere.html"

    /** The fragment file holding the words on the site's pages, which the client may reword. */
    const val copyFile = "grantsSite"

    /** The home page's card for a signed-out visitor, pointing to the site. */
    const val homeCard = "grantsSite"

    /** The grants demo's own home page's card (issue #2022), pointing its people to the site their applicants use. */
    const val clientHomeCard = "grantsSiteOwn"

    /** The public home page's card featuring the site (issue #2110), for a visitor signed in to `public`. */
    const val featureCard = "grantsSiteFeature"

    /** The picture on [featureCard]: the site's own riverbank. */
    const val featureImage = "kdr:riverbend"

    /** The images the site's cards show. */
    val images: List<ComponentImageDef> = listOf(componentImage(featureImage, "riverbend.svg"))

    /** Whether this deployment runs the site, by the names `KDR_SITES` gives. */
    fun isLive(cxt: KdrCxt): Boolean = name in MemberSites.liveNames(cxt.instanceConfig)

    /**
     * The site's address as copy links to it: `/cp/`, or `/cp/grants/` where the deployment names another site with pages
     * first (issue #2144). Copy writes the content root as `/cp`, whatever the deployment calls it.
     */
    fun address(cxt: KdrCxt): String = "/cp${MemberSites.pagesRootOf(cxt.instanceConfig, name).orEmpty()}/"

    /**
     * Whether a visitor signed in to `public` can get to the site (issue #2110): it is live, and the deployment offers
     * joining its client, which is their way in, since the site is not shown to them as they are.
     */
    fun isReachedByJoining(cxt: KdrCxt): Boolean = isLive(cxt) && ClientJoin.isOffered(cxt)
}

/**
 * The site, as kdn declares it. An applicant is an ordinary member of the client, as one who joins the demo as an
 * applicant is; its pages read the applicant's own forms and the workflow that starts one.
 */
fun grantsSite(): SiteDef = SiteDef(
    name = GrantsSite.name,
    client = GrantsDemo.client,
    description = "The Riverbend Community Fund's applicants: they apply for a grant, and follow their applications.",
    member = SiteMember(persona = PERSONA.member),
    publicCalls = listOf(
        "GET ${clientPath(GEP.workflowView, GrantsDemo.client)}",
        "POST ${clientPath(GEP.workflowSave, GrantsDemo.client)}",
        "GET ${clientPath(GEP.formDocs, GrantsDemo.client)}",
        "GET ${clientPath(GEP.formDoc, GrantsDemo.client)}",
        "GET ${clientPath(GEP.formDocStates, GrantsDemo.client)}",
    ),
    pages = StaticSitePages(GrantsSite.resourceDir),
    placeholderPage = GrantsSite.placeholderPage,
)

/**
 * The home page's card pointing a signed-out visitor to the grants site, at [address] (issue #2007). A choice of this
 * demo's, for a deployment that shows it off, rather than something every member site gets; kdn contributes it only where
 * the site is live.
 */
fun grantsSiteCard(origin: String, address: String): UiBlockSource = uiBlockOverlay(HCARD.block, origin = origin) {
    items(HCARD.cards) {
        homeCard(
            GrantsSite.homeCard, "A member site: the grants demo",
            "The grants demo's applicants have a site of their own, [Riverbend Community Fund grants]($address): a few plain " +
                "pages in the fund's words, where they sign up, apply for a grant, and follow their applications. It is " +
                "how a business's members would use this deployment from its own website, rather than through this " +
                "application, which is for its staff.",
            jumpLabel = "A member site",
            cfactExpression = "${CFACTS.anonymous},${CFACTS.app}",
            // Just after the invitation to register (an order of a twentieth of a step), which is what a visitor here is
            // most likely to want.
            displayOrder = UIB.orderStep * 3 / 40,
        )
    }
}

/**
 * The public home page's card featuring the site (issue #2110), for a visitor signed in to `public`, a guest among them,
 * who no longer sees [grantsSiteCard]. Its picture and its place above the walk-through's note make it the first thing
 * offered there. It sends them to the demo's Join page rather than to the site, which shows a person signed in to another
 * client only its placeholder; the home page joining lands them on has [grantsSiteClientCard]. Contributed only where
 * [GrantsSite.isReachedByJoining].
 *
 * Theme: #GUEST.
 */
fun grantsSiteFeatureCard(origin: String): UiBlockSource = uiBlockOverlay(HCARD.block, origin = origin) {
    items(HCARD.cards) {
        homeCard(
            GrantsSite.featureCard, "See an example website: the Riverbend Community Fund",
            """
            ![A river town drawn in flat colors: a garden, a mural, a shaded bench, and a repair café](img:${GrantsSite.featureImage})

            The grants demo comes with a website of its own, as a business using this deployment might have for its
            customers. People apply for a grant there, add a budget, and follow their application to a decision.

            The website is for the demo's own people, so **join the demo first**, as an applicant. The home page you
            land on links to the website.

            **[Join the grants demo](/wa/join/${GrantsDemo.client})**. If you have joined it already, the same page
            opens the demo for you.
            """.trimIndent(),
            jumpLabel = "An example website",
            cfactExpression = "${CFACTS.publicMember},${CFACTS.app}",
            // Where the signed-out visitor's card is, ahead of the assistant's.
            displayOrder = UIB.orderStep * 3 / 40,
        )
    }
}

/**
 * The grants demo's own home page's card pointing its people to the member site, at [address] (issue #2022): its staff
 * and reviewers, to see what an applicant sees, and an applicant who joined through the application, to find the fund's
 * own pages. An overlay for the demo's client alone, which kdn contributes, as it does [grantsSiteCard], only where the
 * site is live.
 */
fun grantsSiteClientCard(
    origin: String, address: String,
): UiBlockSource = uiBlockOverlay(HCARD.block, origin = origin, client = GrantsDemo.client) {
    items(HCARD.cards) {
        homeCard(
            GrantsSite.clientHomeCard, "The applicants' site",
            "The fund's applicants have a site of their own, [Riverbend Community Fund grants]($address), in the fund's " +
                "words: they sign up there, apply for a grant, and follow their applications to a decision. Open it to " +
                "see what they see.",
            jumpLabel = "The applicants' site",
            cfactExpression = CFACTS.app,
            displayOrder = UIB.orderStep * 3 / 40,
        )
    }
}
