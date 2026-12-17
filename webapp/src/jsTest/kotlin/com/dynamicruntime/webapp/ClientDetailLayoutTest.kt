package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.ClientStatus
import com.dynamicruntime.common.gedra.GedraConfigOrigin
import com.dynamicruntime.common.home.PFRAG
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The client page's layout (issue #1397): its header, the definition's groups, and the Menu panel's filter. */
class ClientDetailLayoutTest {
    private fun row(
        sandboxOf: String? = null, hasSandbox: Boolean = false, staticHere: Boolean = false, sandboxOfName: String? = null,
    ) = ClientOverview(
        "acme", "Acme", ClientStatus.present.name, GedraConfigOrigin.stored.name, 1, 3, 5, 2, 4, true, emptyList(), 0, 0,
        sandboxOf = sandboxOf, hasSandbox = hasSandbox, publishedOnly = hasSandbox || sandboxOf != null, staticHere = staticHere,
        sandboxOfName = sandboxOfName,
    )

    private fun definition() = parseClientDefinition(
        mapOf(
            CLD.client to mapOf(CLD.clientId to "acme", CLD.name to "Acme", CLD.usageType to "production", CLD.audience to "customer"),
            CLD.present to true,
            CLD.traits to listOf(mapOf(CCT.traitId to "acmeSiteAudit")),
        ),
    )

    @Test
    fun formsAndDataSectionsAreWhatThePanelDraws() {
        // Issue #1891: the panel draws these, and its sub-links lead to them.
        assertEquals(
            listOf(
                FDSEC.traits to "Traits", FDSEC.listing to "Listing columns",
                FDSEC.workflows to "Workflows", FDSEC.formStates to "Form states",
            ),
            formsDataSections(workflowsShown = true, hasOverview = true),
        )
        // Traits and Listing columns on every client's page (issue #2102): no Form states without a row, and neither
        // Workflows nor Form states for a client this node does not run.
        assertEquals(
            listOf(FDSEC.traits to "Traits", FDSEC.listing to "Listing columns", FDSEC.workflows to "Workflows"),
            formsDataSections(workflowsShown = true, hasOverview = false),
        )
        assertEquals(
            listOf(FDSEC.traits to "Traits", FDSEC.listing to "Listing columns"),
            formsDataSections(workflowsShown = false, hasOverview = true),
        )
    }

    @Test
    fun traitsAndColumnsNotEditedHereAreListed() {
        // Issue #2102: what they are, a dash for none, and where they are changed.
        assertEquals("acmeSiteAudit", includedTraitsText(definition()))
        assertEquals("—", listingColumnsText(definition()))
        assertEquals("Changed in its sandbox.", formsDataReadOnlyNote(changedInSandbox = true, stored = true))
        assertEquals("Set in its code.", formsDataReadOnlyNote(changedInSandbox = false, stored = false))
        assertNull(formsDataReadOnlyNote(changedInSandbox = false, stored = true))
    }

    @Test
    fun theDefinitionIsGroupedAsItsEditorIs() {
        val groups = clientSummaryGroups("acme", row(), definition(), canSeeAllClients = true)
        assertEquals(listOf("About", "How it behaves", "Platform", runsGroupHeading), groups.map { it.heading })
        assertEquals(listOf(PFRAG.aboutNs, PFRAG.behaviorNs, PFRAG.platformNs, PFRAG.runsNs), groups.map { it.explanationNs })
        assertEquals(listOf("Client id", "Name", "Description"), groups[0].rows.map { it.first })
        assertEquals("customer", groups[2].rows.toMap()["Audience"])
        assertEquals("Configured", groups[3].rows.toMap()["Definition"])
        // The traits and listing columns are Forms and data's, never a row here (issue #2102).
        assertNull(groups[1].rows.toMap()["Traits"])
        assertNull(groups[1].rows.toMap()["Listing columns"])
        // With no definition (a client this node does not carry), only what the listing knows; an empty group goes.
        assertEquals(listOf("About", runsGroupHeading), clientSummaryGroups("acme", row(), null, canSeeAllClients = true).map { it.heading })
        assertEquals(listOf("About"), clientSummaryGroups("acme", null, null, canSeeAllClients = true).map { it.heading })
    }

