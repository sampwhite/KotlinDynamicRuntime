package com.dynamicruntime.webapp

import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ACEP
import com.dynamicruntime.common.gedra.PLAN
import com.dynamicruntime.common.gedra.PlanUsage
import com.dynamicruntime.common.gedra.QUOTA
import com.dynamicruntime.common.gedra.QuotaMeasure
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.CFEP
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.COV
import com.dynamicruntime.common.gedra.CPY
import com.dynamicruntime.common.gedra.EDM
import com.dynamicruntime.common.gedra.MNU
import com.dynamicruntime.common.gedra.sandboxOf
import com.dynamicruntime.common.gedra.GCI
import com.dynamicruntime.common.gedra.UF
import com.dynamicruntime.common.gedra.ClientPresentationFields
import com.dynamicruntime.common.gedra.ClientStatus
import com.dynamicruntime.common.gedra.GedraConfigOrigin
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.uiblock.UIB
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.user.USF
import com.dynamicruntime.common.util.humanizeFieldName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull

/** The Clients page's pure half (issue #905): reading the overview's rows, and how each fact reads in the table. */
class ClientsPageTest {
    @Test
    fun theOverviewParsesAndDropsWhatIsNotAClient() {
        val parsed = parseClientOverview(
            listOf(
                mapOf(
                    CLD.clientId to "acme", CLD.name to "Acme", CLD.status to ClientStatus.present.name,
                    CLD.origin to GedraConfigOrigin.source.name, CLD.storedConfigs to 1, CLD.forms to 3, CLD.users to 5,
                    CLD.unclaimedUsers to 2, CLD.workflowCount to 4, CLD.hasCoreDetails to true,
                    CLD.issues to listOf(mapOf(GCI.message to "m", GCI.degradedTo to "d"), mapOf(GCI.degradedTo to "no message")),
                    CLD.copyOverrides to 5, CLD.blockOverrides to 4,
                ),
                // Keys missing: defaults, not a dropped row.
                mapOf(CLD.clientId to "bare"),
                // No id: not a client.
                mapOf(CLD.name to "stray"),
            ),
        )
        assertEquals(listOf("acme", "bare"), parsed.map { it.clientId })
        val acme = parsed[0]
        assertEquals(listOf(1, 3, 5, 2, 4), listOf(acme.storedConfigs, acme.forms, acme.users, acme.unclaimedUsers, acme.workflowCount))
        assertEquals(true, acme.hasCoreDetails)
        // The messages, so the listing can say what was forgiven; an issue with none is not a message.
        assertEquals(listOf("m"), acme.issues)
        assertEquals(5 to 4, acme.copyOverrides to acme.blockOverrides)
        val bare = parsed[1]
        assertEquals("", bare.name)
        assertEquals(0, bare.forms + bare.users + bare.issues.size)
        assertEquals(false, bare.hasCoreDetails)
    }

    @Test
    fun aClientsLoadReadsAsLoadedOrAsWhyNot() {
        assertEquals("Loaded", clientLoadText(ClientStatus.present.name, 0))
        assertEquals("Loaded, 1 issue forgiven", clientLoadText(ClientStatus.present.name, 1))
        assertEquals("Loaded, 2 issues forgiven", clientLoadText(ClientStatus.present.name, 2))
        assertEquals("Not enabled here", clientLoadText(ClientStatus.notEnabled.name, 0))
        // A warning (issue #1948) was kept, not forgiven, and is counted apart.
        assertEquals("Loaded, 1 warning", clientLoadText(ClientStatus.present.name, 1, warningCount = 1))
        assertEquals("Loaded, 1 issue forgiven, 2 warnings", clientLoadText(ClientStatus.present.name, 3, warningCount = 2))
        assertEquals("Dropped by a check \u2014 1 issue", clientLoadText(ClientStatus.dropped.name, 1))
        assertEquals("Configuration only", clientLoadText(ClientStatus.storedOnly.name, 0))
        // A status this build does not know still says something.
        assertEquals("odd", clientLoadText("odd", 0))
    }

    @Test
    fun aClientsPlanReadsAsItsNameAndHowMuchOfEachMeasureItHolds() {
        // Issue #1109: the plan's name, then each measure it limits.
        val free = PlanUsage(PLAN.free, listOf(QuotaMeasure(QUOTA.forms, 12, 100), QuotaMeasure(QUOTA.workflows, 3, 4)))
        assertEquals("Free: 12 of 100 forms, 3 of 4 workflows", planUsageText(free))
        assertEquals("Unlimited", planUsageText(PlanUsage(PLAN.unlimited, emptyList())))
        // Issue #1837: megabytes of files read as such, not by the measure's name.
        assertEquals("Free: 40 of 500 MB of files", planUsageText(PlanUsage(PLAN.free, listOf(QuotaMeasure(QUOTA.fileMegabytes, 40, 500)))))
        val row = parseClientOverview(listOf(mapOf(CLD.clientId to "free_x", CLD.planUsage to free.toInfo()))).single()
        assertEquals(free, row.planUsage)
        assertEquals("Free: 12 of 100 forms, 3 of 4 workflows", clientSummaryRows("free_x", row, null, canSeeAllClients = true).toMap()["Plan"])
        // A client on no plan has no such row.
        assertEquals(null, parseClientOverview(listOf(mapOf(CLD.clientId to "plain"))).single().planUsage)
    }

    @Test
    fun aDefinitionsOriginCountsOverlaysButNeverItself() {
        assertEquals("Code", clientOriginText(GedraConfigOrigin.source.name, 0))
        assertEquals("Code + 2 configured", clientOriginText(GedraConfigOrigin.source.name, 2))
        // A configured definition's own config is among the loaded ones, so one is just "Configured".
        assertEquals("Configured", clientOriginText(GedraConfigOrigin.stored.name, 1))
        assertEquals("Configured", clientOriginText(GedraConfigOrigin.stored.name, 0))
        assertEquals("Configured (3 configs)", clientOriginText(GedraConfigOrigin.stored.name, 3))
    }

    @Test
    fun theCountsLeadToTheListingsBehindThem() {
        // Across clients the link chooses the client; a scoped administrator's listing is their own already.
        assertEquals("/forms?${EI.client}=acme", clientFormsHref("acme", acrossClients = true))
        assertEquals("/forms", clientFormsHref("acme", acrossClients = false))
        assertEquals("/users?${USF.client}=acme", clientUsersHref("acme", acrossClients = true))
        assertEquals("/users", clientUsersHref("acme", acrossClients = false))
    }

    @Test
    fun aClientsOwnPageIsOneAddress() {
        assertEquals("/clients/acme", clientDetailHref("acme"))
        // A sandbox's id holds a colon, which an address value must carry encoded.
        assertEquals("/clients/acme:sandbox", clientDetailHref("acme:sandbox"))
        assertEquals(clientDetailHref("acme"), clientOverridesHref("acme"))
        // At a panel: from a client's publishing panel to its sandbox's, and back.
        assertEquals("/clients/acme:sandbox#client-publishing", clientDetailHref("acme:sandbox", panelPublishing))
        assertEquals(
            listOf(HP.page to HMENU.pageClients, HP.client to "acme", HP.section to panelPublishing),
            clientDetailRoute("acme", panelPublishing),
        )
    }

    @Test
    fun aUsersFormsLinkNamesTheUserByIdAndAClientOnlyWhenOneIsChosen() {
        // By id: an address names a person, whose default user need not be the row the link is on.
        assertEquals("/forms?${EI.user}=42", userFormsHref(42L, surfaceClient = null))
        // With a client chosen the listing is drawn on that client's surface.
        assertEquals("/forms?${EI.user}=42&${EI.client}=globex", userFormsHref(42L, "globex"))
        // The page keeps both keys when it loads: the client chosen, the user within it.
        val search = formsInitialSearch(mapOf(HP.page to HMENU.pageForms, EI.user to "42", EI.client to "globex"), seeAllClients = true)
        assertEquals(mapOf(EI.user to "42", EI.client to "globex"), search)
    }

