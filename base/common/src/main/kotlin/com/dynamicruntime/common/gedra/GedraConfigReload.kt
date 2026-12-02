package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.SPAN
import com.dynamicruntime.common.context.timed
import com.dynamicruntime.common.counter.CounterService
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.fileref.FileRefService
import com.dynamicruntime.common.gedra.report.ReportService
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.http.request.RequestService
import com.dynamicruntime.common.logging.LogStartup
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.uiblock.UiBlockService

/**
 * What a reload did: how many stored configs the node now runs for the client, and any it had to drop.
 *
 * Theme: #RELSY.
 */
class ConfigReloadResult(
    val client: String,
    /** The stored configs the collector took -- what the node now runs for this client. */
    val loaded: Int,
    /** Path-keyed compiled-type cache entries dropped, so the next request re-parses against the new store. */
    val evictedTypes: Int,
    /**
     * Every issue the client's configuration now has, from every phase of the reload (issue #840) -- what the
     * client's own list holds afterward, not just what the collector reported while taking the configs.
     */
    val issues: List<GedraConfigIssue>,
    /** The newest configuration date the client now runs at (issue #618): what the sync tracking announces. */
    val marker: kotlin.time.Instant?,
    /**
     * The reload of the client's **sandbox** (issue #928), which a parent's reload runs after its own: the sandbox
     * runs the parent's latest configuration, so every change to the parent is a change to it. Null when the
     * client has no sandbox and had none, and on a sandbox's own reload.
     */
    val sandbox: ConfigReloadResult? = null,
) {
    /** This reload and its [sandbox]'s, the client's first -- each is announced to peers under its own marker. */
    val all: List<ConfigReloadResult> get() = listOfNotNull(this, sandbox)
}

/**
 * Reloads one client's stored configuration on a running node (issue #616) -- the mechanism the multi-node
 * sync trigger (#618, `ClientSyncService`) calls, and the one thing that makes the configuration "dynamic".
 *
 * ### Two phases, and the line between them
 *
 * **Phase one is reversible.** The client's current stored configs are read (through #615's cache, the latest
 * revision per class, or the latest published one for a client under protection, #617), reassembled, and
 * swapped into the collectors: the data-loaded configs the node holds for the client are withdrawn and the new
 * ones added through the very checks the boot runs. If any of that throws, the withdrawal is undone and nothing has
 * changed -- the collectors are the *input* to everything below, so they must be right before anything is
 * rebuilt from them.
 *
 * **Phase two publishes, in a fixed order.** Each service rebuilds the client's derived state off the
 * collectors and swaps it in under its own reference: the schema (variant, endpoint copies, cfacts, in one
 * snapshot) with its path-keyed type-cache entries dropped right behind it, the client set, the fragment and
 * UiBlock overlays, and then the workflow registries -- overlays before workflows, as at boot, because a
 * workflow is admitted by validating its labels against the fragments. A request in flight keeps the
 * store it started with; a new request sees a whole new set. What this does **not** promise is atomicity
 * *across* those services: a rebuild that throws part-way (a check that would have refused the boot) leaves
 * the earlier swaps in place. That is deliberate rather than papered over -- the collectors already hold the
 * new configuration by then, so the recorded state is the new one and **re-running the reload is the repair**:
 * it withdraws and re-adds the same configs and re-runs every publish, idempotently.
 *
 * Reloads are serialized. Per client only; a global reload is a restart.
 *
 * ### A sandbox reloads with its parent
 *
 * A sandbox (issue #928) runs its parent's source configuration and latest stored revisions, copied under its own
 * id (`SandboxConfigs`). So a parent's reload is followed by its sandbox's, under the same lock, and the result
 * carries both; a sandbox may also be reloaded alone -- a peer catching up on the sandbox's own marker does that --
 * and is then rebuilt from its parent as it stands. When the parent no longer asks for a sandbox, the sandbox's
 * reload withdraws everything it held, and the client checks drop it.
 *
 * ### Timed
 *
 * A timed reload (issue #2002) is the span `reload <client>`, holding one `reload.client <client>` for the client and
 * one for its sandbox, each holding a `reload.<step>` span for each step. Rebuilding the client's schema is most of it.
 *
 * Theme: #RELSY.
 */
object GedraConfigReload {
    private val lock = Any()

