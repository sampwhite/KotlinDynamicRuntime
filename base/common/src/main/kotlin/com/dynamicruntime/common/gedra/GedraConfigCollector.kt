package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.startup.BCHK
import com.dynamicruntime.common.startup.BootCheckMode
import com.dynamicruntime.common.startup.BootCheckRegistry
import com.dynamicruntime.common.startup.bootCheckMode
import com.dynamicruntime.common.startup.modeOverride
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.logging.LogStartup
import com.dynamicruntime.common.naming.OwnedNameKind
import com.dynamicruntime.common.gedra.report.ClientReport
import com.dynamicruntime.common.naming.clientNameProblem
import com.dynamicruntime.common.naming.clientNamespaceProblem
import com.dynamicruntime.common.naming.OWNR
import com.dynamicruntime.common.naming.namespaceRoot
import com.dynamicruntime.common.naming.rootedNameProblem
import java.util.concurrent.CopyOnWriteArrayList

/** Names and modes for the Gedra config checks (issue #299). */
@Suppress("ConstPropertyName")
object GCFG {
    /**
     * The namespace component-contributed definitions live in, owned by [GID.globalClient].
     *
     * Reserved as *an owner claiming a namespace* rather than as one name special-cased, because that is the
     * shape the rule has to have when clients define their own config: a namespace belongs to exactly one
     * owner, and a config owned by client C may only reach into namespaces owned by C or by `global`. This is
     * simply the first claim.
     */
    const val globalNamespace = "kdr.core"

    /** Overrides what a config problem does at startup; see [gedraConfigCheckMode]. */
    val checkEnvVar = EnvVarDef(
        "KDR_GEDRA_CONFIG_CHECK", group = ENVGRP.gedra, defaultDoc = "strict (`warn` in `prod`)",
        description = "What a Gedra config problem does at startup: `strict` (refuse to boot), `warn`, or " +
            "`off`. Unset means strict everywhere except `prod`, which warns.",
    )

    /**
     * Overrides what a problem in **stored** config does, at boot and on a reload; see [storedConfigCheckMode].
     *
     * Theme: #CFGFG.
     */
    val storedCheckEnvVar = EnvVarDef(
        "KDR_STORED_CONFIG_CHECK", group = ENVGRP.gedra, defaultDoc = "warn (`strict` in `unit`)",
        description = "What a problem in a client's stored (database) configuration does when it is loaded: " +
            "`strict` (refuse), `warn` (log, drop the offending piece, carry on) or `off`. Unset means warn " +
            "everywhere except `unit`, which is strict. Source-code config is governed by KDR_GEDRA_CONFIG_CHECK.",
    )

    /**
     * `KdrCxt.locals` key of a **trial**'s capture list (issue #843): while a context carries one,
     * [reportConfigProblem] adds each problem to it and returns -- no refusal, no log, no record -- so a trial
     * reload can evaluate a candidate configuration with the load's own checks and see everything they find.
     */
    const val trialCaptureKey = "gedraConfigTrialCapture"

    // The mode words live on `BootCheckMode` (issue #303), shared with every other boot check rather than
    // spelled out a third time here.
}

/** What kind of definition a [GedraConfigIssue] names (issue #839), so a report can say which piece was dropped. */
@Suppress("ConstPropertyName")
object GCEL {
    /** A whole config bundle -- one that could not be reassembled, or was refused on arrival. */
    const val config = "config"
    const val client = "client"
    const val workflow = "workflow"
    /** One function usage on a workflow or task. */
    const val function = "function"
    /** A trait, by its write rule (issue #2065). */
    const val trait = "trait"
    /** A schema type a client altered. */
    const val type = "type"
    /** A trait-usage rule. */
    const val usage = "usage"

    /** A cfact a client declared. */
    const val cfact = "cfact"

    /** A UiBlock layer: a component's block, or an overlay of one. */
    const val uiBlock = "uiBlock"

    /** A Markdown fragment overlay. */
    const val fragment = "fragment"

    /** A named report (issue #979). */
    const val report = "report"

    /** A customer (issue #1107). */
    const val customer = "customer"

    /** A file ref (issue #1153). */
    const val fileRef = "fileRef"

    /** A counter, or a field naming one (issue #1849). */
    const val counter = "counter"

    /** An ftype (issue #1902), by its id. */
    const val ftype = "ftype"
}

/**
 * What a Gedra config problem does at startup: an explicit [GCFG.checkEnvVar] decides it, and otherwise it is
 * [BootCheckMode.strict] everywhere except [ENV.prod], where it is [BootCheckMode.warn].
 *
 * The paradigm #296 established for Markdown fragments, applied to the same class of problem: **a
 * configuration defect degrades in production and refuses everywhere else.** Silence while the author is
 * still at the keyboard is how a defect reaches production; refusing to boot a production node over one bad
 * trait takes down every endpoint that had nothing to do with it.
 *
 * The boundary matters and is narrow. This degrades because a duplicated trait is a defect *on the side* —
 * one trait is wrong and the rest of the instance is fine. A security fence never degrades (see
 * `SchemaService.checkInit` refusing a test instance outside `local`/`unit`), and neither does a
 * misconfiguration that leaves the node unable to do its job (see `SqlSchemaDrift`, which refuses in
 * production too, because a table that cannot be written to is the second case rather than the first).
 *
 * Keyed on the **environment**, never on `isTestInstance`: that flag is inferred from in-memory-ness and the
 * unit environment, so an ordinary local run against a real database is not a test instance, and keying on it
 * would hand a developer production behavior on their own machine.
 *
 * Was the third hand-rolled mode resolver, after `MarkdownFragmentService.fragmentCheckMode` and
 * `SqlSchemaDrift.driftMode`; #303 retired all three onto [bootCheckMode], which now owns the environment
 * default the three of them each carried a copy of.
 */