    @Test
    fun anAdministratorOfOneClientOpensItInPlace() {
        fun open(named: String?, manages: Boolean = true, across: Boolean = false, own: String = "acme") =
            clientsOpenId(named, manages, across, own)
        // No client named: the one client they have, where the listing was a table of one row.
        assertEquals("acme", open(null))
        // A sandbox is its user's one client too.
        assertEquals("acme:sandbox", open(null, own = "acme:sandbox"))
        // A client the address names is the one shown, whoever asks: the endpoint says whether they may see it.
        assertEquals("globex", open("globex"))
        assertEquals("globex", open("globex", across = true))
        // Across clients there is a listing to show.
        assertEquals(null, open(null, across = true, own = "hub"))
        // A public self-administrator administers only their own users: the listing's refusal is what they are shown.
        assertEquals(null, open(null, own = CL.public))
        assertEquals("hub", open(null, own = CL.hub))
        // Nobody who may not administer, and nothing before the shell has said who is asking.
        assertEquals(null, open(null, manages = false))
        assertEquals(null, clientsOpenId(null, canManageUsers = false, canSeeAllClients = false, ownClient = ""))
    }

    @Test
    fun aClientOpenInPlaceIsTheOneShownWithNoneNamed() {
        fun inPlace(openId: String?, across: Boolean = false, own: String = "acme") =
            clientOpenInPlace(openId, canManageUsers = true, canSeeAllClients = across, ownClient = own)
        assertEquals(true, inPlace("acme"))
        // Another client's address, which the endpoint will refuse them, is not their page.
        assertEquals(false, inPlace("globex"))
        // Across clients nothing is in place: there is a listing behind every detail, their own client's included.
        assertEquals(false, inPlace("hub", across = true, own = "hub"))
        assertEquals(false, inPlace(null))
    }

    @Test
    fun aDetailOpenInPlaceOffersNoWayBackToItself() {
        // The listing is behind every detail but the one open in place, where it would open this page again.
        assertEquals(true, clientBackOffered(inPlace = false, from = null))
        assertEquals(false, clientBackOffered(inPlace = true, from = null))
        assertEquals(false, clientBackOffered(inPlace = true, from = HMENU.pageClients))
        // A listing the page was opened from is still somewhere to go; an unknown one is not a listing.
        assertEquals(true, clientBackOffered(inPlace = true, from = HMENU.pageUsers))
        assertEquals(false, clientBackOffered(inPlace = true, from = "nowhere"))
    }

    @Test
    fun theSummarysCountsLeadToTheListingsBehindThem() {
        fun row(status: ClientStatus) = parseClientOverview(
            listOf(mapOf(CLD.clientId to "acme", CLD.name to "Acme", CLD.status to status.name, CLD.forms to 3, CLD.users to 5)),
        ).single()
        val present = row(ClientStatus.present)
        // As the listing's counts do: bare for the client's own administrator, the client chosen across clients.
        assertEquals(clientFormsHref("acme", acrossClients = false), clientSummaryHref(summaryFormsRow, present, acrossClients = false))
        assertEquals(clientUsersHref("acme", acrossClients = false), clientSummaryHref(summaryUsersRow, present, acrossClients = false))
        assertEquals(clientFormsHref("acme", acrossClients = true), clientSummaryHref(summaryFormsRow, present, acrossClients = true))
        // Every other row is a fact, and so are the counts of a client this node does not carry.
        assertEquals(null, clientSummaryHref("Workflows", present, acrossClients = true))
        val absent = ClientStatus.entries.first { it != ClientStatus.present }
        assertEquals(null, clientSummaryHref(summaryFormsRow, row(absent), acrossClients = true))
        assertEquals(null, clientSummaryHref(summaryFormsRow, null, acrossClients = true))
        // The header draws them as its links (issue #1397), with Reports after them, and the summary no longer does.
        val links = clientHeaderLinks(present, acrossClients = false, clientId = "acme")
        assertEquals(listOf("3 forms", "5 users", "Reports"), links.map { it.text })
        assertEquals(clientFormsHref("acme", acrossClients = false), links[0].href)
        assertEquals(reportsHref(null), links[2].href)
        assertEquals(reportsHref("acme"), clientHeaderLinks(present, acrossClients = true, clientId = "acme")[2].href)
        val labels = clientSummaryRows("acme", present, null, canSeeAllClients = false).map { it.first }
        assertEquals(false, summaryFormsRow in labels || summaryUsersRow in labels)
        // A client this node does not carry has its counts as text, and no reports to run.
        assertEquals(listOf("3 forms", "5 users"), clientHeaderLinks(row(absent), acrossClients = true, clientId = "acme").map { it.text })
        assertEquals(listOf(null, null), clientHeaderLinks(row(absent), acrossClients = true, clientId = "acme").map { it.href })
        assertEquals(emptyList(), clientHeaderLinks(null, acrossClients = true, clientId = "acme"))
    }

    @Test
    fun aClientOpenInPlaceHasTwoAddresses() {
        val named = mapOf(HP.page to HMENU.pageClients, HP.client to "acme")
        val bare = mapOf(HP.page to HMENU.pageClients)
        // Named, it is that client's page for anyone.
        assertEquals(true, staysOnClientPage(named, "acme", inPlace = false))
        assertEquals(false, staysOnClientPage(named, "globex", inPlace = false))
        // With none named it is the listing -- except for the caller whose one client the page opens in place.
        assertEquals(false, staysOnClientPage(bare, "acme", inPlace = false))
        assertEquals(true, staysOnClientPage(bare, "acme", inPlace = true))
        // In place or not, another client or another page is somewhere else.
        assertEquals(false, staysOnClientPage(mapOf(HP.page to HMENU.pageClients, HP.client to "globex"), "acme", inPlace = true))
        assertEquals(false, staysOnClientPage(mapOf(HP.page to HMENU.pageUsers), "acme", inPlace = true))
    }

    @Test
    fun aFormsLinkChoosesOnlyAClientThisNodeCarries() {
        val carried = setOf("hub", "acme", "globex")
        assertEquals("globex", userFormsSurface("globex", carried))
        // A user whose client is not carried here has no surface to draw; the link lists their forms without one.
        assertEquals(null, userFormsSurface("retired", carried))
        // A client-scoped administrator is told of no clients, and their listing is their own already.
        assertEquals(null, userFormsSurface("acme", emptySet()))
        // A row with no client (never the case for a stored user) chooses none.
        assertEquals(null, userFormsSurface("", carried))
    }

    private fun acmeDefinition() = parseClientDefinition(
        mapOf(
            CLD.client to mapOf(
                CLD.clientId to "acme", CLD.name to "Acme", CLD.usageType to "production", CLD.audience to "customer",
                CLD.enabledEnvironments to listOf("local", "unit"), CLD.domainPrefix to "acme", CLD.staticConfig to false,
                CLD.userLabels to listOf("reviewer"),
            ),
            CLD.present to true,
            CLD.issues to listOf(mapOf(GCI.message to "Bad thing.", GCI.degradedTo to "Dropped it.", GCI.origin to "stored")),
            CLD.traits to listOf(mapOf(CCT.traitId to "acmeSiteAudit"), mapOf(CCT.typeName to "no id")),
            CLD.usages to listOf(mapOf(UF.label to "Auditor"), mapOf(UF.label to "Year")),
            CLD.workflows to listOf("reviewForm", "auditReview"),
        ),
    )

    @Test
    fun aWarningSaysSo() {
        // Issue #1948: a warning is listed as one, and counted apart, wherever a client's issues are read.
        val warning = mapOf(GCI.message to "Optional, but required.", GCI.warning to true)
        assertEquals("Warning: Optional, but required.", configIssueText(warning))
        assertEquals("Plain.", configIssueText(mapOf(GCI.message to "Plain.")))
        assertEquals(null, configIssueText(mapOf(GCI.warning to true)))
        val row = parseClientOverview(listOf(mapOf(CLD.clientId to "acme", CLD.issues to listOf(warning, mapOf(GCI.message to "m")))))
        assertEquals(listOf("Warning: Optional, but required.", "m") to 1, row.single().issues to row.single().warningCount)
        val def = parseClientDefinition(mapOf(CLD.client to mapOf(CLD.clientId to "acme"), CLD.issues to listOf(warning)))
        assertEquals(listOf(true), def.issues.map { it.warning })
    }

