package com.dynamicruntime.common.startup

import com.dynamicruntime.common.annotation.KdrPrivate
import com.dynamicruntime.common.cfact.CFactDef
import com.dynamicruntime.common.cfact.CFactRegistries
import com.dynamicruntime.common.cfact.CFactRegistry
import com.dynamicruntime.common.cfact.CFactSource
import com.dynamicruntime.common.cfact.LabelFacts
import com.dynamicruntime.common.cfact.buildCFactRegistries
import com.dynamicruntime.common.cfact.referencedNames
import com.dynamicruntime.common.content.CMK
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.content.PageFeedSource
import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.context.ClientSchemaSource
import com.dynamicruntime.common.context.DebugTagDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrSchemaStore
import com.dynamicruntime.common.context.UPF
import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.counter.CounterService
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.KdrEndpoint
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.endpoint.defaultEndpointListLimit
import com.dynamicruntime.common.endpoint.renderEndpoint
import com.dynamicruntime.common.endpoint.resolveEndpointInputType
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.ClientTraitUsage
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.GCFG
import com.dynamicruntime.common.gedra.GID
import com.dynamicruntime.common.gedra.GU
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigIssue
import com.dynamicruntime.common.gedra.GedraCreateCheck
import com.dynamicruntime.common.gedra.GedraPrepForSaveFn
import com.dynamicruntime.common.gedra.GedraStateDeriver
import com.dynamicruntime.common.gedra.GedraTrait
import com.dynamicruntime.common.gedra.GedraWriteGuard
import com.dynamicruntime.common.gedra.GedraWriteHook
import com.dynamicruntime.common.gedra.ListingDef
import com.dynamicruntime.common.gedra.UsageColumn
import com.dynamicruntime.common.gedra.checkMode
import com.dynamicruntime.common.gedra.clientAttribute
import com.dynamicruntime.common.gedra.declaredColumns
import com.dynamicruntime.common.gedra.entryEditUnionDefs
import com.dynamicruntime.common.gedra.entryUnionDefs
import com.dynamicruntime.common.gedra.formDocsQueryDefName
import com.dynamicruntime.common.gedra.issue
import com.dynamicruntime.common.gedra.misplacedUnique
import com.dynamicruntime.common.gedra.nestedUniqueProblems
import com.dynamicruntime.common.gedra.reportConfigProblem
import com.dynamicruntime.common.gedra.reservedQueryFieldNames
import com.dynamicruntime.common.gedra.resolveColumns
import com.dynamicruntime.common.gedra.searchParamCollisions
import com.dynamicruntime.common.gedra.stateEntryUnionDefs
import com.dynamicruntime.common.gedra.supportedTraits
import com.dynamicruntime.common.gedra.usageColumnClashes
import com.dynamicruntime.common.gedra.withSearchProperties
import com.dynamicruntime.common.gedra.workflow.TraitWriteRules
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WfFunctionCreation
import com.dynamicruntime.common.gedra.workflow.requestLabels
import com.dynamicruntime.common.home.HDOC
import com.dynamicruntime.common.http.request.ContextRoot
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.http.request.RequestService
import com.dynamicruntime.common.http.request.sectionOf
import com.dynamicruntime.common.job.JobDef
import com.dynamicruntime.common.schema.LayoutPullHit
import com.dynamicruntime.common.schema.LogSchema
import com.dynamicruntime.common.schema.MSCH
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchFormOptionsProvider
import com.dynamicruntime.common.schema.SchFunctionCreation
import com.dynamicruntime.common.schema.SchLayout
import com.dynamicruntime.common.schema.SchMetaSchema
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.schema.SchOptionsProvider
import com.dynamicruntime.common.schema.SchStdKeywords
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.SchWriteFunction
import com.dynamicruntime.common.schema.collectDefs
import com.dynamicruntime.common.schema.collectLayouts
import com.dynamicruntime.common.schema.errorMessageProblems
import com.dynamicruntime.common.schema.functionKindDefs
import com.dynamicruntime.common.schema.layoutFieldProblems
import com.dynamicruntime.common.schema.layoutPullProblems
import com.dynamicruntime.common.schema.layoutTemplateProblems
import com.dynamicruntime.common.schema.misplacedComputedProblems
import com.dynamicruntime.common.schema.optionsSourceProblems
import com.dynamicruntime.common.schema.pageFunctionsByType
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.schema.requiredGateProblem
import com.dynamicruntime.common.schema.requiredVisibleWhenProblems
import com.dynamicruntime.common.schema.resolveDeliveredLayouts
import com.dynamicruntime.common.schema.resolveExtensions
import com.dynamicruntime.common.schema.resolveOptionsSources
import com.dynamicruntime.common.schema.resolveWriteFunctions
import com.dynamicruntime.common.schema.skippedWriteFunction
import com.dynamicruntime.common.schema.visibleWhenProblems
import com.dynamicruntime.common.schema.withTypedWorkflowFunctions
import com.dynamicruntime.common.schema.withTypedWriteFunctions
import com.dynamicruntime.common.schema.writeFunctionProblems
import com.dynamicruntime.common.test.SIM
import com.dynamicruntime.common.user.AdminRules
import com.dynamicruntime.common.user.EnvGate
import com.dynamicruntime.common.user.PublicTestDeployment
import com.dynamicruntime.common.user.SandboxAccess
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.refreshActingRoles
import com.dynamicruntime.common.util.addDays
import com.dynamicruntime.common.util.checkTemplateSyntax
import com.dynamicruntime.common.util.formatDate
import com.dynamicruntime.common.util.loneFieldPath
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMap
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Startup service that compiles the collected schema into the read-only
 * [KdrSchemaStore]. In [onCreate] it captures the [SchemaCollector] (which
 * components have populated, and which other startup services may still add to);
 * in [checkInit] it parses the merged `$defs` into resolved [com.dynamicruntime.common.schema.SchType]s,
 * indexes the endpoints by path, and publishes the built store into the instance
 * config so [KdrSchemaStore.get] can find it.
 *
 * This is an initial port of dn's `DnSchemaService`: it does the collected-to-built
 * aggregation, without dn's builder-keyword resolution pass, because kd2's endpoint and
 * type schema are already realized eagerly by the `Sch*` builders.
 */
class SchemaService : ServiceInitializer, ClientSchemaSource {
    override val serviceName: String = SchemaService.serviceName

    @KdrPrivate
    var collector: SchemaCollector? = null

    @KdrPrivate
    var isInit: Boolean = false

    /**
     * Everything a request resolves against, published as **one** immutable object under a `@Volatile`
     * reference (issue #616): the global store, the per-client variants, and the cfact registries. They are
     * coupled -- every store carries the same endpoint map, and a client's cfacts and its variant must be from
     * the same configuration -- so they change together or not at all. A reader that has read the reference
     * holds a consistent set for as long as it likes; a reload assembles a new one off to the side and swaps
     * it in, the pattern `InternCache` uses. A request already in flight keeps the store it started with,
     * because `KdrCxt.getGlobalSchema` memoizes per request.
     */
    class SchemaSnapshot(
        val store: KdrSchemaStore,
        val clientStores: Map<String, KdrSchemaStore>,
        val cfactRegistries: CFactRegistries,
        /**
         * The collation keys of the **generated** endpoints (issue #1087) -- those a client's configuration made,
         * as against the declared ones and a client's copies of them. Kept beside the stores, and swapped with them,
         * because the catalog asks it of an endpoint it is about to show (issue #1128).
         */
        val generatedKeys: Set<String> = emptySet(),
        /**
         * The usage rules this snapshot's schema was built with (issue #1508), each client's own and global's under
         * the global client: what [columns] are resolved from, so they pair this snapshot's usages with its types
         * even when a failed reload republishes it after the collector moved on.
         */
        val usages: Map<String, List<ClientTraitUsage>> = emptyMap(),
    ) {
        /** [client]'s usage rules as this snapshot holds them: its own if it declared any, else global's. */
        fun usagesFor(client: String): List<ClientTraitUsage> = usages[client] ?: usages[GID.globalClient].orEmpty()

        /**
         * Each client's listing columns as this snapshot's schema resolves them (issue #1508), filled on first ask and
         * replaced with the snapshot -- so a reload resolves them afresh against the client's rebuilt types.
         */
        val columns = ConcurrentHashMap<String, List<UsageColumn>>()

        /**
         * The clients some endpoint is bound to (issue #1087): a client's copies of the client-shaped endpoints, and
         * any generated for it. Not the keys of [clientStores]: a client that varies nothing has no store of its own
         * and may still have endpoints generated for it, which the catalog must be able to show.
         */
        val clientsWithEndpoints: Set<String> by lazy { store.endpoints.values.mapNotNullTo(HashSet()) { it.client } }
    }

    @Volatile
    private var snapshot: SchemaSnapshot = SchemaSnapshot(KdrSchemaStore(), emptyMap(), CFactRegistries.empty)

    /** Serializes reloads against each other; readers never take it. */
    private val reloadLock = Any()

    /** The compiled schema store; empty until [checkInit] runs. */
    val schemaStore: KdrSchemaStore get() = snapshot.store

    /**
     * Retained from the boot for a running-node reload (issue #616): the forms-listing query type **before** the
     * global usage parameters were merged onto it -- the collector's copy is overwritten with the augmented one
     * at boot, so this is the only pristine copy -- and the shared endpoint set the client copies are minted
     * from. Both are the inputs a single client's rebuild needs and that nothing else retains.
     */
    private var queryBase: Any? = null
    private var sharedEndpoints: Map<String, KdrEndpoint> = emptyMap()

    /**
     * What a snapshot is assembled **from**, before anything generated is folded in (issue #1087): the global
     * document with the shared endpoints, each varying client's variant as it was built, and which clients vary.
     * Kept apart from the published [snapshot] because that one carries the generated types and endpoints in every
     * store, and a rebuild that started from it would compound them -- a client's variant would be overlaid on a
     * document already holding another client's generated types. Null until [checkInit]; replaced under [reloadLock],
     * and volatile because a config trial reads it without the lock.
     */
    private class SchemaBase(
        val store: KdrSchemaStore,
        val variants: Map<String, KdrSchemaStore>,
        val varyingClients: Set<String>,
    )

    @Volatile
    private var base: SchemaBase? = null

    /** A [GeneratedSurface] as [publishGenerated] admitted it: the endpoints this node serves of it, and its types parsed. */
    private class AdmittedSurface(val defs: Map<String, Any?>, val types: Map<String, SchType>, val endpoints: List<KdrEndpoint>)

    /** The generated surfaces in force, by client (issue #1087). Read and replaced under [reloadLock]. */
    private var generated: Map<String, AdmittedSurface> = emptyMap()

    /**
     * The options providers components contributed, keyed by the id a `g-optionsSource` names (issue #413).
     * Empty until [checkInit] runs, after which it never changes -- a provider is startup wiring, and the
     * per-caller part of it is the callback's own answer rather than the set of callbacks.
     */
    var optionsProviders: Map<String, SchOptionsProvider> = emptyMap()
        private set

    /**
     * The providers among [optionsProviders] that read the form being edited (issue #2169), as registered: a page drawing a
     * form hands them it (`providersForForm`); every other reader asks them through [optionsProviders], with no form.
     */
    var formOptionsProviders: Map<String, SchFormOptionsProvider> = emptyMap()
        private set

    /** The page feeds components registered (issue #2093), by name: what a page may name, and what answers it. */
    var feedSources: Map<String, PageFeedSource> = emptyMap()
        private set

    override fun onCreate(cxt: KdrCxt) {
        collector = SchemaCollector.get(cxt)
            ?: throw KdrException("Schema collector was not created for SchemaService.")
    }

    override fun checkInit(cxt: KdrCxt) {
        if (isInit) {
            return
        }
        val collected = collector ?: throw KdrException("SchemaService.checkInit ran before onCreate.")
        LogSchema.debug(cxt, "Creating read only schema store from the collected schema.")

        // Test-only endpoints (issue #125) are dropped from the store -- neither dispatchable nor in the
        // catalog -- unless this is a test instance. And a test instance outside a local/unit environment is a
        // misconfiguration we refuse to run with, so nothing test-only can ever reach a real environment -- except a
        // public test deployment in `dev`, whose env auth the same check hardens (issue #1150).
        val isTestInstance = cxt.instanceConfig.isTestInstance
        PublicTestDeployment.checkBoot(cxt.instanceConfig)
        val availableEndpoints =
            if (isTestInstance) collected.endpoints else collected.endpoints.filterNot { it.forTestingOnly }
        EnvGate.checkBoot(cxt.instanceConfig, availableEndpoints)

        // Manufactured last and compiled with everything else: the union's branches are not known until
        // every component has contributed, and by the time anything reads the store, it is an ordinary type.
        // Called once with the global scope; per-client views call the same function with a different one.
        // Without one that joins no group (issue #1902): a client that includes them all runs these unions, and has not it.
        val globalTraits = collected.gedraConfigs.traitsFor(GID.globalClient).filter { it.joinsGroups }
        // The kinds that carry validated entries -- see `GU.entryKinds`, which the per-client pass reads too.
        for (kind in GU.entryKinds) {
            collected.defs.putAll(entryUnionDefs(cxt, GCFG.globalNamespace, kind, globalTraits))
            // The edit union beside it, from the same traits (issue #337): one source, two renderings.
            collected.defs.putAll(entryEditUnionDefs(cxt, GCFG.globalNamespace, kind, globalTraits))
        }
        // The single state entry union (issue #597), from every state trait regardless of gedra kind -- built
        // **only here**, at the global scope. State has no per-client variant (decision 3), which is why the
        // per-client pass in `ClientSchemaVariants` builds no state union, and why there is one `StateEntry`
        // rather than one per kind (a trait's kind applicability is a write guard, not union membership).
        collected.defs.putAll(stateEntryUnionDefs(cxt, GCFG.globalNamespace, collected.gedraConfigs.stateTraits()))

        // The forms-listing search fields (issue #538): a scope's usage rules contribute a search parameter
        // each, merged onto the authored query type. The global scope's set is merged here, so the shared
        // listing advertises and accepts them; the pristine base is kept for the per-client build, which merges
        // each client's own set onto *it* (never onto the global-augmented one, or an overriding client would
        // inherit global's parameters too). As declared for now: what each column's field says is known only
        // once the types are parsed, below (issue #1508).
        val queryName = formDocsQueryDefName()
        val queryBase = collected.defs[queryName]
        this.queryBase = queryBase
        val globalUsages = collected.gedraConfigs.usagesFor(GID.globalClient)
        if (queryBase != null) {
            collected.defs[queryName] = withSearchProperties(queryBase, declaredColumns(globalUsages))
        }

        // Every registered function kind's settings type, and the unions over them a workflow's and a type's function
        // lists are published as (issue #1501). The definition schema's own lists stay untyped where definitions are
        // read, so a bad usage costs only itself; here they document what each usage takes.
        collected.defs.putAll(functionKindDefs(cxt, collected.workflowFunctions, collected.schemaFunctions))
        collected.defs.putAll(withTypedWorkflowFunctions(collected.defs).filterKeys { it.startsWith("${WFD.namespace}.") })

        // The cfact registries come first (issue #841): the global document and each client's variant are repaired
        // against the global registry -- a `g-visibleWhen` naming what does not parse is dropped as the document is
        // compiled -- so it must exist before either does. Built from the declarations alone, so nothing here
        // waits on the store. This is the first moment every contributor has been heard, and a client's
        // declarations can only be held to "add, never redefine" against a complete global set. Once built, it
        // never changes -- which is what makes a registry something an expression can be parsed against once and
        // evaluated many times.
        val cfacts = cfactRegistriesOf(cxt, collected, collected.clientCFacts)
        // The global document gets the repair a client's variant gets (issue #841), judged as **source** config:
        // outside production the first fault refuses the boot, as these checks always have; in production the
        // faulty keyword, message or layout is dropped and the node serves, as every other source-config check
        // does there. A document that will not *compile* still refuses everywhere -- the node cannot do its job
        // without one.
        // Extensions first (issue #990): a type declared as another plus a delta is resolved before anything judges
        // it, so the repair, the parse and the served schema all see one resolved type.
        resolveGlobalExtensions(cxt, collected)
        repairGlobalDefs(cxt, collected, repairContext(collected, cfacts.global))
        var types = parseSchemaTypes(collected.defs)
        if (dropFaultyGlobalLayouts(cxt, collected, types)) types = parseSchemaTypes(collected.defs)
        // The search fields again, now from the columns as the parsed types resolve them (issue #1508): a column over
        // a number field searches by a range, and one over a choice field offers its choices. Only the query type is
        // parsed again, against the rest.
        if (queryBase != null) {
            val query = withSearchProperties(queryBase, resolveColumns(globalUsages, types))
            if (query != collected.defs[queryName]) {
                collected.defs[queryName] = query
                types = types + parseSchemaTypes(mapOf(queryName to query), types)
            }
        }
        // A `g-onWrite` function that cannot run on its type (issue #1501): reported as source config, and skipped where
        // the type is written. Nothing is dropped from the document, so the type is served as it was declared.
        checkGlobalWrites(cxt, collected, types)
        val endpoints = availableEndpoints.associateBy { it.collationKey }
        val tables = collected.tables.associateBy { it.tableName }
        // The raw defs ride along so the /schema/endpoints catalog can serve types with their `$ref`s intact.
        // The per-type layouts (issue #584) and the layout-stripped `servedDefs` are derived from them by the
        // store itself, so no construction site can hand it one and not the other.
        val store = KdrSchemaStore(
            types, endpoints, tables, collected.defs, pageFunctionsByType(cxt, collected.schemaFunctions.associateBy { it.fn }, types),
        )

        // Fail fast: input resolution is deferred to request time (it needs the compiled types), so resolve
        // every endpoint's input once here. A missing referenced input type surfaces at boot instead of on
        // the first request. (Explicit-field parse errors already thrown from parseSchemaTypes.)
        for (endpoint in endpoints.values) {
            resolveEndpointInputType(endpoint, types)
                ?: throw KdrException(
                    "Endpoint '${endpoint.collationKey}' references an unknown input type '${endpoint.inputTypeRef}'.",
                )
        }

        // (The endpoints' access rules are checked in RequestService.checkInit, which owns them and runs in
        // the later service tier -- see the note there on why it cannot live here.)

        sharedEndpoints = endpoints
        publish(cxt, SchemaSnapshot(store, emptyMap(), cfacts, usages = collected.gedraConfigs.usagesByClient()))
        // Built after the global store, from it (issue #356). A variant is the same document with one
        // client's overlays applied and re-parsed, so it cannot exist until the document is complete.
        val dropped = HashMap<String, Set<String>>()
        // For the clients present here (issue #819), which the client checks decide -- `ClientService` runs ahead of
        // this service in the startup tier for exactly this; forced here so that ordering is not an assumption.
        val present = ClientService.get(cxt).also { it.checkInit(cxt) }.presentClients.associateBy { it.clientId }
        val variants = buildClientVariants(
            cxt, collected, store, queryBase, present, repair = repairContext(collected), droppedTypes = dropped,
        )
        droppedTypes = dropped
        // Each client that varies something gets its own copy of the client-shaped endpoints (issue #387).
        // After the variants, because a client varying nothing needs none -- its endpoints would be the
        // global ones under a longer name.
        //
        // "Varies something" is no longer "has a schema variant" (issue #455): a client whose config adds
        // cfacts and no types still answers `/clientOperator/cfacts` differently. Leaving it as the schema set
        // would have quietly made client-shapedness mean *client-shaped schema*, which is not what the
        // endpoints being copied are about -- and the client's copies would have gone missing rather than
        // failed, which is the shape of thing nobody reports.
        val assembledFrom = SchemaBase(store, variants, variants.keys + collected.clientCFacts.keys)
        base = assembledFrom
        publish(cxt, assemble(cxt, assembledFrom, generated, cfacts))
        optionsProviders = collected.optionsProviders.toMap()
        formOptionsProviders = collected.formOptionsProviders.toMap()
        feedSources = collected.feedSources.toMap()
        checkOptionsSources(optionsProviders)
        // After the registry exists (issue #545): a `g-visibleWhen` expression that does not parse would otherwise
        // fault the catalog at request time -- for one caller, on one surface -- rather than at boot.
        checkVisibleWhen()
        // A computed column's keyword where no table reads it (issue #1952): accepted by the parser, it would do nothing.
        checkComputedColumns()
        // Trait-usage rules that would not present as declared -- a search parameter colliding with a reserved
        // listing field (issue #538), or two usages for one trait id (issue #681) -- are caught here rather than
        // left to silently drop the search or collide at request time.
        checkUsageRules(cxt, collected)
        // A save-time function bound to a trait no client can share (issue #807).
        checkTraitBindings(cxt, collected)
        // A `g-layout` naming a field its type does not declare is caught at boot (issue #584), not discovered
        // as a control that renders nothing.
        checkLayouts()
        // A `g-errors` message whose `${'$'}{…}` names a param its failure code does not provide is caught at boot
        // (issue #589), the same way its keys already are -- not discovered as a template that renders as itself.
        checkErrorMessages()
        isInit = true
    }

