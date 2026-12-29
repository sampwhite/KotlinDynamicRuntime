package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.app.IdleRefresh
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.site.CSITE
import com.dynamicruntime.common.site.MemberSites
import com.dynamicruntime.common.site.SITE
import com.dynamicruntime.common.site.SitePlaceholder
import com.dynamicruntime.common.site.SiteSignIn
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.ADEP
import com.dynamicruntime.common.user.SessionLifetime
import com.dynamicruntime.common.util.toOptStr

/**
 * The administrative view of which clients this deployment carries (issue #343).
 *
 * Three endpoints -- the client listing, one client's definition, and the cross-client summary listing (issue
 * #672) -- plus the options provider behind `clientAttribute()`, which answers from the same set as the listing.
 * The endpoints are in the **`admin`** section -- so they take [ROLE.admin] *and* the [ROLE.allClients]
 * capability, the path prefix being the access control. Both, because the question each answers is a
 * cross-client one: a client-scoped administrator does not get a narrowed version of the listing, they get
 * nothing, since the only client they could be shown is the one they already know they are in.
 *
 * The listing reports what was **declared and survived**, which is the useful thing rather than the tidy one: a client
 * whose definition was refused is simply not here, and on a production node that refusal is in the startup log
 * beside the reason (see [checkClientDefs]). This listing is not the place to explain an absence: it feeds choice
 * lists too, which a client-scoped caller reads. The full-scope summary listing is, with its `allKnown` option
 * (issue #828): every client this node knows of, each with its status and the issues that say why.
 *
 * The module is named `clientCatalog`, not `clientAdmin` (issue #466). This is a *catalog of clients*, served
 * full-scope under the `admin` section; `clientAdmin` now names the opposite thing -- the client-*scoped*
 * administration section -- and one name reading both ways was the ambiguity #466 cleared.
 */