    @Test
    fun theDefinitionParsesToWhatTheDetailShows() {
        val def = acmeDefinition()
        assertEquals("acme", def.info[CLD.clientId])
        assertEquals(true, def.present)
        assertEquals(listOf("Bad thing."), def.issues.map { it.message })
        assertEquals("stored", def.issues.single().origin)
        assertEquals(listOf("acmeSiteAudit"), def.traitIds)
        assertEquals(listOf("Auditor", "Year"), def.usageLabels)
        assertEquals(listOf("reviewForm", "auditReview"), def.workflowIds)
    }

    @Test
    fun theSummaryRowsNoteThePlatformsFieldsForAScopedAdministrator() {
        val row = ClientOverview("acme", "Acme", ClientStatus.present.name, GedraConfigOrigin.source.name, 1, 3, 5, 2, 4, true, emptyList(), 0, 0)
        val across = clientSummaryRows("acme", row, acmeDefinition(), canSeeAllClients = true).toMap()
        assertEquals("acme", across["Client id"])
        assertEquals("Code + 1 configured", across["Definition"])
        assertEquals("production", across["Usage type"])
        assertEquals("customer", across["Audience"])
        assertEquals("local, unit", across["Enabled in"])
        assertEquals("acme (prefix)", across["Domain"])
        assertEquals("\u2014", across["Extends"])
        // What the page shows elsewhere is not repeated (issue #1397): the traits and workflows are Forms and data's
        // (issue #2102), the counts are the header's links, and the load is its chip.
        assertEquals(null, across["Traits"])
        assertEquals(null, across["Workflows"])
        assertEquals(null, across["Users"])
        assertEquals(null, across["Load"])
        // A client's own administrator sees the operator-only fields marked as the platform's.
        val scoped = clientSummaryRows("acme", row, acmeDefinition(), canSeeAllClients = false).toMap()
        assertEquals("production $platformSetNote", scoped["Usage type"])
        assertEquals("customer $platformSetNote", scoped["Audience"])
        // As are where it runs and what it is built on, which only the platform changes (issue #1108).
        assertEquals("local, unit $platformSetNote", scoped["Enabled in"])
        assertEquals("\u2014", scoped["Extends"])
        // And where it is reached (issue #1116).
        assertEquals("acme (prefix) $platformSetNote", scoped["Domain"])
        // Without a definition (a client this node does not carry), the listing's facts still show.
        val listingOnly = clientSummaryRows("acme", row, null, canSeeAllClients = true).toMap()
        assertEquals("Code + 1 configured", listingOnly["Definition"])
        assertEquals(null, listingOnly["Traits"])
        // Without a listing row (a deep link before the listing loads), the definition's do.
        val definitionOnly = clientSummaryRows("acme", null, acmeDefinition(), canSeeAllClients = true).toMap()
        assertEquals("acme", definitionOnly["Client id"])
        assertEquals(null, definitionOnly["Load"])
        // Neither yet (a deep link before anything answered): the id the address named still heads the summary.
        assertEquals("globex", clientSummaryRows("globex", null, null, canSeeAllClients = false).toMap()["Client id"])
    }

    @Test
    fun theStoredConfigurationsAreAskedOfTheListingTheCallerMayUse() {
        // Across clients: the full-scope listing, naming the client -- any client.
        assertEquals("${ACEP.bundles}?${CFEP.client}=globex", storedConfigsPath("globex", acrossClients = true, ownClient = "hub"))
        // Scoped: the caller's own listing, for their own client only...
        assertEquals(CFEP.bundles, storedConfigsPath("acme", acrossClients = false, ownClient = "acme"))
        // ...and nothing for another's, rather than their own under a foreign heading.
        assertEquals(null, storedConfigsPath("globex", acrossClients = false, ownClient = "acme"))
    }

    @Test
    fun theStoredConfigurationsParse() {
        val parsed = parseConfigSummaries(
            listOf(
                mapOf(CFEP.name to "main", CFEP.version to 3, CFEP.published to true, CFEP.publishedAt to "2026-09-29T10:00:00Z", CFEP.issues to listOf(mapOf(GCI.message to "m"))),
                mapOf(CFEP.name to "draft"),
                mapOf(CFEP.version to 1),
            ),
        )
        assertEquals(listOf("main", "draft"), parsed.map { it.name })
        assertEquals(3, parsed[0].version)
        assertEquals(true, parsed[0].published)
        assertEquals(1, parsed[0].issueCount)
        assertEquals(false, parsed[1].published)
        assertEquals(null, parsed[1].publishedAt)
    }

    // --- the overrides (issue #917) -------------------------------------------------------------------------

    private fun copyRow(file: String, ns: String, key: String, base: String?, value: String, config: String, origin: String, source: String? = null, orphan: Boolean = false, shownOn: String? = "the home page") =
        mapOf(
            COV.fileId to file, COV.namespaceField to ns, COV.key to key, COV.audience to "frontend", COV.baseValue to base,
            COV.value to value, COV.configName to config, COV.origin to origin, COV.sourceValue to source, COV.orphan to orphan,
            COV.shownOn to shownOn,
        )

    private fun field(name: String, base: String?, value: String, config: String = "acmeClient", origin: String = "source") =
        mapOf(COV.field to name, COV.baseValue to base, COV.value to value, COV.configName to config, COV.origin to origin)

    private fun blockRow(block: String, item: String?, added: Boolean, hidden: Boolean, vararg fields: Map<String, Any?>, baseLabel: String? = null) =
        mapOf(COV.blockId to block, COV.path to "items", COV.itemId to item, COV.added to added, COV.hidden to hidden, COV.baseLabel to baseLabel, COV.fields to fields.toList())

    private fun acmeOverrides() = parseClientOverrides(
        mapOf(
            COV.client to "acme",
            COV.copy to listOf(
                copyRow("home", "home", "brand", "KDR", "Acme Co", "edits", "stored", source = "ACME KDR"),
                copyRow("home", "home", "renamed", null, "Stale", "acmeClient", "source", orphan = true),
                // No key: not an override.
                mapOf(COV.fileId to "home", COV.namespaceField to "home"),
            ),
            COV.blocks to listOf(
                blockRow("homeMenu", "cfactReference", false, true, field(UIB.cfactExpression, null, "#never"), baseLabel = "Client facts"),
                blockRow("homeMenu", "workflows", false, false, field(UIB.cfactExpression, "#never", "kdr:loggedIn,kdr:app"), baseLabel = "Workflows"),
                blockRow("sampleNav", "overview", false, false, field("label", "Overview", "Acme overview")),
                blockRow("sampleNav", "siteAudits", true, false, field("label", null, "Site audits"), field(UIB.displayOrder, null, "150")),
                blockRow("homeMenu", null, true, false, field("label", null, "Stray")),
                // No block: not an override.
                mapOf(COV.itemId to "x"),
            ),
        ),
    )

    @Test
    fun theOverridesParseAndDropWhatIsNotOne() {
        val acme = acmeOverrides()
        assertEquals("acme", acme.clientId)
        assertEquals(listOf("home: home.brand", "home: home.renamed"), acme.copy.map { "${it.fileId}: ${it.namespace}.${it.key}" })
        val brand = acme.copy[0]
        assertEquals("KDR" to "Acme Co", brand.baseValue to brand.value)
        assertEquals("ACME KDR", brand.sourceValue)
        assertEquals(false, brand.orphan)
        assertEquals(true, acme.copy[1].orphan)
        assertEquals(null, acme.copy[1].baseValue)
        assertEquals(5, acme.blocks.size)
        assertEquals("Client facts", acme.blocks[0].baseLabel)
        assertEquals(null, acme.blocks[3].baseLabel)
        assertEquals("homeMenu: cfactReference", blockItemText(acme.blocks[0]))
        assertEquals("homeMenu: (new item)", blockItemText(acme.blocks[4]))
        assertEquals("(block)", blockItemName(BlockOverrideView("m", "", null, added = false, hidden = false, baseLabel = null, fields = emptyList())))
        assertEquals("m: nav", blockItemText(BlockOverrideView("m", "nav", null, added = false, hidden = false, baseLabel = null, fields = emptyList())))
    }