    /**
     * Runs [block] under the reload lock -- for a trial (issue #843), which reads the collectors a reload swaps and
     * so must not overlap one, or it could copy them half-swapped.
     */
    fun <T> underReloadLock(block: () -> T): T = synchronized(lock) { block() }

    fun reloadClient(cxt: KdrCxt, client: String): ConfigReloadResult = cxt.timed(SPAN.reload, client) {
        val uniqueBefore = UniqueClaims.kindsFor(cxt, client)
        val sandboxUniqueBefore = if (isSandboxClient(client)) emptySet() else UniqueClaims.kindsFor(cxt, sandboxOf(client))
        val result = synchronized(lock) { reloadWithSandbox(cxt, client) }
        // Outside the reload lock: a field just made unique (issue #1851) has the values forms already hold claimed.
        cxt.timed("reload.fillUnique") {
            UniqueClaims.fillNewlyUnique(cxt, client, uniqueBefore)
            result.sandbox?.let { UniqueClaims.fillNewlyUnique(cxt, it.client, sandboxUniqueBefore) }
        }
        result
    }

    private fun reloadWithSandbox(cxt: KdrCxt, client: String): ConfigReloadResult {
        val own = reloadOne(cxt, client)
        if (client == GID.globalClient || isSandboxClient(client)) return own
        // After the parent, since whether it has a sandbox is read from the definition it now runs. A sandbox it
        // had and no longer asks for is reloaded too, so that reload withdraws it.
        val sandbox = sandboxOf(client)
        val collector = SchemaCollector.get(cxt) ?: throw KdrException("No schema collector to reload into.")
        val had = GedraConfigLoadService.get(cxt).loadedFor(sandbox).isNotEmpty()
        if (!had && !SandboxConfigs.hasSandbox(collector.gedraConfigs, client)) return own
        return ConfigReloadResult(own.client, own.loaded, own.evictedTypes, own.issues, own.marker, reloadOne(cxt, sandbox))
    }

    private fun reloadOne(cxt: KdrCxt, client: String): ConfigReloadResult {
        // The client's issue list is replaced by what this reload finds (issue #840): cleared first, so every
        // phase records afresh, and restored if the reload throws, so a refused reload leaves it as it was.
        val issueRegistry = ClientConfigIssues.get(cxt)
        val priorIssues = issueRegistry.replace(client, emptyList())
        return try {
            cxt.timed("reload.client", client) { reloadLocked(cxt, client) }
        } catch (e: Exception) {
            issueRegistry.replace(client, priorIssues)
            throw e
        }
    }