fun clientCatalogSchema(cxt: KdrCxt): SchModule = schemaModule(cxt, CLD.catalogNamespace) {
    ClientDef.defineInfoType(this)
    // And the form a write must give one in (issue #1051), which the `kdr:clientDef` slot's declaration refers to.
    ClientDef.defineInfoType(this, written = true)

    listEndpoint(
        ADEP.clients,
        "Lists the clients enabled in this environment, as they were declared.",
        outputRef = CLD.infoTypeName,
        // No `limit` field: a deployment's clients are a declared set loaded at boot, small enough that
        // paging it would be pretending it came from somewhere it did not.
        noLimit = true,
    ) { c, _ ->
        namableClients(c).map { it.toInfo() }
    }

    // The choice list behind every attribute marked `clientAttribute()` (issue #413). Declared in the same
    // block as the listing it agrees with, so the two cannot answer differently about who may name what. It answers
    // per caller, so a client's stored schema may name it too (issue #1193).
    optionsProvider(CLD.clientOptions, storedConfigMayName = true) { c, _ ->
        namableClients(c).map { SchOption(it.clientId, clientLabel(it.clientId, it.name)) }
    }

    // --- one client's definition + a cross-client summary listing (issue #672) ------------------------------
    //
    // Both are full-scope (the `admin` section takes `allClients`), because they answer a cross-client question:
    // an `allClients` administrator retrieves another client's rules so a formDocs surface can list, filter,
    // edit and create in *that* client's terms. This is the backend those surfaces read from; the forms list's
    // choose-a-client reads the summary listing.
    //
    // What they do NOT carry is the *resolved* trait schema. A trait's `dataSchema` is a bare `$ref` into the
    // client's `$defs` (an altered trait resolves only in that client's variant store), and the endpoint catalog
    // already resolves a named client's schema and ships the `$defs` bag -- `GET /schema/endpoints?client=X`
    // (`SchemaService.catalogSurface`). So the retrieve reports the *definition* the catalog does not (attributes,
    // supported traits, usage columns, workflow ids) and the form/edit surfaces read the schema from the catalog
    // with `client=`, rather than this endpoint duplicating it (issue #672 review, option b).
    //
    // `testFeatures` never leaks here: the retrieve projects `ClientDef.toInfo()` off the **present** definition,
    // which `ClientService` has already neutralized on a non-test node (issue #696), so the field is simply
    // absent off a test instance whatever the stored row held. No per-endpoint strip is needed.

    // One of a client's traits, as metadata. The map and this schema are the shared trait projection
    // (`GedraTrait.toMetadataMap` / `traitMetadataFields`, issue #702) -- the same shape the config serializer
    // writes, minus the config-only extras. Not the resolved field schema; see the note above.
    type(CLD.traitInfoTypeName) {
        type = SCT.kObject
        description = "One of a client's traits: its id, generated entry type, and applicable gedra kinds."
        traitMetadataFields()
    }

    // One of a client's trait-usage rules -- a listing column and its search behavior (issues #537, #538). The
    // shared usage projection (`ClientTraitUsage.toRuleMap` / `usageRuleFields`, issue #702) without `display`,
    // the internal expression an admin view has no use for.
    type(CLD.usageInfoTypeName) {
        type = SCT.kObject
        description = "One of a client's trait-usage rules: a listing column and how its value searches."
        usageRuleFields(includeDisplay = false)
    }

    // One configuration issue a check forgave (issue #840). Here, in the module every node loads, so the config
    // endpoints (app-only) reference it by its qualified name.
    type(CLD.configIssueTypeName) {
        type = SCT.kObject
        description = "A problem found in a client's configuration and forgiven, or a warning about it: what was wrong, " +
            "what was dropped or kept, and where the definition came from."
        property(GCI.message, "What is wrong.", required = true)
        property(GCI.degradedTo, "What was dropped, and what kept, so the node could carry on.", required = true)
        property(GCI.client, "The client holding the offending definition (`global` for a component's own).")
        property(GCI.storedConfigId, "The stored configuration holding it, when it came from the database.")
        property(GCI.elementKind, "What kind of definition is at fault: config, client, workflow, function, type or usage.")
        property(GCI.elementId, "Which one: its id within its kind.")
        property(GCI.origin, "Where the offending definition came from: code, or stored configuration.", required = true) {
            options(GedraConfigOrigin.entries)
        }
        property(
            GCI.warning,
            "True when this is a warning: the definition was kept as written, though it very likely does not do what was " +
                "meant. Absent on a problem that was forgiven.",
        ) { type = SCT.boolean }
    }

    // One of the client's live member sites (issue #2190): a website of its own, apart from the application.
    type(CSITE.typeName) {
        type = SCT.kObject
        description = "A live member site whose visitors join the client: a website of the client's own, which the deployment " +
            "made live by naming it in ${SITE.liveEnvVar.name}."
        property(CSITE.name, "The site's name.", required = true)
        property(CSITE.description, "What the site is for.", required = true) { emptyIsAbsent = false }
        property(CSITE.address, "Where this node serves the site's pages, as a path. Absent when they are served elsewhere.")
        property(
            CSITE.signIn,
            "Who signs in through the site: anyone, who joins the client by it; only its existing users; or nobody.",
            required = true,
        ) { options(SiteSignIn.entries) }
        property(
            CSITE.shownToEveryone,
            "Whether its pages are shown to every visitor, whatever client they are signed in to.",
            required = true,
        ) { type = SCT.boolean }
        property(
            CSITE.shownToCaller,
            "Whether the caller, as they are signed in now, is shown its pages rather than a placeholder. Absent when the " +
                "pages are served elsewhere, since the site then decides that itself.",
        ) { type = SCT.boolean }
    }

    type(CLD.definitionTypeName) {
        type = SCT.kObject
        description = "One client's definition: its attributes, supported traits, usage rules and workflow ids."
        property(CLD.client, "The client's attributes.", required = true) { ref(CLD.infoTypeName) }
        property(
            CLD.storedDefinition,
            "On the scoped retrieve: the client's stored definition as its latest revision holds it (issue #1026), " +
                "when it has one -- what an edit starts from, which differs from the attributes the client runs by " +
                "an unpublished draft and by what a template fills in. Absent for a client defined in code, " +
                "for a sandbox, and on the full-scope retrieve.",
        ) { ref(CLD.infoTypeName) }
        property(CLD.storedDefinitionConfig, "With storedDefinition: the name of the stored configuration holding it.")
        property(
            CLD.templateFills,
            "On the scoped retrieve (issue #1621): what the client's template supplies of the definition it runs, by key -- " +
                "the ${CLD.webResourcesId}, ${CLD.sessionHours} and ${CLD.refreshIntervalSeconds} the client leaves unset, " +
                "and the template's ${CLD.includedTraits} and ${CLD.userLabels} the client does not name itself. Absent " +
                "for a client built on no template.",
        ) {
            type = SCT.kObject
            property(CLD.webResourcesId, "The template's web resources package, which the client presents.")
            property(CLD.sessionHours, "The template's session lifetime, in hours.") { type = SCT.integer }
            property(CLD.refreshIntervalSeconds, "The template's refresh interval, in seconds.") { type = SCT.integer }
            property(CLD.includedTraits, "The traits the template includes that the client does not name.") {
                type = SCT.array
                items { type = SCT.string }
            }
            property(CLD.userLabels, "The template's user labels that the client does not name.") {
                type = SCT.array
                items { type = SCT.string }
            }
            property(CLD.userLabelNotes, "The template's notes on its user labels that the client does not write over.") {
                mapOfValues { type = SCT.string }
            }
        }
        property(
            CLD.platformDefaults,
            "On the scoped retrieve (issue #1308): the deployment's values of the fields a client may leave unset to take " +
                "them, so a page can say what an unset one means.",
        ) {
            type = SCT.kObject
            // Naming the variables here also declares them at boot, when this schema is built (EnvVarRegistry).
            property(CLD.sessionHours, "The deployment's default session lifetime, in hours (${SessionLifetime.sessionHoursEnvVar.name}).", required = true) {
                type = SCT.integer
            }
            property(
                CLD.maxSessionHours,
                "The most a client's own session lifetime may be, in hours (${SessionLifetime.sessionMaxHoursEnvVar.name}).",
                required = true,
            ) {
                type = SCT.integer
            }
            property(CLD.refreshIntervalSeconds, "The deployment's refresh interval, in whole seconds, at least one.", required = true) {
                type = SCT.integer
            }
        }
        property(
            CLD.present,
            "Whether this node carries the client. False for one whose definition a check dropped -- returned " +
                "anyway, with its issues, so the reason is visible; its traits, usages and workflows are then empty.",
            required = true,
        ) { type = SCT.boolean }
        property(CLD.issues, "Problems found in the client's configuration and forgiven (issue #840).", required = true) {
            type = SCT.array
            items { ref(CLD.configIssueTypeName) }
        }
        property(CLD.traits, "The traits this client supports (metadata; read the schema from the endpoint catalog).", required = true) {
            type = SCT.array
            items { ref(CLD.traitInfoTypeName) }
        }
        property(CLD.usages, "The client's listing columns / search rules.", required = true) {
            type = SCT.array
            items { ref(CLD.usageInfoTypeName) }
        }
        property(CLD.workflows, "The ids of the workflows this client sees.", required = true) {
            type = SCT.array
            items { type = SCT.string }
        }
        property(
            CLD.memberSites,
            "The live member sites whose visitors join this client (issue #2190), none for most clients. A site a component " +
                "declares and the deployment does not run is not among them.",
            required = true,
        ) {
            type = SCT.array
            items { ref(CSITE.typeName) }
        }
    }

    type(CLD.summaryTypeName) {
        type = SCT.kObject
        description = "A cross-client overview row: a client and a brief summary of what it defines."
        property(CLD.clientId, "The client's unique key.", required = true)
        // `emptyIsAbsent = false`: an empty name is a handled state (clientLabel falls back to the id), so it
        // must not read as a missing required field (issue #672 review).
        property(CLD.name, "The client's presented name.", required = true) { emptyIsAbsent = false }
        property(CLD.workflowIds, "The ids of the workflows this client sees.", required = true) {
            type = SCT.array
            items { type = SCT.string }
        }
        property(CLD.traitIds, "The trait ids this client supports.", required = true) {
            type = SCT.array
            items { type = SCT.string }
        }
        property(CLD.usageLabels, "The client's listing-column labels.", required = true) {
            type = SCT.array
            items { type = SCT.string }
        }
        property(CLD.hasCoreDetails, "Whether the client declares a core details workflow (issue #695): a forms surface working in " +
            "this client then offers its status filter.", required = true) {
            type = SCT.boolean
        }
        property(CLD.status, "Where the client stands on this node (issue #828).", required = true) {
            options(ClientStatus.entries)
        }
        property(CLD.issues, "Problems found in the client's configuration and forgiven (issue #840).", required = true) {
            type = SCT.array
            items { ref(CLD.configIssueTypeName) }
        }
    }

    itemEndpoint(
        ADEP.clientDefinition,
        "One client's definition: its attributes, supported traits, usage rules and workflow ids.",
        HttpMethod.GET,
        outputRef = CLD.definitionTypeName,
        inputFields = { field(CLD.client, "The client to retrieve.", required = true) },
        // Reads a client's stored definition, so opt into the config sync (issue #618): a peer's write to this
        // client's config is picked up before the read rather than served stale.
        needsClientConfig = true,
    ) { c, request ->
        clientDefinitionItem(c, request[CLD.client].toOptStr().orEmpty())
    }

    listEndpoint(
        ADEP.clientSummaries,
        "Every present client with a brief summary: its workflow ids, trait ids and usage-column labels -- or, with " +
            "allKnown, every client this node knows of, each with its status.",
        outputRef = CLD.summaryTypeName,
        inputFields = {
            field(
                CLD.allKnown,
                "Also list every client this node knows of but does not carry -- not enabled here, dropped by a " +
                    "check, or known only from stored configuration -- each with its status (issue #828).",
            ) { type = SCT.boolean }
        },
        // The clients are a declared set loaded at boot, small enough that paging would pretend otherwise -- as
        // the `/admin/clients` listing above says for the same reason.
        noLimit = true,
        needsClientConfig = true,
    ) { c, request ->
        val present = namableClients(c).map { clientSummaryOf(c, it) }
        if (request[CLD.allKnown] == true) present + absentClientSummaries(c) else present
    }
}