    /**
     * Refuses a `g-errors` message template that could not render right (issue #589): a malformed `${'$'}{…}`, a
     * fragment pull, a `%{…}` backend block, or a `${'$'}{…}` naming a param the failure code cannot provide. Walks
     * every type -- global and each client's own variants -- and every field beneath it (`errorMessageProblems`
     * recurses), sharing one visited-set so a shared `$ref` type is checked once. The substitution itself is
     * resolved in the kernel validator (`SchType.failure`); this is the boot half that keeps a bad template from
     * shipping.
     */
    @KdrPrivate
    fun checkErrorMessages() {
        val problems = LinkedHashSet<String>()
        val seen = HashSet<SchType>()
        fun checkStore(label: String, types: Map<String, SchType>) {
            for ((name, type) in types) {
                problems.addAll(
                    errorMessageProblems("Type '$name'$label", type, seen, MarkdownFragmentService.backendPassPrefix),
                )
            }
        }
        checkStore("", schemaStore.types)
        for ((client, store) in clientStores) {
            if (store.defs === schemaStore.defs) continue
            checkStore(" (client '$client')", store.types)
        }
        if (problems.isNotEmpty()) {
            throw KdrException(
                "Refusing to start: ${problems.size} problem(s) with '${SCH.errors}' message template(s).\n" +
                    problems.joinToString("\n"),
            )
        }
    }

    /**
     * Refuses (or warns, per the check mode of the rules' holder, issue #839) a client whose trait-usage rules would
     * not present as declared. The checks below, over one pass of the columns each scope's listing actually generates
     * from -- its own usages if it declared any, else global's (`usagesFor`), resolved against the schema it runs
     * ([columnsOf], issue #1508) -- across the same scopes: `global`, and every client that declared a usage. All read
     * that one set per scope, so they cannot come to disagree about which scopes or columns they judge.
     *
     * - A **search parameter colliding with a reserved forms-listing field** (issue #538): a usage on a trait
     *   named `user`, say, asks for an exact parameter `user`, the listing's own user filter. `gedraSearchParams`
     *   leaves a reserved name out regardless, so the effect is a silently unsearchable trait -- worth reporting
     *   so the client learns their usage did not take. The cursor field `after` is among them (issue #987).
     * - **Two columns of one name, or whose search parameters meet** (issues #681, #1490): the presentation model is
     *   keyed by the column's name throughout -- the display-value map, the search predicate's value lookup, the
     *   sort's column resolution, and the frontend's column key -- so two columns of one name silently collide. A
     *   trait may have several columns, each with a name of its own (`columnId`).
     * - **A declared kind its field contradicts** (issue #1508): a `string` column over a number field would sort
     *   "100" before "9" ([UsageColumn.kindConflict]). The declared kind is kept, so a load stays forgiving.
     * - **A presentation that does not parse** (issue #1323): it is evaluated where the listing is drawn, which
     *   shows the value when it cannot be, so an unknown function or a bad date style would never be seen. The write
     *   gate refuses one in stored configuration; this catches one declared in source, and is the trial's word too.
     */
    private fun checkUsageRules(
        cxt: KdrCxt,
        collected: SchemaCollector,
        /** Check only this scope (issue #842, a reload); null checks every scope, as the boot does. */
        onlyScope: String? = null,
        /**
         * A scope's columns as its listing would run them (issue #1508): the published ones, except in a trial, whose
         * candidate schema is never published.
         */
        columnsOf: (String) -> List<UsageColumn> = { listingColumnsFor(it) },
    ) {
        val issues = mutableListOf<GedraConfigIssue>()
        val usageScopes = (
            listOf(GID.globalClient) +
                collected.gedraConfigs.configs.filter { it.usages.isNotEmpty() }.map { it.gedraId.client }
            ).distinct().filter { onlyScope == null || it == onlyScope }
        for (scope in usageScopes) {
            // As the scope's listing runs them (issue #1508), so a column's search parameters are judged as generated.
            val columns = columnsOf(scope)
            // The rules' holder (issue #839): the scope's own usage-declaring configs, or global's when it inherits
            // them -- a stored one first, since a stored rule joining a source one is what made the set collide.
            val declaring = collected.gedraConfigs.configs.filter { it.usages.isNotEmpty() }
            val holders = declaring.filter { it.gedraId.client == scope }
                .ifEmpty { declaring.filter { it.gedraId.client == GID.globalClient } }
            val holder = holders.firstOrNull { it.isStored } ?: holders.firstOrNull()
            if (holder == null || holder.checkMode(cxt) == BootCheckMode.off) {
                continue
            }
            val collisions = searchParamCollisions(columns)
            if (collisions.isNotEmpty()) {
                reportConfigProblem(
                    cxt,
                    holder.issue(
                        "Client '$scope' declares a trait usage whose search parameter(s) " +
                            "${collisions.joinToString(", ")} collide with a reserved forms-listing field " +
                            "(${reservedQueryFieldNames.joinToString(", ")}).",
                        "Dropping the colliding search parameter; the column still shows, but that trait cannot " +
                            "be searched. Rename the trait, or present it under a different one.",
                        GCEL.usage, collisions.joinToString(","),
                    ),
                    issues,
                )
            }
            for (column in columns) {
                val usage = column.usage
                // A declared kind its field contradicts (issue #1508): a `string` column over a number would sort "100"
                // before "9". The declared kind is kept, as a load is forgiving; a write is refused.
                if (column.kindConflict) {
                    reportConfigProblem(
                        cxt,
                        holder.issue(
                            "Client '$scope' declares column '${usage.columnKey}' as kind '${usage.kind?.name}', but its " +
                                "field reads as '${column.fieldShape?.kind?.name}'.",
                            "Searching and sorting the column as '${usage.kind?.name}'. Leave the kind out to take the " +
                                "field's, or make the display computed to keep your own.",
                            GCEL.usage, usage.columnKey,
                        ),
                        issues,
                    )
                }
                val faults = usage.presentation?.checkTemplateSyntax().orEmpty()
                if (faults.isEmpty()) continue
                reportConfigProblem(
                    cxt,
                    holder.issue(
                        "Client '$scope' declares a presentation for column '${usage.columnKey}' that does not parse: " +
                            faults.joinToString("; ") { it.message } + ".",
                        "Showing the column's value as it is. Correct the presentation.",
                        GCEL.usage, usage.columnKey,
                    ),
                    issues,
                )
            }
            // Two columns of one name, or whose search parameters meet (issue #1490); one trait may have several.
            val clashes = usageColumnClashes(columns)
            if (clashes.isNotEmpty()) {
                reportConfigProblem(
                    cxt,
                    holder.issue(
                        "Client '$scope' declares listing columns that share the name(s) " +
                            "${clashes.joinToString(", ")}, as a column or a search parameter.",
                        "Keeping the columns as declared, but their values, search and sort collide. Give a second " +
                            "column of a trait a columnId of its own.",
                        GCEL.usage, clashes.joinToString(","),
                    ),
                    issues,
                )
            }
        }
    }

    /**
     * Refuses the boot when a `g-optionsSource` names no registered provider, or sits beside a declared
     * options list (issue #413).
     *
     * Here because this is the one moment holding both halves: the compiled document (global and every
     * client's) and the complete registration set. Deferring either check to request time would turn a typo
     * into an empty choice list on a page -- silent, and possibly only for one client, which is the hardest
     * shape of all to notice.
     *
     * The endpoints carry schema of their own (inline input fields, and the realized output envelope) that
     * lives in no `$defs`, so they are walked as well. A client's endpoint copies share those very objects
     * with the shared endpoint they were copied from, so checking the shared map covers them.
     *
     * Takes [providers] rather than reading [optionsProviders], so a test can ask what this node's real,
     * compiled document would say when checked against a registry that is missing something -- which is the
     * only way to see that the scan reaches the document at all rather than quietly finding nothing.
     */
    @KdrPrivate
    fun checkOptionsSources(providers: Map<String, SchOptionsProvider>) {
        // A set: the same shared def is reachable from the global document and from every client variant
        // that did not alter it, and one problem reported once is the useful form of it.
        val problems = LinkedHashSet<String>()
        fun check(where: String, node: Any?) {
            problems.addAll(optionsSourceProblems(where, node, providers))
        }
        for ((name, body) in schemaStore.defs) check("Type '$name'", body)
        for ((client, store) in clientStores) {
            for ((name, body) in store.defs) check("Type '$name' (client '$client')", body)
        }
        for (endpoint in schemaStore.endpoints.values) {
            endpoint.inputFields?.forEach { check("Endpoint '${endpoint.collationKey}' field '${it.name}'", it.schema) }
            check("Endpoint '${endpoint.collationKey}' output", endpoint.outputSchema)
        }
        if (problems.isNotEmpty()) {
            throw KdrException(
                "Refusing to start: ${problems.size} problem(s) with sourced choice lists.\n" +
                    problems.joinToString("\n"),
            )
        }
    }

    /**
     * What is wrong with one `g-visibleWhen` expression, or null when it is sound -- judged against the global
     * registry, which validates *syntax* (an unknown fact name evaluates absent). Two ways it can be wrong: it does
     * not parse (a typo or an undeclared name), or it names a real cfact that is not delivered to the frontend --
     * where the gate is evaluated (issue #564). The second would hide the field from everyone, silently. Shared by
     * [checkVisibleWhen] and the repair of a client's own definitions (issue #841).
     */
    private fun visibleWhenExpressionProblem(expression: String, registry: CFactRegistry = cfactsFor(null)): String? {
        val report = registry.analyze(expression)
        val predicate = report.predicate ?: return "does not parse: ${report.problems.first().message}"
        val notDelivered = predicate.referencedNames().filterNot { registry.defs[it]?.toFrontend == true }.sorted()
        return if (notDelivered.isEmpty()) {
            null
        } else {
            "names cfact(s) $notDelivered that are not delivered to the frontend -- set 'toFrontend' on their " +
                "CFactDef, or the gate hides the field from every caller"
        }
    }

    /**
     * What a definition is repaired against as it is compiled (issue #841): the registered options providers, the
     * ones a client's stored schema may name (issue #1193), and the `g-visibleWhen` check against [registry] (the
     * published global one, unless the caller has it in hand before anything is published).
     */
    private fun repairContext(collected: SchemaCollector, registry: CFactRegistry? = null): DefRepairContext =
        DefRepairContext(collected.optionsProviders.keys.toSet(), collected.storedConfigMayName.toSet()) { expression ->
            visibleWhenExpressionProblem(expression, registry ?: cfactsFor(null))
        }

    /**
     * Resolves every global **extension** onto its base ([resolveExtensions], issue #990), in place, each one that
     * cannot be reported as source config -- refused outside production, and in production dropped.
     *
     * Resolved **once, on the global document**, so a global extension is a fixed type every client shares: a client
     * that alters the base does not change the extension with it. A client narrowing `kdr.B` therefore leaves
     * `kdr.A`, which extends it, accepting what the client narrowed away. Deliberate for now -- following each client's
     * base would make a global type vary by client without being altered -- and a client wanting the narrowing on the
     * extension too alters the extension as well.
     */
    private fun resolveGlobalExtensions(cxt: KdrCxt, collected: SchemaCollector) {
        val resolved = resolveExtensions(collected.defs)
        if (resolved.defs === collected.defs) return
        val issues = mutableListOf<GedraConfigIssue>()
        for ((name, problem) in resolved.refused) {
            reportConfigProblem(cxt, globalTypeIssue(collected, name, problem.message, "Dropping '$name'."), issues)
        }
        collected.defs.clear()
        collected.defs.putAll(resolved.defs)
    }

    /**
     * Repairs every **global** type as a client's own are repaired ([repairTypeDef], issue #841), in place, each
     * fault reported as source config -- held by the global Gedra config that declared the type, or else by the
     * component's schema -- so outside production the first refuses the boot and in production it is dropped.
     */
    private fun repairGlobalDefs(cxt: KdrCxt, collected: SchemaCollector, repair: DefRepairContext) {
        val issues = mutableListOf<GedraConfigIssue>()
        for ((name, body) in collected.defs.toList()) {
            if (body !is Map<*, *>) continue
            val (repaired, repairs) = repairTypeDef("Type '$name'", body.toJsonMap(), repair)
            if (repairs.isEmpty()) continue
            for (r in repairs) {
                reportConfigProblem(cxt, globalTypeIssue(collected, name, r.message, r.degradedTo), issues)
            }
            collected.defs[name] = repaired
        }
    }

