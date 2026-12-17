package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.ClientPresentationFields
import com.dynamicruntime.common.gedra.ClientStatus
import com.dynamicruntime.common.home.PFRAG
import com.dynamicruntime.common.util.humanizeFieldName
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import kotlin.time.Clock

/*
 * The client page's layout (issue #1397), its pure half: what the header says and links to, how the definition's
 * read-only rows are grouped, and what the collapsed Menu panel says of itself. `ClientsPage.kt` draws it; covered by
 * `ClientsPageTest`.
 */

/**
 * A headed group of the definition's read-only rows (issue #1397): [heading] over its [rows], with the "What is this?"
 * of the `clients` file's namespace [explanationNs]. The first three are the definition editor's own sections
 * ([ClientPresentationFields.Section]), so the rows and the editor group a field alike; the fourth is where the client
 * runs, which the editor does not change.
 */
class SummaryGroup(val heading: String, val explanationNs: String, val rows: List<Pair<String, String>>)

/** Forms and data's sections' element ids (issue #1891), which the sub-links beside its panel link lead to. */
@Suppress("ConstPropertyName")
object FDSEC {
    const val traits = "client-forms-data-traits"
    const val listing = "client-forms-data-listing"
    const val workflows = "client-forms-data-workflows"
    const val formStates = "client-forms-data-form-states"
}

/**
 * Forms and data's sections (issue #1891), each `id to heading`, in the order the panel draws them: the panel draws a
 * section only when it is here, and the sub-links beside its panel link are this list, so the two cannot disagree.
 * Traits and Listing columns always, edited or listed (issue #2102), so the panel's "What is this?" describes the same
 * sections on every client's page; Workflows only where they are listed ([workflowsShown]), and Form states only where
 * they are and the page has a summary row for the client ([hasOverview]).
 */
fun formsDataSections(workflowsShown: Boolean, hasOverview: Boolean): List<Pair<String, String>> = buildList {
    add(FDSEC.traits to "Traits")
    add(FDSEC.listing to "Listing columns")
    if (workflowsShown) add(FDSEC.workflows to "Workflows")
    if (workflowsShown && hasOverview) add(FDSEC.formStates to "Form states")
}

/** The traits a client's forms may hold, listed where they are not edited (issue #2102): a dash for none. Pure. */
fun includedTraitsText(def: ClientDefinitionView): String =
    (if (def.traitIds.isEmpty()) "—" else def.traitIds.joinToString(", "))
        .let { list -> templateFillNote(CLD.includedTraits, def)?.let { "$list $it" } ?: list }

/** The columns a client's forms listing adds, listed where they are not edited (issue #2102): a dash for none. Pure. */
fun listingColumnsText(def: ClientDefinitionView): String =
    if (def.usageLabels.isEmpty()) "—" else def.usageLabels.joinToString(", ")

/**
 * Where a client's traits and listing columns are changed, under them where this page lists them rather than edits them
 * (issue #2102): in its sandbox ([changedInSandbox]), or in its code, for a client with no stored definition ([stored]).
 * Null otherwise -- a definition with unpublished changes, or a client this node does not run -- where the page's header
 * already says why nothing is changed here. Pure.
 */
fun formsDataReadOnlyNote(changedInSandbox: Boolean, stored: Boolean): String? = when {
    changedInSandbox -> "Changed in its sandbox."
    !stored -> "Set in its code."
    else -> null
}

/** The heading of the group of where a client runs (issue #1397): the one group the definition editor has no section for. */
const val runsGroupHeading = "Where it runs"

/**
 * The read-only summary of a client (issues #906, #1397) as [SummaryGroup]s, empty groups left out. From the overview
 * [row] when the listing has one (origin, plan) and the definition [def] when it could be read; either may be missing
 * -- a client this node does not carry has no definition to retrieve, and a deep link arrives before the listing -- so
 * [clientId] is the address's, which is always there. The attributes the caller does not edit here say who sets them
 * ([whoSetsNote], issue #1116). A list that is empty reads as a dash.
 *
 * What the page shows elsewhere is not repeated here: the load is a chip in the header, the forms and users counts are
 * its links ([clientHeaderLinks]), and the traits, the listing columns, and the workflows are sections of Forms and data
 * ([formsDataSections]).
 * Pure, and covered under `jsNodeTest`.
 */