fun gedraConfigCheckMode(cxt: KdrCxt): BootCheckMode =
    bootCheckMode(cxt, modeOverride(cxt, GCFG.checkEnvVar), prodMode = BootCheckMode.warn)

/**
 * What a problem in **stored** config does (issue #839): an explicit [GCFG.storedCheckEnvVar] decides it, and
 * otherwise it is [BootCheckMode.warn] everywhere except [ENV.unit], where it is [BootCheckMode.strict].
 *
 * The inverse of [gedraConfigCheckMode]'s default, and deliberately. A defect in source code is caught while its
 * author is at the keyboard, so refusing the boot is the fastest way to it. A defect in stored data is not
 * anybody's keyboard: a node refused over it -- local, staging, or production -- leaves no tool to repair it but
 * hand-written SQL or a temporary code change to let the node start. So stored config is forgiven: logged, the
 * offending piece dropped, and the rest served. Unit tests stay strict so a test's bad fixture fails loudly,
 * and set this to `warn` to exercise the forgiving path itself.
 *
 * Theme: #CFGFG.
 */
fun storedConfigCheckMode(cxt: KdrCxt): BootCheckMode =
    modeOverride(cxt, GCFG.storedCheckEnvVar)
        ?: if (cxt.instanceConfig.env == ENV.unit) BootCheckMode.strict else BootCheckMode.warn

/** The mode a problem in a config of [origin] is judged under (issue #839). */
fun configCheckMode(cxt: KdrCxt, origin: GedraConfigOrigin): BootCheckMode = when (origin) {
    GedraConfigOrigin.source -> gedraConfigCheckMode(cxt)
    GedraConfigOrigin.stored -> storedConfigCheckMode(cxt)
}

/** The mode a problem in this config is judged under: its [GedraConfig.origin]'s. */
fun GedraConfig.checkMode(cxt: KdrCxt): BootCheckMode = configCheckMode(cxt, origin)

/**
 * A problem found in the configs, and what was done about it -- with **where it came from** (issue #839): the
 * client, the stored config holding the offending definition when it is stored, and which definition that is.
 *
 * The provenance is what decides the consequence ([reportConfigProblem] judges a stored problem under
 * [storedConfigCheckMode]), and it follows **whoever holds the reference**, not whoever changed last. A code
 * change that unregisters a function a stored workflow still names has broken stored data, and the broken
 * reference sits in that stored workflow -- so it is forgiven there. A dangling reference inside source code is
 * a source problem, and still refuses the boot outside production.
 *
 * Build one with [GedraConfig.issue] where the holding config is known, so the provenance cannot be left out.
 *
 * Theme: #CFGFG.
 */
class GedraConfigIssue(
    /** What is wrong, as a complete sentence naming both sides. */
    val message: String,
    /** What was kept, and what was dropped, when the instance carried on regardless. */
    val degradedTo: String,
    /** The client whose definition this is (`global` for a component's own); null when no one config holds it. */
    val client: String? = null,
    /** The full id of the **stored** config holding the offending definition; null when it is source code. */
    val storedConfigId: String? = null,
    /** What kind of definition is at fault, a [GCEL] value; null when the issue is about no one definition. */
    val elementKind: String? = null,
    /** Which one: its id within [elementKind] (a workflow id, a type name, a function name). */
    val elementId: String? = null,
    /**
     * The origin to judge this under when no one config holds it, so [storedConfigId] cannot say (issue #1169): a
     * problem of a whole client -- more file refs than it is served -- that is the stored configuration's to answer
     * for once the client's own data holds any of what makes it. Null, the ordinary case, reads it off
     * [storedConfigId].
     */
    val judgedAs: GedraConfigOrigin? = null,
    /**
     * A **warning** (issue #1948): a definition that loads and runs as written, but very likely does not do what its
     * author meant. Said wherever the client's other issues are -- logged, kept on the client, and returned by a write
     * and a reload -- and never refused, in any mode: nothing was dropped, so [degradedTo] says what was kept.
     */
    val warning: Boolean = false,
) {
    /** Where the offending definition came from, which decides the mode it is judged under. */
    val origin: GedraConfigOrigin
        get() = judgedAs ?: if (storedConfigId != null) GedraConfigOrigin.stored else GedraConfigOrigin.source
}

/**
 * An issue about a definition this config holds, carrying its provenance: the config's client, and its id when
 * it is stored. [elementKind]/[elementId] name the definition when the issue is about one piece of the bundle.
 */
fun GedraConfig.issue(
    message: String,
    degradedTo: String,
    elementKind: String? = null,
    elementId: String? = null,
    warning: Boolean = false,
): GedraConfigIssue = GedraConfigIssue(
    message, degradedTo,
    client = gedraId.client,
    storedConfigId = gedraId.fullId.takeIf { isStored },
    elementKind = elementKind,
    elementId = elementId,
    warning = warning,
)