    /**
     * Drops each global `g-layout` that fails the layout check or will not parse (issue #841), in place, reported as
     * source config -- refused outside production, dropped in it (the type then renders without a layout). Returns
     * whether anything was dropped, so the caller re-parses.
     */
    private fun dropFaultyGlobalLayouts(cxt: KdrCxt, collected: SchemaCollector, types: Map<String, SchType>): Boolean {
        val issues = mutableListOf<GedraConfigIssue>()
        var dropped = false
        for ((name, body) in collected.defs.toList()) {
            if (body !is Map<*, *> || body[SCH.layout] == null) continue
            val where = "Type '$name'"
            val problems = layoutProblems(name, where, body, types[name]).map { it.message }
            if (problems.isEmpty()) continue
            reportConfigProblem(
                cxt,
                globalTypeIssue(
                    collected, name, problems.joinToString(" "),
                    "Dropping the '${SCH.layout}' on '$name'; the type renders without a layout.",
                ),
                issues,
            )
            collected.defs[name] = body.toJsonMap() - SCH.layout
            dropped = true
        }
        return dropped
    }

    /** Reports each global type's `g-onWrite` and `g-unique` problems -- see [writeFunctionProblems] and [nestedUniqueProblems]. */
    private fun checkGlobalWrites(cxt: KdrCxt, collected: SchemaCollector, types: Map<String, SchType>) {
        val issues = mutableListOf<GedraConfigIssue>()
        val creations = collected.schemaFunctions.associateBy { it.fn }
        for ((name, message) in writeFunctionProblems(cxt, creations, types, types.keys)) {
            reportConfigProblem(cxt, globalTypeIssue(collected, name, message, skippedWriteFunction), issues)
        }
        for ((name, message) in nestedUniqueProblems(types, types.keys)) {
            reportConfigProblem(cxt, globalTypeIssue(collected, name, message, misplacedUnique), issues)
        }
    }

    private fun globalTypeIssue(collected: SchemaCollector, name: String, message: String, degradedTo: String) =
        collected.gedraConfigs.contributorOf(GID.globalClient, name)?.issue(message, degradedTo, GCEL.type, name)
            ?: GedraConfigIssue(
                message, degradedTo, client = GID.globalClient, elementKind = GCEL.type, elementId = name,
            )

    /**
     * Evaluates [client]'s schema over a trial's [scratch] collector (issue #843) -- its cfact registry, its variant
     * (built and repaired, never published) and its usage rules -- with every problem going to the trial's capture.
     * [def] is the client's definition as the trial's client check kept it, when the client would be present; with
     * none there is no variant, as a reload would build none (issue #819). Returns what the rest of the trial reads:
     * the client's cfact names, the types its variant dropped, and the types it would run with (issue #980).
     */
    fun trialClient(cxt: KdrCxt, scratch: SchemaCollector, client: String, def: ClientDef?): SchemaTrial {
        val own = scratch.clientCFacts[client].orEmpty()
        val registry = cfactRegistriesOf(cxt, scratch, mapOf(client to own)).byClient[client] ?: cfactsFor(null)
        val dropped = HashMap<String, Set<String>>()
        // Against the document as components and configuration made it, not as published (issue #1087): what is
        // generated from a client's configuration is no part of what that configuration is judged against.
        val global = base?.store ?: snapshot.store
        val variant = buildClientVariants(
            cxt, scratch, global, queryBase, def?.let { mapOf(client to it) } ?: emptyMap(),
            onlyClient = client, repair = repairContext(scratch), droppedTypes = dropped,
        )[client]
        // Judged against the columns the write would produce (issue #1508): the trial's usages over its candidate types.
        val candidateTypes = (variant ?: global).types
        checkUsageRules(cxt, scratch, onlyScope = client) { scope -> resolveColumns(scratch.gedraConfigs.usagesFor(scope), candidateTypes) }
        // The candidate store -- the client's variant, or global's when it varies nothing -- for the checks that run
        // after this one and judge against the schema the write would produce (a workflow's type alterations #984,
        // a report's bindings #980).
        return SchemaTrial(registry.defs, dropped[client].orEmpty(), variant ?: global)
    }

    /**
     * A trait's code bindings -- its save-time functions (issue #728) -- name their trait by bare id, so they must name a
     * **global** trait (issue #807): a client's trait id may be another client's too, and a binding to it would run on
     * both. No client may reuse a global id, so a binding to one reaches that trait alone. Judged as source config, since
     * the bindings are code: outside production an offending binding refuses the boot; in production it is dropped and
     * the node serves.
     */
    private fun checkTraitBindings(cxt: KdrCxt, collected: SchemaCollector) {
        val issues = mutableListOf<GedraConfigIssue>()
        fun unbound(what: String, traitId: String): Boolean {
            if (collected.gedraConfigs.isGlobalTrait(traitId)) return false
            reportConfigProblem(
                cxt,
                GedraConfigIssue(
                    "A $what is bound to trait '$traitId', which is not a global trait. A binding names its trait by " +
                        "bare id, so it must name a global one: a client's trait id may be another client's too, and " +
                        "the binding would run on both.",
                    "Dropping that $what.",
                    client = GID.globalClient, elementKind = GCEL.function, elementId = traitId,
                ),
                issues,
            )
            return true
        }
        collected.prepForSaveFns.removeAll { unbound("save-time function", it.traitId) }
    }

    /**
     * The user labels [client] suggests (issue #2076), from the definition its configuration declares, with those of the
     * client it is built on (`ClientExtension.mergeDef`): read from [collected] rather than the client service, which a
     * reload brings up to date only after the schema. Null when no configuration defines the client.
     */
    private fun suggestedLabelsOf(collected: SchemaCollector, client: String): Set<String>? {
        val defs = collected.gedraConfigs.configs.mapNotNull { it.client }
        val def = defs.firstOrNull { it.clientId == client } ?: return null
        val template = def.extendsFromClientId?.let { base -> defs.firstOrNull { it.clientId == base } }
        return (template?.userLabels.orEmpty() + def.userLabels).toSet()
    }

    /**
     * The cfact registries for [perClient], a problem with a client's declaration dropping **that declaration**
     * (issue #841) and reported under the declaring config's check mode -- refused for source config outside
     * production, forgiven for stored config outside unit tests -- rather than refusing the boot outright.
     */
    private fun cfactRegistriesOf(
        cxt: KdrCxt,
        collected: SchemaCollector,
        perClient: Map<String, List<CFactDef>>,
    ): CFactRegistries {
        val issues = mutableListOf<GedraConfigIssue>()
        val labelFacts = LabelFacts(
            suggested = { client -> suggestedLabelsOf(collected, client) },
            holds = { label -> CFactSource { label in requestLabels(it) } },
        )
        return buildCFactRegistries(collected.cfacts, collected.cfactSources, perClient, labelFacts) { client, def, message ->
            val degradedTo = "Dropping that declaration of '${def.name}'."
            val holder = collected.gedraConfigs.configs.lastOrNull { it.gedraId.client == client && def in it.cfacts }
            reportConfigProblem(
                cxt,
                holder?.issue(message, degradedTo, GCEL.cfact, def.name)
                    ?: GedraConfigIssue(
                        message, degradedTo, client = client, elementKind = GCEL.cfact, elementId = def.name,
                    ),
                issues,
            )
        }
    }

    /**
     * Refuses the boot -- or a client's reload, and so the write a reload tries -- when `g-computed` is written where no
     * table reads it (issue #1952, [misplacedComputedProblems]): on a trait's own field it would be accepted and do
     * nothing. The boot checks every store at once, global's and each client's, since a row type declared in one may be
     * a table's in another. A reload checks only the reloaded client's (issue #1983): walking every client's store on
     * each reload made a shared test instance's reloads slower with each client it gathered.
     */
    @KdrPrivate
    fun checkComputedColumns(
        /** Check only this client's variant (a reload), as [checkVisibleWhen] does; null checks every store, as the boot does. */
        onlyClient: String? = null,
    ) {
        val stores: Map<String?, Map<String, SchType>> = if (onlyClient != null) {
            // A variant is the whole document re-parsed for the client, so it holds every table its own row types can
            // be one of. A client varying nothing has the global store, which the boot checked.
            val store = clientStores[onlyClient] ?: return
            mapOf(onlyClient to store.types)
        } else {
            mapOf<String?, Map<String, SchType>>(null to schemaStore.types) + clientStores.mapValues { it.value.types }
        }
        val problems = misplacedComputedProblems(stores)
        if (problems.isNotEmpty()) {
            throw KdrException(
                "Refusing to start: ${problems.size} problem(s) with '${SCH.computed}'.\n" + problems.joinToString("\n"),
            )
        }
    }

    /**
     * Refuses the boot when a `g-visibleWhen` expression does not parse (issue #545). The same reasoning as
     * [checkOptionsSources]: this is the one moment holding the whole compiled document, and a bad expression
     * left for request time would fault the catalog for one caller on one surface. Parsed against the global
     * registry, which validates *syntax* -- an unknown fact name is not an error (it evaluates absent), the same
     * leniency the parser applies everywhere, so a client-cfact gate is not rejected here.
     */
    @KdrPrivate
    fun checkVisibleWhen(
        /** Check only this client's variant (issue #842, a reload); null checks everything, as the boot does. */
        onlyClient: String? = null,
    ) {
        val problems = LinkedHashSet<String>()
        fun check(where: String, node: Any?) {
            problems.addAll(visibleWhenProblems(where, node, ::visibleWhenExpressionProblem))
            // A gate on a *required* property is refused too: it hides the field while the schema still requires
            // it, so a caller it hides could never submit (issue #564). This shape is a `properties` child named
            // in the sibling `required`; an endpoint field, whose required-ness sits on the field itself, is
            // checked below.
            problems.addAll(requiredVisibleWhenProblems(where, node))
        }
        if (onlyClient != null) {
            // A reload changes one client's variant; the global document and the endpoints stand as the boot
            // checked them.
            clientStores[onlyClient]?.let { store ->
                for ((name, body) in store.defs) check("Type '$name' (client '$onlyClient')", body)
            }
        } else {
            for ((name, body) in schemaStore.defs) check("Type '$name'", body)
            for ((client, store) in clientStores) {
                for ((name, body) in store.defs) check("Type '$name' (client '$client')", body)
            }
        }
        for (endpoint in schemaStore.endpoints.values.takeIf { onlyClient == null }.orEmpty()) {
            endpoint.inputFields?.forEach { field ->
                check("Endpoint '${endpoint.collationKey}' field '${field.name}'", field.schema)
                // The field's gate lives on its schema, its required-ness on the field, so the walk above cannot
                // see them together -- match them here (issue #564).
                if (field.required && field.schema[SCH.visibleWhen] is String) {
                    problems.add(requiredGateProblem("Endpoint '${endpoint.collationKey}'", field.name))
                }
            }
            check("Endpoint '${endpoint.collationKey}' output", endpoint.outputSchema)
        }
        if (problems.isNotEmpty()) {
            throw KdrException(
                "Refusing to start: ${problems.size} problem(s) with '${SCH.visibleWhen}' expressions.\n" +
                    problems.joinToString("\n"),
            )
        }
    }

    /**
     * Refuses the boot when a `g-layout` names a field its type does not declare, or sits on a type that is
     * not an object (issue #584) -- the same enumerate-rather-than-discover move [checkVisibleWhen] makes, so a
     * layout referencing a renamed or absent property fails here instead of rendering nothing.
     *
     * It reads the layouts **unpruned** (straight from each store's defs), because what it holds to account is
     * what an author *wrote*; the pruned form on `KdrSchemaStore.layouts` is what is delivered. And it holds a
     * layout to the type it was **authored** on: every global layout, but on a client variant only a layout the
     * client altered -- merged with global's by field (issue #985), the inherited entries for fields the client's
     * type dropped already left out by the merge, so what remains of global's has been checked as global's. A
     * variant that narrowed a type and left its layout alone inherits global's layout by reference -- the same
     * object -- and that layout naming a property the client dropped is the sanctioned outcome (pruned on
     * delivery), not a mistake, so it is skipped rather than allowed to take the node down.
     */
    /**
     * The layouts a boot check must examine, each with the `where` label, `client` and resolved `type` it needs
     * (issue #620). One place decides *which* layouts get checked -- every global layout, and on a client
     * variant only a layout the client altered (merged with global's, issue #985) -- so [checkLayouts] and
     * [checkLayoutPulls] cannot drift apart on that rule.
     *
     * A variant that narrowed a type inherits global's layout **by reference** (the same object); it is skipped
     * because its field/template checks are identical to global's -- save one, the required fields an
     * authoritative layout owes, which the client's narrowing may add to and which the variant build therefore
     * re-checks against the client's type (`dropFaultyLayouts`, issue #811) -- and its fragment pulls resolve
     * identically too: a client always merges the global fragment layers plus its own, `mergeFragmentLayers` only adds or
     * overrides keys (never removes), and a backend file stays backend, so a pull that resolves globally
     * resolves for every client. Checking global once therefore covers the inherited case for both checks.
     */
    private fun forEachLayoutToCheck(
        /** Only this client's own layouts (issue #842, a reload); null walks every layout, as the boot does. */
        onlyClient: String? = null,
        action: (where: String, name: String, client: String?, layout: SchLayout, type: SchType?) -> Unit,
    ) {
        fun rawLayout(defs: Map<String, Any?>, name: String): Any? = (defs[name] as? Map<*, *>)?.get(SCH.layout)
        if (onlyClient == null) {
            for ((name, layout) in collectLayouts(schemaStore.defs)) {
                action("Type '$name'", name, null, layout, schemaStore.types[name])
            }
        }
        for ((client, store) in clientStores) {
            if (onlyClient != null && client != onlyClient) continue
            // A client sharing the global document has nothing of its own to check.
            if (store.defs === schemaStore.defs) continue
            for ((name, layout) in collectLayouts(store.defs)) {
                if (rawLayout(store.defs, name) === rawLayout(schemaStore.defs, name)) continue // inherited
                action("Type '$name' (client '$client')", name, client, layout, store.types[name])
            }
        }
    }

    @KdrPrivate
    fun checkLayouts(
        /** Check only this client's own layouts (issue #842, a reload); null checks every layout, as the boot does. */
        onlyClient: String? = null,
    ) {
        val problems = LinkedHashSet<String>()
        forEachLayoutToCheck(onlyClient) { where, _, _, layout, type ->
            buildList {
                addAll(layoutFieldProblems(where, layout, type))
                addAll(layoutTemplateProblems(where, layout, type))
                addAll(layoutBackendBlockProblems(where, layout))
            }.mapTo(problems) { it.message }
        }
        if (problems.isNotEmpty()) {
            throw KdrException(
                "Refusing to start: ${problems.size} problem(s) with '${SCH.layout}' field references.\n" +
                    problems.joinToString("\n"),
            )
        }
    }

    /**
     * The layout **fragment-pull resolution** problems (issue #620) -- the cross-service half of the layout boot
     * check the startup-phase [checkLayouts] cannot do, because it needs the fragment registry that a regular
     * service (`LayoutCheckService`) holds. It walks the same layouts [checkLayouts] does (via
     * [forEachLayoutToCheck]) and hands each to [layoutPullProblems] with a client-bound [resolve]. Returns the
     * problems; the caller decides whether an empty result is required. [resolve] answers whether a
     * `(fileId, namespace.key)` resolves as a backend pull for the given client -- the one thing that needs the
     * registry, injected so this stays free of a dependency on the fragment service.
     */
    fun checkLayoutPulls(resolve: (client: String?, fileId: String, nsKey: String) -> LayoutPullHit): List<String> =
        layoutPullFaults(resolve).map { it.message }

    /**
     * [checkLayoutPulls] with each problem's type and client (issue #841), so `LayoutCheckService` can judge it under
     * the check mode of the config that holds the layout rather than refusing outright.
     */
    fun layoutPullFaults(
        resolve: (client: String?, fileId: String, nsKey: String) -> LayoutPullHit,
    ): List<LayoutPullFault> {
        val faults = mutableListOf<LayoutPullFault>()
        forEachLayoutToCheck { where, name, client, layout, _ ->
            layoutPullProblems(where, layout) { fileId, nsKey -> resolve(client, fileId, nsKey) }
                .forEach { faults.add(LayoutPullFault(client, name, it.message)) }
        }
        return faults
    }

    /**
     * The cfacts each scope knows about (issue #455): the global set, and the additions of each client that
     * made any. Empty until [checkInit] runs.
     */
    val cfactRegistries: CFactRegistries get() = snapshot.cfactRegistries

    /**
     * The cfacts [client] may write in an expression: their own registry when they add any, otherwise the
     * global one -- the same absent-means-global shape as [storeFor], and for the same reason.
     */
    fun cfactsFor(client: String?): CFactRegistry = cfactRegistries.forClient(client)

    /**
     * The **frontend-delivered** cfacts for [client] and whether each is present for [cxt]'s caller (issue #564):
     * the whole `toFrontend` vocabulary mapped `name -> present`, not just the present ones, so a `g-visibleWhen`
     * expression naming an absent cfact still parses against it (an absent name is `false`, matching the backend
     * evaluator). The one place this shape is computed -- the endpoint catalog and the resolved workflow view
     * both hand it to the frontend so a field's gate is evaluated the same way on either surface.
     */
    fun deliveredCfactsFor(cxt: KdrCxt, client: String?): Map<String, Boolean> =
        cfactsFor(client).let { it.deliveredCfacts(it.assemble(cxt)) }