    private fun reloadLocked(cxt: KdrCxt, client: String): ConfigReloadResult {
        val collector = SchemaCollector.get(cxt) ?: throw KdrException("No schema collector to reload into.")
        val loader = GedraConfigLoadService.get(cxt)
        val configService = GedraConfigService.get(cxt)

        val reloadIssues = mutableListOf<GedraConfigIssue>()
        val sandboxParent = sandboxParentOf(client)
        val (fresh, marker) = cxt.timed("reload.configs") {
            if (sandboxParent != null) {
                sandboxConfigs(cxt, collector, loader, configService, sandboxParent, reloadIssues)
            } else {
                clientConfigs(cxt, collector, loader, configService, client, reloadIssues)
            }
        }
        // What the fresh revisions' marked entries stand over of the client's own code (issue #1634), judged before phase
        // one as every check here is. A sandbox's code is all copies, cut as they were made.
        val judged = if (sandboxParent != null) CodeOverrides.Judged(fresh, ConfigKeys.none) else cxt.timed("reload.judge") {
            val def = fresh.firstNotNullOfOrNull { c -> c.client?.takeIf { it.clientId == client } }
                ?: loader.sourceClientsOf(collector)[client]
            CodeOverrides.judge(cxt, fresh, loader.codeLayerOf(collector, client, def), reloadIssues)
        }

        // --- phase one: swap the collectors, reversibly ---
        // As one change to every other thread (issue #1264): the client's configs withdrawn and the fresh ones added
        // are published together when the batch ends, so a request never sees the client part way through, or gone.
        val previous = loader.loadedFor(client)
        val previousCuts = loader.sourceCutsFor(client)
        var cuts = previousCuts
        val taken = mutableListOf<GedraConfig>()
        cxt.timed("reload.swap") {
            collector.batch {
                try {
                    previous.forEach { collector.removeGedraConfig(it) }
                    // The client's own code put back as declared, then cut by what the fresh revisions stand over (#1634).
                    cuts = loader.cutSource(collector, client, judged.over, previousCuts)
                    for (config in judged.stored) {
                        if (collector.addGedraConfig(cxt, config)) taken.add(config)
                    }
                    // The client's copy of its template (issue #945), made against what it now holds, so a revision that
                    // starts or stops redefining a template trait changes the copy with it. Its overlays reach the
                    // services through `taken`, below, like the client's own.
                    taken.addAll(loader.addTemplateClones(cxt, collector, client, boot = false))
                } catch (e: Exception) {
                    taken.forEach { collector.removeGedraConfig(it) }
                    // Back as it was, and recorded, so the next reload finds the cuts the collector holds.
                    loader.recordSourceCuts(client, loader.cutSource(collector, client, previousCuts.over, cuts))
                    previous.forEach { collector.addGedraConfig(cxt, it) }
                    throw e
                }
            }
        }
        // Recorded now, so a failure below is repaired by running the reload again over the right prior set.
        loader.recordLoaded(client, taken)
        loader.recordSourceCuts(client, cuts)

        // --- phase two: rebuild and publish, in order ---
        // The client's definition is judged first (issue #819): the schema builds a variant only for a present client,
        // from the definition this recheck keeps -- a client the checks now drop, or one not enabled here, loses its
        // variant. Committed only once the schema is in place, so a schema check refusing the reload leaves the
        // client set as it was, beside the schema it restored.
        val clientService = ClientService.get(cxt)
        val rechecked = cxt.timed("reload.recheck") { clientService.recheck(cxt, client) }
        // The schema swap and the eviction of its path-keyed types go together, back to back: a request between
        // them would resolve against the new store but find a type parsed against the old one. The two cannot be
        // made one atomic step without versioning the cache, so the window is kept to the unavoidable minimum.
        val typeKeys = cxt.timed("reload.schema") {
            SchemaService.get(cxt).reloadClient(cxt, client, clientService.presentIn(rechecked, client))
        }
        clientService.commit(client, rechecked)
        RequestService.get(cxt).evictTypes(typeKeys)
        // Overlays before workflows, as at boot: admitting a workflow validates its labels against the
        // fragments, so the fragments a revision adds must be in place before its workflows are judged.
        cxt.timed("reload.fragments") {
            MarkdownFragmentService.get(cxt).reloadClient(cxt, client, previous.flatMap { it.fragments }, taken.flatMap { it.fragments })
        }
        cxt.timed("reload.uiBlocks") {
            UiBlockService.get(cxt).reloadClient(cxt, client, previous.flatMap { it.uiBlocks }, taken.flatMap { it.uiBlocks })
        }
        // Its ftypes (issue #1902), which name the traits its schema was just rebuilt with -- before the workflows, which
        // collect those traits (issue #1903).
        cxt.timed("reload.ftypes") { FTypeService.getOrNull(cxt)?.reloadClient(cxt, client) }
        cxt.timed("reload.workflows") { WorkflowService.get(cxt).reloadClient(cxt, client) }
        // Reports after workflows (issue #980): a report's workflow paths bind to the workflows the reload kept.
        // Its typed endpoints are regenerated with it (issue #1088), and theirs are types too: a redefined report
        // keeps its paths, so what was cached for the old definition is dropped, or it would refuse the new rows.
        val reportKeys = cxt.timed("reload.reports") { ReportService.get(cxt).reloadClient(cxt, client) }
        RequestService.get(cxt).evictTypes(reportKeys)
        // The client's file refs (issue #1153), from the configurations it now holds. Absent on a node that keeps
        // no files.
        cxt.timed("reload.fileRefs") { FileRefService.getOrNull(cxt)?.reloadClient(cxt, client) }
        // And its counters (issue #1849).
        cxt.timed("reload.counters") { CounterService.getOrNull(cxt)?.reloadClient(cxt, client) }
        val evicted = (typeKeys + reportKeys).size

        val inherited = taken.count { it.inheritedFrom != null }
        val copies = if (inherited == 0) "" else ", $inherited from its template"
        LogStartup.info(cxt) {
            "Reloaded client '$client': ${taken.size - inherited} stored configuration(s)$copies, $evicted type-cache entries dropped."
        }
        val issues = ClientConfigIssues.get(cxt).issuesFor(client)
        // `loaded` is what the client stores and runs: the template's copies are source, so they are not counted.
        return ConfigReloadResult(client, taken.size - inherited, evicted, issues, marker)
    }
    /**
     * The stored configs [client] now consumes, reassembled and judged, with its marker: the ordinary client's half
     * of phase one's input (issues #616, #617).
     *
     * Theme: #CFGFG.
     */
    private fun clientConfigs(
        cxt: KdrCxt,
        collector: SchemaCollector,
        loader: GedraConfigLoadService,
        configService: GedraConfigService,
        client: String,
        reloadIssues: MutableList<GedraConfigIssue>,
    ): Pair<List<GedraConfig>, kotlin.time.Instant?> {
        // The client's current stored configuration, by its protection tier (issue #617): the latest revision
        // of each class, or the latest *published* one for a published-only (or static) client.
        val bound = if (cxt.client == client) cxt else cxt.mkSubContext("configReload", client)
        val currentRows = configService.currentConfigs(bound, client)
        // The marker peers compare against (issue #618) is the newest of what this client now consumes: the
        // newest consumed revision, and the tier row's own date -- because a tier toggle (#617) changes what is
        // consumed without touching a content row, and can even make the consumed set older, so a content-only
        // marker with a monotonic-max announce would never carry a toggle to the other nodes.
        val contentMarker = currentRows.mapNotNull { it.updatedAt }.maxOrNull()
        val marker = listOfNotNull(contentMarker, configService.tierMarker(bound, client)).maxOrNull()
        // The extends rule a data config is held to, against the source-code clients alone.
        val sourceClients = loader.sourceClientsOf(collector)
        // A client static here takes nothing stored (issue #824): `currentConfigs` gave none, and it is said so when
        // the database holds some.
        if (configService.isStaticHere(bound, client) && configService.listConfigs(bound).isNotEmpty()) {
            reportConfigProblem(cxt, loader.staticIgnoredIssue(client), reloadIssues)
        }
        // A row that will not reassemble, or a config breaking the extends rule, costs only that config (issue
        // #841) -- judged as stored config, as the boot load judges it -- rather than refusing the whole reload.
        // Reported before phase one, so a strict refusal changes nothing.
        // The client's code, which the rows' overlays are read over (issue #1657).
        val code = loader.codeEntriesFor(collector, client, currentRows, sourceClients[client])
        val fresh = currentRows.mapNotNull { row ->
            val config = try {
                loader.toConfig(cxt, row, code)
            } catch (e: KdrException) {
                reportConfigProblem(cxt, loader.unloadableIssue(row.configId.fullId, row.client, e), reloadIssues)
                return@mapNotNull null
            }
            val problem = loader.storedConfigProblem(config, sourceClients)
            if (problem != null) {
                reportConfigProblem(cxt, problem, reloadIssues)
                null
            } else {
                loader.unknownSlotsIssue(row)?.let { reportConfigProblem(cxt, it, reloadIssues) }
                loader.unreadEntryIssues(config).forEach { reportConfigProblem(cxt, it, reloadIssues) }
                config
            }
        }
        return fresh to marker
    }