    @Test
    fun aMenuChangeReadsAsWhatTheClientDid() {
        val b = acmeOverrides().blocks
        assertEquals("hidden", menuChangeText(b[0]))
        assertEquals("shown", menuChangeText(b[1]))
        assertEquals("renamed", menuChangeText(b[2]))
        assertEquals("added", menuChangeText(b[3]))
        // Several at once read together; a field with no word of its own is "changed".
        val renamedAndHidden = BlockOverrideView("m", "items", "x", added = false, hidden = true, baseLabel = "A", fields = listOf(
            BlockFieldView(HFLD.label, "A", "B", "c", "source"), BlockFieldView(UIB.cfactExpression, null, "#never", "c", "source"),
        ))
        assertEquals("hidden, renamed", menuChangeText(renamedAndHidden))
        val other = BlockOverrideView("m", "items", "x", added = false, hidden = false, baseLabel = "A", fields = listOf(BlockFieldView("icon", "a", "b", "c", "source")))
        assertEquals("changed", menuChangeText(other))
        // Put in the app bar or taken off it (issue #2117), which its words say, so there is no value to read.
        fun bar(value: String) = BlockOverrideView("m", "items", "x", added = false, hidden = false, baseLabel = "A",
            fields = listOf(BlockFieldView(HFLD.inBar, null, value, "c", "source")))
        assertEquals("in the app bar" to "", menuChangeText(bar("true")) to blockValueText(bar("true")))
        assertEquals("not in the app bar" to "", menuChangeText(bar("false")) to blockValueText(bar("false")))
        // A condition that neither hides nor un-hides -- narrowed, or `#never` on an item the base already withdraws
        // (which #916 does not call hidden) -- is a change to the condition, not "shown".
        fun condition(base: String?, value: String) = BlockOverrideView("m", "items", "x", added = false, hidden = false, baseLabel = "A",
            fields = listOf(BlockFieldView(UIB.cfactExpression, base, value, "c", "source")))
        assertEquals("condition changed", menuChangeText(condition("kdr:loggedIn", "kdr:hasAdminLevel")))
        assertEquals("condition changed", menuChangeText(condition("#never", "#never")))
        assertEquals("shown", menuChangeText(condition("#never", "#always")))
        // The client's value: the label when set; nothing for a hide or a show (the condition is not a value anybody
        // reads); the one field's value otherwise, all of them as a last resort.
        assertEquals("Acme overview", blockValueText(b[2]))
        assertEquals("", blockValueText(b[0]))
        assertEquals("", blockValueText(b[1]))
        assertEquals("kdr:hasAdminLevel", blockValueText(condition("kdr:loggedIn", "kdr:hasAdminLevel")))
        assertEquals("b", blockValueText(other))
        assertEquals("Site audits", blockValueText(b[3]))
        assertEquals("icon: a, ${UIB.displayOrder}: 1", blockValueText(BlockOverrideView("m", "items", "x", added = true, hidden = false, baseLabel = null, fields = listOf(
            BlockFieldView("icon", null, "a", "c", "source"), BlockFieldView(UIB.displayOrder, null, "1", "c", "source"),
        ))))
        // In a phrase, for the view across clients: the words, and the label when one was set.
        assertEquals("hidden", blockSummaryText(b[0]))
        assertEquals("renamed: Acme overview", blockSummaryText(b[2]))
        assertEquals("added: Site audits", blockSummaryText(b[3]))
    }

    @Test
    fun whoSetAValueReadsWithWhereTheConfigLives() {
        assertEquals("code", originWord(GedraConfigOrigin.source.name))
        assertEquals("configured", originWord(GedraConfigOrigin.stored.name))
        assertEquals("acmeClient (code)", setByText("acmeClient", "source"))
        assertEquals("edits (configured)", setByText("edits", "stored"))
        assertEquals("code", setByText(null, "source"))
        assertEquals("acmeClient", setByText("acmeClient", ""))
        // A value inherited from the template the client extends (issue #945) names the template, not the origin.
        assertEquals("base (template starter)", setByText("base", "source", "starter"))
        assertEquals("template starter", setByText(null, "source", "starter"))
        val inherited = parseClientOverrides(
            mapOf(
                COV.client to "kid",
                COV.copy to listOf(
                    mapOf(COV.fileId to "home", COV.namespaceField to "home", COV.key to "brand", COV.value to "TPL",
                        COV.configName to "base", COV.origin to "source", COV.template to "starter"),
                ),
                COV.blocks to listOf(
                    mapOf(COV.blockId to "m", COV.path to "items", COV.itemId to "x", COV.fields to listOf(
                        mapOf(COV.field to HFLD.label, COV.value to "X", COV.configName to "base", COV.origin to "source",
                            COV.template to "starter"),
                    )),
                ),
            ),
        )
        assertEquals("starter", inherited.copy.single().template)
        assertEquals("base (template starter)", blockSetByText(inherited.blocks.single()))
        assertEquals("acmeClient (code)", blockSetByText(acmeOverrides().blocks[2]))
        // A row two configs set names both, the stored one first: applied last, its values are the ones that win.
        val mixed = BlockOverrideView("m", "items", "x", added = false, hidden = false, baseLabel = "A", fields = listOf(
            BlockFieldView(HFLD.label, "A", "B", "edits", "stored"), BlockFieldView(UIB.cfactExpression, null, "kdr:loggedIn", "acmeClient", "source"),
            BlockFieldView(UIB.displayOrder, null, "5", "acmeClient", "source"),
        ))
        assertEquals("edits (configured), acmeClient (code)", blockSetByText(mixed))
    }

    @Test
    fun theCustomizedColumnCountsBothHalvesAndLinksOnlyWhenThereIsSomething() {
        assertEquals("3 copy, 2 menu", customizedText(3, 2))
        assertEquals("3 copy", customizedText(3, 0))
        assertEquals("2 menu", customizedText(0, 2))
        assertEquals("\u2014", customizedText(0, 0))
        assertEquals("/clients/acme", clientOverridesHref("acme"))
        assertEquals("/clients?${HP.overrides}=1", overridesAcrossHref())
    }

    @Test
    fun theViewAcrossClientsGroupsEachKeyWithWhoOverridesIt() {
        val globex = parseClientOverrides(
            mapOf(
                COV.client to "globex",
                COV.copy to listOf(copyRow("mail", "common", "footer", "Sent by KDR.", "Sent by Globex.", "globexClient", "source")),
                COV.blocks to listOf(blockRow("homeMenu", "cfactReference", false, true, field(UIB.cfactExpression, null, "#never"))),
            ),
        )
        val acme = acmeOverrides()
        val keys = overridesAcrossClients(listOf("acme" to acme, "globex" to globex))
        // Grouped by file or block then key, sorted, with the clients in the order given.
        assertEquals(
            listOf("home|home.brand", "home|home.renamed", "homeMenu|(new item)", "homeMenu|cfactReference", "homeMenu|workflows", "mail|common.footer", "sampleNav|overview", "sampleNav|siteAudits"),
            keys.map { "${it.group}|${it.key}" },
        )
        assertEquals(listOf("acme" to "hidden", "globex" to "hidden"), keys.first { it.key == "cfactReference" }.clients)
        assertEquals(listOf("globex" to "Sent by Globex."), keys.first { it.key == "common.footer" }.clients)
        assertEquals(listOf("acme" to "renamed: Acme overview"), keys.first { it.key == "overview" }.clients)
        assertEquals(emptyList<KeyAcrossClients>(), overridesAcrossClients(emptyList()))
    }

    // --- editing the copy (issue #918) ---------------------------------------------------------------------

