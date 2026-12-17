package com.dynamicruntime.common

import com.dynamicruntime.common.app.appSchema
import com.dynamicruntime.common.cfact.addCommonCFacts
import com.dynamicruntime.common.cfact.cfactSchema
import com.dynamicruntime.common.content.ComponentImageDef
import com.dynamicruntime.common.content.ComponentImageService
import com.dynamicruntime.common.content.FRAG
import com.dynamicruntime.common.content.FragmentSource
import com.dynamicruntime.common.content.MarkdownDocDef
import com.dynamicruntime.common.content.MarkdownDocService
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.content.backendFragmentFiles
import com.dynamicruntime.common.content.componentImage
import com.dynamicruntime.common.content.fragmentFiles
import com.dynamicruntime.common.content.pageFeedSchema
import com.dynamicruntime.common.context.BOOT
import com.dynamicruntime.common.context.DebugTagDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.counter.CounterClaimHook
import com.dynamicruntime.common.counter.CounterService
import com.dynamicruntime.common.counter.counterTables
import com.dynamicruntime.common.datafile.DataFileDeleteGuard
import com.dynamicruntime.common.datafile.DataFileLinkHook
import com.dynamicruntime.common.datafile.DataFileService
import com.dynamicruntime.common.datafile.dataFileSchema
import com.dynamicruntime.common.datafile.dataFileSweepJob
import com.dynamicruntime.common.fileref.FileRefService
import com.dynamicruntime.common.fileref.clientFileRefSchema
import com.dynamicruntime.common.filestore.FSDBG
import com.dynamicruntime.common.filestore.FileStoreService
import com.dynamicruntime.common.filestore.fileStoreOperatorSchema
import com.dynamicruntime.common.flavor.FLV
import com.dynamicruntime.common.flavor.FlavorContribution
import com.dynamicruntime.common.flavor.FlavorDef
import com.dynamicruntime.common.flavor.flavor
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.ClientSyncService
import com.dynamicruntime.common.gedra.DerivedStateWriteHook
import com.dynamicruntime.common.gedra.EditorDeleteGuard
import com.dynamicruntime.common.gedra.FTypeHook
import com.dynamicruntime.common.gedra.FTypeService
import com.dynamicruntime.common.gedra.GDBG
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigLoadService
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraService
import com.dynamicruntime.common.gedra.JOIN
import com.dynamicruntime.common.gedra.SSML
import com.dynamicruntime.common.gedra.UniqueClaimHook
import com.dynamicruntime.common.gedra.adminGedraConfigSchema
import com.dynamicruntime.common.gedra.clientCatalogSchema
import com.dynamicruntime.common.gedra.clientCopySchema
import com.dynamicruntime.common.gedra.clientJoinSchema
import com.dynamicruntime.common.gedra.clientMenuSchema
import com.dynamicruntime.common.gedra.clientOverviewSchema
import com.dynamicruntime.common.gedra.clientSyncTables
import com.dynamicruntime.common.gedra.coreClients
import com.dynamicruntime.common.gedra.coreTraits
import com.dynamicruntime.common.gedra.designViewSchema
import com.dynamicruntime.common.gedra.ftypeSchema
import com.dynamicruntime.common.gedra.gedraConfigSchema
import com.dynamicruntime.common.gedra.gedraConfigTables
import com.dynamicruntime.common.gedra.gedraDataTables
import com.dynamicruntime.common.gedra.gedraSchema
import com.dynamicruntime.common.gedra.gedraStateAdminSchema
import com.dynamicruntime.common.gedra.report.ReportDefSchema
import com.dynamicruntime.common.gedra.report.ReportService
import com.dynamicruntime.common.gedra.report.reportHistoryJob
import com.dynamicruntime.common.gedra.report.reportHistoryTables
import com.dynamicruntime.common.gedra.report.reportSchema
import com.dynamicruntime.common.gedra.siteFormSchema
import com.dynamicruntime.common.gedra.stateRecomputeJob
import com.dynamicruntime.common.gedra.uniqueClaimsJob
import com.dynamicruntime.common.gedra.valueClaimTables
import com.dynamicruntime.common.gedra.workflow.ApprovalEditGuard
import com.dynamicruntime.common.gedra.workflow.ComputeCFactsFromDataCreation
import com.dynamicruntime.common.gedra.workflow.CoreDetailsStateDeriver
import com.dynamicruntime.common.gedra.workflow.CtaFilterByUserCreation
import com.dynamicruntime.common.gedra.workflow.CtaFilterByValueCreation
import com.dynamicruntime.common.gedra.workflow.OwnerOnlyGuard
import com.dynamicruntime.common.gedra.workflow.PrefillFromOwnerCreation
import com.dynamicruntime.common.gedra.workflow.TraitLockGuard
import com.dynamicruntime.common.gedra.workflow.TraitReadGuard
import com.dynamicruntime.common.gedra.workflow.TraitWriteGuard
import com.dynamicruntime.common.gedra.workflow.UserHasLabelCreation
import com.dynamicruntime.common.gedra.workflow.UserInFieldCreation
import com.dynamicruntime.common.gedra.workflow.WfDefSchema
import com.dynamicruntime.common.gedra.workflow.WorkflowParamsService
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.gedra.workflow.WorkflowStateDeriver
import com.dynamicruntime.common.gedra.workflow.coreDetailsStateConfig
import com.dynamicruntime.common.gedra.workflow.coreWorkflowTemplates
import com.dynamicruntime.common.gedra.workflow.workflowParamsTables
import com.dynamicruntime.common.gedra.workflow.workflowStateConfig
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.home.PFRAG
import com.dynamicruntime.common.home.coreDocs
import com.dynamicruntime.common.home.homeCardsBlock
import com.dynamicruntime.common.home.homeMenuBlock
import com.dynamicruntime.common.home.homeSchema
import com.dynamicruntime.common.http.client.OutboundHttpService
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.http.request.RequestService
import com.dynamicruntime.common.http.request.VariantBehavior
import com.dynamicruntime.common.http.request.variantSchema
import com.dynamicruntime.common.job.JobService
import com.dynamicruntime.common.job.jobExceptionTables
import com.dynamicruntime.common.job.jobOperatorSchema
import com.dynamicruntime.common.job.jobTables
import com.dynamicruntime.common.logging.RLOG
import com.dynamicruntime.common.mail.MailService
import com.dynamicruntime.common.naming.OWNR
import com.dynamicruntime.common.node.InstanceConfigService
import com.dynamicruntime.common.node.NodeService
import com.dynamicruntime.common.operator.operatorSchema
import com.dynamicruntime.common.schema.coreWriteFunctionKinds
import com.dynamicruntime.common.simulation.DesignDemo
import com.dynamicruntime.common.simulation.DesignDemoBootService
import com.dynamicruntime.common.simulation.simulationSchema
import com.dynamicruntime.common.site.SITEDBG
import com.dynamicruntime.common.site.SiteContentService
import com.dynamicruntime.common.site.siteCopySchema
import com.dynamicruntime.common.sql.SQLDBG
import com.dynamicruntime.common.sql.SqlTopicService
import com.dynamicruntime.common.sql.cache.SqlTableCacheService
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.LayoutCheckService
import com.dynamicruntime.common.startup.PRI
import com.dynamicruntime.common.startup.Presence
import com.dynamicruntime.common.startup.SS
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.startup.ServiceEntry
import com.dynamicruntime.common.startup.service
import com.dynamicruntime.common.test.testSchema
import com.dynamicruntime.common.uiblock.UiBlockService
import com.dynamicruntime.common.uiblock.UiBlockSource
import com.dynamicruntime.common.user.AFRAG
import com.dynamicruntime.common.user.AccessTokenService
import com.dynamicruntime.common.user.ApiKeyService
import com.dynamicruntime.common.user.ServicePrincipalService
import com.dynamicruntime.common.user.UserFieldHook
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.accessTokenSchema
import com.dynamicruntime.common.user.adminSchema
import com.dynamicruntime.common.user.apiKeySchema
import com.dynamicruntime.common.user.authSchema
import com.dynamicruntime.common.user.authTables
import com.dynamicruntime.common.user.profileSchema
import com.dynamicruntime.common.user.scopedUserAdminSchema
import com.dynamicruntime.common.user.userDirectorySchema
import com.dynamicruntime.common.webasset.ClientWebAssetService
import com.dynamicruntime.common.webasset.clientWebSchema