    /**
     * The gedra traits [client] can see -- its own and global's (issue #487). The collector is what the unions were
     * built from, so this is the same set they select on. A trait's key is its data type's `g-primaryKey`, read off
     * the compiled types (issue #1521).
     */
    fun gedraTraitsFor(client: String): List<GedraTrait> = collector?.gedraConfigs?.traitsFor(client) ?: emptyList()

    /**
     * The config declaring the data trait [traitId] as [client] sees it -- its own, else the global one -- or null
     * (issue #972). What Design View reports a trait's provenance from.
     */
    fun configOfTrait(client: String, traitId: String): GedraConfig? =
        collector?.gedraConfigs?.configOfTrait(client, traitId)

    /**
     * The client's own config contributing the type [typeName] -- the last of its configs to declare it, the one its
     * variant folds in last -- or null (issue #972). For a type the global document also holds, this is the client's
     * **alteration** of it, not its declaration (issue #1013).
     */
    fun clientConfigOfType(client: String, typeName: String): GedraConfig? =
        collector?.gedraConfigs?.contributorOf(client, typeName)

    /**
     * The global config declaring the type [typeName], or null -- also for a type declared in a component's code,
     * which no config holds (that one is in the global document, [schemaStore], all the same).
     */
    fun globalConfigOfType(typeName: String): GedraConfig? =
        collector?.gedraConfigs?.contributorOf(GID.globalClient, typeName)

    /** Whether [traitId] is a global data trait's id -- the same trait for every client (issue #807). */
    fun isGlobalTrait(traitId: String): Boolean = collector?.gedraConfigs?.isGlobalTrait(traitId) ?: false

    /**
     * The gedra traits [client] actually **supports** (issue #672) -- narrower than [gedraTraitsFor], which is
     * what the client can *see* (its own plus every global trait). A client that omits a global trait can see
     * but does not support it, and this is the set its forms are built from. [def] is the client's definition
     * (its `includedTraits` drive the computation). The same `supportedTraits` the workflow and variant builds use.
     */
    fun supportedGedraTraitsFor(client: String, def: ClientDef): List<GedraTrait> =
        collector?.let { supportedTraits(it.gedraConfigs, client, def, overlaidTypesFor(client), droppedTypesFor(client)) }
            ?: emptyList()

    /**
     * The qualified names of the types [client] overlays -- alters or extends -- in its configuration. A trait whose
     * entry type is among them is customized, and supported without being named (`supportedTraits`).
     */
    fun overlaidTypesFor(client: String): Set<String> = collector?.clientOverlays?.get(client)?.keys ?: emptySet()

    /**
     * The types [client] declared that its variant dropped because they would not compile (issue #841) -- what
     * `supportedTraits` leaves out wherever it is asked, so a trait whose type is gone is supported nowhere.
     */
    fun droppedTypesFor(client: String): Set<String> = droppedTypes[client].orEmpty()

    @Volatile
    private var droppedTypes: Map<String, Set<String>> = emptyMap()

    /**
     * The gedra **state** traits in force (issue #597) -- every one, since state is global and a client does not
     * vary the set (decision 3), which is why this takes no client. Each carries its `stateClass`. The same set the
     * `StateEntry` unions were built from, so a state write keys and validates on exactly what those unions declare.
     */
    fun gedraStateTraits(): List<GedraTrait> = collector?.gedraConfigs?.stateTraits() ?: emptyList()

    /**
     * The registered state derivations (issue #599) -- what `GedraDataService` runs on create/import to compute
     * a gedra's initial derived state. Empty on a node whose components registered none.
     */
    fun stateDerivers(): List<GedraStateDeriver> = collector?.stateDerivers ?: emptyList()

    /** The registered batch-job types (issue #869) -- what `JobService` runs. Empty on a node whose components registered none. */
    fun jobDefs(): List<JobDef> = collector?.jobs ?: emptyList()

    /**
     * The registered trait save-time functions (issue #728) -- what a create or update runs through
     * `prepForSaveData` before its transaction to calculate or validate a trait's data. Empty on a node whose
     * components registered none.
     */
    fun prepForSaveFns(): List<GedraPrepForSaveFn> = collector?.prepForSaveFns ?: emptyList()

    /** The workflow function kinds components registered (issue #677), as registered. */
    fun workflowFunctionKinds(): List<WfFunctionCreation> = collector?.workflowFunctions ?: emptyList()

    /** The schema function kinds components registered (issue #1501), by `fn`. */
    fun schemaFunctions(): Map<String, SchFunctionCreation> = collector?.schemaFunctions?.associateBy { it.fn } ?: emptyMap()

    // Each type's resolved `g-onWrite` functions (issue #1501), by the type's identity: a reload parses new types, so
    // a replaced type's entry goes with it rather than going stale.
    private val writeFunctionCache: MutableMap<SchType, List<SchWriteFunction>> = Collections.synchronizedMap(WeakHashMap())

    /**
     * The functions to run when an object of [type] is written (issue #1501), in run order: its `g-onWrite` usages
     * resolved once against the registered kinds, a usage that cannot run on the type left out -- the boot, reload or
     * trial that compiled the type has already reported it.
     */
    fun writeFunctionsFor(cxt: KdrCxt, type: SchType): List<SchWriteFunction> {
        if (type.onWrite.isEmpty()) return emptyList()
        return writeFunctionCache.getOrPut(type) { resolveWriteFunctions(cxt, schemaFunctions(), type).mapNotNull { it.function } }
    }

    /** The registered post-write hooks (issue #675), in registration order. */
    fun writeHooks(): List<GedraWriteHook> = collector?.writeHooks ?: emptyList()

    /** The registered write guards (issue #857); see [GedraWriteGuard]. */
    fun writeGuards(): List<GedraWriteGuard> = collector?.writeGuards ?: emptyList()

    /** The registered checks on a gedra about to be created (issue #2114). */
    fun createChecks(): List<GedraCreateCheck> = collector?.createChecks ?: emptyList()

    /** [client]'s listing-wide settings (issue #1599): how its forms listing is drawn as a whole. */
    fun listingDefFor(client: String): ListingDef = collector?.gedraConfigs?.listingFor(client) ?: ListingDef.defaults

    /** The trait-usage rules [client] applies (issue #537) -- what a listing's columns are computed from. */
    fun traitUsagesFor(client: String): List<ClientTraitUsage> =
        collector?.gedraConfigs?.usagesFor(client) ?: emptyList()

    /**
     * [client]'s listing columns (issue #1508): its usage rules resolved against the schema it runs under, both as the
     * published schema holds them, so they are what its listing query type was generated from. What the listing, its
     * search, its sort, and its value suggestions read. Resolved once per published schema.
     */
    fun listingColumnsFor(client: String): List<UsageColumn> {
        val snap = snapshot
        return snap.columns.getOrPut(client) {
            resolveColumns(snap.usagesFor(client), (snap.clientStores[client] ?: snap.store).types)
        }
    }

    /**
     * The choices a field whose options are drawn from a source has for [client] (issue #1949): what a report column
     * reading it names each stored value by, as [listingColumnsFor] gives a forms-list column's. Asked as [client]: a
     * column's choices are the client's, the same for every reader. None for a source this node does not register, or
     * one that fails. Each source and field is asked once for what is returned, which serves one request or one snapshot:
     * a report listing asks it for each column of each report.
     */
    fun sourcedChoicesFor(cxt: KdrCxt, client: String): (source: String, field: String) -> List<SchOption> {
        val asClient = if (cxt.client == client) cxt else cxt.mkSubContext("reportChoices", client)
        val asked = HashMap<Pair<String, String>, List<SchOption>>()
        return { source, field ->
            asked.getOrPut(source to field) {
                optionsProviders[source]?.let { askSource(asClient, it, source, field) }.orEmpty()
            }
        }
    }

    /**
     * What [provider], the source [source], gives [field] for a column's choices, or none when it fails: a column whose
     * labels cannot be had shows the stored values, rather than failing the page, the run, or the snapshot it is in.
     */
    private fun askSource(cxt: KdrCxt, provider: SchOptionsProvider, source: String, field: String): List<SchOption> =
        try {
            provider(cxt, field)
        } catch (e: Exception) {
            LogSchema.warn(cxt) { "Options source '$source' failed for field '$field' of client '${cxt.client}': ${e.message}" }
            emptyList()
        }

    /**
     * [client]'s listing columns ([listingColumnsFor]) as a request reads them (issue #1970): a column over a field whose
     * choices are drawn from a source has them asked of the source now, so they are current -- a type added or renamed
     * since the schema was built shows at once. Asked as [client]: a column's choices are the client's, the same for
     * every reader, unlike a form's field, whose source may answer for the person filling it in. What the listing, its
     * search and sort, and its value suggestions read.
     */
    fun listingColumnsFor(cxt: KdrCxt, client: String): List<UsageColumn> {
        val columns = listingColumnsFor(client)
        if (columns.none { it.shape.choicesSource != null }) return columns
        val asClient = if (cxt.client == client) cxt else cxt.mkSubContext("listingChoices", client)
        return columns.map { column ->
            val source = column.shape.choicesSource ?: return@map column
            val provider = optionsProviders[source] ?: return@map column
            val field = column.usage.display.loneFieldPath()?.lastOrNull() ?: return@map column
            // A source that fails leaves the column's stored values showing (issue #1949), not the listing failing.
            column.withChoices(askSource(asClient, provider, source, field))
        }
    }

    /**
     * The schema each client sees, for the clients that vary something. Absent from this map means the global
     * store; see [storeFor].
     */
    val clientStores: Map<String, KdrSchemaStore> get() = snapshot.clientStores

    /** Publishes [next] as the set every new request resolves against, and mirrors the global store where it is read. */
    private fun publish(cxt: KdrCxt, next: SchemaSnapshot) {
        snapshot = next
        cxt.instanceConfig.put(KdrSchemaStore.key, next.store)
        // Where `KdrCxt.getClientSchema` resolves a client's store: this service, which reads the live snapshot.
        cxt.instanceConfig.put(KdrSchemaStore.clientSourceKey, this)
        cxt.schemaStore = next.store
    }

    /**
     * The snapshot [from] and [surfaces] make: **the one place a published set is put together**, for the boot, a
     * client's reload and a generated surface's publication alike (issue #1087) -- so none of them can leave out
     * what another put in. A reload that rebuilt the endpoint map from the shared endpoints and the client copies
     * alone would silently drop every generated endpoint, of every client.
     *
     * Every store carries the **same, final** endpoint map: the shared endpoints, each varying client's copies of
     * the client-shaped ones (issue #387; re-minted here, since the copy set follows the varying set), and the
     * generated ones. A variant built against an older map would not find the very endpoints it is for. And every
     * store carries the generated types, since an endpoint's types resolve in the store of the client it is bound
     * to, which for a client that varies nothing is the global one. Parsed types are reused -- the variants' as
     * built, a surface's as admitted -- so this costs map merges and no parsing.
     *
     * A client that varies nothing about *schema* gets the global store itself -- present rather than absent, since
     * a client with endpoints of its own is advertised them, and the same object, which is how the checks that walk
     * every store know not to judge the global document twice.
     *
     * Refuses a generated endpoint at a declared endpoint's address or a client copy's, whichever arrived second.
     *
     * Theme: #CLCPY.
     */
    private fun assemble(
        cxt: KdrCxt,
        from: SchemaBase,
        surfaces: Map<String, AdmittedSurface>,
        cfacts: CFactRegistries,
    ): SchemaSnapshot {
        val declared = sharedEndpoints + buildClientEndpoints(cxt, sharedEndpoints.values, from.varyingClients).associateBy { it.collationKey }
        val generatedEndpoints = surfaces.values.flatMap { it.endpoints }
        // Held here, where every set is put together, because either may come second: a surface published at a
        // declared address, or a client that starts to vary and is minted a copy at a generated one. Neither may
        // replace the other without a word.
        generatedEndpoints.firstOrNull { it.collationKey in declared }?.let {
            throw KdrException(
                "The endpoint generated for client '${it.client}' cannot be published: an endpoint is already " +
                    "published at '${it.collationKey}' -- a declared one, or a client's copy of one.",
            )
        }
        val allEndpoints = declared + generatedEndpoints.associateBy { it.collationKey }
        val genTypes = buildMap { surfaces.values.forEach { putAll(it.types) } }
        val genDefs = buildMap { surfaces.values.forEach { putAll(it.defs) } }
        // With nothing generated a store keeps its own maps, so "this client shares the global document" stays
        // the identity it has always been.
        fun withGenerated(store: KdrSchemaStore) = KdrSchemaStore(
            if (genTypes.isEmpty()) store.types else store.types + genTypes,
            allEndpoints,
            store.tables,
            if (genDefs.isEmpty()) store.defs else store.defs + genDefs,
            // A generated type is an endpoint's, which lists no write functions.
            store.inPage,
        )
        val global = withGenerated(from.store)
        val clientStores = from.varyingClients.associateWith { client -> from.variants[client]?.let(::withGenerated) ?: global }
        return SchemaSnapshot(
            global, clientStores, cfacts, generatedEndpoints.mapTo(HashSet()) { it.collationKey },
            usages = collector?.gedraConfigs?.usagesByClient().orEmpty(),
        )
    }

    /**
     * Rebuilds [client]'s derived schema off the current collector and swaps it in atomically (issue #616):
     * its variant store, every client's endpoint copies (re-minted, since the copy set follows the varying set),
     * every store re-wrapped with the new endpoint map, and its cfact registry. Assembled off to the side and
     * published in one reference swap, so a request sees the old set or the new one and never a mix; anything
     * that throws -- a variant that fails the narrowing check, a cfact a client may not redeclare -- throws
     * **before** the swap and leaves the running set untouched. Serialized against other reloads.
     *
     * [def] is [client]'s rechecked definition when it would be present here, null when it would not (issue #819):
     * a variant is built only for a present client, so without one the client loses its variant.
     *
     * Returns the collation keys of [client]'s endpoint copies before and after, which is exactly the set of
     * path-keyed type-cache entries the caller must evict: the copies' paths name the client, so their cached
     * types are the ones a changed variant invalidates and no shared entry is touched.
     *
     * Theme: #RELSY.
     */
    fun reloadClient(cxt: KdrCxt, client: String, def: ClientDef?): Set<String> = synchronized(reloadLock) {
        val collected = collector ?: throw KdrException("$serviceName.reloadClient ran before onCreate.")
        val from = base ?: throw KdrException("$serviceName.reloadClient ran before checkInit.")
        val current = snapshot
        val before = current.store.endpoints.values.filter { it.client == client }.map { it.collationKey }.toSet()

        val dropped = HashMap<String, Set<String>>()
        val present = def?.let { mapOf(client to it) } ?: emptyMap()
        // Built from the base document, never the published one (issue #1087), which carries generated types.
        val variant =
            buildClientVariants(
                cxt, collected, from.store, queryBase, present, onlyClient = client, repair = repairContext(collected),
                droppedTypes = dropped,
            )[client]
        droppedTypes = (droppedTypes - client) + dropped
        val variants = (from.variants - client) + (variant?.let { mapOf(client to it) } ?: emptyMap())
        // A client that varied keeps its place until it is the one reloaded, as it always has: this client is
        // varying now if it has a variant or declares cfacts, and the rest are as they were.
        val varyingClients = buildSet {
            addAll((from.varyingClients - client))
            addAll(variants.keys)
            addAll(collected.clientCFacts.keys) }
        val rebuilt = SchemaBase(from.store, variants, varyingClients)
        // Only this client's cfact registry is rebuilt (through the same additive-only check the boot runs); the
        // rest are carried across by reference, since a client's registry is global plus its own.
        val own = collected.clientCFacts[client].orEmpty()
        val registry = cfactRegistriesOf(cxt, collected, mapOf(client to own)).byClient[client]
        val byClient = (current.cfactRegistries.byClient - client) + (registry?.let { mapOf(client to it) } ?: emptyMap())
        val cfacts = CFactRegistries(current.cfactRegistries.global, byClient)

        // With every generated surface as it stands (issue #1087): this reload changed none of them, another
        // client's least of all.
        val next = assemble(cxt, rebuilt, generated, cfacts)
        publish(cxt, next)
        // The validations the boot runs on the published set -- a `g-visibleWhen` that does not parse, a
        // `g-layout` naming a field its type lacks, a search parameter colliding with a listing field -- read the
        // published snapshot, so they run after the swap; a failure restores the prior snapshot and rethrows,
        // which refuses the reload exactly as the boot would have refused the configuration, with the running
        // set as it was (the review of #616 caught these being skipped, so a bad config faulted per request).
        // Over this client's variant alone (issue #842): nothing else changed, and re-judging the rest could only
        // refuse this reload over another client's problem.
        try {
            checkVisibleWhen(onlyClient = client)
            checkComputedColumns(onlyClient = client)
            checkUsageRules(cxt, collected, onlyScope = client)
            checkLayouts(onlyClient = client)
        } catch (e: Exception) {
            publish(cxt, current)
            throw e
        }
        base = rebuilt
        val after = next.store.endpoints.values.filter { it.client == client }.map { it.collationKey }.toSet()
        before + after
    }