    @Test
    fun theCopyKeysParseAndTheFilesAreOfferedShownOnesFirst() {
        val keys = parseCopyKeys(
            listOf(
                mapOf(COV.fileId to "sampleContent", COV.namespaceField to "welcome", COV.key to "title", COV.audience to "frontend", COV.value to "Welcome"),
                mapOf(COV.fileId to "home", COV.namespaceField to "home", COV.key to "brand", COV.audience to "frontend", COV.value to "ACME KDR", COV.shownOn to "the app bar"),
                mapOf(COV.fileId to "home", COV.namespaceField to "home", COV.key to "title", COV.audience to "frontend", COV.value to "Welcome", COV.shownOn to "the app bar"),
                mapOf(COV.fileId to "mail", COV.namespaceField to "common", COV.key to "footer", COV.audience to "backend", COV.value to "Sent by KDR.", COV.shownOn to "the mails"),
                // No key: not a key.
                mapOf(COV.fileId to "home", COV.namespaceField to "home"),
            ),
        )
        assertEquals(listOf("sampleContent:welcome.title", "home:home.brand", "home:home.title", "mail:common.footer"), keys.map { "${it.fileId}:${it.namespace}.${it.key}" })
        assertEquals("backend", keys[3].audience)
        assertEquals(null, keys[0].shownOn)
        // The files the File choice offers: shown ones first, each saying where; the fixture last, with nothing (issue #933).
        val files = copyFileChoices(keys)
        assertEquals(listOf("home", "mail", "sampleContent"), files.map { it.fileId })
        assertEquals(listOf("home \u2014 the app bar", "mail \u2014 the mails", "sampleContent"), files.map { copyFileLabel(it) })
        assertEquals(null, files[2].shownOn)
    }

    @Test
    fun onlyAStoredValueOffersAReset() {
        val rows = acmeOverrides().copy
        assertEquals(true, copyRowResettable(rows[0]))   // stored over source
        assertEquals(false, copyRowResettable(rows[1]))  // set in source: overridable, not removable
    }

    @Test
    fun theEditResultParses() {
        val result = parseCopyEditResult(
            mapOf(COV.configName to "copy", COV.value to "Acme Co", CPY.stored to true, CPY.issues to listOf(mapOf(GCI.message to "m"))),
        )
        assertEquals("copy", result.configName)
        assertEquals("Acme Co", result.value)
        assertEquals(true, result.stored)
        assertEquals(listOf("m"), result.issues)
        val reset = parseCopyEditResult(mapOf(COV.configName to "copy", CPY.stored to false))
        assertEquals(null, reset.value)
        assertEquals(false, reset.stored)
        // How the save took effect (issue #930): live unless the result says it stayed a draft.
        assertEquals(EDM.live, reset.mode)
        assertEquals(EDM.draft, parseCopyEditResult(mapOf(COV.configName to "copy", CPY.mode to EDM.draft)).mode)
        assertEquals(EDM.draft, parseMenuEditResult(mapOf(COV.configName to "copy", CPY.mode to EDM.draft)).mode)
    }

    // A draft says where it can be seen and how it goes live; a live save says only what changed (issue #930).
    @Test
    fun aDraftSaveSaysWhereItShowsAndHowItGoesLive() {
        assertEquals("Saved x.", savedNote("Saved x.", EDM.live))
        savedNote("Saved x.", EDM.draft).let { assertTrue(it.startsWith("Saved x. ") && "draft" in it, it) }
    }

    // What an editor says beside its save comes from the same test as what it sends (issue #1191).
    @Test
    fun anEditorSaysBeforeASaveHowItTakesEffect() {
        val live = saveEffectText(savesAsDraft(null, hasSandbox = false))
        val draft = saveEffectText(savesAsDraft(null, hasSandbox = true))
        assertTrue("draft" !in live && "draft" in draft)
        assertEquals(saveEffectText(true), saveEffectText(savesAsDraft("acme", hasSandbox = false)))
    }

    // A save refused for no longer taking effect as the page said is answered with the backend's account and that the
    // page has been read again; any other failure is the caller's to show as it would (issue #1191).
    @Test
    fun aSaveRefusedForHowItWouldTakeEffectSaysThePageWasReadAgain() {
        val said = "This would take effect at once for client 'acme', not as a draft: it has no sandbox now. Nothing was changed."
        val conflict = ApiError(said, false, EXC.conflict, EDM.notAsExpected, null)
        // The backend's account leads, and the page says more after it.
        saveConflict(conflict)!!.text.let { assertTrue(it.startsWith("$said ") && it != said, it) }
        // Only that refusal: a 409 for another reason, and any other failure, are shown as they would be.
        assertNull(saveConflict(ApiError("Changed since this page was drawn.", false, EXC.conflict, null, null)))
        assertNull(saveConflict(ApiError("No.", false, EXC.badInput, EDM.notAsExpected, null)))
        assertNull(saveConflict(IllegalStateException("network")))
        // Answered so, the page reads the client again; nothing else does that.
        var reread = 0
        assertEquals(saveConflict(conflict)?.text, saveFailure(conflict) { reread++ }.text)
        assertEquals(1, reread)
    }

    // The page's one answer to "is a save here a draft?": the listing's row when it has one, else what it knows
    // without it (issue #1191).
    @Test
    fun aPageSavesADraftByItsRowOrWithoutOneByWhatItKnows() {
        fun row(hasSandbox: Boolean) = parseClientOverview(listOf(mapOf(CLD.clientId to "acme", CLD.hasSandbox to hasSandbox))).single()
        assertTrue(pageSavesDraft("acme", row(hasSandbox = true), defSandbox = false))
        // The row wins over the definition: it is what the page last read of the client.
        assertFalse(pageSavesDraft("acme", row(hasSandbox = false), defSandbox = true))
        // No row: a sandbox by its name, else the definition's flag.
        assertTrue(pageSavesDraft(sandboxOf("acme"), null, defSandbox = false))
        assertTrue(pageSavesDraft("acme", null, defSandbox = true))
        assertFalse(pageSavesDraft("acme", null, defSandbox = false))
    }

    // --- editing the definition (issue #1026) ----------------------------------------------------------------

    private val storedInfo = mapOf(
        CLD.clientId to "globex", CLD.name to "Globex", CLD.description to "A note.", CLD.domainPrefix to "globex",
        CLD.userLabels to listOf("reviewer", "auditor"),
    )

    @Test
    fun theDraftOpensOnTheStoredDefinitionAndTheRequestCarriesOnlyWhatChanged() {
        val draft = definitionDraftOf(storedInfo)
        assertEquals(ClientPresentationFields.namesFor(platform = true), draft.keys.toList())
        assertEquals("Globex", draft[CLD.name])
        assertEquals("", draft[CLD.customDomain])
        assertEquals("reviewer, auditor", draft[CLD.userLabels])
        // Untouched: nothing but the client, and how the page said a save would take effect.
        val same = definitionEditRequest("globex", storedInfo, draft, EDM.live)
        assertEquals(mapOf(CLD.client to "globex", CPY.mode to EDM.live), same)
        assertEquals(false, definitionEditChanges(same))
        // A rename trimmed, the note cleared (sent blank, so the backend clears it), the labels re-read as a list --
        // each once and trimmed -- and the fields left alone not sent.
        val edited = draft + mapOf(CLD.name to " Globex Corp ", CLD.description to "  ", CLD.userLabels to "auditor, reviewer ,auditor,,")
        val request = definitionEditRequest("globex", storedInfo, edited, EDM.draft)
        assertEquals(true, definitionEditChanges(request))
        assertEquals(
            mapOf(
                CLD.client to "globex", CPY.mode to EDM.draft, CLD.name to "Globex Corp", CLD.description to "",
                CLD.userLabels to listOf("auditor", "reviewer"),
            ),
            request,
        )
        // A label line that only re-spells the same list is not a change.
        assertEquals(listOf("reviewer", "auditor"), labelsOfText(" reviewer,auditor , reviewer"))
        assertEquals(false, definitionEditChanges(definitionEditRequest("globex", storedInfo, draft + (CLD.userLabels to " reviewer,auditor "), EDM.live)))
    }