/** The image beside the profile's "What is this?" (issue #1382): one address reaching several users. Copy names it so. */
private const val emailToUsersImage = "kdr:emailToUsers"

/** The Clients page's Files explanation's own image (issue #1337), which the explanation shows a client how to replace. */
private const val fileRefsImage = "kdr:fileRefs"

/**
 * The sandbox's image (issue #1397): a change saved as a draft the sandbox runs, published to the client's people, and
 * the administrator's two users. Shown by the Clients page's Sandbox explanation and the sandbox chip's.
 */
private const val sandboxImage = "kdr:sandbox"

/**
 * The README's banner (issue #1510): what an application built on the runtime does, step by step. Kept in `docs/images/`
 * so GitHub draws it from the file, and served from the same file in the app.
 */
private const val overviewImage = "kdr:overview"

/**
 * The `common` module's component. It owns the foundational schema and services: the [SchemaService]
 * that compiles all contributed schemas at startup, the [NodeService] (which also contributes the
 * `/health` endpoint), and the [RequestService] dispatcher. Dn's separate `core` component is folded
 * in here (see [ComponentDefinition]).
 *
 * Lives at the module's root package, beside [Common], matching how `KdnComponent` sits at the root of
 * the `kdn` module.
 */
class CommonComponent : ComponentDefinition {
    override val providerName: String = "common"