/** Whether [cxt] is running a trial reload (issue #843): its config problems are captured, and nothing is recorded. */
fun isTrial(cxt: KdrCxt): Boolean = cxt.locals[GCFG.trialCaptureKey] != null

/**
 * This issue re-attributed to [config], the config holding the offending definition -- for a check whose finding
 * is built without the config in hand (a rule judging a `ClientDef` alone), so the provenance is added where the
 * config is known rather than threaded into every rule.
 */
fun GedraConfigIssue.heldBy(
    config: GedraConfig,
    elementKind: String? = this.elementKind,
    elementId: String? = this.elementId,
): GedraConfigIssue = config.issue(message, degradedTo, elementKind, elementId, warning)

/**
 * Does to [problem] what its mode says to do: refuse the boot, or log it, record it and carry on. The mode is the
 * problem's own ([configCheckMode] of its [GedraConfigIssue.origin], issue #839), so a stored problem is judged
 * under [storedConfigCheckMode] and a source one under [gedraConfigCheckMode] -- a caller cannot pass the wrong one.
 *
 * The one place that turns a check's finding into a consequence, so the two sets of config checks -- the ones
 * over configs as they arrive, and `checkClientDefs` over the clients they declared -- cannot come to differ
 * about what "strict" and "warn" mean. Only *what is dropped* differs between them, and that is each caller's
 * to decide: this is told what happened, not what to keep.
 *
 * Logged at **error** rather than warn, whichever check found it. A dropped definition is not a caveat; it is
 * something the deployment believes it has and does not.
 *
 * A [GedraConfigIssue.warning] (issue #1948) is never refused, whatever the mode, and is logged at warn: it is said and
 * kept with the client's issues, as a forgiven problem is, but nothing was dropped and the operator report, which lists
 * what a node dropped, does not carry it.
 *
 * [aroseWhileRunning] is for the one kind of problem that comes about with no configuration changing (issue #1154):
 * something outside the configuration, which a definition this node **already runs** points at, has gone. Such a
 * problem is never refused, whatever the mode -- it is said and recorded, as under `warn`. Refusing a reload would
 * not bring the thing back, and would fail a reload for something the reload did not bring: the write that led to
 * it is already stored. What a boot finds is never one of these.
 *
 * Theme: #CFGFG.
 */
fun reportConfigProblem(
    cxt: KdrCxt,
    problem: GedraConfigIssue,
    issues: MutableList<GedraConfigIssue>,
    aroseWhileRunning: Boolean = false,
) {
    // A trial (issue #843) only wants to know: captured, and treated as forgiven so the evaluation goes on.
    @Suppress("UNCHECKED_CAST")
    (cxt.locals[GCFG.trialCaptureKey] as? MutableList<GedraConfigIssue>)?.let { capture ->
        capture.add(problem)
        issues.add(problem)
        return
    }
    val stored = problem.origin == GedraConfigOrigin.stored
    if (problem.warning) {
        val where = if (stored) " (stored config '${problem.storedConfigId}')" else ""
        LogStartup.warn(cxt, "${problem.message}$where ${problem.degradedTo}")
        issues.add(problem)
        ClientConfigIssues.get(cxt).record(problem)
        return
    }
    val mode = configCheckMode(cxt, problem.origin).let { if (aroseWhileRunning && it == BootCheckMode.strict) BootCheckMode.warn else it }
    if (mode == BootCheckMode.strict) {
        throw KdrException(
            if (stored) {
                "${problem.message} (in stored config '${problem.storedConfigId}') Fix it, or set " +
                    "${GCFG.storedCheckEnvVar}=${BootCheckMode.warn} to load anyway (the default outside ${ENV.unit})."
            } else {
                "${problem.message} Fix it, or set ${GCFG.checkEnvVar}=${BootCheckMode.warn} to start anyway " +
                    "(which is the default in ${ENV.prod})."
            },
        )
    }
    val where = if (stored) " (stored config '${problem.storedConfigId}')" else ""
    LogStartup.error(cxt, "${problem.message}$where ${problem.degradedTo}")
    issues.add(problem)
    // Kept on the client it belongs to (issue #840), so the client's own reads can say what was forgiven.
    ClientConfigIssues.get(cxt).record(problem)
    // Also recorded for the operator report (issue #303): what a production node dropped is precisely what
    // somebody arriving later needs, and the error log said it once while nobody was watching. Stored and source
    // problems are reported under separate checks, each naming the variable that governs it.
    val (check, envVar) =
        if (stored) BCHK.storedConfig to GCFG.storedCheckEnvVar else BCHK.gedraConfig to GCFG.checkEnvVar
    val finding = "${problem.message}$where ${problem.degradedTo}"
    BootCheckRegistry.get(cxt).record(check, envVar.name, mode, listOf(finding))
}

/**
 * Gathers the [GedraConfig]s components contribute, and refuses the ones that would make the set incoherent
 * (issue #299).
 *
 * Checked as each config arrives rather than in one pass afterward, for a reason worth keeping: the arriving
 * config is the one being rejected, and the one already held is the one being kept — so "first contributor
 * wins" falls out of arrival order instead of being imposed, and it is stable across restarts because
 * component load order is (`loadPriority`, then registration).
 *
 * What happens to a problem depends on where this runs and on the arriving config's origin; see
 * [configCheckMode]. For source config, outside production a problem refuses the boot; for stored config, only
 * in unit tests (issue #839). Otherwise it is logged at error, the loser is dropped, and the instance
 * carries on — which is only survivable because the manufactured union declares a default branch (#301), so
 * entries carrying a dropped trait fall through as unrecognized rather than failing validation. Removing that
 * default branch would quietly make this check unsafe.
 */