/** The ids of the workflows [clientId] sees (issue #672); its own plus the inherited global ones. */
internal fun workflowIdsFor(cxt: KdrCxt, clientId: String): List<String> =
    WorkflowService.get(cxt).forClient(clientId).workflows.keys.toList()

/**
 * The definition item for [clientId], as the retrieve answers it: the present definition, else the dropped one with
 * its issues, else a 404 ([droppedClientDefinitionOf] says which). Shared by the full-scope retrieve and the scoped
 * one (issue #904), so the two cannot answer differently about the same client.
 */
internal fun clientDefinitionItem(
    cxt: KdrCxt,
    clientId: String,
    /** Whether to read and return the stored definition too (issue #1026) -- the scoped retrieve, which the Clients page reads. */
    withStored: Boolean = false,
): Map<String, Any?> {
    val def = ClientService.get(cxt).present(clientId)
    return if (def != null) clientDefinitionOf(cxt, def, withStored) else droppedClientDefinitionOf(cxt, clientId)
}

/** One client's definition for the retrieve endpoint (issue #672): its attributes, the traits it **supports**
 *  (as metadata -- the resolved schema is read from the endpoint catalog with `client=`), its usage rules, and
 *  the ids of the workflows it sees. Reads the *present* (neutralized) definition, so `testFeatures` is already
 *  absent off a test instance. */