    /** Core's root (issue #950). */
    override val ownerRoot: String = OWNR.kdrRoot

    override fun addSchema(cxt: KdrCxt, collector: SchemaCollector) {
        // The surface that belongs to an application and not to a perimeter (issues #432, #433). An edge is
        // deliberately exposed to the internet, and every one of these is a way in that has nothing to do with
        // its job: it has no user store, so serving the application's account endpoints from its own database
        // is an account-creation surface on the one node that should have none.
        val appOnly = Presence(roles = setOf(BOOT.app))
        // The cfacts every deployment has (issue #455): the core, workflow, core details, and singleton ones, in one
        // list the facts reference reads too. Not presence-gated, and that is the point: a cfact an expression may name
        // has to be declared on every node that could serve the data naming it, or shared data would parse on some
        // nodes and refuse the boot on others.
        addCommonCFacts(collector)
        // The deriver that fills the two core details form-facts (issue #657): a form records its core details workflow
        // state on any create/import path, so a plain create or a bad import is recorded, not only a workflow step.
        collector.addStateDeriver(CoreDetailsStateDeriver)
        // The per-workflow state a normal workflow computes about a form (issue #794). Registered **after** the
        // core details workflow's, and the order matters: eligibility (issue #783) is evaluated against the cfacts
        // the core details workflow's deriver emits in the same pass, which a deriver sees only from the derivers
        // registered before it.
        collector.addStateDeriver(WorkflowStateDeriver)
        // The batch job that recomputes derived state nightly and on demand (issue #793): the derivers above run
        // on every write, and this catches the forms nobody wrote -- state gone stale against configuration or time.
        collector.addJob(stateRecomputeJob())
        collector.addJob(uniqueClaimsJob())
        // The nightly report snapshots (issue #1035), half an hour after the recompute they read the results of.
        collector.addJob(reportHistoryJob())
        // The nightly sweep of data files (issue #1839): what uploads leave behind, an hour after the snapshots.
        collector.addJob(dataFileSweepJob())
        // The first cfactCalc function (issue #678): a workflow's cfactCalc usages emit cfacts into the same
        // form-singleton state the core details workflow derives, run inside that recompute (not a standalone pass).
        collector.addWorkflowFunction(ComputeCFactsFromDataCreation)
        // The first prefillData function (issue #679): a task's prefillData usages default a field from the form
        // owner's attributes as the view resolves -- presented as entered, never counted toward requiredness.
        collector.addWorkflowFunction(PrefillFromOwnerCreation)
        // The first viewerCfacts function (issue #786): a temporary cfact about the viewer, from a user label.
        collector.addWorkflowFunction(UserHasLabelCreation)
        // The first ctaFilter function (issue #1594): who may act on a task as its workflow's CTA, chosen by a value
        // in the form's data.
        collector.addWorkflowFunction(CtaFilterByValueCreation)
        collector.addWorkflowFunction(CtaFilterByUserCreation)
        collector.addWorkflowFunction(UserInFieldCreation)
        // The schema functions (issue #1501): a type's `g-onWrite` usages, run on the object's data each time it is written.
        coreWriteFunctionKinds.forEach { collector.addSchemaFunction(it) }
        // The built-in post-write hook (issue #675): recompute derived state after every gedra data write, inside
        // its transaction. This is what makes a raw patch (not only the core details save) keep core details state fresh.
        // A counter's field holds only an id issued to the writer, stored once and never changed (issue #1849). First, so
        // a write it refuses fails before the work below is done for nothing; it reads only who is acting.
        collector.addWriteHook(CounterClaimHook)
        // A form's type is one its client defines and the writer may set, and is kept once stored (issue #1902). Beside the
        // counter's, and for its reason: it judges the writer's own facts.
        collector.addWriteHook(FTypeHook)
        // A value another of the owner's forms holds is refused, and a form's own claimed (issue #1851).
        collector.addWriteHook(UniqueClaimHook)
        // The links between forms and the data files their fields name (issue #1838), before the state hook: that hook
        // rebinds the write's context to the form's owner, and a file newly linked must be one the caller may use.
        collector.addWriteHook(DataFileLinkHook)
        // Who may change a user field, and who it may name (issue #1937): judged as the caller, before the state hook too.
        collector.addWriteHook(UserFieldHook)
        collector.addWriteHook(DerivedStateWriteHook)
        // The trait-lock guard (issue #857): a normal workflow's locks refuse an edit of a locked trait on every
        // path, under the form's lock -- or record the override a permitted writer asked for.
        // The guards run in this order, so the broadest refusal is the one said: a form an editor may not delete, then
        // one kept to its owner (issue #1433) -- the whole form, not one trait -- and only then a trait's lock.
        collector.addWriteGuard(EditorDeleteGuard)
        collector.addWriteGuard(OwnerOnlyGuard)
        // A trait the caller may not read (issue #2077), which they may not write either, before what its rules say of it. An
        // edit has been asked already, of every trait it names (issue #2159).
        collector.addWriteGuard(TraitReadGuard)
        // A trait's write rule (issue #2065) before the locks, since nobody may override it.
        collector.addWriteGuard(TraitWriteGuard)
        collector.addWriteGuard(TraitLockGuard)
        // An edit of what an approval shows reverses it (issue #2054): after the lock's guard, so an override's event
        // comes first on the trail.
        collector.addWriteGuard(ApprovalEditGuard)
        // A data file a live form's field names is not removed (issue #1838).
        collector.addWriteGuard(DataFileDeleteGuard)
        // The workflow definition schema, published so the types a definition is validated against are the
        // same ones a catalog or a frontend can read.
        collector.defs.putAll(WfDefSchema.defs(cxt))
        // The report definition schema (issue #979), published for the same reason, and what a stored report's slot
        // references.
        collector.defs.putAll(ReportDefSchema.defs(cxt))
        // Endpoints/types live with the services that own them; the component just wires them in.
        collector.addModule(NodeService.schema(cxt))
        collector.addModule(SchemaService.schema(cxt))
        // The topic service contributes the list-tables endpoint.
        collector.addModule(SqlTopicService.schema(cxt))
        // Domain tables: the node's private InstanceConfig table (owned by InstanceConfigService).
        collector.addTables(InstanceConfigService.tables(cxt))
        // The one row every node reads to find out which cached tables have changed (see SqlTableCacheService),
        // plus the operator endpoint reporting this node's caches against it.
        collector.addTables(SqlTableCacheService.tables(cxt))
        collector.addModule(SqlTableCacheService.schema(cxt))
        // Auth (issue #67): the user/auth endpoints and the AuthUsers/AuthUserDevices tables.
        collector.addModule(authSchema(cxt), appOnly)
        // API keys (issue #1402): a person's own and an administrator's, over the auth topic's AuthApiKeys table.
        collector.addModule(apiKeySchema(cxt), appOnly)
        collector.addModule(accessTokenSchema(cxt), appOnly)
        // A live member site's copy in its client's words (issue #2007), for the site's pages.
        collector.addModule(siteCopySchema(cxt), appOnly)
        collector.addTables(authTables(cxt), appOnly)
        // Profile (issue #70): the login-gated profile page endpoints (its own widget-group namespace).
        collector.addModule(profileSchema(cxt), appOnly)
        // Admin: the user-management endpoints, gated on ROLE.admin by their `admin` section.
        collector.addModule(adminSchema(cxt), appOnly)
        // Admin: the clients this deployment carries (issue #343), in the same full-scope section.
        // NOT app-only, deliberately. It registers the `clientOptions` choice list, which `schema.EndpointQuery`
        // sources -- and that type belongs to the endpoint catalog, which every node serves. Marking this
        // app-only makes an edge refuse to boot: "property 'client' sources its options from 'clientOptions',
        // which no component registered."
        //
        // The provider could be split out and contributed everywhere, but it is co-located with the listing it
        // agrees with on purpose (see ClientEndpoints, and #390, whose lesson was that a comment saying two
        // lists must match is not a mechanism). Its listing is `/admin/clients` -- read-only, fenced by the
        // admin section, and no part of the account surface #432 is about -- so carrying it costs an edge
        // little. Worth revisiting when the endpoint axis lands and the two can be declared apart without
        // being written apart.
        collector.addModule(clientCatalogSchema(cxt))
        // The same user-administration operations, scoped to the caller's client (issue #225): the
        // `clientAdmin` section (renamed from `userAdmin` in #466).
        collector.addModule(scopedUserAdminSchema(cxt), appOnly)
        collector.addModule(userDirectorySchema(cxt), appOnly)
        // The administrators' clients overview (issue #904): the same `clientAdmin` section, and app-only like the
        // user administration -- its counts read the user and gedra caches, which an edge does not carry.
        collector.addModule(clientOverviewSchema(cxt), appOnly)
        // The named reports (issue #981): the same section, app-only for the same reason -- a run reads the caches.
        // Building it also declares KDR_REPORT_SCAN_LIMIT, which the endpoint's description names.
        collector.addModule(reportSchema(cxt), appOnly)
        collector.addModule(clientCopySchema(cxt), appOnly)
        collector.addModule(clientMenuSchema(cxt), appOnly)
        // A client's own tab icon and brand mark (issue #1130): the administrator's endpoints, and the bucket the
        // images are kept in. Declared only where they are kept: an edge has no file store to check a bucket of.
        collector.addModule(clientWebSchema(cxt), appOnly)
        collector.addFileBucket(ClientWebAssetService.bucketDef(), appOnly)
        // A client's file refs (issue #1153): the administrator's endpoints. Their files are kept in the same bucket.
        collector.addModule(clientFileRefSchema(cxt), appOnly)
        // Files uploaded for forms' data (issue #1837): their endpoints, and the bucket their bytes are kept in.
        collector.addModule(dataFileSchema(cxt), appOnly)
        collector.addFileBucket(DataFileService.bucketDef(), appOnly)
        // The operator's browser over the file store (issue #1297): app-only, as the store is.
        collector.addModule(fileStoreOperatorSchema(cxt), appOnly)
        // Joining a demo client from `public` (issue #1248): app-only, as joining makes a user.
        collector.addModule(clientJoinSchema(cxt), appOnly)
        // The cfacts an expression may name, for whoever is authoring configuration against them. In the
        // `clientAdmin` section rather than `operator`, and everywhere rather than app-only, because an edge
        // has a registry of its own to report -- see `cfactSchema`.
        collector.addModule(cfactSchema(cxt))
        // Operator: running-the-deployment diagnostics, gated on ROLE.operator by their `operator` section.
        collector.addModule(operatorSchema(cxt))
        // The batch-job operator surface (issue #869): launch, status, abort.
        collector.addModule(jobOperatorSchema(cxt), appOnly)
        // Home/shell: the UI-config endpoint that tells the frontend which layout to build and which
        // Markdown documents to link to.
        collector.addModule(homeSchema(cxt))
        // App-level (issue #118): deployment-global config the whole frontend shares (the error-display policy).
        collector.addModule(appSchema(cxt))
        // Test-only endpoints (issue #125): filtered out of the store unless the deployment allows them.
        collector.addModule(testSchema(cxt))
        // Simulations (issue #997): canned scenarios a test instance provisions in one call; test-only like the above.
        collector.addModule(simulationSchema(cxt))
        // Request-variant escape hatch (issue #471): selects a configured misbehavior scenario by cookie so the
        // frontend's loading/failure states can be driven. App-only -- it exists for the browser talking to this
        // node -- and registered only when the deployment configured scenarios, so it is not a squatting,
        // always-400 endpoint on a node that never opted in (the `fixture` section's every-endpoint-is-gated rule).
        if (VariantBehavior.isEnabled(cxt.instanceConfig)) {
            collector.addModule(variantSchema(cxt), appOnly)
        }
        // Fragment checking: the operator endpoint that validates this instance's Markdown fragment files.
        collector.addModule(MarkdownFragmentService.schema(cxt))
        // The choices of a form's type (issue #1902), which a core trait names, so on every kind of node.
        collector.addModule(ftypeSchema(cxt))
        // A form as a site's page shows it (issue #2034), for the output of an endpoint answering a site's visitors.
        collector.addModule(siteFormSchema(cxt))
        // Gedra data (issue #310): the form-document endpoints and the two tables under them.
        collector.addModule(gedraSchema(cxt), appOnly)
        // The lists components put on pages (issue #2093), answered by one endpoint.
        collector.addModule(pageFeedSchema(cxt), appOnly)
        // The global admin state surface (issue #600): read/replace a gedra's state, on `/admin/…`. Registered
        // once (state is global, so it is not client-scoped and not per-client-copied like the gedra section).
        collector.addModule(gedraStateAdminSchema(cxt), appOnly)
        collector.addTables(gedraDataTables(cxt), appOnly)
        // Gedra config storage (issue #612): the two tables a stored client configuration lives in, keyed so
        // every revision of one config locks on one root row. Nothing reads or writes them yet (#613, #614).
        collector.addTables(gedraConfigTables(cxt), appOnly)
        // Client-config multi-node sync tracking (issue #618), in its own topic.
        collector.addTables(clientSyncTables(cxt), appOnly)
        // Batch-job status rows (issue #868): the launch and per-client rows every claim and heartbeat locks.
        collector.addTables(jobTables(cxt), appOnly)
        // The report-snapshot table (issue #1034): read and written by the report endpoints and the nightly job.
        collector.addTables(reportHistoryTables(cxt), appOnly)
        // A workflow's parameters, its time windows first (issue #1356): set per client, in force at once.
        collector.addTables(workflowParamsTables(cxt), appOnly)
        // Counters (issue #1849): the counts, in a topic of their own, and the values a form claims -- a counter's id
        // first -- written with a form's data.
        collector.addTables(counterTables(cxt), appOnly)
        collector.addTables(valueClaimTables(cxt), appOnly)
        // Per-gedra job failures (issue #871), in the same topic.
        collector.addTables(jobExceptionTables(cxt), appOnly)
        collector.addModule(gedraConfigSchema(cxt), appOnly)
        // The cross-client admin config surface (issue #685): the same operations full-scope, for managing any
        // client's stored configuration (and creating a new one) over the API.
        collector.addModule(adminGedraConfigSchema(cxt), appOnly)
        // Design View (issue #972): reading a definition by its address, for a client administrator.
        collector.addModule(designViewSchema(cxt), appOnly)
    }