    /** A note per label (issue #1660): a line each in the draft, a map on the wire, and none on a label no longer suggested. */
    @Test
    fun labelNotesAreALineEachAndGoWithTheirLabel() {
        val stored = storedInfo + (CLD.userLabelNotes to mapOf("reviewer" to "Approves plans"))
        val draft = definitionDraftOf(stored)
        assertEquals("reviewer: Approves plans", draft[CLD.userLabelNotes])
        assertEquals(false, definitionEditChanges(definitionEditRequest("globex", stored, draft, EDM.live)))
        val noted = draft + (CLD.userLabelNotes to "reviewer: Approves plans\nauditor: Audits the books")
        assertEquals(
            mapOf("reviewer" to "Approves plans", "auditor" to "Audits the books"),
            definitionEditRequest("globex", stored, noted, EDM.live)[CLD.userLabelNotes],
        )
        // Taking a label away takes its note with it, rather than sending one the definition's check would refuse.
        val unlabeled = noted + (CLD.userLabels to "auditor")
        assertEquals(
            mapOf("auditor" to "Audits the books"),
            definitionEditRequest("globex", stored, unlabeled, EDM.live)[CLD.userLabelNotes],
        )
    }

    /** The platform's fields (issue #1116): sent only for an administrator who sees every client, each by its kind. */
    @Test
    fun thePlatformsFieldsAreSentForAPlatformAdministratorOnly() {
        val stored = storedInfo + mapOf(
            CLD.usageType to "dev", CLD.audience to "customer", CLD.enabledEnvironments to listOf("unit", "local"),
        )
        val draft = definitionDraftOf(stored)
        assertEquals("unit, local", draft[CLD.enabledEnvironments])
        assertEquals("false", draft[CLD.preload])
        val edited = draft + mapOf(
            CLD.usageType to "production", CLD.enabledEnvironments to "local, dev, unit", CLD.preload to "true", CLD.domainPrefix to "gx",
        )
        // A client's own administrator is not offered them, so nothing of theirs is sent.
        assertEquals(mapOf(CLD.client to "globex", CPY.mode to EDM.live), definitionEditRequest("globex", stored, edited, EDM.live))
        assertEquals(
            mapOf(
                CLD.client to "globex", CPY.mode to EDM.live, CLD.usageType to "production",
                CLD.enabledEnvironments to listOf("unit", "local", "dev"), CLD.preload to true, CLD.domainPrefix to "gx",
            ),
            definitionEditRequest("globex", stored, edited, EDM.live, platform = true),
        )
        // The same environments in another order are no change.
        assertEquals(false, definitionEditChanges(definitionEditRequest("globex", stored, draft + (CLD.enabledEnvironments to "local, unit"), EDM.live, platform = true)))
        // Who sets what is read-only for the caller.
        assertEquals(platformSetNote, whoSetsNote(CLD.domainPrefix, canSeeAllClients = false))
        assertEquals(null, whoSetsNote(CLD.domainPrefix, canSeeAllClients = true))
        assertEquals(configurationSetNote, whoSetsNote(CLD.customerId, canSeeAllClients = true))
        assertEquals(sourceSetNote, whoSetsNote(CLD.staticConfig, canSeeAllClients = true))
        // A web resources package is source code's alone (issue #1301), so no editor offers it.
        assertEquals(sourceSetNote, whoSetsNote(CLD.webResourcesId, canSeeAllClients = true))
        assertEquals(null, whoSetsNote(CLD.timeZone, canSeeAllClients = false))
    }

    /** The retrieve's stored definition (issue #1026) is the editor's baseline; a source-defined client has none. */
    @Test
    fun theStoredDefinitionParsesWhenPresent() {
        assertEquals(null, acmeDefinition().stored)
        val withStored = parseClientDefinition(mapOf(CLD.client to storedInfo, CLD.storedDefinition to mapOf(CLD.name to "Draft"), CLD.storedDefinitionConfig to "main", CLD.present to true))
        assertEquals("Draft", withStored.stored?.get(CLD.name))
        assertEquals("main", withStored.storedConfig)
        assertEquals("Globex", withStored.info[CLD.name])
    }

    @Test
    fun theEditorIsOfferedOnlyWhereASaveCouldLand() {
        fun row(status: String = ClientStatus.present.name, origin: String = GedraConfigOrigin.stored.name, sandboxOf: String? = null, staticHere: Boolean = false) =
            ClientOverview("globex", "Globex", status, origin, 1, 0, 0, 0, 0, false, emptyList(), 0, 0, sandboxOf = sandboxOf, staticHere = staticHere)
        assertEquals(true, definitionEditable(row()))
        // A source definition is edited in source; a static client takes nothing stored;
        // a client this node does not carry has nothing to reload; and before the listing answers there is no row.
        assertEquals(false, definitionEditable(row(origin = GedraConfigOrigin.source.name)))
        // A sandbox's page edits its parent's, as drafts (issue #1358).
        assertEquals(true, definitionEditable(row(sandboxOf = "globex", origin = GedraConfigOrigin.source.name)))
        assertEquals(false, definitionEditable(row(sandboxOf = "globex", staticHere = true)))
        assertEquals(false, definitionEditable(row(staticHere = true)))
        assertEquals(false, definitionEditable(row(status = ClientStatus.dropped.name)))
        assertEquals(false, definitionEditable(null))
    }

    /** The note before the attempt (issue #1026): only when the definition's config is unpublished and saves would publish. */
    @Test
    fun theEditorIsHeldBackWhileTheDefinitionsConfigHasUnpublishedChanges() {
        fun config(name: String, published: Boolean) = ConfigSummaryView(name, 2, published, null, null, 0)
        val drafted = listOf(config("main", published = false), config("copy", published = true))
        val held = definitionEditOffer("main", drafted, sandbox = false)
        assertEquals(false, held.editor)
        assertEquals(true, held.note?.contains("'main'") == true && held.note.contains("Publish it first"))
        // Published, held in another config, or a definition asking for a sandbox (its saves are drafts): the editor.
        for (offer in listOf(
            definitionEditOffer("main", listOf(config("main", published = true)), sandbox = false),
            definitionEditOffer("copy", drafted, sandbox = false),
            definitionEditOffer("main", drafted, sandbox = true),
        )) {
            assertEquals(true, offer.editor)
            assertEquals(null, offer.note)
        }
        // Not yet known -- the configs still loading, or no stored definition: neither, so an editor is never opened
        // and then replaced by the note.
        for (offer in listOf(definitionEditOffer("main", null, sandbox = false), definitionEditOffer(null, drafted, sandbox = false))) {
            assertEquals(false, offer.editor)
            assertEquals(null, offer.note)
        }
        // The row the note sends people to is the one offered Publish.
        val row = ClientOverview("globex", "Globex", ClientStatus.present.name, GedraConfigOrigin.stored.name, 1, 0, 0, 0, 0, false, emptyList(), 0, 0)
        assertEquals(true, configRowNeedsPublish(row, config("main", published = false)))
        assertEquals(false, configRowNeedsPublish(row, config("main", published = true)))
    }

    @Test
    fun theDefinitionEditResultParses() {
        val result = parseDefinitionEditResult(
            mapOf(
                COV.configName to "main", CLD.definition to mapOf(CLD.name to "Globex Corp"), CPY.mode to EDM.draft,
                CPY.issues to listOf(mapOf(GCI.message to "Old problem."), mapOf("other" to 1)),
            ),
        )
        assertEquals("main", result.configName)
        assertEquals("Globex Corp", result.info[CLD.name])
        assertEquals(EDM.draft, result.mode)
        assertEquals(listOf("Old problem."), result.issues)
        assertEquals(EDM.live, parseDefinitionEditResult(emptyMap()).mode)
    }

    // --- editing the menu (issue #919) ---------------------------------------------------------------------

    private fun menuRow(
        id: String, base: String?, label: String?, baseCond: String?, cond: String?, stored: Boolean = false, parent: String? = null,
        baseAudience: String? = null, audience: String? = null, audiences: List<Pair<String, String>> = emptyList(),
    ) = mapOf(
        COV.itemId to id, MNU.parentId to parent, COV.baseLabel to base, MNU.label to label, MNU.baseCondition to baseCond,
        MNU.condition to cond, CPY.stored to stored, MNU.baseAudience to baseAudience, MNU.audience to audience,
        MNU.audiences to audiences.map { (condition, name) -> mapOf(MNU.condition to condition, MNU.name to name) },
    )