private fun clientDefinitionOf(cxt: KdrCxt, def: ClientDef, withStored: Boolean): Map<String, Any?> {
    val schema = SchemaService.get(cxt)
    // The shared projections (issue #702): a trait's metadata as the serializer writes it, and a usage rule
    // without its internal `display` expression.
    val traits = schema.supportedGedraTraitsFor(def.clientId, def).map { it.toMetadataMap() }
    val usages = schema.traitUsagesFor(def.clientId).map { it.toRuleMap(includeDisplay = false) }
    return buildMap {
        put(CLD.client, def.toInfo())
        // Read only where asked for: the full-scope retrieve is on every node, and its callers do not edit.
        if (withStored) {
            storedDefinitionOf(cxt, def.clientId)?.let { (configName, stored) ->
                put(CLD.storedDefinition, stored)
                put(CLD.storedDefinitionConfig, configName)
            }
            put(
                CLD.platformDefaults,
                mapOf(
                    CLD.sessionHours to SessionLifetime.deploymentHours(cxt),
                    CLD.maxSessionHours to SessionLifetime.maxHours(cxt),
                    // Rounded to the nearest second, at least one: a deployment may tune it below what a client may set.
                    CLD.refreshIntervalSeconds to maxOf(1, (IdleRefresh.deploymentMillis(cxt) + 500) / 1000),
                ),
            )
            // What its template supplies of what it runs (issue #1621), so the page can say which values are the template's.
            ClientService.get(cxt).templateFills(def.clientId).takeIf { it.isNotEmpty() }?.let { put(CLD.templateFills, it) }
        }
        put(CLD.present, true)
        put(CLD.issues, ClientConfigIssues.get(cxt).issuesFor(def.clientId).map { it.toWireMap() })
        put(CLD.traits, traits)
        put(CLD.usages, usages)
        put(CLD.workflows, workflowIdsFor(cxt, def.clientId))
        put(CLD.memberSites, memberSitesOf(cxt, def.clientId))
    }
}

