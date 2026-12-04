package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.counter.CounterService
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.fileref.FileRefService
import com.dynamicruntime.common.gedra.report.ReportService
import com.dynamicruntime.common.gedra.workflow.WorkflowRegistry
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.startup.SchemaTrial
import com.dynamicruntime.common.uiblock.UiBlockService

/**
 * A **trial reload** (issue #843): what reloading a client would find if some of its stored configs were replaced --
 * run with the load's own checks, so a write and a load cannot come to disagree about what is valid, and without
 * publishing anything.
 *
 * Stored configuration is judged strictly when it is **written** and forgivingly once it is stored (#839): a
 * write is where a person is still at the keyboard to fix it. So the write endpoints refuse a change whose trial
 * finds anything the client's configuration did not already have.
 *
 * ### What it judges
 *
 * The client's configuration **as stored**, not as this node last loaded it: one revision per config -- its latest,
 * or its latest published, as the caller asks (`GedraConfigService.configsAt`) -- with the replaced configs swapped
 * in. A client's definition is spread across its configs, so a write is judged
 * against the others as they stand -- including ones written since the last reload, or on another node. The
 * caller holds the client's config lock (see `gedraConfigTables`), so none of them changes while it is judged.
 * Another client's configuration is never an input: a stored config depends only on source code and its own
 * client's configs.
 *
 * ### How it avoids side effects
 *
 * Every check reports through `reportConfigProblem`, and a context carrying [GCFG.trialCaptureKey] makes that
 * collect instead of refusing, logging, or recording -- so the trial sees every problem, each treated as forgiven so
 * the evaluation carries on past it. The checks run over a scratch copy of the schema collector
 * (`SchemaCollector.trialCopy`) with the client's loaded configs withdrawn and the trial's set added, and each
 * service evaluates its part with a `trialClient` that builds what a reload would build and keeps nothing.
 *
 * Theme: #CFGFG.
 */
object GedraConfigTrial {

    /**
     * Refuses the change with a 400 -- its message led by [refusal] -- when a trial of [client]'s latest or
     * [published] revisions with [replacing] in place finds anything **beyond** what the client's configuration
     * already has (the issues its last load recorded, #840). A pre-existing problem elsewhere in the client does not
     * block the change -- or fixing one of two broken configs would be refused over the other -- but anything the
     * change introduces does, wherever in the client it lands.
     *
     * What its file refs "already have" is asked **now** rather than read from the last load ([fileRefBaseline]):
     * theirs is the one check whose answer changes with no configuration changing.
     *
     * **A sandbox's problems are the client's own only for a write.** A write is judged with the client's latest
     * revisions, which its sandbox runs, so what the sandbox already has is what the client's drafts already have.
     * A change to what the client itself runs -- [published] -- is judged against the client alone: a draft's
     * problem is new to the people about to be served it, and publishing it is the change that introduces it.
     *
     * **Drafts nothing runs are judged as they were** (issue #1171). A client set to run only its published
     * configuration that has no sandbox has latest revisions no node loads, so no load records what they already
     * have, and a problem one of them has -- a draft ref whose file went missing -- would be found as new by every
     * later draft write. For such a client a draft write passes [before], the written configs' revisions as they
     * stood (null for one new), and what the stored set had then is part of the baseline: the same trial, of the
     * stored set as it was ([unrunBaseline]). Run only when the write's own trial finds something the other
     * baselines do not account for, so a clean write pays one trial, as ever.
     *
     * Theme: #CFGFG.
     */
    fun requireClean(
        cxt: KdrCxt,
        client: String,
        replacing: List<GedraConfigRow>,
        published: Boolean,
        refusal: String,
        before: Map<String, GedraConfigRow?>? = null,
    ) {
        val drafts = if (published) emptyList() else draftBaseline(cxt, client)
        val baseline = buildList {
            addAll(ClientConfigIssues.get(cxt).issuesFor(client))
            addAll(drafts)
            addAll(fileRefBaseline(cxt, client, withSandbox = !published))
        }
        val candidate = candidate(cxt, client, replacing, published) ?: return
        // A warning (issue #1948) refuses nothing: the write stores, and its reload says the warning with the client's issues.
        var found = candidate.issues.filterNot { issue -> issue.warning || baseline.any { it.sameAs(issue) } }
        if (found.isNotEmpty() && !published && before != null) {
            val unrun = unrunBaseline(cxt, client, before)
            found = found.filterNot { issue -> unrun.any { it.sameAs(issue) } }
        }
        // What the client's plan allows (issue #1109), judged on the candidate as a whole once it is otherwise sound.
        if (found.isEmpty()) {
            PlanLimits.requireConfigWithin(cxt, client, candidate.def, candidate.usage)
            return
        }
        throw KdrException.mkInput(
            "$refusal: loading client '$client' would find ${found.size} problem(s). " +
                found.joinToString(" ") { it.message },
        ).also {
            // Each problem as data too (issue #1434), so a caller -- a dry run's, say -- can show it beside what it is about.
            it.extraData[CFEP.issues] = found.map { issue -> issue.toWireMap() }
        }
    }