    /** The app-bar menu, registered as a UiBlock (issue #458) so its items can be varied without an `if`. */
    override fun uiBlocks(cxt: KdrCxt): List<UiBlockSource> = listOf(homeMenuBlock(), homeCardsBlock())

    /** The README and the repo docs it links to (issue #492), served in-app and offered on the Documents list. */
    override fun docs(cxt: KdrCxt): List<MarkdownDocDef> = coreDocs()

    /**
     * The images core ships (issues #1339, #1382), named from copy as `img:<name>`: one address reaching several users,
     * floated beside the profile's "What is this?" (`profile.md`, `users.whatIsThis`), and the README's banner (issue
     * #1510), named from the document by its path.
     */
    override fun images(cxt: KdrCxt): List<ComponentImageDef> = listOf(
        componentImage(emailToUsersImage, "email-to-users.png"),
        componentImage(fileRefsImage, "file-refs.svg"),
        componentImage(sandboxImage, "sandbox.svg"),
        componentImage(overviewImage, "overview.svg", sourcePath = "docs/images/overview.svg"),
    )

    /**
     * The Gedra configs this module defines: the traits every deployment has, in the reserved `kdr.core`
     * namespace (issue #300), the workflow templates (issue #1120), and the two clients every deployment has
     * (issue #343). Declared here rather than in a sample, because these are part of what the runtime is -- and
     * because anything a test needs to reach has to come from a component that always loads.
     */
    override fun gedraConfigs(cxt: KdrCxt): List<GedraConfig> =
        listOf(coreTraits(cxt), coreDetailsStateConfig(cxt), workflowStateConfig(cxt), coreWorkflowTemplates(cxt)) + coreClients(cxt)