class GedraConfigCollector {
    private val configsById = LinkedHashMap<String, GedraConfig>()
    // Data traits, keyed by their owning client as well as their id (issue #807): two clients may each declare
    // the same trait id, and each gets its own. What stays unique is a **global** trait's id -- a client may not
    // reuse one, so a client's own traits and the global ones it sees never share an id -- and a client's own
    // ids within that client. See [firstProblem].
    private val traitOwners = LinkedHashMap<TraitKey, GedraTrait>()
    private val traitConfigs = LinkedHashMap<TraitKey, GedraConfig>()
    // State traits (issue #597) kept in their own registries, so data-trait consumers (traitsFor -> the entry /
    // edit unions and the patch keying) never see one. Global only (#873), so their ids are global ids -- the
    // collision check below scans them with the global data traits.
    private val stateTraitOwners = LinkedHashMap<String, GedraTrait>()
    private val stateTraitConfigs = LinkedHashMap<String, GedraConfig>()
    // Config traits (issue #316), likewise in their own registries so no data consumer reaches one, and
    // likewise in the one global id space -- the collision check scans all three.
    private val configTraitOwners = LinkedHashMap<String, GedraConfigTrait>()
    private val configTraitConfigs = LinkedHashMap<String, GedraConfig>()
    private val namespaceOwners = linkedMapOf(GCFG.globalNamespace to GID.globalClient)

    /**
     * What the readers below see (issue #1264): the maps they read, as one immutable snapshot replaced by reference.
     * A client's reload changes the maps above under the reload lock -- withdrawing the client's configs, then adding
     * the fresh ones -- while requests read them with no lock, and a request iterating a map mid-change met a
     * `ConcurrentModificationException`, an empty slot, or a client briefly gone. So a reader on another thread reads
     * [published], which a change outside a [batch] replaces at once and a [batch] replaces once, when it ends: a
     * reader sees the collector before the reload's swap or after it, never in between.
     */
    private class Registry(
        val configsById: Map<String, GedraConfig>,
        val traitOwners: Map<TraitKey, GedraTrait>,
        val traitConfigs: Map<TraitKey, GedraConfig>,
        val stateTraitOwners: Map<String, GedraTrait>,
        val configTraitOwners: Map<String, GedraConfigTrait>,
    )

    @Volatile
    private var published = Registry(emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap())

    /** The thread inside a [batch], which reads the maps as it is changing them; null outside one. */
    @Volatile
    private var batchThread: Thread? = null

    /** The snapshot this thread reads: the working maps inside its own [batch], else the published ones. */
    private fun read(): Registry = if (batchThread === Thread.currentThread()) {
        Registry(configsById, traitOwners, traitConfigs, stateTraitOwners, configTraitOwners)
    } else {
        published
    }

    private fun publish() {
        published = Registry(
            LinkedHashMap(configsById), LinkedHashMap(traitOwners), LinkedHashMap(traitConfigs),
            LinkedHashMap(stateTraitOwners), LinkedHashMap(configTraitOwners),
        )
    }

    /** After a change: published now, unless a [batch] on this thread publishes when it ends. */
    private fun changed() {
        if (batchThread !== Thread.currentThread()) publish()
    }

    /** Whether this thread is inside a [batch] -- what `SchemaCollector` asks of its own per-client maps. */
    fun isBatchingHere(): Boolean = batchThread === Thread.currentThread()

    /**
     * Runs [body], which changes the collector, publishing what it changed **once**, when it ends (issue #1264):
     * readers on other threads see the collector as it was before [body] or as it is after, never part way -- a
     * reload's withdrawal of a client's configs before it adds the fresh ones is never seen. Inside [body] this
     * thread reads the working maps, so what it has just added is there for it. Reentrant on one thread. One
     * writer at a time, which the reload lock (`GedraConfigReload`) guarantees, as boot's single thread does.
     */
    fun <T> batch(body: () -> T): T {
        if (batchThread === Thread.currentThread()) return body()
        batchThread = Thread.currentThread()
        try {
            return body()
        } finally {
            publish()
            batchThread = null
        }
    }

    /**
     * Problems found, in the order they were found. Empty unless something degraded. Copy-on-write, since a reload
     * adds to it while a request may be reading it (issue #1264).
     */
    val issues: MutableList<GedraConfigIssue> = CopyOnWriteArrayList()

    /** The configs kept, in contribution order. */
    val configs: List<GedraConfig> get() = read().configsById.values.toList()

    /**
     * The traits [client] can see: its own, and `global`'s. Nothing else — that is the visibility rule, and
     * this is the one place that has to know it, since assembling a client's view is the only thing that ever
     * asks the question. Unique by id (issue #807): a client may not reuse a global trait's id, so its own traits
     * and the global ones never share one -- which is what lets every consumer of one client's view key by id.
     */
    fun traitsFor(client: String): List<GedraTrait> = read().traitOwners.entries
        .filter { (key, _) -> key.client == GID.globalClient || key.client == client }
        .map { it.value }

    /** Whether [traitId] is a **global** data trait's id -- one no client may reuse (issue #807). */
    fun isGlobalTrait(traitId: String): Boolean = TraitKey(GID.globalClient, traitId) in read().traitOwners