    /**
     * The problems [client]'s **drafts** already have, as its sandbox's last load recorded them (issue #1153). A
     * write is judged against the client's latest revisions, and for a client with a sandbox those are loaded only
     * by the sandbox -- so a problem a draft already has is recorded there and not under the client, and without
     * this it would be found as new by every later write. Re-addressed to the client's own config ids, which is how
     * a trial of the client names them. It matches only a problem worded without the client that loaded it; the file
     * refs' are (`FileRefService`).
     */
    private fun draftBaseline(cxt: KdrCxt, client: String): List<GedraConfigIssue> {
        if (client == GID.globalClient || isSandboxClient(client)) return emptyList()
        val sandbox = sandboxOf(client)
        return ClientConfigIssues.get(cxt).issuesFor(sandbox).map { it.asOwners(client, sandbox) }
    }

    /**
     * The problems [client]'s drafts had before a write, when nothing runs them (issue #1171): a trial of the stored
     * set with each config [before] names back as it stood -- its prior revision, or left out when it is new. Empty
     * for a client whose drafts something runs: its own load, when it runs its latest revisions, or its sandbox's.
     *
     * Named explicitly, rather than taken to be what the stored set already reads: through the config cache, which
     * does not refresh inside a transaction, it does read as before the write, but on the SQL path it reads the
     * write's own revisions.
     */
    private fun unrunBaseline(cxt: KdrCxt, client: String, before: Map<String, GedraConfigRow?>): List<GedraConfigIssue> {
        if (client == GID.globalClient || isSandboxClient(client)) return emptyList()
        if (!GedraConfigService.get(cxt).publishedOnly(cxt, client) || ClientService.get(cxt).isPresent(sandboxOf(client))) return emptyList()
        return candidate(cxt, client, before.values.filterNotNull(), published = false, excluding = before.keys)?.issues.orEmpty()
    }

    /** This issue of [sandbox]'s load as a trial of [client], its parent, names it: by the parent's own config id. */
    private fun GedraConfigIssue.asOwners(client: String, sandbox: String): GedraConfigIssue {
        val asOwners = storedConfigId?.let { GedraId.parseOrNull(it) }?.takeIf { it.client == sandbox }
            ?.let { GedraId.of(it.kind, client, it.baseId, it.suffix).fullId }
        return GedraConfigIssue(message, degradedTo, client, asOwners ?: storedConfigId, elementKind, elementId, judgedAs, warning)
    }

    /**
     * The problems [client]'s file refs have **as things are now** (issue #1154): the configurations this node
     * runs for it -- and, [withSandbox], for its sandbox -- judged again at the moment of the write.
     *
     * Every other check reads only configuration, so what the last load recorded stays true until a configuration
     * changes. Whether a ref's file is there does not: a local file is edited, moved, and deleted on a disk, with
     * no write and no reload. Judged against the last load alone, a picture that went missing an hour ago would be
     * a problem "the change introduces" to every later write of the client -- whatever it changed, including the
     * one that takes the ref away. Asked now, on both sides of the comparison, what was already broken is seen to
     * be, and a write is refused only for a file that its own ref names and that is not there.
     */
    private fun fileRefBaseline(cxt: KdrCxt, client: String, withSandbox: Boolean): List<GedraConfigIssue> {
        val refs = FileRefService.getOrNull(cxt) ?: return emptyList()
        return GedraConfigReload.underReloadLock {
            val own = refs.problemsNow(cxt, client)
            if (!withSandbox || client == GID.globalClient || isSandboxClient(client)) {
                own
            } else {
                val sandbox = sandboxOf(client)
                own + refs.problemsNow(cxt, sandbox).map { it.asOwners(client, sandbox) }
            }
        }
    }