    @Test
    fun theHeaderSaysWhatTheClientIsAndHowASaveTakesEffect() {
        assertEquals(listOf("Loaded"), clientStatusChips(row(), 0))
        assertEquals(listOf("Loaded, 2 issues forgiven", "Has a sandbox"), clientStatusChips(row(hasSandbox = true), 2))
        assertEquals(listOf("Loaded", "Sandbox of acme"), clientStatusChips(row(sandboxOf = "acme"), 0))
        // By its name where the row has one (issue #2153): a self-serve client's ID is generated.
        val named = row(sandboxOf = "free_bc1", sandboxOfName = "Book Club")
        assertEquals(listOf("Loaded", "Sandbox of Book Club"), clientStatusChips(named, 0))
        assertEquals(emptyList(), clientStatusChips(null, 0))

        fun line(row: ClientOverview?, defSandbox: Boolean = false) = clientSaveEffectLine(row, pageEditing("acme", row, defSandbox))
        assertEquals("Changes made here are live for the client's people at once.", line(row()))
        // A client with a sandbox is changed there (issue #1824), and its page leads there after the line.
        assertEquals(true, line(row(hasSandbox = true))!!.contains("changed in its sandbox"))
        assertEquals(true, line(row(sandboxOf = "acme"))!!.contains("acme's configuration"))
        assertEquals(true, line(row(sandboxOf = "free_bc1", sandboxOfName = "Book Club"))!!.contains("Book Club's configuration"))
        // A client that takes nothing stored here saves nothing from this page.
        assertNull(line(row(staticHere = true)))
    }

    @Test
    fun aClientWithASandboxIsChangedThereAndItsOwnPageChangesNothing() {
        // Issue #1824: seen from itself, a client with a sandbox is read-only, and its sandbox's page is where it changes.
        assertTrue(editedInSandbox(row(hasSandbox = true)))
        assertFalse(editedInSandbox(row()))
        assertFalse(editedInSandbox(row(sandboxOf = "acme")))
        assertFalse(editedInSandbox(row(hasSandbox = true, staticHere = true)))
        assertFalse(editedInSandbox(null))
        assertEquals(true, configEditLock(row(hasSandbox = true))?.contains("changed there"))
        assertNull(configEditLock(row()))
        assertNull(configEditLock(row(sandboxOf = "acme")))
        assertFalse(definitionEditable(row(hasSandbox = true)))
        // Before its row is read, a client whose definition asks for a sandbox is read-only already, and says why.
        pageEditing("acme", null, defSandbox = true).let {
            assertFalse(it.editable)
            assertTrue(it.changedInSandbox)
            assertEquals(true, clientSaveEffectLine(null, it)?.contains("changed in its sandbox"))
        }
        assertTrue(pageEditing("acme", null, defSandbox = false).editable)
        // Its workflows' parameters are its own, not its sandbox's, so they are still set on its own page.
        pageEditing("acme", row(hasSandbox = true), defSandbox = true).let {
            assertFalse(it.editable)
            assertTrue(it.paramsEditable)
        }
        // The sandbox's own page edits, as drafts.
        pageEditing("acme:sandbox", row(sandboxOf = "acme"), defSandbox = false).let {
            assertTrue(it.editable)
            assertTrue(it.savesDraft)
        }
    }

    @Test
    fun theBannerCountsWhatCouldBePublished() {
        fun config(name: String, published: Boolean) = ConfigSummaryView(name, 2, published, null, null, 0, publishedVersion = 1.takeIf { published })
        assertNull(unpublishedBannerText(row(), null))
        assertNull(unpublishedBannerText(row(), listOf(config("main", true))))
        assertEquals("1 configuration has unpublished changes.", unpublishedBannerText(row(), listOf(config("main", false), config("copy", true))))
        assertEquals("2 configurations have unpublished changes.", unpublishedBannerText(row(), listOf(config("main", false), config("copy", false))))
        // A client that takes nothing stored here has nothing to publish.
        assertNull(unpublishedBannerText(row(staticHere = true), listOf(config("main", false))))
    }

    @Test
    fun theMenuListsWhatTheClientsPeopleMayBeOffered() {
        fun item(id: String, parentId: String? = null, deploymentOnly: Boolean = false, stored: Boolean = false) =
            MenuItemView(id, parentId, id, id, null, null, stored = stored, deploymentOnly = deploymentOnly)
        val items = listOf(
            item("account"),
            item("profile", parentId = "account"),
            item("becomeUser", parentId = "account", deploymentOnly = true),
            item("operator", deploymentOnly = true),
            item("systemInfo", parentId = "operator", deploymentOnly = true),
            item("envReference", parentId = "operator", deploymentOnly = true, stored = true),
            item("users"),
        )
        // The deployment's own items go -- except one the client changed, which keeps its group with it.
        assertEquals(listOf("account", "profile", "operator", "envReference", "users"), menuItemsForPeople(items).map { it.itemId })
        assertEquals(emptyList(), menuItemsForPeople(emptyList()))

        assertEquals("Shipped as is", menuPanelSummary(0))
        assertEquals("1 item changed by this client", menuPanelSummary(1))
        assertEquals("3 items changed by this client", menuPanelSummary(3))
    }
}