    private val everyone = "kdr:app" to "Everyone"
    private val signedIn = "kdr:loggedIn,kdr:app" to "Everyone signed in"

    private fun sampleMenu() = parseMenuItems(
        listOf(
            menuRow("account", "Account", "Account", "kdr:app", "kdr:app", baseAudience = "Everyone", audience = "Everyone", audiences = listOf(everyone, signedIn)),
            menuRow(
                "profile", "Profile", "My account", "kdr:loggedIn,kdr:app", "kdr:loggedIn,kdr:app", stored = true, parent = "account",
                baseAudience = "Everyone signed in", audience = "Everyone signed in", audiences = listOf(everyone, signedIn),
            ),
            // No condition at all: drawn for everyone on every node, which the backend names and offers to this item alone.
            menuRow(
                "catalog", "Endpoint catalog", "Endpoint catalog", null, null,
                baseAudience = "Everyone, edge nodes included", audience = "Everyone, edge nodes included",
                audiences = listOf(everyone, signedIn, "#always" to "Everyone, edge nodes included"),
            ),
            menuRow("docs", "Documents", "Documents", "kdr:app", "#never", stored = true, baseAudience = "Everyone", audiences = listOf(everyone, signedIn)),
            menuRow("workflows", "Workflows", "Workflows", "#never", "kdr:loggedIn,kdr:app", audience = "Everyone signed in", audiences = listOf(everyone, signedIn)),
            // A condition somebody wrote by hand in a source config: the backend has no name for it.
            menuRow("users", "Users", "Users", "kdr:hasAdminLevel,kdr:app", "isChief", baseAudience = "Anyone at the administrator level", audiences = listOf(everyone)),
            mapOf(MNU.label to "no id"),
        ),
    )

    @Test
    fun theMenuItemsParseAndSayHowEachIsOffered() {
        val items = sampleMenu()
        assertEquals(listOf("account", "profile", "catalog", "docs", "workflows", "users"), items.map { it.itemId })
        assertEquals("account", items[1].parentId)
        assertEquals(true, items[1].stored)
        // An audience reads by its name (issue #1094), never as the expression...
        assertEquals("Everyone", menuVisibilityText(items[0]))
        assertEquals("Everyone signed in", menuVisibilityText(items[1]))
        assertEquals("Everyone, edge nodes included", menuVisibilityText(items[2]))
        assertEquals("hidden (shipped: Everyone)", menuVisibilityText(items[3]))
        assertEquals("Everyone signed in (shipped: hidden)", menuVisibilityText(items[4]))
        // ...a condition with no name as "Custom"...
        assertEquals("Custom (shipped: Anyone at the administrator level)", menuVisibilityText(items[5]))
        // ...and the expression is the detail, for each.
        assertEquals("kdr:app", menuVisibilityDetail(items[0]))
        assertEquals("#always", menuVisibilityDetail(items[2]))
        assertEquals("#never (shipped: kdr:app)", menuVisibilityDetail(items[3]))
        assertEquals("isChief (shipped: kdr:hasAdminLevel,kdr:app)", menuVisibilityDetail(items[5]))
        assertEquals(listOf(false, false, false, true, false, false), items.map { menuItemHidden(it) })
        // The groups: what some other item sits under; those get no Hide.
        assertEquals(setOf("account"), menuGroups(items))
    }

    @Test
    fun aChangedConditionIsNotedEvenWhenTheNamesReadAlike() {
        // Whether the client changed the audience is judged by the conditions: were two ever given one name, the
        // note must still be there.
        val item = parseMenuItems(listOf(menuRow("docs", "Documents", "Documents", "kdr:app", "kdr:other", baseAudience = "Everyone", audience = "Everyone"))).single()
        assertEquals("Everyone (shipped: Everyone)", menuVisibilityText(item))
        // No condition and `#always` are one condition, so that is no change.
        val same = parseMenuItems(listOf(menuRow("catalog", "Catalog", "Catalog", null, "#always", baseAudience = "All", audience = "All"))).single()
        assertEquals("All", menuVisibilityText(same))
        assertEquals("#always", menuVisibilityDetail(same))
    }

    @Test
    fun anItemTheClientAddedHasNoShippedStateToNote() {
        // Nothing shipped under this id (issue #1094): its own audience is all there is to say, and there is nothing
        // to mark "as shipped" -- where a shipped item with no condition shipped for everyone.
        val added = parseMenuItems(listOf(menuRow("siteAudits", null, "Site audits", null, "kdr:app", audience = "Everyone") + (COV.added to true))).single()
        assertEquals(true, added.added)
        assertEquals("Everyone", menuVisibilityText(added))
        assertEquals("kdr:app", menuVisibilityDetail(added))
        assertEquals(emptyList(), menuShowChoices(added))
        val shipped = parseMenuItems(listOf(menuRow("docs", "Documents", "Documents", null, "kdr:app", baseAudience = "All", audience = "Everyone"))).single()
        assertEquals(false, shipped.added)
        assertEquals("Everyone (shipped: All)", menuVisibilityText(shipped))
    }

    @Test
    fun theShowChoicesAreTheBackendsByNameWithTheShippedOneMarked() {
        val items = sampleMenu().associateBy { it.itemId }
        // Exactly what the backend listed for the item, each by its name, sending its condition.
        assertEquals(
            listOf("Everyone (as shipped)" to "kdr:app", "Everyone signed in" to "kdr:loggedIn,kdr:app"),
            menuShowChoices(items.getValue("docs")),
        )
        // An item with no condition shipped under `#always`, which is marked as its own.
        assertEquals(
            listOf("Everyone", "Everyone signed in", "Everyone, edge nodes included (as shipped)"),
            menuShowChoices(items.getValue("catalog")).map { it.first },
        )
        // An item shipped withdrawn has no shipped audience to mark; one whose shipped audience is not listed, none either.
        assertEquals(listOf("Everyone", "Everyone signed in"), menuShowChoices(items.getValue("workflows")).map { it.first })
        assertEquals(listOf("Everyone"), menuShowChoices(items.getValue("users")).map { it.first })
        // A choice the backend sent without a name or a condition is no choice.
        val partial = parseMenuItems(listOf(mapOf(COV.itemId to "x", MNU.audiences to listOf(mapOf(MNU.condition to "kdr:app"), mapOf(MNU.name to "Nobody"))))).single()
        assertEquals(emptyList(), menuShowChoices(partial))
    }

    @Test
    fun aMenuEditRequestCarriesOnlyWhatIsAsked() {
        assertEquals(
            mapOf(COV.client to "acme", COV.itemId to "profile", MNU.label to "Me", CPY.mode to EDM.live),
            menuEditRequest("acme", "profile", "Me", null, null, EDM.live),
        )
        assertEquals(
            mapOf(COV.client to "acme", COV.itemId to "docs", MNU.visibility to MNU.hide, CPY.mode to EDM.draft),
            menuEditRequest("acme", "docs", null, MNU.hide, null, EDM.draft),
        )
        assertEquals(
            mapOf(COV.client to "acme", COV.itemId to "workflows", MNU.visibility to MNU.show, MNU.condition to "kdr:loggedIn,kdr:app", CPY.mode to EDM.live),
            menuEditRequest("acme", "workflows", null, MNU.show, "kdr:loggedIn,kdr:app", EDM.live),
        )
        val result = parseMenuEditResult(mapOf(COV.configName to "copy", MNU.label to "Me", MNU.condition to "#never", CPY.stored to true))
        assertEquals("copy" to "Me", result.configName to result.label)
        assertEquals("#never", result.condition)
        assertEquals(true, result.stored)
        // A show's note names the audience (issue #1094), as the result gave it.
        val shown = parseMenuEditResult(mapOf(COV.configName to "copy", MNU.condition to "kdr:loggedIn,kdr:app", MNU.audience to "Everyone signed in"))
        menuShownNote("workflows", shown).let { assertTrue("workflows" in it && "Everyone signed in" in it, it) }
        // A condition the result gives no audience for is named as custom rather than as the condition.
        menuShownNote("workflows", result).let { assertTrue("Custom" in it && "#never" !in it, it) }
    }