    /**
     * Adds, replaces or removes clients' **generated surfaces** in the published schema (issue #1087): for each
     * client in [surfaces], the endpoints and types generated for it -- or none, for a null. Atomic, as a reload is:
     * the new set is assembled off to the side and swapped in, and anything refused is refused before the swap, with
     * the running set untouched. Serialized against reloads and other publications.
     *
     * Refused here, so that a fault is one of the boot or of a reload rather than of somebody's first request, and so
     * that what is generated cannot go round a rule the boot holds declared endpoints to:
     * - an endpoint not bound to the surface's client ([KdrEndpoint.client]) -- that is how the catalog knows whose
     *   it is and how a client's reload finds its type-cache entries;
     * - an endpoint whose **section has no access rules**. The boot's check has long since run and does not run
     *   again, and an unruled section is served to everybody;
     * - an endpoint at the address of a declared endpoint, a client's copy, or another client's generated one;
     * - a type, an input field or an output schema carrying a keyword the boot **judges** -- `g-visibleWhen`,
     *   `g-layout`, `g-errors`, `g-optionsSource`. Those checks run over the declared schema at boot and over a
     *   client's variant at its reload; a generated type is in every store, so one carrying such a keyword would go
     *   unjudged here and then refuse some client's later reload over a type that client never wrote. A generated
     *   type is a contract for data, with nothing to present. Should a generator come to need one of them, the
     *   answer is to run that keyword's check here, not to stop looking;
     * - a type named as a type already in the schema or in another client's surface, and a surface whose types are
     *   not **self-contained** -- one that refers outside itself would mean the global type in every store, a
     *   client's own altered copy never, and would break when another surface went;
     * - an endpoint whose input type or output schema does not resolve in the store it will be served from.
     *
     * An endpoint marked test-only is left out on a node that is not a test instance, as a declared one is.
     *
     * Returns the collation keys of the named clients' generated endpoints **before and after**: the path-keyed
     * type-cache entries the caller must evict (`RequestService.evictTypes`), since a regenerated endpoint keeps its
     * path while its types change.
     *
     * Theme: #SECGT.
     */
    fun publishGenerated(cxt: KdrCxt, surfaces: Map<String, GeneratedSurface?>): Set<String> = synchronized(reloadLock) {
        val before = surfaces.keys.flatMap { generated[it]?.endpoints.orEmpty() }.map { it.collationKey }.toSet()
        val (next, candidate) = withSurfaces(cxt, surfaces)
        publish(cxt, candidate)
        generated = next
        before + surfaces.keys.flatMap { next[it]?.endpoints.orEmpty() }.map { it.collationKey }
    }

    /**
     * Whether [publishGenerated] would take [surface], asked without publishing anything (issue #1088): everything
     * that call refuses is refused here, with the same words, and nothing else happens. For a configuration **trial**,
     * so that a write whose generated surface cannot be published is refused as a write, where its author is, rather
     * than accepted and then found by the reload that tries to publish it.
     *
     * Judged against the schema as it runs now, with the client's own current surface set aside -- which is the
     * schema the publication will meet unless the write changes the client's variant too; the endpoints' own types
     * are generated, so that does not change what resolves.
     */
    fun trialGenerated(cxt: KdrCxt, surface: GeneratedSurface) {
        synchronized(reloadLock) { withSurfaces(cxt, mapOf(surface.client to surface)) }
    }

    /**
     * The generated surfaces with [surfaces] put in, and the snapshot they make -- every refusal of
     * [publishGenerated] made, and nothing published. Called under [reloadLock].
     */
    private fun withSurfaces(cxt: KdrCxt, surfaces: Map<String, GeneratedSurface?>): Pair<Map<String, AdmittedSurface>, SchemaSnapshot> {
        val from = base ?: throw KdrException("$serviceName.publishGenerated ran before checkInit.")
        var next = generated
        for ((client, surface) in surfaces) {
            next = if (surface == null) next - client else next + (client to admit(cxt, from, next - client, client, surface))
        }
        // Refuses a surface at a declared endpoint's address, or a client copy's.
        val candidate = assemble(cxt, from, next, snapshot.cfactRegistries)
        for (client in surfaces.keys) {
            // In the store each will be served from: its client's variant, or the global one.
            val store = candidate.clientStores[client] ?: candidate.store
            for (endpoint in next[client]?.endpoints.orEmpty()) requireResolves(endpoint, store.types)
        }
        return next to candidate
    }

    /**
     * [surface] checked for what is its own to get right, and against the schema's types and the [others] -- the
     * other clients' surfaces -- and parsed. What it must not take from the declared endpoints is [assemble]'s to say.
     */
    private fun admit(
        cxt: KdrCxt,
        from: SchemaBase,
        others: Map<String, AdmittedSurface>,
        client: String,
        surface: GeneratedSurface,
    ): AdmittedSurface {
        fun refuse(what: String): Nothing = throw KdrException("The surface generated for client '$client' cannot be published: $what")
        if (surface.client != client) refuse("it says it is for '${surface.client}'.")
        val endpoints = if (cxt.instanceConfig.isTestInstance) surface.endpoints else surface.endpoints.filterNot { it.forTestingOnly }
        endpoints.firstOrNull { it.client != client }?.let {
            refuse("its endpoint '${it.collationKey}' is bound to ${it.client?.let { c -> "'$c'" } ?: "no client"}.")
        }
        endpoints.groupBy { it.collationKey }.filterValues { it.size > 1 }.keys.firstOrNull()?.let { refuse("it has two endpoints at '$it'.") }
        // Asked of the dispatcher, which owns the rules. None to ask is no leave to publish: nothing could then say
        // whether a section is open to everybody.
        val requests = cxt.instanceConfig.get(RequestService.serviceName) as? RequestService
            ?: refuse("this node has no request dispatcher to say whether its endpoints' sections have access rules.")
        requests.unruledSections(endpoints).takeIf { it.isNotEmpty() }?.let { unruled ->
            refuse("the endpoint section(s) ${unruled.joinToString(", ") { "'$it'" }} have no access rules, so they would be served to anyone.")
        }
        val taken = others.values.flatMap { it.endpoints }.mapTo(HashSet()) { it.collationKey }
        endpoints.firstOrNull { it.collationKey in taken }?.let {
            refuse("an endpoint is already published at '${it.collationKey}', generated for another client.")
        }
        for ((name, body) in surface.defs) {
            judgedKeywordIn(body)?.let { refuse("its type '$name' carries '$it', which nothing would judge.") }
        }
        for (endpoint in endpoints) {
            val carried = endpoint.inputFields?.firstNotNullOfOrNull { judgedKeywordIn(it.schema) } ?: judgedKeywordIn(endpoint.outputSchema)
            carried?.let { refuse("its endpoint '${endpoint.collationKey}' carries '$it', which nothing would judge.") }
        }
        surface.defs.keys.firstOrNull { name ->
            name in from.store.defs || from.variants.values.any { name in it.defs } || others.values.any { name in it.defs }
        }?.let { refuse("the schema already has a type named '$it'.") }
        // Parsed against nothing: a reference that leaves the surface does not resolve, which is the refusal.
        val types = try {
            parseSchemaTypes(surface.defs)
        } catch (e: KdrException) {
            refuse("its types do not compile on their own -- a generated surface's types may refer only to each other. ${e.message}")
        }
        return AdmittedSurface(surface.defs, types, endpoints)
    }

    /**
     * The first keyword the boot judges ([judgedKeywords]) that the schema [node] carries, at any depth, or null. A
     * walk of **schema nodes**, by the keyword tables' own account of where they sit, so a property that happens to
     * be named `g-layout` is a property and not a keyword.
     */
    private fun judgedKeywordIn(node: Any?, depth: Int = 0): String? {
        if (depth > MSCH.maxDepth) throw KdrException("A generated schema nests deeper than ${MSCH.maxDepth} levels.")
        val schema = node as? Map<*, *> ?: return null
        judgedKeywords.firstOrNull { it in schema }?.let { return it }
        for ((key, value) in schema) {
            if (key !is String) continue
            for ((_, child) in SchStdKeywords.nodesIn(key, value)) judgedKeywordIn(child, depth + 1)?.let { return it }
        }
        return null
    }

    /** Refuses [endpoint] when its input type or its output schema does not resolve against [types]. */
    private fun requireResolves(endpoint: KdrEndpoint, types: Map<String, SchType>) {
        resolveEndpointInputType(endpoint, types)
            ?: throw KdrException("Endpoint '${endpoint.collationKey}' references an unknown input type '${endpoint.inputTypeRef}'.")
        if (endpoint.outputSchema.isEmpty()) return
        val name = "${endpoint.collationKey}#output"
        try {
            parseSchemaTypes(mapOf(name to endpoint.outputSchema), types)
        } catch (e: KdrException) {
            throw KdrException("The output schema of the generated endpoint '${endpoint.collationKey}' does not resolve: ${e.message}", e)
        }
    }

    /**
     * Whether [client] has endpoints to be shown as its own (issue #387): it varies something, or endpoints were
     * generated for it (issue #1087) -- which a client that varies nothing may still have.
     */
    fun advertisesFor(client: String): Boolean = snapshot.let { it.clientStores.containsKey(client) || client in it.clientsWithEndpoints }

    /**
     * Whether [endpoint] is one **generated** for its client ([publishGenerated]) rather than declared, or a client's
     * copy of a declared one. What the catalog's one exception to "the published API alone" turns on (issue #1128).
     */
    fun isGenerated(endpoint: KdrEndpoint): Boolean = endpoint.collationKey in snapshot.generatedKeys

    /**
     * The compiled schema [client] sees: their variant, or the global store when they have none (issue #356).
     *
     * What `KdrCxt.getClientSchema` returns for the context's bound client (issue #946). **Not what
     * `KdrCxt.getGlobalSchema` returns, and deliberately.** That stays global, because `RequestService`
     * resolves each endpoint's input and output types through it and caches them **keyed by path** -- so an
     * endpoint has to mean one type for every caller or the cache is unsound. `docs/design/client-definition.md`
     * settles the split as case (a): permissive at the edge, strict where it is stored. The published type stays
     * global; this is what the *storage* side validates against.
     *
     * A client with no variant, and a caller with no client at all, both get the global store -- the same
     * answer, which is what lets `SqlTopicService` read the table catalog at boot before any client exists
     * and anonymous callers be served without a special case.
     */
    fun storeFor(client: String?): KdrSchemaStore {
        val store = schemaStore
        return if (client == null) store else clientStores[client] ?: store
    }

    /** [client]'s own variant, or null when it varies nothing: what a context asks ([ClientSchemaSource]). */
    override fun variantFor(client: String?): KdrSchemaStore? = client?.let { clientStores[it] }