    /**
     * The **state** traits in force (issue #597). State is global -- a client does not vary the set (decision
     * 3) -- so this is every kept state trait, independent of client. It takes no client for that reason, unlike
     * [traitsFor]: there is nothing per-client to narrow to.
     */
    fun stateTraits(): List<GedraTrait> = read().stateTraitOwners.values.toList()

    /**
     * The **config** traits in force (issue #316). Hardwired by the runtime rather than contributed per client,
     * so like [stateTraits] there is nothing per-client to narrow to.
     */
    fun configTraits(): List<GedraConfigTrait> = read().configTraitOwners.values.toList()

    /**
     * The traits [client] **owns** -- declared in a config of its own, rather than seen from `global`.
     *
     * The other half of [traitsFor], and kept apart from it because the two answer different questions: that
     * one is what a client can *see* (for `$ref` resolution), this is part of what it may *use*. See
     * `supportedTraits`, which is where they are combined.
     */
    fun traitsOwnedBy(client: String): List<GedraTrait> = read().traitOwners.entries
        .filter { (key, _) -> key.client == client }
        .map { it.value }

    /** Whether any configuration [client] holds declares an ftype (issue #1902). */
    fun definesFtypes(client: String): Boolean = configs.any { it.gedraId.client == client && it.ftypes.isNotEmpty() }

    /**
     * The trait-usage rules [client] applies (issue #537): **its own if it declared any, otherwise the global
     * defaults**. Unlike [traitsFor], this is an override rather than own-and-global: once a client says how it
     * presents its forms, that is authoritative -- a global default (like the `name` column `coreTraits` ships)
     * fills in only where a client has said nothing, so a client that omits `name` is not given a blank column
     * for it, and a client that presents `name` itself does not get it twice. In declaration order.
     */
    fun usagesFor(client: String): List<ClientTraitUsage> {
        val configs = read().configsById.values
        val own = configs.filter { it.gedraId.client == client }.flatMap { it.usages }
        if (own.isNotEmpty()) return own
        return configs.filter { it.gedraId.client == GID.globalClient }.flatMap { it.usages }
    }

    /**
     * The listing-wide settings [client] runs with (issue #1599): the one its configs declare, **stored over code** --
     * an entry in its own stored configuration first, then one stored and inherited, then its own code's, then its
     * template's -- else the defaults. Among configs of one standing, the first in contribution order. Never another
     * client's, nor global's: a listing setting is the client's own choice.
     */
    fun listingFor(client: String): ListingDef = read().configsById.values
        .filter { it.gedraId.client == client && it.listing != null }
        .minByOrNull { (if (it.isStored) 0 else 2) + (if (it.inheritedFrom == null) 0 else 1) }
        ?.listing ?: ListingDef.defaults

    /**
     * Every scope's own usage rules (issue #1508), by client, global's under the global client: what [usagesFor] picks
     * from, taken whole so a published schema can hold the rules it was built with. A scope that declared none is
     * absent.
     */
    fun usagesByClient(): Map<String, List<ClientTraitUsage>> = read().configsById.values
        .groupBy({ it.gedraId.client }, { it.usages })
        .mapValues { (_, lists) -> lists.flatten() }
        .filterValues { it.isNotEmpty() }

    /**
     * The named reports [client] sees (issue #979): the global ones, then its own, each in contribution order. Unlike
     * [usagesFor] these are **both**, not one or the other -- a component's report ids are rooted and a client's bare
     * (#921), so a client's report never shadows a global one and both are there to run. A client built on a template
     * holds the template's reports as its own, by its copy (`ClientExtension`); a sandbox holds its parent's.
     *
     * Two of a client's own configs declaring one report id keep the first; saying so is the registry's (#980), which
     * judges reports when the configuration loads.
     */
    fun reportsFor(client: String): List<ClientReport> {
        val out = LinkedHashMap<String, ClientReport>()
        val owners = if (client == GID.globalClient) listOf(client) else listOf(GID.globalClient, client)
        val configs = read().configsById.values
        for (owner in owners) {
            for (config in configs.filter { it.gedraId.client == owner }) {
                for ((id, report) in config.reports) out.putIfAbsent(id, report)
            }
        }
        return out.values.toList()
    }

    /** The `$defs` the kept configs generated, merged, for compiling with everything else. */
    fun defs(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for (config in read().configsById.values) {
            out.putAll(config.defs)
        }
        return out
    }

    /**
     * Takes a config, or refuses it. Returns whether it was kept, so a caller can tell a degraded boot from a
     * clean one without reading [issues].
     */
    fun add(cxt: KdrCxt, config: GedraConfig): Boolean {
        // The arriving config is the one refused, so its origin decides the mode (issue #839).
        val mode = config.checkMode(cxt)
        // Registered on the way past, findings or not, so the report can say the check ran (issue #303) -- but not
        // by a trial (issue #843), which records nothing: it loaded nothing the operator report is about.
        if (!isTrial(cxt)) {
            if (config.isStored) {
                BootCheckRegistry.get(cxt).record(BCHK.storedConfig, GCFG.storedCheckEnvVar.name, mode)
            } else {
                BootCheckRegistry.get(cxt).record(BCHK.gedraConfig, GCFG.checkEnvVar.name, mode)
            }
        }
        if (mode == BootCheckMode.off) {
            keep(config)
            return true
        }
        // A client's state and config traits cost only themselves (issues #873, #951): the rest of the config is
        // judged as usual, and `keep` never registers them.
        for (traitId in config.stateTraits.keys - keptStateTraits(config).keys) {
            reportConfigProblem(cxt, clientStateTraitIssue(config, traitId), issues)
        }
        for (traitId in config.configTraits.keys - keptConfigTraits(config).keys) {
            reportConfigProblem(cxt, clientConfigTraitIssue(config, traitId), issues)
        }
        val problem = firstProblem(config)
        if (problem == null) {
            keep(config)
            return true
        }
        reportConfigProblem(cxt, problem, issues)
        return false
    }