    @Test
    fun theCountsReadWithTheirQualifiers() {
        assertEquals("12", userCountText(12, 0))
        assertEquals("12 (3 unclaimed)", userCountText(12, 3))
        assertEquals("4", workflowsText(4, false))
        assertEquals("4, core details", workflowsText(4, true))
    }

    /** Retiring is offered only where the backend's switch can take it, and each place it cannot says why (issue #1182). */
    @Test
    fun retirementIsOfferedWhereTheSwitchCanTakeIt() {
        fun row(vararg more: Pair<String, Any?>) = parseClientOverview(
            listOf(mapOf(CLD.clientId to "acme", CLD.status to ClientStatus.present.name, CLD.origin to GedraConfigOrigin.stored.name) + more),
        ).single()
        val published = listOf(ConfigSummaryView("main", 2, true, null, null, 0))
        assertEquals(true, retirementControl(row(), "main", published).retire)
        assertEquals(false, retirementControl(row(CLD.status to ClientStatus.retired.name), null, null).retire)
        // Nothing offered, with the reason: a sandbox, source code, a customer's root, unpublished changes, not loaded.
        fun refusal(r: ClientOverview, configs: List<ConfigSummaryView>? = published) =
            retirementControl(r, "main", configs).also { assertEquals(null, it.retire) }.text
        assertTrue("with its parent, acme" in refusal(row(CLD.clientId to "acme:sandbox", CLD.sandboxOf to "acme")))
        assertTrue("Defined in code" in refusal(row(CLD.origin to GedraConfigOrigin.source.name)))
        assertTrue("root of the customer 'acme'" in refusal(row(CLD.rootOf to "acme")))
        assertTrue("unpublished changes" in refusal(row(), listOf(ConfigSummaryView("main", 3, false, null, null, 0))))
        assertTrue("Not loaded" in refusal(row(CLD.status to ClientStatus.notEnabled.name)))
    }

    @Test
    fun aValueTheTemplateFillsInSaysSo() {
        // Issue #1621: the rows a template supplies name it; the editor's placeholder says what an unset field takes.
        val item = mapOf(
            CLD.client to mapOf(
                CLD.clientId to "free_x", CLD.name to "Mine", CLD.extendsFromClientId to "starterkit",
                CLD.userLabels to listOf("vip", "own"), CLD.sessionHours to 24, CLD.webResourcesId to "kit:pack",
            ),
            CLD.templateFills to mapOf(
                CLD.userLabels to listOf("vip"), CLD.sessionHours to 24, CLD.webResourcesId to "kit:pack",
                CLD.includedTraits to listOf("kdr:name"),
            ),
            CLD.platformDefaults to mapOf(CLD.sessionHours to 720, CLD.refreshIntervalSeconds to 30),
            CLD.present to true,
        )
        val def = parseClientDefinition(item)
        assertEquals("starterkit", def.template)
        assertEquals("(from template starterkit: vip)", templateFillNote(CLD.userLabels, def))
        assertEquals("(from template starterkit)", templateFillNote(CLD.sessionHours, def))
        assertNull(templateFillNote(CLD.refreshIntervalSeconds, def))
        val rows = clientSummaryRows("free_x", null, def, canSeeAllClients = false).toMap()
        assertEquals("vip, own (from template starterkit: vip)", rows["User labels"])
        assertEquals("1 day (from template starterkit)", rows[humanizeFieldName(CLD.sessionHours)])
        assertEquals("30 seconds (platform default)", rows[humanizeFieldName(CLD.refreshIntervalSeconds)])
        assertTrue(rows.getValue("Web resources").endsWith("(from template starterkit)"))
        assertEquals(
            "From template starterkit: 1 day",
            unsetValueText(CLD.sessionHours, def.platformDefaults, def.template, def.templateFills),
        )
        assertEquals(
            "Platform default: 30 seconds",
            unsetValueText(CLD.refreshIntervalSeconds, def.platformDefaults, def.template, def.templateFills),
        )
        // The deployment's limit holds a value whoever supplies it, so the template's placeholder says it too.
        assertEquals(
            "From template starterkit: 1 day; at most 30 days",
            unsetValueText(CLD.sessionHours, def.platformDefaults + (CLD.maxSessionHours to 720), def.template, def.templateFills),
        )
        // A client on no template has no note.
        val plain = parseClientDefinition(mapOf(CLD.client to mapOf(CLD.clientId to "acme"), CLD.present to true))
        assertNull(plain.template)
        assertNull(templateFillNote(CLD.userLabels, plain))
    }

    @Test
    fun aSessionLifetimeAndRefreshIntervalShowTheValueInForce() {
        // Issue #1308: the client's own, else the platform's, said as such.
        val defaults = mapOf(CLD.sessionHours to 720, CLD.refreshIntervalSeconds to 30)
        assertEquals("30 days (platform default)", inForceText(CLD.sessionHours, emptyMap(), defaults))
        assertEquals("8 hours", inForceText(CLD.sessionHours, mapOf(CLD.sessionHours to 8), defaults))
        assertEquals("1 day", inForceText(CLD.sessionHours, mapOf(CLD.sessionHours to 24L), defaults))
        assertEquals("30 seconds (platform default)", inForceText(CLD.refreshIntervalSeconds, emptyMap(), defaults))
        assertEquals("2 minutes", inForceText(CLD.refreshIntervalSeconds, mapOf(CLD.refreshIntervalSeconds to 120), defaults))
        assertEquals("\u2014", inForceText(CLD.sessionHours, emptyMap(), emptyMap()))
        assertEquals("Platform default: 30 days", unsetValueText(CLD.sessionHours, defaults))
        // With the limit known, the session lifetime's placeholder says it too; the refresh interval's has none.
        val withLimit = defaults + (CLD.maxSessionHours to 720)
        assertEquals("Platform default: 30 days; at most 30 days", unsetValueText(CLD.sessionHours, withLimit))
        assertEquals("Platform default: 30 seconds", unsetValueText(CLD.refreshIntervalSeconds, withLimit))
        // The summary says so; the refresh interval a client's own administrator cannot change is marked when the
        // client sets one, and a platform default is not.
        val item = mapOf(
            CLD.client to mapOf(CLD.clientId to "acme", CLD.name to "Acme", CLD.refreshIntervalSeconds to 45),
            CLD.platformDefaults to defaults,
            CLD.present to true,
        )
        val scoped = clientSummaryRows("acme", null, parseClientDefinition(item), canSeeAllClients = false).toMap()
        assertEquals("30 days (platform default)", scoped["Session hours"])
        assertEquals("45 seconds $platformSetNote", scoped["Refresh interval seconds"])
    }

    @Test
    fun theDefinitionEditorDrawsItsFieldsInSections() {
        val scoped = ClientPresentationFields.bySection(ClientPresentationFields.namesFor(platform = false))
        assertEquals(listOf("About", "How it behaves"), scoped.map { it.first.heading })
        assertEquals(
            listOf(CLD.timeZone, CLD.userLabels, CLD.userLabelNotes, CLD.sessionHours, CLD.manualFormStates, CLD.membersSeeEmails),
            scoped[1].second,
        )
        // The platform's own fields join theirs, the refresh interval among how the client behaves.
        val platform = ClientPresentationFields.bySection(ClientPresentationFields.namesFor(platform = true))
        assertEquals(listOf("About", "How it behaves", "Platform"), platform.map { it.first.heading })
        assertTrue(CLD.refreshIntervalSeconds in platform[1].second)
        assertEquals(ClientPresentationFields.namesFor(platform = true).toSet(), platform.flatMap { it.second }.toSet())
        // A number rides as text, as the editor's other fields do: unchanged is no change, and blank clears it.
        val stored = mapOf(CLD.name to "Acme", CLD.sessionHours to 48L)
        val draft = definitionDraftOf(stored)
        assertEquals("48", draft[CLD.sessionHours])
        assertFalse(definitionEditChanges(definitionEditRequest("acme", stored, draft, EDM.live)))
        assertEquals("", definitionEditRequest("acme", stored, draft + (CLD.sessionHours to " "), EDM.live)[CLD.sessionHours])
    }
}