    /**
     * A sandbox's configs (issue #928), rebuilt from its [parent] as it stands: the parent's source configs and its
     * **latest** stored revisions, whatever its tier, rebound -- or nothing, when the parent no longer asks for a
     * sandbox, so the swap withdraws it. Nothing stored when the parent is static here, which takes none. The marker
     * is the newest of those revisions: a sandbox has no tier, so no tier date is folded in.
     *
     * Theme: #RELSY.
     */
    private fun sandboxConfigs(
        cxt: KdrCxt,
        collector: SchemaCollector,
        loader: GedraConfigLoadService,
        configService: GedraConfigService,
        parent: String,
        reloadIssues: MutableList<GedraConfigIssue>,
    ): Pair<List<GedraConfig>, kotlin.time.Instant?> {
        if (!SandboxConfigs.hasSandbox(collector.gedraConfigs, parent)) return emptyList<GedraConfig>() to null
        val bound = if (cxt.client == parent) cxt else cxt.mkSubContext("configReload", parent)
        val latest = if (configService.isStaticHere(bound, parent)) emptyList() else configService.configsAt(bound, parent, published = false)
        val built = loader.sandboxConfigs(cxt, collector, parent, latest, loader.sourceClientsOf(collector), reloadIssues)
        return built.configs to built.marker
    }
}