    /**
     * Takes every config [other] holds, unchecked and in its order -- a scratch copy for a trial (issue #843),
     * whose configs were all judged when [other] took them.
     */
    fun absorbAll(other: GedraConfigCollector) {
        batch { other.configs.forEach { keep(it) } }
    }

    /**
     * The config that contributed [client]'s definition of [typeName] -- the last of the client's kept configs
     * declaring it, matching the order `SchemaCollector` folds them in -- or null. What an issue about a client's
     * altered type names as its holder (issue #839).
     */
    fun contributorOf(client: String, typeName: String): GedraConfig? =
        read().configsById.values.lastOrNull { it.gedraId.client == client && typeName in it.defs }

    /**
     * The config that declares the data trait [traitId] as [client] sees it -- the client's own, else the global one
     * (issue #972): the same visibility [traitsFor] applies, and, since a client's trait ids and global ones never
     * coincide, at most one of the two exists. Null when neither does.
     */
    fun configOfTrait(client: String, traitId: String): GedraConfig? = read().traitConfigs.let {
        it[TraitKey(client, traitId)] ?: it[TraitKey(GID.globalClient, traitId)]
    }

    /**
     * Un-registers [config] -- the exact reverse of [keep] -- so a client's stored configuration can be
     * **replaced** on a running node (issue #616). Every claim the config made is withdrawn: its entry, its
     * trait ownerships of all three kinds, and its namespace claim, the last only if it was the claimant (a
     * namespace is first-come, so a config that merely used one another config claimed leaves the claim). Nothing
     * else in the collector is touched, so a client's *source* configs stay in place while its data-loaded one
     * is swapped out. Returns whether the config was held.
     */
    fun remove(config: GedraConfig): Boolean {
        if (configsById.remove(config.configKey) == null) {
            return false
        }
        for (traitId in config.traits.keys) {
            val key = TraitKey(config.gedraId.client, traitId)
            // By the config itself: a stored bundle and a code bundle of one name share an id (issue #1646).
            if (traitConfigs[key] === config) {
                traitOwners.remove(key); traitConfigs.remove(key)
            }
        }
        for (traitId in keptStateTraits(config).keys) {
            if (stateTraitConfigs[traitId] === config) {
                stateTraitOwners.remove(traitId); stateTraitConfigs.remove(traitId)
            }
        }
        for (traitId in keptConfigTraits(config).keys) {
            if (configTraitConfigs[traitId] === config) {
                configTraitOwners.remove(traitId); configTraitConfigs.remove(traitId)
            }
        }
        // Withdraw the namespace claim only when no other kept config of the same owner still uses it.
        if (namespaceOwners[config.namespace] == config.namespaceClaimant &&
            configsById.values.none { it.namespace == config.namespace }
        ) {
            namespaceOwners.remove(config.namespace)
        }
        changed()
        return true
    }

    /**
     * Puts [replacement] in [held]'s place (issue #1634): the same config id, at the same point in contribution order,
     * so "first declaration wins" reads as it did. Unchecked, and only for a replacement that is [held] with definitions
     * taken out -- a client's code cut to what its stored entries stand over -- or the original put back, so nothing it
     * holds is new. Returns whether [held] was the config kept under its id.
     */
    fun replace(held: GedraConfig, replacement: GedraConfig): Boolean {
        if (configsById[held.configKey] !== held || replacement.configKey != held.configKey) return false
        for (traitId in held.traits.keys) {
            val key = TraitKey(held.gedraId.client, traitId)
            if (traitConfigs[key] === held) {
                traitOwners.remove(key); traitConfigs.remove(key)
            }
        }
        // The id stays in the map, so `keep` writes over it where it stands.
        keep(replacement)
        return true
    }

    private fun keep(config: GedraConfig) {
        configsById[config.configKey] = config
        namespaceOwners.putIfAbsent(config.namespace, config.namespaceClaimant)
        for ((traitId, trait) in config.traits) {
            val key = TraitKey(config.gedraId.client, traitId)
            traitOwners[key] = trait
            traitConfigs[key] = config
        }
        for ((traitId, trait) in keptStateTraits(config)) {
            stateTraitOwners[traitId] = trait
            stateTraitConfigs[traitId] = config
        }
        for ((traitId, trait) in keptConfigTraits(config)) {
            configTraitOwners[traitId] = trait
            configTraitConfigs[traitId] = config
        }
        changed()
    }

    /**
     * The state traits [config] may contribute (issue #873): all of a `global` config's, and none of a client's.
     * State is global -- one set, the same for every client, declared by components -- so a client's declaration
     * would put its trait in every client's state and point the global state union at a type only that client
     * has. [add] reports each one it leaves out; this is what keeps them out of the registries whatever the mode.
     */
    private fun keptStateTraits(config: GedraConfig): Map<String, GedraTrait> =
        if (config.gedraId.client == GID.globalClient) config.stateTraits else emptyMap()