/**
 * The client's stored definition as its latest revision holds it (issue #1026), redacted for emission as every
 * stored read is (`testFeatures` off a test instance, #696) -- or null for a client with none stored, one defined in
 * source code. A sandbox holds no configuration of its own, so for one it is its parent's (issue #1358): what the
 * sandbox runs, and what its page's editors change, as drafts of the parent's.
 */
private fun storedDefinitionOf(cxt: KdrCxt, clientId: String): Pair<String, Map<String, Any?>>? {
    val owner = sandboxParentOf(clientId) ?: clientId
    val holder = ClientStoredEdit.definitionHolder(cxt.mkSubContext("storedDefinition", owner)) ?: return null
    val stored = holder.slotsForEmission(cxt.instanceConfig.isTestInstance)[CCT.clientDef]?.firstOrNull() ?: return null
    return holder.configId.baseId to stored
}

/**
 * The definition of a client this node does **not** carry because a check dropped it (issue #840): its declared
 * attributes, nothing it supports, and the issues that say why. Anything else absent -- a client nobody declared,
 * or one declared but not enabled here -- is a 404, the house contract for a retrieve of a missing resource (see
 * GedraEndpoints' formDoc get) rather than a null item, which would fail output validation. A client whose whole
 * configuration was refused has no declared definition to show; its 404 carries the issues in its message.
 *
 * Theme: #CFGFG.
 */
private fun droppedClientDefinitionOf(cxt: KdrCxt, clientId: String): Map<String, Any?> {
    // A warning (issue #1948) dropped nothing, so it says nothing about why a client is absent.
    val issues = ClientConfigIssues.get(cxt).issuesFor(clientId).filterNot { it.warning }
    // Known but not enabled here is an ordinary absence, not a dropped definition.
    if (issues.isEmpty() || ClientService.get(cxt).known(clientId) != null) {
        throw KdrException("No present client '$clientId'.", code = EXC.notFound)
    }
    val declared = ClientService.get(cxt).declared(clientId)
        ?: throw KdrException(
            "No present client '$clientId': its configuration was not loaded. " +
                issues.joinToString(" ") { "${it.message} ${it.degradedTo}" },
            code = EXC.notFound,
        )
    return mapOf(
        CLD.client to declared.toInfo(),
        CLD.present to false,
        CLD.issues to issues.map { it.toWireMap() },
        CLD.traits to emptyList<Any?>(),
        CLD.usages to emptyList<Any?>(),
        CLD.workflows to emptyList<Any?>(),
        // Live all the same, though a visitor is told the client is missing.
        CLD.memberSites to memberSitesOf(cxt, clientId),
    )
}

/** The live member sites whose visitors join [clientId] (issue #2190), as its definition lists them ([CSITE]). */
private fun memberSitesOf(cxt: KdrCxt, clientId: String): List<Map<String, Any?>> =
    MemberSites.ofClient(cxt.instanceConfig, clientId).map { site ->
        buildMap {
            put(CSITE.name, site.name)
            put(CSITE.description, site.description)
            put(CSITE.signIn, site.signIn.name)
            put(CSITE.shownToEveryone, site.shownToEveryone)
            MemberSites.addressOf(cxt.instanceConfig, site.name)?.let {
                put(CSITE.address, it)
                put(CSITE.shownToCaller, SitePlaceholder.admits(cxt, site))
            }
        }
    }

/** One row of the cross-client summary listing (issue #672): a client and short lists of what it defines. */
private fun clientSummaryOf(cxt: KdrCxt, def: ClientDef): Map<String, Any?> {
    val schema = SchemaService.get(cxt)
    return mapOf(
        CLD.clientId to def.clientId,
        CLD.name to def.name,
        CLD.workflowIds to workflowIdsFor(cxt, def.clientId),
        CLD.traitIds to schema.supportedGedraTraitsFor(def.clientId, def).map { it.traitId },
        CLD.usageLabels to schema.traitUsagesFor(def.clientId).map { it.label },
        CLD.hasCoreDetails to (WorkflowService.get(cxt).forClient(def.clientId).coreDetails != null),
        CLD.issues to ClientConfigIssues.get(cxt).issuesFor(def.clientId).map { it.toWireMap() },
        CLD.status to ClientStatus.present.name,
    )
}