fun clientSummaryGroups(
    clientId: String,
    row: ClientOverview?,
    def: ClientDefinitionView?,
    canSeeAllClients: Boolean,
): List<SummaryGroup> {
    val info = def?.info.orEmpty()
    fun text(key: String): String = info[key].toOptStr()?.ifBlank { null } ?: "—"
    fun list(items: List<String>): String = if (items.isEmpty()) "—" else items.joinToString(", ")
    // Said whose it is when this caller does not edit it here.
    fun marked(key: String, value: String): String =
        whoSetsNote(key, canSeeAllClients)?.takeIf { value != "—" }?.let { "$value $it" } ?: value
    // Said when the value in force is the template's, or partly (issue #1621).
    fun fromTemplate(key: String, value: String): String = templateFillNote(key, def)?.let { "$value $it" } ?: value
    val name = row?.name?.ifBlank { null } ?: info[CLD.name].toOptStr().orEmpty()
    val about = buildList {
        add("Client id" to clientId)
        add("Name" to name.ifBlank { "—" })
        add("Description" to text(CLD.description))
    }
    val behavior = buildList {
        if (def == null) return@buildList
        add("Time zone" to timeZoneText(info[CLD.timeZone].toOptStr(), Clock.System.now()))
        add("User labels" to fromTemplate(CLD.userLabels, list(info[CLD.userLabels].toJsonListOfStrings())))
        // Each label's note (issue #1660), listed only when there is one.
        val notes = info[CLD.userLabelNotes].toJsonMapOrEmpty().mapValues { it.value.toOptStr().orEmpty() }
        if (notes.isNotEmpty()) add("Label notes" to fromTemplate(CLD.userLabelNotes, notes.entries.joinToString("; ") { "${it.key}: ${it.value}" }))
        // The value in force (issue #1308): the client's, its template's, else the platform's, said as such.
        val session = inForceText(CLD.sessionHours, info, def.platformDefaults)
        add(humanizeFieldName(CLD.sessionHours) to fromTemplate(CLD.sessionHours, session))
        val refresh = inForceText(CLD.refreshIntervalSeconds, info, def.platformDefaults)
        val refreshMarked = if (info[CLD.refreshIntervalSeconds] != null) marked(CLD.refreshIntervalSeconds, refresh) else refresh
        add(humanizeFieldName(CLD.refreshIntervalSeconds) to fromTemplate(CLD.refreshIntervalSeconds, refreshMarked))
        // How a change reaches the forms (issue #1741): the client's choice, then the deployment's limit.
        add("Form states" to formStatesRowText(info[CLD.manualFormStates] == true, row?.formStatesAutoLimit))
        // Whether its members see other people's addresses (issue #1937).
        add("Email addresses" to if (info[CLD.membersSeeEmails] == true) "Members see them" else "Members see names only")
    }
    val platform = buildList {
        if (def == null) return@buildList
        // The authority the platform sets (#820, #1107): a client's own administrator sees it, marked.
        for (key in listOf(CLD.audience, CLD.usageType, CLD.customerId)) add(humanizeFieldName(key) to marked(key, text(key)))
        add("Extends" to marked(CLD.extendsFromClientId, text(CLD.extendsFromClientId)))
        add("Domain" to marked(CLD.domainPrefix, info[CLD.customDomain].toOptStr() ?: info[CLD.domainPrefix].toOptStr()?.let { "$it (prefix)" } ?: "—"))
        add("Web resources" to fromTemplate(CLD.webResourcesId, marked(CLD.webResourcesId, text(CLD.webResourcesId))))
    }
    val runs = buildList {
        row?.let { add("Definition" to clientOriginText(it.origin, it.storedConfigs)) }
        if (def != null) {
            add("Enabled in" to marked(CLD.enabledEnvironments, list(info[CLD.enabledEnvironments].toJsonListOfStrings())))
            add("Static config" to marked(CLD.staticConfig, if (info[CLD.staticConfig] == true) "Yes" else "No"))
            add("Preload" to marked(CLD.preload, if (info[CLD.preload] == true) "Yes" else "No"))
        }
        row?.planUsage?.let { usage -> add("Plan" to planUsageText(usage)) }
    }
    return listOf(
        SummaryGroup(ClientPresentationFields.Section.about.heading, PFRAG.aboutNs, about),
        SummaryGroup(ClientPresentationFields.Section.behavior.heading, PFRAG.behaviorNs, behavior),
        SummaryGroup(ClientPresentationFields.Section.platform.heading, PFRAG.platformNs, platform),
        SummaryGroup(runsGroupHeading, PFRAG.runsNs, runs),
    ).filter { it.rows.isNotEmpty() }
}

/** Every row of [clientSummaryGroups], in order: the summary as one list, for what reads a row by its label. Pure. */
fun clientSummaryRows(clientId: String, row: ClientOverview?, def: ClientDefinitionView?, canSeeAllClients: Boolean): List<Pair<String, String>> =
    clientSummaryGroups(clientId, row, def, canSeeAllClients).flatMap { it.rows }

/** A link in the client page's header (issue #1397): its words, and where it goes -- null for a count with nowhere to go. */
class HeaderLink(val text: String, val href: String?)

/**
 * The line of links under a client's name (issue #1397): its forms and users, counted, each opening the listing
 * behind it ([clientSummaryHref], as the Clients listing's counts do), then its **Reports**. For a client this node
 * carries, which is where those pages work; one it does not carry has its counts only, as text, and no Reports. Pure,
 * and covered under `jsNodeTest`.
 */