    /**
     * The fragment files `base/common` ships, each saying where the application shows it (issue #933). `errors`
     * and `sample` are here as much as the widget-group files: `errors` is reached through the error-message path
     * rather than a UI-config, so nothing else names it, and an unchecked error fragment is exactly the one you
     * find out about during an incident. `sample` is the reference syntax file, shown nowhere, and declared so.
     */
    override fun fragments(cxt: KdrCxt): List<FragmentSource> =
        buildList {
            addAll(
                fragmentFiles(
                    AFRAG.auth,
                    shownOn = "the sign-in, register and claim pages, and a member site's placeholder for a visitor of another client",
                ),
            )
            addAll(fragmentFiles(AFRAG.profile, shownOn = "the profile page"))
            addAll(fragmentFiles(HFRAG.home, shownOn = "the app bar and home page, the forms listing and the Documents page, and every \"What is this?\" link"))
            // The pages with no UI-config of their own (issue #1337), named by the home config after its own file.
            addAll(fragmentFiles(PFRAG.clients, shownOn = "the Clients page"))
            addAll(fragmentFiles(PFRAG.reports, shownOn = "the Reports page"))
            addAll(fragmentFiles(PFRAG.design, shownOn = "Design View's inspector"))
            addAll(fragmentFiles(PFRAG.users, shownOn = "the Users page"))
            addAll(fragmentFiles(PFRAG.catalog, shownOn = "the endpoint catalog page"))
            addAll(fragmentFiles(PFRAG.grid, shownOn = "the data grid on a form, for a table or a list: its keyboard and shortcuts guide"))
            addAll(fragmentFiles(FRAG.errors, shownOn = "error messages"))
            addAll(fragmentFiles(FRAG.sample))
            // The auth mails (issue #773): private copy, read by `MailCopy` rather than delivered.
            addAll(backendFragmentFiles(AFRAG.mail, shownOn = "the mails the sign-in and invitation flows send"))
        }