    /**
     * Every problem a reload of [client] would find running its latest revisions -- or its latest [published] ones --
     * with [replacing] in place of the stored configs of the same class (see the class note); an empty [replacing]
     * judges the client as it is stored. The stored set is read on [cxt], so inside a transaction it sees what the
     * transaction wrote.
     *
     * Run under the reload lock, since it reads the collectors a reload swaps. A write calls this inside its
     * transaction, so the order is always the client's config lock, then the reload lock; a reload never takes a
     * config lock (it reads the configs), so the two cannot wait on each other.
     */
    fun trial(
        cxt: KdrCxt,
        client: String,
        replacing: List<GedraConfigRow> = emptyList(),
        published: Boolean = false,
    ): List<GedraConfigIssue> = candidate(cxt, client, replacing, published)?.issues.orEmpty()

    /**
     * What [client] would run with [replacing] in place -- the same trial as [trial], keeping what it built: the
     * schema and workflows a reload would give the client, beside the problems it found. What a publish impact report
     * judges stored data by (issue #935). Null on a node with no schema collector, where there is nothing to judge.
     */
    fun candidate(
        cxt: KdrCxt,
        client: String,
        replacing: List<GedraConfigRow> = emptyList(),
        published: Boolean = false,
        /** Configs left out of the stored set, by config id, beside those [replacing] stands in for: one a write created. */
        excluding: Set<String> = emptySet(),
    ): TrialCandidate? {
        val replaced = replacing.map { it.configId.fullId }.toSet() + excluding
        val stored = GedraConfigService.get(cxt).configsAt(cxt, client, published)
        val rows = stored.filter { it.configId.fullId !in replaced } + replacing
        return GedraConfigReload.underReloadLock { trialLocked(cxt, client, rows) }
    }