fun clientHeaderLinks(row: ClientOverview?, acrossClients: Boolean, clientId: String): List<HeaderLink> {
    if (row == null) return emptyList()
    val present = row.status == ClientStatus.present.name
    return buildList {
        add(HeaderLink(countWord(row.forms, "form"), clientSummaryHref(summaryFormsRow, row, acrossClients)))
        val users = countWord(row.users, "user") + if (row.unclaimedUsers == 0) "" else " (${row.unclaimedUsers} unclaimed)"
        add(HeaderLink(users, clientSummaryHref(summaryUsersRow, row, acrossClients)))
        // Named by client only for an administrator who looks across them; a scoped one's reports are their own.
        if (present) add(HeaderLink("Reports", reportsHref(clientId.takeIf { acrossClients })))
    }
}

/** "1 form", "3 forms". */
private fun countWord(n: Int, noun: String): String = if (n == 1) "1 $noun" else "$n ${noun}s"

/**
 * The chips beside a client's name (issue #1397): its load ([clientLoadText]), and what it is to a sandbox -- whose
 * sandbox it is, or that it has one. Pure, and covered under `jsNodeTest`.
 */
fun clientStatusChips(row: ClientOverview?, issueCount: Int, warningCount: Int = 0): List<String> {
    if (row == null) return emptyList()
    return buildList {
        add(clientLoadText(row.status, issueCount, warningCount))
        when {
            row.sandboxOf != null -> add("Sandbox of ${row.sandboxParentName}")
            row.hasSandbox -> add("Has a sandbox")
        }
    }
}

/**
 * The line under the chips that says how a save on the page takes effect (issue #1397), before anything is edited:
 * the answer every editor below says beside its own save ([saveEffectText], [pageEditing]). Null for a client
 * that takes nothing stored here, whose page saves nothing. Pure, and covered under `jsNodeTest`.
 */
fun clientSaveEffectLine(row: ClientOverview?, editing: PageEditing): String? = when {
    row?.staticHere == true -> null
    // A visitor kept out of a demo client's configuration (issue #1668): why the page changes nothing for them.
    row?.configLocked != null -> "${row.configLocked} Its configuration is shown here, and not changed."
    // A client edited in its sandbox (issue #1824): the page leads there, after this line.
    editing.changedInSandbox -> "Its configuration is shown here, and changed in its sandbox, where a change is previewed and published:"
    row?.sandboxOf != null ->
        "Changes made here are drafts of ${row.sandboxParentName}'s configuration, which this sandbox shows until they are published."
    editing.savesDraft -> "Changes made here are drafts, shown in the client's sandbox until they are published."
    else -> "Changes made here are live for the client's people at once."
}

/**
 * The banner under the header while configuration waits to be published (issue #1397): how many of the client's
 * stored configurations have a latest revision that could be published, or checked, from the table below
 * ([selectableBundles]); null when none has. Pure, and covered under `jsNodeTest`.
 */
fun unpublishedBannerText(row: ClientOverview?, configs: List<ConfigSummaryView>?): String? {
    val n = configs?.let { selectableBundles(row, it).size } ?: 0
    return when (n) {
        0 -> null
        1 -> "1 configuration has unpublished changes."
        else -> "$n configurations have unpublished changes."
    }
}

/**
 * The menu items the client's own people may be offered (issue #1397), which the Menu panel lists unless asked for
 * every item: all but those shipped for the deployment's own people ([MenuItemView.deploymentOnly], the backend's to
 * say) -- its operators, a test instance, a debug session -- unless the client changed one, which always shows, as
 * does a group any listed item sits under. Pure, and covered under `jsNodeTest`.
 */
fun menuItemsForPeople(items: List<MenuItemView>): List<MenuItemView> {
    fun forPeople(item: MenuItemView): Boolean = !item.deploymentOnly || item.stored
    val parents = items.filter(::forPeople).mapNotNull { it.parentId }.toSet()
    return items.filter { forPeople(it) || it.itemId in parents }
}

/**
 * What the collapsed Menu panel says of itself (issue #1397): how many home-menu items the client's configuration
 * changes, from the overrides report's rows ([changedItems]). Pure, and covered under `jsNodeTest`.
 */
fun menuPanelSummary(changedItems: Int): String = when (changedItems) {
    0 -> "Shipped as is"
    1 -> "1 item changed by this client"
    else -> "$changedItems items changed by this client"
}

/**
 * The definition's Form states row (issue #1741): by hand when the client asks for that ([manual]); otherwise as a
 * change is saved while the client holds no more than the deployment's [autoLimit] forms -- or not at all when the
 * deployment brings none up to date that way. The limit is the overview row's, unknown (null) without one. Pure.
 */
fun formStatesRowText(manual: Boolean, autoLimit: Int?): String = when {
    manual -> "Brought up to date by hand, or by the nightly recalculation"
    autoLimit == null -> "Brought up to date as a change is saved, while the client holds few forms"
    autoLimit <= 0 -> "Brought up to date by hand, or by the nightly recalculation: this deployment does none as a change is saved"
    else -> "Brought up to date as a change is saved, while the client holds no more than $autoLimit forms"
}