    private fun clientStateTraitIssue(config: GedraConfig, traitId: String): GedraConfigIssue = config.issue(
        "Gedra config '${config.gedraId}' declares the state trait '$traitId', but state is global -- declared by " +
            "components, the same for every client -- so client '${config.gedraId.client}''s configuration " +
            "cannot declare one.",
        "Dropping the state trait; the rest of the config stands.",
        GCEL.type, config.stateTraits.getValue(traitId).typeName,
    )

    /**
     * The config traits [config] may contribute (issue #951): all of a `global` config's, and none of a client's.
     * A config trait is a slot of the config store itself -- core's, the same for every client -- so a client's
     * would add a slot to every client's, under an id no owner rule judges. As with [keptStateTraits], [add]
     * reports each one it leaves out, and this keeps them out of the registries whatever the mode.
     */
    private fun keptConfigTraits(config: GedraConfig): Map<String, GedraConfigTrait> =
        if (config.gedraId.client == GID.globalClient) config.configTraits else emptyMap()

    private fun clientConfigTraitIssue(config: GedraConfig, traitId: String): GedraConfigIssue = config.issue(
        "Gedra config '${config.gedraId}' declares the config trait '$traitId', but config traits are global -- " +
            "the slots of the config store, declared by core -- so client '${config.gedraId.client}''s " +
            "configuration cannot declare one.",
        "Dropping the config trait; the rest of the config stands.",
        GCEL.type, config.configTraits.getValue(traitId).typeName,
    )

    /**
     * The first thing wrong with [config], or null. First rather than all, because a config is taken or left
     * whole: reporting the other four problems with something already being rejected buries the one that has
     * to be fixed first.
     */
    private fun firstProblem(config: GedraConfig): GedraConfigIssue? {
        // Dropping a config drops all of its traits, data and state alike, so the count says both (issue #597).
        val stateTraits = keptStateTraits(config)
        val configTraits = keptConfigTraits(config)
        val traitCount = config.traits.size + stateTraits.size + configTraits.size
        configsById[config.configKey]?.let {
            return config.issue(
                "Gedra config '${config.gedraId}' is contributed twice.",
                "Keeping the first; the second is dropped, along with its $traitCount trait(s).",
                GCEL.config, config.gedraId.fullId,
            )
        }
        // A client's config declares into its own namespace (issue #949) -- a sandbox's copy into its parent's, a
        // template's copy into the template's -- so no client's types can land where a global name or another
        // client's lives.
        if (config.gedraId.client != GID.globalClient) {
            clientNamespaceProblem(config.namespace, config.namespaceClaimant)?.let { why ->
                return config.issue(
                    "Gedra config '${config.gedraId}' declares its types in '${config.namespace}'. $why",
                    "Dropping '${config.gedraId}' and its $traitCount trait(s).",
                    GCEL.config, config.gedraId.fullId,
                )
            }
        }
        // A backstop now, not the rule (issue #950): a client config is held to its own namespace above, and a
        // component's namespace to its owner root -- never the reserved `client` one -- as it is contributed. The one
        // way here is a component namespace under `client` that a production boot forgave and took; refusing the
        // config then still keeps another owner's definitions out of a client's namespace. Not an assertion, since
        // the forgiving path that leads here is meant to keep the node up.
        val owner = namespaceOwners[config.namespace]
        if (owner != null && owner != config.namespaceClaimant) {
            return config.issue(
                "Gedra config '${config.gedraId}' declares its types in namespace '${config.namespace}', " +
                    "which belongs to '$owner'. A namespace has exactly one owner, and reaching into " +
                    "somebody else's is how one owner's definitions become visible to another.",
                "Dropping '${config.gedraId}'; '$owner' keeps the namespace.",
                GCEL.config, config.gedraId.fullId,
            )
        }
        // A client's own names are bare (issue #921): a colon means a reference to another owner's definition, and
        // the rest of each name is held to its kind's rule. A global config's are judged below (#951, #952).
        if (config.gedraId.client != GID.globalClient) {
            clientNamesProblem(config)?.let { why ->
                return config.issue(
                    "Gedra config '${config.gedraId}' declares a name its client may not use. $why",
                    "Dropping '${config.gedraId}' and its $traitCount trait(s).",
                    GCEL.config, config.gedraId.fullId,
                )
            }
        }
        // A global config's trait ids, cfacts, workflow ids and task ids are rooted (issues #951-#953), with the root
        // its namespace is under -- whoever owns `abc` owns every `abc:` name of every kind. Judged before the
        // uniqueness check below, which is what keeps that check's cross-owner arm unreachable.
        if (config.gedraId.client == GID.globalClient) {
            globalNamesProblem(config, buildSet {
                addAll(config.traits.keys)
                addAll(stateTraits.keys)
                addAll(configTraits.keys)
            })?.let { why ->
                return config.issue(
                    "Gedra config '${config.gedraId}' declares a global name it may not. $why",
                    "Dropping '${config.gedraId}' and its $traitCount trait(s).",
                    GCEL.config, config.gedraId.fullId,
                )
            }
        }
        // Trait ids (issues #807, #951). A trait id is unique within its owner -- a client's within that client, a
        // global one across every gedra kind -- and, since #951, a client's and a global one can never be the same:
        // a client's is bare and a global one rooted, both judged above. So a stored entry's trait id resolves
        // unambiguously against the client of the gedra that holds it, and no release adding a global trait can take
        // an id some client already uses.
        for (traitId in buildSet {
            addAll(config.traits.keys)
            addAll(stateTraits.keys)
            addAll(configTraits.keys)
        }) {
            val held = traitHolder(config, traitId) ?: continue
            if (held.gedraId.client != config.gedraId.client) {
                // The two owners' name rules make this impossible; reaching it means one of them was bypassed.
                throw KdrException(
                    "Trait '$traitId' is declared by both '${held.gedraId}' and '${config.gedraId}', a global trait " +
                        "and a client's -- which the owner-name rules (issue #951) should have made impossible.",
                )
            }
            return config.issue(
                "Trait '$traitId' is declared by both '${held.gedraId}' and '${config.gedraId}'. A trait id is " +
                    "unique within its owner -- a client's within that client, a global one across every gedra kind.",
                "Keeping '${held.gedraId}''s; dropping '${config.gedraId}' and its $traitCount trait(s).",
                GCEL.config, config.gedraId.fullId,
            )
        }
        return null
    }