    private fun trialLocked(cxt: KdrCxt, client: String, rows: List<GedraConfigRow>): TrialCandidate? {
        val collector = SchemaCollector.get(cxt) ?: return null
        val capture = mutableListOf<GedraConfigIssue>()
        val tcxt = cxt.mkSubContext("configTrial", client).also { it.locals[GCFG.trialCaptureKey] = capture }
        val loader = GedraConfigLoadService.get(tcxt)
        val previous = loader.loadedFor(client)

        // Phase one's checks, as the reload runs them: each row reassembled (one that will not costs only itself),
        // the extends rule against the source clients alone, then admission into a scratch copy of the collectors.
        val loaded = loader.allLoadedKeys()
        val sourceClients = collector.gedraConfigs.configs
            .filter { it.configKey !in loaded }.mapNotNull { it.client }.associateBy { it.clientId }
        val scratch = collector.trialCopy()
        previous.forEach { scratch.removeGedraConfig(it) }
        val taken = mutableListOf<GedraConfig>()
        val ignored = mutableListOf<GedraConfigIssue>()
        val readable = mutableListOf<GedraConfig>()
        // The client's code as declared, which the rows' overlays are read over (issue #1657), as the reload reads them.
        val code = loader.codeEntriesFor(scratch, client, rows, sourceClients[sandboxParentOf(client) ?: client])
        for (row in rows) {
            val config = try {
                loader.toConfig(tcxt, row, code)
            } catch (e: KdrException) {
                reportConfigProblem(tcxt, loader.unloadableIssue(row.configId.fullId, row.client, e), ignored)
                continue
            }
            val problem = loader.storedConfigProblem(config, sourceClients)
            if (problem != null) {
                reportConfigProblem(tcxt, problem, ignored)
                continue
            }
            // A slot this node does not read is not judged here (issue #1153), though a load reports one. No write
            // through this node can have put it there -- an unknown slot is refused as input, and the model keeps
            // none -- so a row that holds one carried it from a newer release, and refusing the write for that
            // would make every edit on an older node fail until the release reached it.
            loader.unreadEntryIssues(config).forEach { reportConfigProblem(tcxt, it, ignored) }
            readable.add(config)
        }
        // Judged against the client's code, and the code cut by what the revisions stand over, as the reload does (issue
        // #1634): an unmarked entry matching a code entry, or a marked one with nothing under it, is a problem the write
        // brings, so it is refused. The scratch copy's cuts are dropped with it.
        val definition = readable.firstNotNullOfOrNull { c -> c.client?.takeIf { it.clientId == client } } ?: sourceClients[client]
        val judged = CodeOverrides.judge(tcxt, readable, loader.codeLayerOf(scratch, client, definition), ignored)
        if (!isSandboxClient(client)) loader.cutSource(scratch, client, judged.over, loader.sourceCutsFor(client))
        for (config in judged.stored) {
            if (scratch.addGedraConfig(tcxt, config)) taken.add(config)
        }
        // The template's copy, remade as the reload remakes it (issue #945): a trial keeping the copy the client runs
        // now would refuse a revision that newly redefines a template trait, as a second definition beside the copy.
        taken.addAll(loader.addTemplateClones(tcxt, scratch, client, boot = false))

        // Phase two's, in the reload's order: the client's definition, the schema, the overlays, the workflows, the reports.
        // The client's definition before its schema, as a reload now orders them (issue #819): a variant is built only
        // for a client that would be present.
        val clients = ClientService.get(tcxt)
        val def = checkClientDefs(tcxt, scratch.gedraConfigs, setOf(client), clients.clients, clients.customers)
            .clients[client]
        val present = def?.takeIf { it.isEnabledIn(tcxt.instanceConfig.env) }
        val schema = SchemaService.get(tcxt).trialClient(tcxt, scratch, client, present)
        val fragments = MarkdownFragmentService.get(tcxt)
            .trialClient(tcxt, client, previous.flatMap { it.fragments }, taken.flatMap { it.fragments })
        val uiBlocks = previous.flatMap { it.uiBlocks } to taken.flatMap { it.uiBlocks }
        UiBlockService.get(tcxt).trialClient(tcxt, client, uiBlocks.first, uiBlocks.second, schema.cfactNames, fragments)
        val workflows = WorkflowService.get(tcxt)
            .trialClient(tcxt, scratch, client, def, fragments, schema.cfactNames, schema.droppedTypes, schema.store)
        // Reports last, as a reload orders them (issue #980): a report's workflow paths bind to the workflows kept.
        ReportService.get(tcxt).trialClient(tcxt, scratch, client, def, schema.types, schema.droppedTypes, workflows)
        // And its file refs (issue #1153): a ref naming bytes that are not in the store is refused as a write.
        FileRefService.getOrNull(tcxt)?.trialClient(tcxt, scratch, client)
        // And its counters (issue #1849): one that is no good, or a field naming one the client lacks, is refused here.
        CounterService.getOrNull(tcxt)?.trialClient(tcxt, scratch, client)
        // And its ftypes (issue #1902): one naming a trait the client lacks, or a fact it does not have.
        FTypeService.getOrNull(tcxt)?.trialClient(tcxt, scratch, client, present, schema)
        return TrialCandidate(capture.toList(), present != null, schema, workflows, def, PlanLimits.configUsageOf(scratch, client))
    }
}

/**
 * What a trial built for a client (issue #935): the [issues] it found, whether the client would be [present] at all,
 * and the [schema] and [workflows] a reload would give it. Built over a scratch collector and kept by nothing, so
 * holding one changes nothing the node runs. The workflows' functions are left unassigned, as every trial leaves
 * them (`resolveWorkflowFunctions`), so they describe the candidate's shape and cannot be run.
 */
class TrialCandidate(
    val issues: List<GedraConfigIssue>,
    val present: Boolean,
    val schema: SchemaTrial,
    val workflows: WorkflowRegistry,
    /** The client's definition as the candidate would have it; null when it would have none. */
    val def: ClientDef? = null,
    /** What the candidate's own configuration holds that a plan counts (issue #1109). */
    val usage: ConfigUsage = ConfigUsage.empty,
)