    @Suppress("ConstPropertyName")
    companion object {
        const val serviceName = "SchemaService"

        /** The endpoint catalog: every endpoint the caller may call, with its schema, which the web app's catalog page lists. */
        const val catalogPath = "/schema/endpoints"

        // Choice-value option sets, defined once and reused by both the schema and the sample data generator.
        private val categoryOptions = listOf("alpha", "beta", "gamma")
        private val tagOptions = listOf("red", "green", "blue")

        /** Suggested query labels -- an **open** list, so anything else is accepted too (issue #418). */
        private val labelOptions = listOf("daily", "weekly", "ad hoc")

        /** The service; throws naming it on a node that does not run it. */
        fun get(cxt: KdrCxt): SchemaService = cxt.instanceConfig.get(serviceName) as? SchemaService
            ?: throw KdrException("The $serviceName is not available on this node.")

        /**
         * The schema-service endpoints (contributed by the `common` component): endpoint introspection
         * and a sample endpoint that exercises the schema surface. Follows the convention of defining a
         * service's endpoints with the service.
         */
        fun schema(cxt: KdrCxt): SchModule = schemaModule(cxt, "kdr.schema") {
            // ---- GET /schema/endpoints: introspect the registered endpoints ----
            // A general (not list) endpoint: its result carries two entries -- the endpoint renderings and a
            // shared `$defs` bag the renderings' `$ref`s bind to -- which the `items` envelope has no room for.
            type("EndpointQuery") {
                type = SCT.kObject
                property(EI.namespace, "Only endpoints declared in this namespace.")
                property(EI.method, "Only endpoints using this HTTP method (GET/POST/PUT).")
                property(SS.pathRegex, "Only endpoints whose path matches this regular expression.")
                property(
                    EI.client,
                    "Show the surface of this client instead of your own -- its endpoints, and its schema. " +
                        "Requires the '" + ROLE.allClients + "' capability unless it names your own client.",
                ) { clientAttribute() }
                property(EI.tags, "Only endpoints carrying **any** of these tags (issue #489).") {
                    type = SCT.array
                    items { type = SCT.string }
                    // A query param is text, so a comma-separated `?tags=internal,frontend` coerces to the list
                    // (an array does not coerce from a string by default). The frontend filters client-side and
                    // sends none of this; a direct caller (curl, a test) is who reaches it this way.
                    allowCoerce = true
                }
                property(
                    EI.publicApi,
                    "Only endpoints in the published API -- the documented, supported set. This filters what " +
                        "is *listed*; it grants nothing, and omitting it lists everything you may already see. " +
                        "A caller without env auth is served these -- and the endpoints generated for a client " +
                        "they administer (issue #1128) -- and cannot ask for the rest (issue #489); `true` still " +
                        "narrows what they are shown to the published ones.",
                ) {
                    type = SCT.boolean
                }
                property(EP.limit, "The maximum number of endpoints to return; by default the whole catalog.") {
                    type = SCT.integer
                    default = defaultEndpointListLimit
                }
            }
            // The EndpointInfo type (one endpoint's rendering) is owned by KdrEndpoint.
            KdrEndpoint.defineInfoType(this)
            type("EndpointCatalog") {
                type = SCT.kObject
                property(EI.endpoints, $$"The matching endpoints, each rendered with its `$ref`s intact.", required = true) {
                    type = SCT.array
                    items { ref(KdrEndpoint.infoTypeName) }
                }
                // The `$defs` bag: every type referenced by the endpoints, keyed by qualified name. A generic
                // object (no declared properties), so any type body is accepted.
                property(SCH.dDefs, "Every type referenced by the endpoints, keyed by name, for the client to resolve.", required = true) {
                    type = SCT.kObject
                }
                property(
                    EI.guide,
                    "Where to start (issue #1493): the address of the API guide, as Markdown -- what a client, a " +
                        "form, a workflow, and a bundle are, the conventions every call shares, and a recipe for each " +
                        "common job.",
                    required = true,
                )
                property(
                    EI.filtersAvailable,
                    "Whether this caller may slice the catalog (issue #489): true when env-authed. When false, " +
                        "only the published endpoints are listed -- and those generated for a client the caller " +
                        "administers (issue #1128) -- and the frontend offers no filters.",
                    required = true,
                ) { type = SCT.boolean }
                property(
                    EI.cfacts,
                    "The frontend-delivered cfacts (issue #564) and whether each is present for this caller: a " +
                        "map from cfact name to boolean, for evaluating a property's `g-visibleWhen` " +
                        "client-side. Only cfacts a `CFactDef` marks deliverable appear -- the whole such " +
                        "vocabulary, so a gate that names an absent one still parses.",
                    required = true,
                ) {
                    type = SCT.kObject
                }
                property(
                    EI.fieldLayouts,
                    $$"The per-type field layouts (issue #585): a map from a type name in `$defs` to its `g-layout` " +
                        "block, for the types that declare one. Delivered here rather than inside the schema, " +
                        "so the schema stays documentation-grade; a friendly form joins a type to its layout by " +
                        "name. A type with no layout has no entry.",
                    required = true,
                ) {
                    type = SCT.kObject
                }
                property(
                    CTR.counters,
                    $$"The client's counters a field of the types in `$defs` names (issue #1852), by counter id, each with " +
                        "`${CTR.issue}`: `${CTR.issueOnOpen}`, a page asks for the id as a form opens, or " +
                        "`${CTR.issueOnSave}`, a create leaves the field out and the server gives the id. Absent when no " +
                        "field names one.",
                ) {
                    type = SCT.kObject
                }
                property(
                    EI.notAtCreation,
                    "The ids of the client's traits a new form may not hold, by their write rules (`${CCT.writeWhen}`, issue #2065): " +
                        "a create naming one is refused, so a page leaves them out of the traits it offers. Absent when there " +
                        "are none.",
                ) {
                    type = SCT.array
                    items { type = SCT.string }
                }
            }
            generalEndpoint(
                catalogPath,
                $$"Lists the registered endpoints (with input/output schema and a shared $defs), filtered by namespace, HTTP method, or a path regex.",
                HttpMethod.GET,
                outputRef = "EndpointCatalog",
                inputRef = "EndpointQuery",
            ) { c, request -> endpointCatalog(c, request) }

            // ---- GET /schema/metaSchema: the dialect's schema for schema (issue #1056) ----
            // Generated from the keyword tables the parser reads, so it cannot disagree with them. Served beside
            // the catalog because the same people read both: whoever writes schema for this runtime -- a client's
            // configuration, a tool, an editor drawing a form for one.
            type("MetaSchemaRule") {
                type = SCT.kObject
                description = "A rule of the dialect the meta-schema document cannot state."
                property(MSCH.rule, "Which kind of rule this is.", required = true) {
                    option(MSCH.closedPrefix, "Only these keys may carry our prefix")
                    option(MSCH.refusedKeyword, "A standard keyword that is refused")
                    option(MSCH.eitherOf, "A value of one shape or another, left untyped")
                    option(MSCH.unsetEntry, "Entries may be null, which the document refuses")
                    option(MSCH.placement, "Read only at the top of a declared type")
                    option(MSCH.closeRead, "A standard keyword read more closely than a shape, which the parser judges")
                }
                property(MSCH.keywords, "The keywords the rule is about.", required = true) {
                    type = SCT.array
                    items { type = SCT.string }
                }
                property(MSCH.detail, "The rule, in words.", required = true)
            }
            type("MetaSchema") {
                type = SCT.kObject
                property(MSCH.nodeType, $$"The name, in `$defs`, of the type a schema is validated against.", required = true)
                property(
                    SCH.dDefs,
                    "The meta-schema, in this runtime's own dialect: every keyword it interprets, held to its shape. " +
                        "A schema is an open record, so any other key passes.",
                    required = true,
                ) { type = SCT.kObject }
                property(
                    MSCH.notStated,
                    "The rules the document cannot state, which a write is held to all the same.",
                    required = true,
                ) {
                    type = SCT.array
                    items { ref("MetaSchemaRule") }
                }
                property(
                    MSCH.notChecked,
                    "What no shape decides -- a schema that passes all of the above is not thereby valid; the parser " +
                        "and the load judge the rest.",
                    required = true,
                ) {
                    type = SCT.array
                    items { type = SCT.string }
                }
            }
            generalEndpoint(
                MSCH.path,
                "The schema for schema: the shape of every keyword this runtime reads in a schema definition, " +
                    "generated from the tables its parser reads, with the rules of the dialect the document cannot state.",
                HttpMethod.GET,
                outputRef = "MetaSchema",
            ) { c, _ ->
                mapOf(
                    MSCH.nodeType to MSCH.nodeTypeName,
                    // The functions `g-onWrite` lists, typed by the registered kinds (issue #1501).
                    SCH.dDefs to withTypedWriteFunctions(c, SchMetaSchema.defs, get(c).schemaFunctions().values.toList()),
                    MSCH.notStated to SchMetaSchema.notStated,
                    MSCH.notChecked to SchMetaSchema.notChecked,
                )
            }

            // ---- GET /fixture/simulations: the simulations this test instance offers (issue #997) ----
            generalEndpoint(
                SIM.list,
                "Test-only: lists the simulations this node offers -- the endpoints tagged '${SIM.tag}' -- in the catalog's shape.",
                HttpMethod.GET,
                outputRef = "EndpointCatalog",
                forTestingOnly = true,
            ) { c, _ -> simulationCatalog(c) }

            // ---- GET /schema/endpoint: look up a single endpoint by exact method + path ----
            // Returns the SAME shape as /schema/endpoints (the reused EndpointCatalog): a one-element (or
            // empty, when unmatched) `endpoints` list plus the shared `$defs`, so a client consumes either
            // feed with identical code.
            type("EndpointLookup") {
                type = SCT.kObject
                property(EI.method, "The endpoint's HTTP method.", required = true) {
                    HttpMethod.entries.forEach { option(it.name) }
                }
                property(
                    EI.path,
                    "The endpoint path, as registered (e.g. `/schema/complex`). Exact by default; with " +
                        "`${EI.resolveClient}` it is a **bare** path resolved to the surface's client's copy.",
                    required = true,
                )
                property(
                    EI.resolveClient,
                    "Read `path` as a **bare** path and resolve it to the surface's client's copy before looking " +
                        "it up (issue #552) -- so a caller holding only the bare path (e.g. `/gedra/formDoc/create`) " +
                        "can fetch its one client-scoped endpoint's closure without first fetching the whole " +
                        "catalog to discover the concrete path. Where there is no client-scoped copy to resolve " +
                        "to -- a bare surface, or an endpoint the client does not vary -- the bare path is used " +
                        "as-is, so the shared endpoint answers rather than nothing.",
                ) {
                    type = SCT.boolean
                    allowCoerce = true
                }
                // The same client choice the listing offers (issue #714): the surface -- and so the copy
                // `resolveClient` resolves to, and the `$defs` the endpoint is rendered against -- is that
                // client's. An `allClients` admin editing another client's form asks for *its* patch endpoint
                // in *its* types this way, with the same fallback to the shared endpoint a non-varying client
                // gets, rather than forming the client path itself and finding nothing.
                property(
                    EI.client,
                    "Look the endpoint up on this client's surface instead of your own -- its copy of the path " +
                        "(with `${EI.resolveClient}`) and its schema. Requires the '" + ROLE.allClients +
                        "' capability unless it names your own client.",
                ) { clientAttribute() }
            }
            generalEndpoint(
                "/schema/endpoint",
                "Looks up a single registered endpoint by exact HTTP method and path, in the same shape as " +
                        $$"/schema/endpoints (a one-element `endpoints` list plus the shared $defs).",
                HttpMethod.GET,
                outputRef = "EndpointCatalog",
                inputRef = "EndpointLookup",
            ) { c, request -> endpointLookup(c, request) }

            // ---- POST /schema/sample: a sample list endpoint exercising the schema surface ----
            type("SampleFilter") {
                type = SCT.kObject
                property(SS.minCount, "Minimum id for an item to be included.") { type = SCT.integer }
                property(SS.activeOnly, "Whether to include only active items.") { type = SCT.boolean }
            }
            type("SampleQuery") {
                type = SCT.kObject
                property(SS.filter, "Nested filter criteria.") { ref("SampleFilter") }
                property(SS.categories, "Category choices to include.") {
                    type = SCT.array
                    items { type = SCT.string; categoryOptions.forEach { option(it) } }
                }
                property(SS.sinceDate, "Only items on or after this day.") { dayOnlyDate() }
                // An **open** choice list (issue #418), beside the closed `categories` above it. The two
                // together are what this endpoint is for: it declares more input than its handler reads
                // precisely so that every construct the schema layer supports has somewhere to be seen and
                // driven, and a list that suggests rather than bounds is now one of them.
                property(SS.label, "A label for this query; the suggestions are not the whole list.") {
                    labelOptions.forEach { option(it) }
                    openOptions()
                }
                // The array counterpart, so both shapes of an open list have somewhere to be driven: this one
                // renders as a multi-select that also accepts a value nobody offered.
                property(SS.labels, "Any number of labels; the suggestions are not the whole list.") {
                    type = SCT.array
                    items { type = SCT.string; labelOptions.forEach { option(it) }; openOptions() }
                }
            }
            type("SampleDetails") {
                type = SCT.kObject
                property(SS.score, "A numeric score.", required = true) { type = SCT.number }
                property(SS.tags, "Choice tags for the item.", required = true) {
                    type = SCT.array
                    items { type = SCT.string; tagOptions.forEach { option(it) } }
                }
                property(SS.rank, "Integer rank.", required = true) { type = SCT.integer }
            }
            type("SampleItem") {
                type = SCT.kObject
                property(SS.id, "Item id.", required = true) { type = SCT.integer }
                property(SS.createdOn, "When the item was created.", required = true) { dateTime() }
                property(SS.active, "Whether the item is active.", required = true) { type = SCT.boolean }
                property(SS.details, "Nested detail object.", required = true) { ref("SampleDetails") }
            }
            listEndpoint(
                "/demo/schema/sample",
                "A sample list endpoint exercising nested request/response schema, choices, dates, booleans, and integers.",
                outputRef = "SampleItem",
                method = HttpMethod.POST,
                inputRef = "SampleQuery",
                // The worked example of search tags (issue #433). This endpoint already exists to demonstrate
                // the schema layer, so it demonstrates this too -- rather than tagging a production endpoint,
                // which would be guessing at a vocabulary nobody has designed yet. Tags are an open set with
                // no runtime effect: a wrong one yields a slightly wrong filter, not a wrong decision.
                tags = setOf(SS.demoTag, SS.schemaTag),
            ) { c, request -> sampleItems(c, request) }

            // ---- PUT /schema/complex: a deliberately complex input that exercises, all at once, deep `$ref`
            //      validation (a chain of referenced object types), recursive validation + a cyclic `$defs`
            //      walk (a self-referential TreeNode), coercion, options, and dates. A list endpoint, so it
            //      also carries a `limit`. As the schema layer gains allOf / anyOf / if / else, extend
            //      `ComplexInput` (and the test) to cover them here -- this is the "everything at once" case.
            type("GeoPoint") {
                type = SCT.kObject
                property(CX.lat, "Latitude.", required = true) { type = SCT.number }
                property(CX.lon, "Longitude.", required = true) { type = SCT.number }
            }
            type("Address") {
                type = SCT.kObject
                property(CX.street, "Street address.", required = true)
                property(CX.zip, "Postal code.")
                property(CX.location, "Geographic location.") { ref("GeoPoint") } // nested $ref -> validated deep
            }
            type("TreeNode") {
                type = SCT.kObject
                property(CX.label, "Node label.", required = true)
                property(CX.weight, "Node weight.") { type = SCT.number }
                // Self-reference: exercises recursive validation AND the cyclic $defs walk (a $ref back to TreeNode).
                property(CX.parent, "Parent node; recursive and optional.") { ref("TreeNode") }
            }
            type("Contact") {
                type = SCT.kObject
                property(CX.kind, "How to reach this contact.", required = true) {
                    option(CX.email); option(CX.phone)
                }
                property(CX.handle, "The address or number itself.", required = true)
                // A ref inside an array's element type: the parser has to resolve an item ref, and the
                // catalog's defs walk has to reach through an array to find GeoPoint.
                property(CX.location, "Where this contact is based.") { ref("GeoPoint") }
            }
            type("ComplexInput") {
                type = SCT.kObject
                property(CX.name, "Item name.", required = true)
                property(CX.priority, "Priority level.", required = true) {
                    option(CX.low); option(CX.medium); option(CX.high)
                    // Only the one code, so an invalidOption here still falls through to the built-in
                    // wording -- which is the fallback chain being exercised rather than an oversight.
                    errors { missingRequired("Choose how urgent this is.") }
                }
                property(CX.createdOn, "Creation timestamp.", required = true) { dateTime() }
                // Carries `g-errors` (issue #202), so the endpoint form has something real to show: the
                // messages below replace the validator's own wording under the field, while the failure
                // listing keeps both -- that surface documents the wire, and "not a valid number" is what an
                // API caller needs to read.
                property(CX.score, "Numeric score (numeric types coerce from a string by default).", required = true) {
                    type = SCT.number
                    // A bound on the numeric pair (issue #203); `aliases` below carries the array pair, so the
                    // sample exercises two of the four with the same two failure codes.
                    minimum = 0
                    maximum = 100
                    errors {
                        missingRequired("A score is needed before this can be processed.")
                        belowMinimum("A score cannot be negative.")
                        aboveMaximum("A score cannot be more than 100.")
                        default("A score has to be a number, such as 42 or 3.5.")
                    }
                }
                // A boolean coerces from a string by default (issue #439), so "true" / "yes" / "on" are all
                // accepted here without the field saying anything -- which is the construct being shown.
                property(CX.active, "Active flag (string-coercible, as a boolean is by default).") {
                    type = SCT.boolean
                }
                property(CX.aliases, "Alternate names (at most three).") {
                    type = SCT.array; items { type = SCT.string }
                    maxItems = 3
                }
                // The list-of-objects case: an array whose items are a referenced object type, so each element
                // is validated property-wise (and the frontend has to offer a way to add one).
                property(CX.contacts, "Contact methods; a list of objects.") {
                    type = SCT.array; items { ref("Contact") }
                }
                property(CX.address, "Primary address.", required = true) { ref("Address") } // -> GeoPoint
                property(CX.tree, "A node hierarchy; its parent chain expands into the result items.") { ref("TreeNode") }
                // The free-form map case (issue #251): an object declaring no properties, which the parser
                // reads as open (`additionalProperties` defaults to `properties.isEmpty()`), so any keys are
                // accepted and none are described. There is nothing to lay out as fields, so the form edits it
                // as raw JSON. `docs/design/gedra/entry.md` leans on this shape for an entry's `origin`, which stays
                // free-form until integrations land.
                property(CX.extras, "Free-form JSON object; any keys are accepted, none are declared.") {
                    type = SCT.kObject
                    // The validator's own wording for this is "Value must be an object.", which is true
                    // and unhelpful to someone looking at a text box: what they need to hear is that the text
                    // did not parse. The field editor names the line and column; this is what the failure
                    // listing and any API caller see.
                    errors { wrongType("This has to be a JSON object, such as {\"a\": 1}.") }
                }
            }
            type("ComplexQuery") {
                type = SCT.kObject
                property(CX.input, "The complex object to process.", required = true) { ref("ComplexInput") }
                property(CX.mode, "Processing mode.") { option(CX.strict); option(CX.lenient) }
                property(CX.sinceDate, "Only consider items on or after this day.") { dayOnlyDate() }
            }
            type("ComplexResult") {
                type = SCT.kObject
                property(CX.name, "The node (or item) name.", required = true)
                property(CX.depth, "Index of this node in the parent chain (0 = the given node).", required = true) {
                    type = SCT.integer
                }
                property(CX.hasLocation, "Whether the address carried a geo location.", required = true) {
                    type = SCT.boolean
                }
                property(CX.priority, "Echoed priority.", required = true)
                property(CX.mode, "Echoed processing mode.", required = true)
                property(CX.contactCount, "How many contacts the input carried.", required = true) {
                    type = SCT.integer
                }
                property(CX.primaryContact, "The first contact's handle, or empty when there were none.",
                    required = true)
                property(CX.extraKeys, "How many keys the free-form map carried.", required = true) {
                    type = SCT.integer
                }
            }
            listEndpoint(
                "/fixture/schema/complex",
                "Processes a deeply nested, recursive object, expanding its tree's parent chain into result " +
                        $$"items (capped by `limit`). Exercises deep $ref validation and the recursive $defs population.",
                outputRef = "ComplexResult",
                method = HttpMethod.PUT,
                inputRef = "ComplexQuery",
                // A fixture, so it is absent outside a test instance (issue #270). It exists for
                // SchemaComplexEndpointTest to assert against, and a client has no business seeing it -- which
                // is the whole distinction between the `fixture` and `demo` roots. The portal loses its
                // richest form on a non-test node as a result; `/demo/schema/sample` is the groomed one that
                // is meant to be seen.
                forTestingOnly = true,
                // numAvailable is on by default (it has a limit): complexItems returns the whole expanded chain
                // as a plain list, so the executor trims it and reports the total for free (issue #499).
            ) { c, request -> complexItems(c, request) }
        }

        /**
         * Whose surface the catalog answers with, or null for the shared one (issue #387).
         *
         * A caller whose client has endpoints of its own is shown those; naming a **different** client takes
         * [ROLE.allClients], which is the picker this was designed around -- an admin says which client they
         * are looking at rather than having it inferred from what they happened to ask for.
         *
         * Naming your own client is always allowed, since it is what you would have been shown anyway.
         *
         * Theme: #CLCPY.
         */
        @KdrPrivate
        fun catalogClient(cxt: KdrCxt, requested: String?): String? {
            val own = cxt.userProfile.client
            val client = requested?.trim()?.ifEmpty { null } ?: return own.takeIf { hasEndpoints(cxt, it) }
            if (client != own && !cxt.userProfile.roles.contains(ROLE.allClients)) {
                throw KdrException.mkInput(
                    "Looking at another client's endpoints takes the '${ROLE.allClients}' capability. " +
                        "Yours is '$own'.",
                )
            }
            return client.takeIf { hasEndpoints(cxt, it) }
        }

        /**
         * Whose surface a catalog call answers with (issue #387).
         *
         * Shared by the listing and the single lookup rather than written in each. It decides *whose schema a
         * caller is shown*, and the lookup's own note says it is "filtered exactly as the listing is" -- a
         * property two copies would hold only until somebody changed one. #390 was that exact shape, days
         * ago: two lists of the same thing with a comment saying they had to agree, and they stopped.
         */
        @KdrPrivate
        fun catalogSurface(cxt: KdrCxt, request: Map<String, Any?>): CatalogSurface {
            // A caller sees their own client's endpoints in place of the shared ones they replace; an
            // `allClients` holder may name another. The `$defs` bag comes from the same client's store, so the
            // advertised types are that client's too -- which is the whole reason a client endpoint exists
            // rather than a differently-named shared one.
            val named = (request[EI.client] as? String)?.trim()?.ifEmpty { null }
            val client = catalogClient(cxt, named)
            return CatalogSurface(
                named = named != null,
                client = client,
                // Read optionally, not through the throwing get(): falling back to the shared store is the
                // deliberate answer when there is no compiled client store to consult -- and this runs in the
                // same handler as isVisibleTo below, which tolerates a missing RequestService for the same
                // reason (a store built by hand, outside a running dispatcher).
                schema = client?.let {
                    (cxt.instanceConfig.get(serviceName) as? SchemaService)?.storeFor(it)
                } ?: cxt.getGlobalSchema(),
            )
        }

        /**
         * Whether [endpoint] is open to [cxt]'s caller **as a client's own** (issue #1293): one bound to no client is;
         * one bound to a client is open to that client's people and to an administrator who may look at every client
         * ([ROLE.allClients]) -- the rule [catalogClient] names a surface by -- and to nobody else. For anybody else
         * another client's copy is as absent as a client that does not exist: the dispatcher answers it as a missing
         * path, and the catalog's lookup as no match, so neither says which clients have endpoints of their own (and
         * the lookup does not hand out another client's schema).
         *
         * Theme: #CLCPY.
         */
        fun clientEndpointOpenTo(cxt: KdrCxt, endpoint: KdrEndpoint): Boolean {
            val client = endpoint.client ?: return true
            return client == cxt.userProfile.client || cxt.userProfile.roles.contains(ROLE.allClients)
        }

        private fun hasEndpoints(cxt: KdrCxt, client: String): Boolean =
            // Read optionally, not through the throwing get(): "this node advertises no endpoints for that
            // client" is the right answer when no store has been compiled, and keeps catalogClient on the
            // shared surface rather than faulting the catalog.
            (cxt.instanceConfig.get(serviceName) as? SchemaService)?.advertisesFor(client) == true

        /**
         * Whether an endpoint belongs on the surface being shown.
         *
         * Three answers, and the middle one is the reason there are three:
         *
         * - **No client** -- the shared surface and nothing else. A client's endpoints are not advertised to
         *   somebody who cannot use them.
         * - **A client, [named] explicitly** -- *only* that client's endpoints. Somebody who asks to see
         *   `acme` is looking at what `acme` has of its own, and answering with the whole application beside
         *   it means reaching for a regex to get back to the question. This is the picker's shape.
         * - **A client, inferred from the caller** -- that client's endpoints **in place of** the shared ones
         *   they copy, with the rest of the shared surface intact. `auth`, `profile` and everything with no
         *   client version are not client-shaped, and a client's people need them exactly as anybody does.
         *
         * Replacing rather than adding, in that last case, is what keeps one `$defs` bag honest. Showing both
         * would need `gedra.FormDoc` to mean the global type for one endpoint and the client's for another, in
         * one map, and whichever way it were filled one of the two would be advertised wrongly.
         *
         * Theme: #CLCPY.
         */
        @KdrPrivate
        fun surfaceOf(
            endpoint: KdrEndpoint,
            forClient: String?,
            named: Boolean,
            all: Collection<KdrEndpoint>,
        ): Boolean {
            if (forClient == null) {
                return endpoint.client == null
            }
            if (named) {
                return endpoint.client == forClient
            }
            if (endpoint.client == forClient) {
                return true
            }
            if (endpoint.client != null) {
                return false
            }
            val replacement = clientPath(endpoint.path, forClient)
            return all.none { it.client == forClient && it.path == replacement }
        }

        /**
         * The address of the API guide's Markdown (issue #1493) under this node's static context root, as the catalog
         * hands it out: `/st/api/doc/api-guide` on a node that keeps the default root.
         */
        @KdrPrivate
        fun apiGuideAddress(cxt: KdrCxt): String {
            val root = cxt.instanceConfig.get(ACFG.staticContextRoot) as? String ?: ContextRoot.st
            return "/$root/${HDOC.apiAppId}/${CMK.doc}/${HDOC.apiGuide}"
        }

        /**
         * Handler for `/schema/endpoints`: filter/sort/limit the registered endpoints, render each with its
         * `$ref`s intact, and pair the renderings with a shared `$defs` bag resolving every referenced type.
         * The client resolves the `$ref`s itself, so a type shared by many endpoints is returned once.
         */
        @KdrPrivate
        fun endpointCatalog(cxt: KdrCxt, request: Map<String, Any?>): Map<String, Any?> {
            // A caller without env auth is confined and cannot lift that (issue #489): the catalog is a developer
            // surface, so a production caller sees what is documented -- and, of a client they administer, what
            // was generated for it (issue #1128; [shownWithoutEnvAuth], which the single lookup asks too).
            // `isEnvAuthEffective` is the gate a suppressed session also fails, which is what makes the
            // restriction previewable locally.
            val published = request[EI.publicApi] as? Boolean
            if (!cxt.isEnvAuthEffective) {
                // The request's `publicApi` cannot widen that, and asking for the unpublished set is ignored, as
                // it always was. Asking for the published one still *narrows*: now that such a caller may be
                // shown something unpublished, ignoring it would answer `publicApi=true` with endpoints that are
                // not -- and a narrowing grants nothing.
                return catalogOf(cxt, request) { shownWithoutEnvAuth(cxt, it) && (published != true || it.publicApi) }
            }
            return catalogOf(cxt, request) { published == null || it.publicApi == published }
        }

        /**
         * Whether a caller **without env auth** is shown [endpoint], access aside (issues #489, #1128): the published
         * API, and one thing more -- an endpoint **generated for a client**, shown to a caller who administers that
         * client.
         *
         * The exception is for a contract that exists nowhere else. A generated endpoint is made from a client's own
         * configuration (a report's typed run, issue #1088), so no published twin could be declared for it, and the
         * section it sits in may not be published at all (issue #433). Without this its catalog entry -- the one
         * place its output type is written down -- would be readable by a developer and by nobody the endpoint is for.
         *
         * It widens **advertisement only, and only to those who may already call**: [AdminRules.oversees] is the
         * very function a generated endpoint's handler refuses by (`overseenClient`), and the section gate
         * ([isVisibleTo]) is applied to this endpoint as to every other. And it stays one rule to read, which is
         * what #433 asks of publication: beyond the published set, a caller is shown exactly the endpoints
         * generated for a client they oversee -- no declared endpoint can opt in, nor a client's copy of one, since
         * being generated is the schema service's own record ([SchemaService.isGenerated]) and not a mark an
         * endpoint carries.
         *
         * Shared by the listing and the single lookup, so that what **publication** hides from one it hides from
         * the other. (Which *surface* each reads is a separate matter, and older: the listing shows one client's
         * surface, while the lookup answers for any endpoint by its address.)
         */
        @KdrPrivate
        fun shownWithoutEnvAuth(cxt: KdrCxt, endpoint: KdrEndpoint): Boolean {
            if (endpoint.publicApi) {
                return true
            }
            val client = endpoint.client ?: return false
            // Read optionally, as the catalog's other questions of the service are: a store built by hand has no
            // service, and so nothing generated.
            val service = cxt.instanceConfig.get(serviceName) as? SchemaService ?: return false
            return service.isGenerated(endpoint) && AdminRules.oversees(cxt, client)
        }

        /**
         * Handler for [SIM.list] (issue #997): the catalog of the **simulations** this node offers -- the endpoints
         * tagged [SIM.tag] -- in the same shape, for the Simulations page to draw forms from. Not narrowed to the
         * published API: simulations are test-only, so the caller has test access by the time this runs (it is
         * itself `forTestingOnly`, issue #1149), and an env-authed caller is not confined to the published set
         * anyway. The access decision is the catalog's own, unchanged.
         */
        @KdrPrivate
        fun simulationCatalog(cxt: KdrCxt): Map<String, Any?> =
            catalogOf(cxt, mapOf(EI.tags to listOf(SIM.tag))) { true }

        /**
         * [endpointCatalog]'s listing, with what is [shown] of the endpoints the caller may reach decided by the
         * caller of this: the published ones or not, as an env-authed caller asked; what a caller without env auth
         * is confined to; or all of them.
         */
        private fun catalogOf(cxt: KdrCxt, request: Map<String, Any?>, shown: (KdrEndpoint) -> Boolean): Map<String, Any?> {
            // Input is flat: the filter fields and `limit` are top-level.
            val namespace = request[EI.namespace] as? String
            val method = (request[EI.method] as? String)?.uppercase()
            val pathRegex = (request[SS.pathRegex] as? String)?.let { Regex(it) }
            // Catalog slicing (issues #433, #489). Both narrow what is *listed* and neither grants anything: the
            // access decision below is unchanged, so a filter can only ever hide endpoints the caller could
            // already have seen. `tags` is OR: an endpoint matches if it carries any of them.
            val requestedTags = request[EI.tags].toJsonListOfStrings().filter { it.isNotBlank() }.toSet()
            val limit = (request[EP.limit] as? Number)?.toInt() ?: defaultEndpointListLimit
            refreshCallerRoles(cxt)
            val surface = catalogSurface(cxt, request)
            // One access decision per endpoint, consumed twice: what survives is rendered, what does not is
            // what `explainAccess` reports. Deriving the explanation from a second, independent pass is how an
            // explanation comes to disagree with the filter it claims to describe -- the same drift issue #211
            // closed between the catalog and the gate. A test-only endpoint the caller has no test access to is
            // not withheld but absent (issue #1149), as the dispatcher treats it, so it is not explained either.
            val (visible, withheld) = surface.schema.endpoints.values
                // An endpoint the caller's API key may not call is left out too (issue #1402), as the dispatcher refuses it.
                .filter {
                    surfaceOf(it, surface.client, surface.named, surface.schema.endpoints.values) && it.existsFor(cxt) &&
                        it.keyRefusal(cxt) == null
                }
                .partition { ep -> isVisibleTo(cxt, ep) }
            explainAccess(cxt, withheld)
            val renderings = visible
                .asSequence()
                .filter { ep ->
                    (namespace == null || ep.namespace == namespace) &&
                            (method == null || ep.method.name == method) &&
                            (pathRegex == null || pathRegex.containsMatchIn(ep.path)) &&
                            (requestedTags.isEmpty() || ep.tags.any { it in requestedTags }) &&
                            shown(ep)
                }
                // collationKey is "path:method", so this sorts by path then method (the same path may be
                // registered under two HTTP methods).
                .sortedBy { it.collationKey }
                .take(limit)
                .map { renderEndpoint(it, surface.schema.defs) }
                .toList()
            return catalogResult(cxt, renderings, surface)
        }

        /**
         * Handler for `/schema/endpoint`: look up the single endpoint with the given method + path (by its
         * `path:method` collation key) and return it in the same shape as [endpointCatalog] -- a one-element
         * (or empty, when unmatched) `endpoints` list plus the shared `$defs`.
         *
         * Theme: #CLCPY.
         */
        @KdrPrivate
        fun endpointLookup(cxt: KdrCxt, request: Map<String, Any?>): Map<String, Any?> {
            val method = (request[EI.method] as? String)?.uppercase()
            val requestedPath = request[EI.path] as? String
            refreshCallerRoles(cxt)
            val surface = catalogSurface(cxt, request)
            // Resolve a bare path to the caller's own copy when asked (issue #552): the surface's client is the
            // one this lookup answers for, so `clientPath` here inverts exactly the mint at [buildClientEndpoints]
            // (`clientPath(endpoint.path, forClient)`). Only the singular does this; the listing shows paths
            // verbatim. Two cases leave the path bare, both deliberately: a bare surface has no client to insert,
            // and a varying client's copy is only made for the endpoints `buildClientEndpoints` copies (its gedra
            // section, plus anything `clientShaped`) -- so a path with no client copy falls back to the shared
            // endpoint, which is the very one that stays on the caller's surface unchanged and the one they would
            // invoke. Without the fallback such a path would answer empty, which the caller cannot distinguish
            // from "no such endpoint" and cannot avoid, since only the catalog knows which endpoints were copied.
            val path = requestedPath?.let { p ->
                if (request[EI.resolveClient] != true) {
                    p
                } else {
                    surface.client
                        ?.let { clientPath(p, it) }
                        ?.takeIf { surface.schema.endpoints.containsKey("$it:$method") }
                        ?: p
                }
            }
            // Filtered exactly as the listing is: a lookup that answered for an endpoint the listing hides
            // would be a one-call way around the hiding, and this endpoint exists to return the same shape.
            // Explained the same way too, so "it came back empty" can be told apart from "you may not see it",
            // which from the outside look identical.
            // A caller without env auth may look up only what the listing shows them (issues #489, #1128) --
            // otherwise the single-lookup would be a one-call way past the restriction.
            // Another client's own endpoint is no match for a caller who may not look at that client (issue #1293),
            // as a client that does not exist is none.
            val found = surface.schema.endpoints["$path:$method"]
                ?.takeIf {
                    it.existsFor(cxt) && it.keyRefusal(cxt) == null && clientEndpointOpenTo(cxt, it) &&
                        (cxt.isEnvAuthEffective || shownWithoutEnvAuth(cxt, it))
                }
            val endpoint = found?.takeIf { isVisibleTo(cxt, it) }
            explainAccess(cxt, if (found != null && endpoint == null) listOf(found) else emptyList())
            val renderings = listOfNotNull(endpoint).map { renderEndpoint(it, surface.schema.defs) }
            return catalogResult(cxt, renderings, surface)
        }

        /**
         * The catalog's answer: the [renderings] paired with a `$defs` bag closed over what they reference,
         * with every sourced choice list resolved for this caller (issue #413).
         *
         * Resolved **once over the assembled result**, rather than per endpoint as each is rendered. A type
         * shared by twenty endpoints appears once in the closed bag, so it is resolved once; doing it inside
         * `renderEndpoint` would call the same provider twenty times to produce twenty equal answers.
         *
         * Shared by the listing and the single lookup for the reason [catalogSurface] is: the two return the
         * same shape by contract, and a client consuming either feed with identical code is entitled to have
         * them stay identical.
         */
        private fun catalogResult(
            cxt: KdrCxt,
            renderings: List<Map<String, Any?>>,
            surface: CatalogSurface,
        ): Map<String, Any?> {
            // Read optionally, like the surface -- a store built by hand, outside a running dispatcher, has
            // no service to consult. But an absent service resolves against an **empty** registry rather than
            // skipping resolution: a document with nothing sourced comes back untouched either way, and one
            // with a sourced list faults instead of quietly shipping the id to a client that has no idea what
            // to do with it.
            val svc = cxt.instanceConfig.get(serviceName) as? SchemaService
            // The frontend-delivered cfacts this caller has (issue #564), for the surface's client -- the whole
            // `toFrontend` vocabulary mapped to presence (see [deliveredCfactsFor]). `g-visibleWhen` is no longer
            // resolved here: the served schema keeps the keyword, identical for every caller, and the client
            // hides a field whose expression these cfacts fail. An absent service resolves to no cfacts, matching
            // how it resolves against an empty registry above.
            val deliveredCfacts = svc?.deliveredCfactsFor(cxt, surface.client).orEmpty()
            // Drawn from the store's `servedDefs` (issue #584): the catalog is friendly-form fuel and
            // documentation both, so the `g-layout` presentation blocks are already stripped there --
            // delivered out-of-band instead, and never part of the documentation-grade schema. Stripped once
            // at boot, not per request.
            val defs = collectDefs(renderings, surface.schema.servedDefs)
            val result = linkedMapOf(
                EI.endpoints to renderings,
                SCH.dDefs to defs,
                // Whether this caller may slice the catalog (issue #489). Emitted here, shared by both the
                // listing and the single-lookup, so the two cannot disagree about it -- and read against the
                // effective env auth, the same gate `endpointCatalog` restricts the listing by.
                EI.filtersAvailable to cxt.isEnvAuthEffective,
                EI.guide to apiGuideAddress(cxt),
                EI.cfacts to deliveredCfacts,
                // The layouts for exactly the types the closure carries (issue #585): what the friendly forms
                // off-workflow (`NewFormPage`, `EditFormPage`, the read-only view) join to a type by name. Over
                // the surface's own store, so a client that overlaid or narrowed a type gets that variant's.
                EI.fieldLayouts to resolveDeliveredLayouts(cxt, surface.schema.layoutsFor(defs)),
            )
            // When each counter the closure's fields name gives its ids (issue #1852), so a create page leaves an `onSave`
            // counter's field to the server. Only where there is one: a client with no counters answers as before.
            CounterService.getOrNull(cxt)?.deliveredFor(surface.client, defs)?.takeIf { it.isNotEmpty() }
                ?.let { result[CTR.counters] = it }
            // The traits a new form may not hold (issue #2065), which a create page offers no section of.
            if (svc != null && surface.client != null) {
                TraitWriteRules.unmetAtCreation(cxt, surface.client).map { it.traitId }.takeIf { it.isNotEmpty() }
                    ?.let { result[EI.notAtCreation] = it }
            }
            val providers = svc?.optionsProviders.orEmpty()
            // Bound to the surface's client (issue #1902), as the cfacts above are: a list that is a client's own is the
            // named client's. Who is asking is unchanged.
            val bound = surface.client?.takeIf { it != cxt.client }?.let { cxt.mkSubContext("catalogOptions", it) } ?: cxt
            return resolveOptionsSources(bound, result, providers)
        }

        /**
         * Reports, under `_meta`, what the catalog's access filter just withheld from this caller and why --
         * the `_debug=explainAccess` tag (issue #215).
         *
         * It exists because a wrong filtering decision is otherwise invisible: it shows up only as a count one
         * lower than expected, with nothing to inspect. The stale-roles defect in #211 was found exactly that
         * way, by reasoning backwards from `36` when `37` was due. So the two things reported are the ones that
         * were unavailable then: the roles the filter actually compared -- **after** [refreshCallerRoles], since
         * the difference between those and the session cookie's *was* the bug -- and each withheld endpoint
         * beside the role its section demands.
         *
         * **Fenced to a test instance, and silently.** `_debug` is accepted from any caller in any environment
         * (`RequestHandler` validates its shape and nothing else), so an unfenced version of this would hand an
         * anonymous caller in production a map of the privileged surface -- undoing, as a debugging aid, the
         * very hiding #211 added. The fence is the one test-only affordances already sit behind, which the
         * runtime refuses to start with outside `local`/`unit`. Off a test instance the key is simply absent
         * rather than empty or refused: an error would confirm the tag exists.
         *
         * [withheld] is what privilege removed, and is deliberately *not* narrowed by the request's
         * namespace/method/regex filters. The question being answered is "what is being kept from me", which is
         * a property of the caller; what a query excluded is already evident from the query.
         *
         * Theme: #SECGT.
         */
        @KdrPrivate
        fun explainAccess(cxt: KdrCxt, withheld: List<KdrEndpoint>) {
            // Fenced to a test node or a session in ENV DEBUG (issues #215, #517): an env-authed operator may
            // ask why a caller cannot see an endpoint on any deployment. Off a test node and outside a debug
            // session the key is simply absent -- an error would confirm the tag exists.
            if (!cxt.hasDebugDiagnostic(SS.explainAccess)) {
                return
            }
            // Read optionally, not through the throwing get(): explainAccess also runs while a store is built
            // by hand in a unit test, where no dispatcher and so no RequestService exists.
            val service = cxt.instanceConfig.get(RequestService.serviceName) as? RequestService
            val bySection = withheld.groupBy { sectionOf(it.path) }.entries.sortedBy { it.key }.map { (section, eps) ->
                val rules = service?.sectionRulesMap?.get(section)
                linkedMapOf(
                    SS.section to section,
                    SS.requiredRole to rules?.requiredRole,
                    // Reported beside the level, not folded into it: a section can withhold itself for either
                    // reason, and "requires admin" would be a puzzling explanation for an administrator.
                    SS.requiredCapability to rules?.requiredCapability,
                    EI.endpoints to eps.map { it.path }.sorted(),
                )
            }
            val explained = linkedMapOf<String, Any?>(
                SS.actingRoles to cxt.userProfile.roles.sorted(),
                SS.withheld to bySection,
            )
            // The roles a sandbox user's row holds that the sandbox rules withhold (issue #929): named, since the
            // acting roles alone would read as though the user never held them.
            val profile = cxt.userProfile
            val row = if (profile.isRowBacked && profile.isLoggedIn) UserService.get(cxt).queryByUserId(cxt, profile.userId) else null
            val standing = row?.let { SandboxAccess.standingOf(cxt, it) }
            val rolesWithheld = standing?.withheld.orEmpty()
            if (rolesWithheld.isNotEmpty()) {
                explained[SS.rolesWithheld] = rolesWithheld.entries.sortedBy { it.key }.map { (role, why) ->
                    linkedMapOf(SS.role to role, SS.rule to why.rule)
                }
            }
            // A sandbox user somebody opened acts with that user's roles and organization, not its own row's: named,
            // since the two differ in either direction.
            standing?.actsAs?.let {
                explained[SS.sandboxActsAs] = linkedMapOf(UPF.userId to it.userId, UPF.client to it.client, UPF.org to standing.org)
            }
            cxt.request?.responseMeta?.put(SS.accessExplained, explained)
        }

        /**
         * Brings the acting caller's "roles" up to date before the catalog decides what to show them, once per
         * request rather than once per endpoint.
         *
         * The dispatcher only refreshes roles for a section that requires one, and the catalog's own section
         * is anonymous -- so without this the filter would run against whatever the session cookie carried at
         * login. A role granted since then would not appear, and would keep not appearing for the cookie's
         * whole life, precisely contradicting the grant taking effect on the next request (issue #212). Costs
         * one row read on a call that is already assembling every endpoint's schema; no-ops when nobody is
         * logged in.
         */
        @KdrPrivate
        fun refreshCallerRoles(cxt: KdrCxt) = refreshActingRoles(cxt)

        /**
         * Whether the acting caller may be *shown* [endpoint] -- the catalog's filter (issue #211), answered by the
         * same section rules the dispatcher enforces with ([RequestService.canAccess]), so the catalog cannot
         * advertise a door that will not open. Asked with the endpoint's verb, since a direct caller may make a
         * section's reads and not its writes (issue #1255).
         *
         * Visible when the request service is absent, which happens only outside a running dispatcher (a unit
         * test building a store by hand). Nothing is being served there, so there is nothing to protect.
         *
         * Theme: #SECGT.
         */
        @KdrPrivate
        fun isVisibleTo(cxt: KdrCxt, endpoint: KdrEndpoint): Boolean =
            // Read optionally, not through the throwing get(): absent only outside a running dispatcher (a unit
            // test building a store by hand), where nothing is served and so nothing needs protecting.
            (cxt.instanceConfig.get(RequestService.serviceName) as? RequestService)
                ?.canAccess(cxt, endpoint.path, endpoint.method) ?: true

        /** Handler for `/schema/sample`: generate an interesting, schema-conforming set of items. */
        @KdrPrivate
        fun sampleItems(cxt: KdrCxt, request: Map<String, Any?>): List<Map<String, Any?>> {
            // Input is flat (issue #40): the query fields are top-level, alongside the framework `limit`.
            val query = request
            // Off-contract `$` annotations (e.g., $note) must have been dropped during coercion before we see them.
            if (query.keys.any { it.startsWith("$") }) {
                throw KdrException("An off-contract '$' annotation key leaked into the endpoint input.")
            }

            // With _debug=explainInput, echo the evaluated request parameters back under _meta. Fenced to a
            // test node or ENV DEBUG like its sibling tags (issue #517), so the diagnostic vocabulary is one gate.
            if (cxt.hasDebugDiagnostic(SS.explainInput)) {
                cxt.request?.responseMeta?.put(SS.paramsEvaluated, query)
            }

            val filter = (query[SS.filter] as? Map<*, *>)?.toJsonMap() ?: emptyMap()
            val minCount = (filter[SS.minCount] as? Number)?.toInt() ?: 0
            val now = cxt.now()
            return (1..15)
                .filter { it >= minCount }
                .map { i ->
                    linkedMapOf<String, Any?>(
                        SS.id to i,
                        SS.createdOn to now.addDays(-i).formatDate(),
                        SS.active to (i % 2 == 0),
                        SS.details to linkedMapOf<String, Any?>(
                            SS.score to i * 1.5,
                            SS.tags to listOf(tagOptions[i % tagOptions.size], tagOptions[(i + 1) % tagOptions.size]),
                            SS.rank to i,
                        ),
                    )
                }
        }

        /**
         * Handler for `/schema/complex`: walk the validated input's recursive parent chain and echo one result
         * per node (root first). That the chain is navigable proves the deeply nested, recursive input passed
         * validation and coercion; `limit` then truncates the expanded items.
         */
        @KdrPrivate
        fun complexItems(@Suppress("UNUSED_PARAMETER") cxt: KdrCxt, request: Map<String, Any?>): List<Map<String, Any?>> {
            val input = (request[CX.input] as? Map<*, *>) ?: return emptyList()
            val itemName = input[CX.name] as? String ?: ""
            val priority = input[CX.priority] as? String ?: ""
            val mode = request[CX.mode] as? String ?: CX.strict
            val hasLocation = (input[CX.address] as? Map<*, *>)?.get(CX.location) != null

            // Echo the list-of-objects back through the result, so a test can see that the array arrived AND
            // that an individual element's fields survived validation.
            val contacts = (input[CX.contacts] as? List<*>).orEmpty()
            val primary = (contacts.firstOrNull() as? Map<*, *>)?.get(CX.handle) as? String ?: ""

            // The same reason as the contacts echo, for the free-form map (issue #251): the parent type is closed,
            // so the question a test needs answered is whether coercion pruned the map's undeclared keys on
            // the way down into a property that is deliberately open. Without a count coming back, a request
            // that silently arrived empty is indistinguishable from one that arrived whole.
            val extraKeys = (input[CX.extras] as? Map<*, *>)?.size ?: 0

            // Follow the recursive `parent` chain. Finite data already terminates it; the bound is belt-and-braces.
            val chain = ArrayList<Map<*, *>>()
            var node = input[CX.tree] as? Map<*, *>
            while (node != null && chain.size < 1000) {
                chain.add(node)
                node = node[CX.parent] as? Map<*, *>
            }
            if (chain.isEmpty()) {
                return listOf(complexResult(itemName, 0, hasLocation, priority, mode, contacts.size, primary, extraKeys))
            }
            return chain.mapIndexed { depth, n ->
                complexResult(
                    n[CX.label] as? String ?: itemName, depth, hasLocation, priority, mode, contacts.size, primary,
                    extraKeys,
                )
            }
        }

        private fun complexResult(
            name: String, depth: Int, hasLocation: Boolean, priority: String, mode: String,
            contactCount: Int, primaryContact: String, extraKeys: Int,
        ): Map<String, Any?> = linkedMapOf(
            CX.name to name, CX.depth to depth, CX.hasLocation to hasLocation, CX.priority to priority,
            CX.mode to mode, CX.contactCount to contactCount, CX.primaryContact to primaryContact,
            CX.extraKeys to extraKeys,
        )
    }
}

