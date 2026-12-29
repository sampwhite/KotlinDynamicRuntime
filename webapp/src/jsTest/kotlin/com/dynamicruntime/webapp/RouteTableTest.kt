package com.dynamicruntime.webapp

import com.dynamicruntime.common.assistant.ASST
import com.dynamicruntime.common.gedra.workflow.WAGG
import com.dynamicruntime.common.home.ClientPages
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.uiblock.UiPages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The route table (issue #1125): each page's params written as a path, and the path read back as the same params --
 * what lets [routeParams] answer for a path what it answered for a hash, so no page had to change. Under Node there
 * is no app root, so an address here is what follows `/wa` in the browser.
 */
class RouteTableTest {
    /** The params [href] reads back as: [routeParamsOf] over its path, query and fragment. */
    private fun readBack(href: String): Map<String, String> {
        val fragment = href.substringAfter('#', "")
        val beforeFragment = href.substringBefore('#')
        return routeParamsOf(beforeFragment.substringBefore('?'), beforeFragment.substringAfter('?', ""), fragment)
    }

    private fun assertRoute(path: String, vararg params: Pair<String, String>) {
        assertEquals(path, routeHref(params.toList()), "written")
        assertEquals(params.toMap(), readBack(path), "read back")
    }

    @Test
    fun everyPageHasItsPathAndReadsBackAsItsParams() {
        assertRoute("/")
        assertRoute("/catalog", HP.page to HMENU.pageCatalog)
        assertRoute("/docs/code-guide", HP.page to HMENU.pageDocs, HP.doc to "code-guide")
        // A page document by its id (issue #1796).
        assertRoute("/page/siteVisits", HP.page to HMENU.pagePage, HP.pageId to "siteVisits")
        assertRoute("/login", HP.page to HMENU.pageLogin)
        assertRoute("/register", HP.page to HMENU.pageRegister)
        assertRoute("/claim", HP.page to HMENU.pageClaim)
        assertRoute("/guest", HP.page to HMENU.pageGuest)
        // From the login page, for a guest coming back (issue #2154).
        assertRoute("/guest?returning=1", HP.page to HMENU.pageGuest, HP.returning to "1")
        assertRoute("/profile", HP.page to HMENU.pageProfile)
        assertRoute("/users", HP.page to HMENU.pageUsers)
        assertRoute("/users/42", HP.page to HMENU.pageUsers, HP.user to "42")
        assertRoute("/users/new", HP.page to HMENU.pageUsers, HP.user to HP.newRecord)
        assertRoute("/clients/acme", HP.page to HMENU.pageClients, HP.client to "acme")
        assertRoute("/customers/acme", HP.page to HMENU.pageCustomers, HP.customer to "acme")
        assertRoute("/reports/audits", HP.page to HMENU.pageReports, HP.report to "audits")
        assertRoute("/forms", HP.page to HMENU.pageForms)
        assertRoute("/forms/new", HP.page to HMENU.pageNewForm)
        assertRoute("/forms/new-for-user", HP.page to pageCreateForUser)
        assertRoute("/forms/gd.fd.acme.a", HP.page to pageCoreDetailsEdit, HP.gedra to "gd.fd.acme.a")
        assertRoute("/forms/gd.fd.acme.a/edit", HP.page to pageCoreDetailsEdit, HP.gedra to "gd.fd.acme.a", HP.edit to "1")
        assertRoute("/forms/gd.fd.acme.a/raw", HP.page to pageEditForm, HP.gedra to "gd.fd.acme.a")
        assertRoute("/workflows", HP.page to HMENU.pageWorkflows)
        assertRoute("/workflows/review/forms", HP.page to pageWorkflowForms, WAGG.workflowId to "review")
        assertRoute("/join/confdemo", HP.page to HMENU.pageJoin, HP.client to "confdemo")
        assertRoute("/operator", HP.page to HMENU.pageOperator)
        assertRoute("/operator/boot-checks", HP.page to HMENU.pageBootChecks)
        assertRoute("/operator/cache", HP.page to HMENU.pageCacheState)
        assertRoute("/operator/tables", HP.page to HMENU.pageDbTables)
        assertRoute("/operator/env", HP.page to HMENU.pageEnv)
        assertRoute("/operator/system", HP.page to HMENU.pageSystemInfo)
        assertRoute("/operator/files", HP.page to HMENU.pageFileStore)
        assertRoute("/operator/fragments", HP.page to HMENU.pageFragmentsCheck)
        assertRoute("/operator/cfacts", HP.page to HMENU.pageCfacts)
        assertRoute("/operator/assistant", HP.page to ASST.operatorPage)
        assertRoute("/assistant", HP.page to ASST.page)
        assertRoute("/assistant?cv=c1", HP.page to ASST.page, HP.conversation to "c1")
        // A client's page names a panel to scroll to as its anchor (issue #1527).
        assertRoute("/clients/acme#client-publishing", HP.page to HMENU.pageClients, HP.client to "acme", HP.section to panelPublishing)
        assertRoute("/test/become-user", HP.page to HMENU.pageBecomeUser)
        assertRoute("/test/simulations", HP.page to HMENU.pageSimulations)
        assertRoute("/debug", HP.page to HMENU.pageDebug)
        assertRoute("/debug/state", HP.page to HMENU.pageDebug, debugToolParam to debugToolState)
    }

    /**
     * The pages an action may name (issue #1909), the guide's among them (issue #1869), by the names and paths they are
     * declared with.
     */
    @Test
    fun thePagesAnActionMayNameAreAtTheirAddresses() {
        for (page in UiPages.declared.filter { it.page != HMENU.pageHome }) assertRoute("/${page.path}", HP.page to page.page)
        // Home named as a page is written as no page. What names no page -- an address given as a name -- is put on Home's.
        assertEquals("/", routeHref(listOf(HP.page to HMENU.pageHome)))
        assertEquals("/", routeHref(listOf(HP.page to "/forms/new")).substringBefore('?'))
    }

    @Test
    fun everyPageTheRouterOpensByNameIsOneAnActionMayName() {
        // Issue #1909: the backend refuses an action naming a page it does not declare, so a page added to the router
        // alone would be one no menu could open, and one declared alone would open Home.
        val routed = pagesRoutedByName()
        // Open by name, but not from a menu: an invitation needs its token, joining a demo its client, and making a form
        // for someone else is reached from the forms list.
        val notNamed = setOf(HMENU.pageInvite, HMENU.pageJoin, pageCreateForUser)
        val declared = UiPages.declared.filter { it.page != HMENU.pageHome }
        assertEquals(routed.keys - notNamed, declared.map { it.page }.toSet())
        for (page in declared) assertEquals(page.path, routed[page.page], page.page)
        assertTrue(ClientPages.all.all { UiPages.forName(it.page) != null })
    }

    @Test
    fun refinementsRideTheQueryAndTheTokenTheFragment() {
        assertRoute(
            "/forms/gd.fd.acme.a/edit?task=review&from=forms",
            HP.page to pageCoreDetailsEdit, HP.gedra to "gd.fd.acme.a", HP.edit to "1", HP.task to "review", HP.from to "forms",
        )
        // A value that is not the path's own (`edit=0`) is a refinement of the view, not the edit mode.
        assertRoute("/forms/gd.fd.acme.a?edit=0", HP.page to pageCoreDetailsEdit, HP.gedra to "gd.fd.acme.a", HP.edit to "0")
        assertRoute("/invite#token=abc", HP.page to HMENU.pageInvite, HMENU.inviteTokenParam to "abc")
        // Any other key in the fragment is not a param.
        assertEquals(mapOf(HP.page to HMENU.pageDocs, HP.doc to "a"), readBack("/docs/a#u=1"))
    }

    @Test
    fun aDocumentsSectionIsItsAnchorAndNoOtherPageHasOne() {
        assertRoute("/docs/code-guide#naming", HP.page to HMENU.pageDocs, HP.doc to "code-guide", HP.section to "naming")
        // An anchor elsewhere is the browser's alone: a jump to one changes no param, so it tells no page.
        assertEquals(mapOf(HP.page to HMENU.pageForms), readBack("/forms#naming"))
        assertEquals(emptyMap(), readBack("#naming"))
        // A section written as a query param (before it was the anchor) still reads as one.
        assertEquals(mapOf(HP.section to "naming", HP.page to HMENU.pageDocs, HP.doc to "a"), readBack("/docs/a?section=naming"))
    }

    @Test
    fun aParamlessPageIsInferredAsTheRouterAlwaysInferredIt() {
        // The catalog's own writes leave the page out: an endpoint is the catalog's, a document the documents page's.
        assertEquals("/catalog?m=GET&p=%2Fkda%2Fhealth", routeHref(listOf(HP.method to "GET", HP.path to "/kda/health")))
        assertEquals("/docs/a", routeHref(listOf(HP.doc to "a")))
        // A page missing what its path needs, or one with no route, keeps home's path and says the page.
        assertRoute("/?page=editForm", HP.page to pageEditForm)
        assertRoute("/?page=elsewhere&x=1", HP.page to "elsewhere", "x" to "1")
    }

    @Test
    fun homeNamedAsAPageIsTheRootAddress() {
        // The menu's Home (issue #1730) names its page, and gets the address the mark at the left of the bar uses: home
        // has one address, not a second `/?page=home`.
        assertEquals(routeHref(emptyList()), routeHref(listOf(HP.page to HMENU.pageHome)))
        assertEquals("/?x=1", routeHref(listOf(HP.page to HMENU.pageHome, "x" to "1")))
    }

    @Test
    fun aPathSegmentIsEncodedAndKeepsAColon() {
        assertRoute("/clients/acme:sandbox", HP.page to HMENU.pageClients, HP.client to "acme:sandbox")
        assertRoute("/docs/a%2Fb%20c", HP.page to HMENU.pageDocs, HP.doc to "a/b c")
        // A malformed escape someone typed is read as written rather than thrown.
        assertEquals(mapOf(HP.page to HMENU.pageUsers, HP.user to "%zz"), readBack("/users/%zz"))
    }

    @Test
    fun aPathNoRouteMatchesIsNotFound() {
        assertEquals(mapOf(HP.page to pageNotFound), readBack("/nowhere"))
        assertEquals(mapOf(HP.page to pageNotFound), readBack("/forms/a/b/c"))
        // The query does not choose the page when the path has none.
        assertEquals(mapOf(HP.page to pageNotFound), readBack("/operator/nothing?page=forms"))
    }

    @Test
    fun anAddressFromBeforePathsIsRewrittenToItsPath() {
        assertEquals("/docs/a", legacyHashUrl("page=docs&doc=a"))
        assertEquals("/catalog?m=GET&p=%2Fkda%2Fhealth", legacyHashUrl("m=GET&p=%2Fkda%2Fhealth"))
        assertEquals("/docs/a", legacyHashUrl("doc=a"))
        assertEquals("/invite#token=abc", legacyHashUrl("page=invite&token=abc"))
        assertEquals("/operator/boot-checks?from=operator", legacyHashUrl("page=bootChecks&from=operator"))
        assertEquals("/docs/code-guide#naming", legacyHashUrl("page=docs&doc=code-guide&section=naming"))
        // An anchor, or a token alone, is not an old address.
        assertNull(legacyHashUrl("section-two"))
        assertNull(legacyHashUrl("token=abc"))
        assertNull(legacyHashUrl(""))
    }

    @Test
    fun homeNamingItsPageInTheQueryIsRewrittenToItsPath() {
        // The form the backend writes a page in (a simulation's start page), since it does not know the paths.
        assertEquals("/forms/new?from=forms", pageQueryUrl("/", "page=newForm&from=forms", ""))
        assertEquals("/clients/acme", pageQueryUrl("", "page=clients&c=acme", ""))
        assertEquals("/invite#token=abc", pageQueryUrl("/", "page=invite", "token=abc"))
        // Not home, no page, or a page with no path of its own: left as it is, which shows the page anyway.
        assertNull(pageQueryUrl("/forms", "page=users", ""))
        assertNull(pageQueryUrl("/", "q=x", ""))
        assertNull(pageQueryUrl("/", "page=elsewhere", ""))
        assertNull(pageQueryUrl("/", "page=editForm", ""))
    }
}