    /**
     * The `_debug` words core reads (issue #1334): the request pipeline's own, the catalog's, the gedra layer's, and the
     * file store's (issue #1650).
     * Core loads on every node, so a word the request pipeline checks is declared wherever it is checked.
     */
    override fun debugTags(cxt: KdrCxt): List<DebugTagDef> = listOf(
        RLOG.captureLogs,
        RequestHandler.timing,
        SQLDBG.logSql,
        FSDBG.logFileStore,
        RequestHandler.explainError,
        SS.explainAccess,
        SS.explainInput,
        GDBG.explainScope,
        GDBG.dataFromSql,
        GDBG.stateFromSql,
        SITEDBG.rawPages,
    )

    /** The deployment flavors core owns (issue #1221). */
    override fun flavorDefs(cxt: KdrCxt): List<FlavorDef> = listOf(
        FlavorDef(FLV.reference, "A reference deployment: a public instance to look around, saying so on its pages."),
    )

    /**
     * What core changes under a reference deployment (issue #1221): its home page, and a word on its sign-in page; and visitors
     * joining its demo clients, with `designdemo` provisioned at boot so there is one to join (issue #1248), and free to
     * change their configuration (issue #1668).
     */
    override fun flavors(cxt: KdrCxt): List<FlavorContribution> = listOf(
        flavor(FLV.reference) {
            omnibusOverlay("kdrReference")
            set(JOIN.offeredKey, true)
            // Visitors may change the demo clients they join, the shared demo being theirs to try (issue #1668).
            set(JOIN.visitorsEditConfigKey, true)
            set(DesignDemo.provisionAtBootKey, true)
            // Anyone may make a self-serve client here, so its administrators mail nobody they name (issue #2044).
            set(SSML.ownAddressOnlyKey, true)
        },
    )