/**
 * Whose endpoints and whose schema a catalog call answers with (issue #387).
 *
 * [named] is kept apart from [client] because the two are different questions: whether the caller *asked* for
 * a client decides how much they are shown, while which client decides what it means. Naming one asks what
 * that client has of its own; having one inferred asks what this caller may use.
 */
@KdrPrivate
class CatalogSurface(val named: Boolean, val client: String?, val schema: KdrSchemaStore)

/**
 * Field-name keys owned by the schema-service endpoints. The endpoint-dump attribute names live on
 * [com.dynamicruntime.common.endpoint.EI] (with [KdrEndpoint]); the `namespace`/`method` query filters
 * reuse those, so only `pathRegex` and the sample-endpoint fields are defined here.
 */
@Suppress("ConstPropertyName")
object SS {
    /**
     * Catalog search tags used by the demonstration endpoints (issue #433).
     *
     * Constants here only because these two are referenced from a test; the axis itself is deliberately an
     * **open vocabulary** and a tag is just a string. Nothing requires a declaration to use a constant, and
     * requiring one would defeat the point -- these are for finding things in a catalog that will one day
     * have hundreds of entries, and cheapness is what makes them get written.
     */
    const val demoTag = "demo"

    /** Companion to [demoTag]; see it for why these are constants at all. */
    const val schemaTag = "schema"