/** A client this node knows of but does not carry (issue #828): its id, its name (the id, when nothing names it) and why. */
internal class AbsentClient(val clientId: String, val name: String, val status: ClientStatus)

/**
 * Every client this node knows of but does not carry (issue #828), by client id: one declared and kept but retired
 * ([ClientStatus.retired], issue #1111) or not enabled here ([ClientStatus.notEnabled]); one declared but dropped by a
 * check ([ClientStatus.dropped]); and one known only from stored configuration or its issues, with no loaded config
 * declaring it ([ClientStatus.storedOnly]). What the summary listing's `allKnown` and the administrators' overview (issue #904)
 * both list, so an administrator asking why a client is not working sees the client, not its absence. Costs one
 * query for the stored clients.
 */
@Suppress("DestructuringDeclaration")
internal fun absentClients(cxt: KdrCxt): List<AbsentClient> {
    val service = ClientService.get(cxt)
    val present = service.presentClients.map { it.clientId }.toSet()
    val absent = LinkedHashMap<String, Pair<ClientStatus, String>>()
    for (def in service.clients.values) {
        if (def.clientId !in present) absent[def.clientId] = (if (def.retired) ClientStatus.retired else ClientStatus.notEnabled) to def.name
    }
    for (def in service.declaredClients()) {
        if (def.clientId !in present) absent.putIfAbsent(def.clientId, ClientStatus.dropped to def.name)
    }
    val stored = GedraConfigService.get(cxt).storedClients(cxt) + ClientConfigIssues.get(cxt).clients()
    for (client in stored) {
        if (client == GID.globalClient || client in present) continue
        absent.putIfAbsent(client, ClientStatus.storedOnly to client)
    }
    return absent.entries.sortedBy { it.key }.map { (client, statusAndName) ->
        AbsentClient(client, statusAndName.second, statusAndName.first)
    }
}

/**
 * A summary row for each of [absentClients]: its issues, which say why, and nothing it defines -- it defines
 * nothing here.
 */
private fun absentClientSummaries(cxt: KdrCxt): List<Map<String, Any?>> {
    val issues = ClientConfigIssues.get(cxt)
    return absentClients(cxt).map { absent ->
        mapOf(
            CLD.clientId to absent.clientId,
            CLD.name to absent.name,
            CLD.workflowIds to emptyList<String>(),
            CLD.traitIds to emptyList<String>(),
            CLD.usageLabels to emptyList<String>(),
            CLD.hasCoreDetails to false,
            CLD.issues to issues.issuesFor(absent.clientId).map { it.toWireMap() },
            CLD.status to absent.status.name,
        )
    }
}

/**
 * The clients this caller may name: every one this node carries for an [ROLE.allClients] holder, and their own
 * alone for everybody else (issue #413).
 *
 * **One rule, read by two surfaces.** The listing above is fenced to `allClients` by its section, so it could
 * as well have said `presentClients` and been right today -- but a sourced choice list is served to *any*
 * caller with a client attribute in front of them, including a client-scoped administrator, and that one
 * cannot. Written twice, the two would agree until somebody changed the fence on one of them. #390 was
 * exactly that shape, and its lesson was that a comment saying two lists must match is not a mechanism.
 *
 * It restates no policy of its own: `catalogClient` and `assignableClient` already refuse a foreign client
 * without the capability, and they keep doing the refusing. This decides what to *offer*, which is a weaker
 * question -- an attribute may be offered a list and still have its value checked by the handler that
 * receives it, and a client attribute always is.
 */
fun namableClients(cxt: KdrCxt): List<ClientDef> {
    val service = ClientService.get(cxt)
    if (cxt.userProfile.roles.contains(ROLE.allClients)) {
        return service.presentClients
    }
    // Their own, when this node carries it. A caller whose client is absent is offered nothing rather than a
    // list they cannot use -- the same answer `hasEndpoints` gives for the same reason.
    return listOfNotNull(service.present(cxt.userProfile.client))
}