    /**
     * The kept config already holding [traitId] in a way [config] may not also hold it (issue #807), or null: for a
     * client's config, a global trait of any kind or the same client's own; for a `global` config -- whose trait ids
     * are global ids -- any holder at all, since a global id may not be one a client already uses.
     */
    private fun traitHolder(config: GedraConfig, traitId: String): GedraConfig? {
        val global = traitConfigs[TraitKey(GID.globalClient, traitId)]
            ?: stateTraitConfigs[traitId] ?: configTraitConfigs[traitId]
        if (global != null) return global
        val client = config.gedraId.client
        return if (client == GID.globalClient) {
            traitConfigs.entries.firstOrNull { it.key.traitId == traitId }?.value
        } else {
            traitConfigs[TraitKey(client, traitId)]
        }
    }

    /**
     * Who a config claims its namespace for: its client, or -- for a sandbox's copy of its parent's configuration
     * (issue #928) -- the parent. A sandbox shares its parent's namespaces and never holds one of its own, so the
     * parent's configuration may later declare into a namespace its sandbox's copy used first. A client's copy of
     * its template (issue #945) claims for the template the same way: the copy keeps the template's namespace, which
     * the template goes on owning, so every client built on it shares the namespace and none may author into it.
     * The same rule as `clientNamespace` (issue #949): a client config's namespace is held to its claimant's own.
     */
    private val GedraConfig.namespaceClaimant: String
        get() = inheritedFrom ?: sandboxParentOf(gedraId.client) ?: gedraId.client

    /**
     * The first name a client's [config] declares that its client may not use (issue #921), or null: a trait id,
     * workflow id, a task id in one of its workflows, or a report id (#979) -- each bare, and following its kind's rule. Not a cfact:
     * a cfact costs only itself (issue #841), so the cfact registry build drops just that declaration (#952).
     */
    private fun clientNamesProblem(config: GedraConfig): String? {
        val names = buildList {
            config.traits.keys.mapTo(this) { OwnedNameKind.trait to it }
            config.workflows.values.flatMapTo(this) { wf ->
                listOf(OwnedNameKind.workflow to wf.workflowId) + wf.tasks.map { OwnedNameKind.task to it.id }
            }
            config.reports.keys.mapTo(this) { OwnedNameKind.report to it }
        }
        return names.firstNotNullOfOrNull { (kind, name) -> clientNameProblem(kind, name) }
    }

    /**
     * The first of a global [config]'s [traitIds], cfact names, workflow ids, and report ids that is not rooted under the
     * config's own root (issues #951-#953), or of its workflows' task ids that is not bare, as a reason, or null.
     *
     * A global workflow is a template (issue #1120), and a task id is a template's own the way a client's is: a workflow
     * made from the template has the template's tasks, under their ids, and a client's task ids are bare. Nobody adds a
     * task to a template, so there is no later release's task for a client's to meet.
     */
    private fun globalNamesProblem(config: GedraConfig, traitIds: Collection<String>): String? {
        val root = namespaceRoot(config.namespace)
        for (wf in config.workflows.values) {
            for (task in wf.tasks) {
                if (clientNameProblem(OwnedNameKind.task, task.id) != null) {
                    return "Template '${wf.workflowId}' has a task '${task.id}', where a template's task ids are bare " +
                        "variable names: a workflow made from it has them as its own."
                }
            }
        }
        val names = buildList {
            traitIds.mapTo(this) { OwnedNameKind.trait to it }
            config.cfacts.mapTo(this) { OwnedNameKind.cfact to it.name }
            config.workflows.values.mapTo(this) { OwnedNameKind.workflow to it.workflowId }
            config.reports.keys.mapTo(this) { OwnedNameKind.report to it }
        }
        for ((kind, name) in names) {
            rootedNameProblem(kind, name)?.let { return it }
            val nameRoot = name.substringBefore(OWNR.rootSep)
            if (nameRoot != root) {
                return "'$name' is under the root '$nameRoot', not '$root', the root of the config's namespace " +
                    "'${config.namespace}'."
            }
        }
        return null
    }

    /** A data trait's registry key: its owning client and its id (issue #807). */
    private data class TraitKey(val client: String, val traitId: String)
}