    // Endpoint introspection: the path-regex query filter. The `endpoints` result key is now the shared
    // kernel EI.endpoints (the `$defs` result key is the JSON Schema keyword itself, SCH.dDefs).
    const val pathRegex = "pathRegex"


    // Debug behavior: the debug tag that triggers echoing input under _meta, and the key it is echoed under.
    val explainInput = DebugTagDef(
        "explainInput",
        "The sample schema endpoint echoes the input it evaluated, under _meta.",
    )
    const val paramsEvaluated = "paramsEvaluated"

    // The debug tag that reports what the catalog's access filter withheld (issue #215), the "_meta" key it is
    // reported under, and that report's own fields. Test instances only -- see `explainAccess`.
    // Theme: #ENVAT.
    val explainAccess = DebugTagDef(
        "explainAccess",
        "The endpoint catalog reports the roles it compared and every endpoint it withheld, with why, under _meta.",
    )
    const val accessExplained = "accessExplained"
    const val actingRoles = "actingRoles"
    const val withheld = "withheld"

    /**
     * In the access report: roles on the caller's row that a rule keeps from taking effect (issue #929), each with
     * the [role] and the [rule] that withheld it (`SandboxAccess.Withheld`).
     */
    const val rolesWithheld = "rolesWithheld"
    const val role = "role"
    const val rule = "rule"

    /** In the access report: for a sandbox user somebody opened, the user outside it acts as, and the organization it acts in. */
    const val sandboxActsAs = "sandboxActsAs"

    const val section = "section"
    const val requiredRole = "requiredRole"
    const val requiredCapability = "requiredCapability"

    // Sample endpoint request/response fields.
    const val filter = "filter"
    const val minCount = "minCount"
    const val activeOnly = "activeOnly"
    const val categories = "categories"
    const val sinceDate = "sinceDate"
    const val label = "label"
    const val labels = "labels"
    const val id = "id"
    const val createdOn = "createdOn"
    const val active = "active"
    const val details = "details"
    const val score = "score"
    const val tags = "tags"
    const val rank = "rank"
}

/**
 * Field-name keys and choice values for the `/schema/complex` endpoint (the "exercise everything" case). Kept
 * separate from [SS] because this is a self-contained showcase of nested / recursive schema; grows alongside
 * `ComplexInput` as the schema layer gains more constructs.
 */
@Suppress("ConstPropertyName")
object CX {
    // Query (input) fields.
    const val input = "input"
    const val mode = "mode"
    const val sinceDate = "sinceDate"

    // ComplexInput fields.
    const val name = "name"
    const val priority = "priority"
    const val createdOn = "createdOn"
    const val score = "score"
    const val active = "active"
    const val aliases = "aliases"
    const val address = "address"
    const val tree = "tree"
    const val extras = "extras"

    // Address / GeoPoint fields.
    const val street = "street"
    const val zip = "zip"
    const val location = "location"
    const val lat = "lat"
    const val lon = "lon"

    // TreeNode fields (self-referential via `parent`).
    const val label = "label"
    const val weight = "weight"
    const val parent = "parent"

    // Contact fields: ComplexInput.contacts is an array whose element type is the Contact object.
    const val contacts = "contacts"
    const val kind = "kind"
    const val handle = "handle"

    // Result fields.
    const val depth = "depth"
    const val hasLocation = "hasLocation"
    const val contactCount = "contactCount"
    const val extraKeys = "extraKeys"
    const val primaryContact = "primaryContact"

    // Choice values: priority levels and processing modes.
    const val low = "low"
    const val medium = "medium"
    const val high = "high"
    const val strict = "strict"
    const val lenient = "lenient"

    // Choice values: contact kinds.
    const val email = "email"
    const val phone = "phone"
}

/**
 * What [SchemaService.trialClient] found that the rest of a trial reads (issue #843): the client's cfacts, the
 * types its variant dropped, and the [store] it would run with -- its variant's, or the global one when it has none --
 * against which a trial judges its workflows' type alterations (issue #984) and binds its reports (issue #980).
 */
class SchemaTrial(val cfacts: Map<String, CFactDef>, val droppedTypes: Set<String>, val store: KdrSchemaStore) {
    /** The names of the client's [cfacts], the platform's with them: what its expressions may write. */
    val cfactNames: Set<String> get() = cfacts.keys

    /** The [store]'s parsed types. */
    val types: Map<String, SchType> get() = store.types
}

/**
 * Endpoints **generated** for one client after the schema was compiled, with the types they use (issue #1087) -- what
 * a service that makes endpoints from data hands [SchemaService.publishGenerated], without needing to know how the
 * published schema is put together. [defs] is `$defs` content, keyed by qualified type name, and is self-contained:
 * its types refer only to each other. Each of [endpoints] is bound to [client].
 */
class GeneratedSurface(val client: String, val defs: Map<String, Any?>, val endpoints: List<KdrEndpoint>)

/**
 * The keywords the boot **judges** over the declared schema -- an expression that must parse, a layout that must name
 * real fields, a message template that must render, a choice source that must be registered -- and that a generated
 * type may therefore not carry (issue #1087): nothing would judge it where it is published.
 */
private val judgedKeywords = listOf(SCH.visibleWhen, SCH.layout, SCH.errors, SCH.optionsSource)