    /**
     * Startup services -- fully initialized before regular services. [GedraConfigLoadService] leads (issue
     * #614): it reads stored client configurations into the schema collector, and every consumer below reads
     * that collector, so the stored configs have to be in it before any of them run. It bootstraps its own
     * database read against the collector's raw tables, so it does not need the schema store the services below
     * build. [ClientService] is next (issue #343), because schema compilation is heading toward being
     * per-client and a variant cannot be built before it is known which clients there are; nothing depends on
     * that ordering yet, which is when it is cheap to establish. Schema compilation comes next, and must be
     * ready before the topic service reads the compiled table definitions; [NodeService] is here so the node's
     * identity and basic facts are known early; [SqlTopicService] is here so that by the time any regular
     * service's `onCreate` runs -- notably [InstanceConfigService], which queries the database in its own -- the
     * database configuration is resolved *and* every topic's tables exist (issue #162). Regular services (and
     * future startup services) may need all of them during their init.
     */
    override fun startupServices(cxt: KdrCxt): List<ServiceEntry> =
        listOf(
            service(::GedraConfigLoadService),
            service(::ClientService), service(::SchemaService),
            service(::NodeService), service(::SqlTopicService),
        )

    /**
     * The request dispatcher, the content root's pages (which register themselves with the dispatcher as a content server),
     * and the instance-config service (whose `onCreate` loads/creates the node's encryption key from the
     * database, relying on the startup-tier [SqlTopicService] having already resolved the database and
     * created the topic's tables).
     */
    override fun services(cxt: KdrCxt): List<ServiceEntry> =
        listOf(
            // The one outbound HTTP client (issue #420). Unscoped on purpose: an edge needs it too, for
            // `GoogleJwksKeySource` on the env-auth sign-in path. Its clients are created lazily on first call,
            // so a node (or a test) that never calls out pays nothing for it.
            service(::OutboundHttpService),
            // Where files are kept (issue #1129). Application-only: an edge stores nothing, and must not need
            // the credentials of a store it never reads.
            service(::FileStoreService, roles = setOf(BOOT.app)),
            // Its `checkReady` performs every cache's initial load, by which point the whole set is
            // registered. Its position here is no longer load-bearing: it reads the caching environment in
            // `onCreate`, which the whole tier completes before any `checkInit` registers a cache.
            service(::SqlTableCacheService),
            service(::RequestService),
            // The content root's pages: a live member site's (issue #2006). Application-only, as the endpoint portal it
            // replaced was: content servers answer in registration order, and an edge serves its sign-in page under
            // its own content root (issues #432, #433).
            service(::SiteContentService, roles = setOf(BOOT.app)),
            service(::MarkdownFragmentService), service(::MarkdownDocService),
            // The images components ship (issue #1339), read from the classpath and served under the static root on
            // every kind of node, as the fragments are.
            service(::ComponentImageService),
            // A client's own web assets (issue #1130), served under the static root beside the fragments.
            // Application-only, as the file store they are kept in is.
            service(::ClientWebAssetService, roles = setOf(BOOT.app)),
            // A client's file refs (issue #1153), read from its configuration and served under the static root.
            // Application-only, as the file store is.
            service(::FileRefService, roles = setOf(BOOT.app)),
            // A client's counters (issue #1849), read from its configuration: what numbers a field's ids.
            service(::CounterService, roles = setOf(BOOT.app)),
            // A client's ftypes (issue #1902), read from its configuration: the kinds of form it has.
            service(::FTypeService, roles = setOf(BOOT.app)),
            // Resolves UiBlocks for a caller (issue #457). A regular service, so the startup tier's
            // SchemaService -- which its boot check reads for each client's cfact vocabulary -- is already
            // compiled by the time this initializes.
            service(::UiBlockService),
            // After the schema, client and fragment services it checks against (issue #533).
            // A workflow's parameters (issue #1356), which every phase check reads: before the workflows they govern.
            service(::WorkflowParamsService, roles = setOf(BOOT.app)),
            service(::WorkflowService),
            // After the workflows its reports' workflow paths bind to (issue #980).
            service(::ReportService),
            // Boot-validates layout `%{@t(...)}` fragment pulls (issue #620): a regular service, like
            // WorkflowService, so both the startup schema and the fragment registry are available.
            service(::LayoutCheckService),
            service(::InstanceConfigService),
            // Application-only, matching the schema they serve (issues #432, #433). An edge keeps the
            // dispatcher, the content servers and the instance config -- everything it needs to answer for
            // itself -- and none of the account machinery.
            //
            // Removing UserService is safe on the per-request path because `refreshActingRoles` returns before
            // reaching it: no profile an edge can hold is row-backed, which is the distinction `isRowBacked`
            // was added for (#386). Every other caller lives in the endpoints removed alongside it.
            service(::MailService, roles = setOf(BOOT.app)),
            service(::UserService, roles = setOf(BOOT.app)),
            // API keys (issue #1402): the lookup every keyed request makes, through its in-memory cache.
            service(::ApiKeyService, roles = setOf(BOOT.app)),
            service(::AccessTokenService, roles = setOf(BOOT.app)),
            // Service principals (issue #2033): checked against the clients and endpoints, and their users made.
            service(::ServicePrincipalService, roles = setOf(BOOT.app)),
            // GedraService before the data service that reads it, though the ordering is a courtesy rather
            // than a requirement: every service is published into the config before any `checkInit` runs.
            service(::GedraService, roles = setOf(BOOT.app)),
            service(::GedraDataService, roles = setOf(BOOT.app)),
            service(::GedraConfigService, roles = setOf(BOOT.app)),
            service(::ClientSyncService, roles = setOf(BOOT.app)),
            // Batch jobs (issue #869): the registry, the node's job pool, and the launches in progress.
            service(::JobService, roles = setOf(BOOT.app)),
            // The Design View demo provisioned at boot, where the deployment says to (issue #1248).
            service(::DesignDemoBootService, roles = setOf(BOOT.app)),
        )

    /** Load just ahead of the standard components (demonstrates relative priority). */
    override fun loadPriority(): Int = PRI.standard - 1
}
