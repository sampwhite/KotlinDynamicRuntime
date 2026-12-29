package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.site.CSITE
import com.dynamicruntime.common.site.SiteSignIn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A client's live member sites on its page (issue #2190): how they are read, and what is said of each. */
class ClientSitesTest {
    private fun site(address: String? = "/cp/staff/", shownToEveryone: Boolean = false, shownToCaller: Boolean? = true) =
        ClientSiteView("staff", "", address, SiteSignIn.existingUsers.name, shownToEveryone, shownToCaller)

    @Test
    fun theDefinitionListsThem() {
        val served = mapOf(
            CSITE.name to "staff", CSITE.description to "The staff's own.", CSITE.address to "/cp/staff/",
            CSITE.signIn to SiteSignIn.existingUsers.name, CSITE.shownToEveryone to false, CSITE.shownToCaller to false,
        )
        val elsewhere = mapOf(CSITE.name to "shop", CSITE.signIn to SiteSignIn.anyone.name, CSITE.shownToEveryone to false)
        val sites = parseClientDefinition(mapOf(CLD.memberSites to listOf(served, elsewhere, mapOf(CSITE.address to "/cp/")))).memberSites
        assertEquals(listOf("staff", "shop"), sites.map { it.name })
        assertEquals("/cp/staff/", sites[0].address)
        assertEquals(false, sites[0].shownToCaller)
        assertNull(sites[1].address)
        assertNull(sites[1].shownToCaller)
        // An answer with none, or from a server that does not say, has none.
        assertTrue(parseClientDefinition(emptyMap()).memberSites.isEmpty())
    }

    @Test
    fun whoSignsInIsSaidForEveryChoice() {
        fun text(signIn: String) = siteSignInText(ClientSiteView("a", "", null, signIn, shownToEveryone = false, shownToCaller = null))
        val said = SiteSignIn.entries.map { text(it.name) }
        assertEquals(SiteSignIn.entries.size, said.toSet().size)
        // None falls through to the choice's own name, which is what a choice this build does not know gets.
        assertTrue(SiteSignIn.entries.none { it.name in said })
        assertEquals("later", text("later"))
    }

    @Test
    fun whoSeesItAndWhetherTheReaderWould() {
        assertEquals("Anyone signed out, or signed in to this client.", siteShownToText(site()))
        assertEquals("Everyone, whichever client they are signed in to.", siteShownToText(site(shownToEveryone = true)))
        assertNull(sitePlaceholderNote(site()))
        assertTrue(sitePlaceholderNote(site(shownToCaller = false))!!.contains("signed in to another client"))
        // A site served elsewhere decides both itself.
        assertNull(siteShownToText(site(address = null, shownToCaller = null)))
        assertNull(sitePlaceholderNote(site(address = null, shownToCaller = null)))
    }
}
