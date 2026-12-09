package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.fileref.FREF
import com.dynamicruntime.common.fileref.FileRefDef
import com.dynamicruntime.common.fileref.FileRefService
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.naming.clientNamespaceProblem
import com.dynamicruntime.common.sql.KdrTable
import com.dynamicruntime.common.sql.PF
import com.dynamicruntime.common.sql.SqlCxt
import com.dynamicruntime.common.sql.SqlStmtUtil
import com.dynamicruntime.common.sql.SqlTopicService
import com.dynamicruntime.common.sql.SqlTopicTranProvider
import com.dynamicruntime.common.sql.SqlTopicUtil
import com.dynamicruntime.common.sql.cache.SqlTableCache
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.ServiceInitializer
import com.dynamicruntime.common.user.AdminRules
import com.dynamicruntime.common.util.toOptInstant
import com.dynamicruntime.common.util.toOptStr
import kotlin.time.Instant

/**
 * One config for [GedraConfigService.writeConfigs] to store, with its own [impliedDelete] (see the service note).
 * [mustBeNew] makes the write a **create**: refused with a 409 when the config's class already has a revision. It is
 * judged under the client's lock, with the revision the write would otherwise replace in hand, so two creates of one
 * config cannot both succeed -- which a check made before the write cannot promise (issue #1054).
 *
 * [authoredInCode] says the config's content was written by the server's own code, **whoever started the code
 * running** (issue #1154): a simulation provisioning a client is started by a signed-in caller, and what it writes
 * is the simulation's. It is what lets such a write name a local file (`GedraConfigService.localFileRefProblem`).
 * Never set for content a request carried.
 */
class ConfigWrite(
    val config: GedraConfig,
    val impliedDelete: Boolean = true,
    val mustBeNew: Boolean = false,
    val authoredInCode: Boolean = false,
)

/**
 * Stores a client [GedraConfig] as a versioned config row, and publishes a revision (issue #633): the write
 * half of #611's "dynamic client configuration in a database", built on the tables #612 declared and the
 * serialization #613 wrote. It holds no identity space of its own -- it shares [GedraService] with
 * [GedraDataService], since a config gedra lives in the same id space as a data one.
 *
 * ### The version / publish transition
 *
 * A config's revision class ([GedraId.revisionClass]) collates all of its revisions, and #611 gives two rules
 * over that class, which [writeConfig] enforces under its client's lock on [GCT.gedraConfigClientTran] (a client's
 * lock rather than the class's since issue #843 -- see [gedraConfigTables]):
 *
 * - **Edit the latest revision until it is published.** While the latest revision has no [GC.publishedAt], a
 *   write updates that row in place at the same [GC.version] -- an author is still working on it.
 * - **The next edit after publishing starts a new revision.** Once the latest revision is published, a write
 *   mints [GC.version] + 1 as a fresh, unpublished row; the published one stays exactly as it was.
 *
 * The very first write of a class has no latest, so it is version 1.
 *
 * ### Diff before stamp, per slot
 *
 * A config is stored as one entry per config-trait slot ([gedraConfigToEntries]), each carrying its own
 * accounting -- who last changed *this slot*, and when. So a write does not restamp what it did not change: a
 * slot whose data equals what is already stored ([entryDataUnchanged], told that a null is not the same as no value,
 * since in configuration it removes something) keeps its stored envelope whole, both the `created` and the `updated`
 * half; a changed slot moves only its `updated` half, preserving
 * `created`; a brand-new slot is stamped fresh. This is the same diff-before-stamp the data patch runs (#626),
 * over config slots rather than data traits. When a new revision is minted after a publish, the prior
 * revision's entries are the diff source, so an unchanged slot carries its original stamps forward across the
 * version bump rather than looking freshly authored.
 *
 * ### Implied delete
 *
 * A write is authoritative by default (`impliedDelete = true`): the stored revision holds exactly the slots the
 * config carries, so a slot dropped from the config is dropped from the row. With `impliedDelete = false` a
 * write is additive -- a slot the config no longer mentions is carried forward from the prior revision, stamps
 * intact -- which is how a partial contribution can touch one slot without restating the rest.
 *
 * ### What is not here
 *
 * No validation of the config's own shape: [writeConfig] takes a [GedraConfig] the builder already assembled,
 * so its traits, schemas, and workflows are well-formed by construction (a config carrying config traits is the
 * one thing refused, by [gedraConfigToEntries], since those are hardwired and never stored). Reading a row back
 * into a [GedraConfig] and loading configs at boot are #614; the two-revision cache is #615.
 */
class GedraConfigService : ServiceInitializer {
    override val serviceName: String = GedraConfigService.serviceName

    private lateinit var gedraService: GedraService

    /**
     * The in-memory `GedraConfig` cache (issue #615), or null when the table-cache service is absent (see
     * [GedraConfigCache]). [readLatest] and [listConfigs] consult it first and fall back to SQL on a miss, so
     * its absence costs queries and nothing else. Public so a test can null it around a call to force the SQL
     * the cached answer must equal.
     */
    var configCache: SqlTableCache<Map<String, Any?>>? = null

    /** Per slot ([CCT] trait id), the ordered primary-key fields its entries are addressed by (issue #625). */
    private lateinit var slotPrimaryKeys: Map<String, List<String>>

    override fun checkInit(cxt: KdrCxt) {
        gedraService = GedraService.get(cxt)
        // Registered during this pass so the cache service's own checkReady -- which runs after every service's
        // checkInit -- performs the initial load at startup rather than in a request.
        // Flag any revision written before the current flag existed (issue #875) before anything reads by it -- the
        // cache's first load included. A no-op once every row has one; the boot load has already run it if it read.
        ConfigCurrentRevisions.backfill(cxt, SqlTopicService.mkSqlCxt(cxt, gedraConfigTopic), configTable(cxt))
        configCache = GedraConfigCache.register(cxt)
        // The config-trait vocabulary is the source of truth for how each slot's entries are keyed -- each slot's data
        // type's `g-primaryKey` (issue #1521) -- read once here rather than per write. A single-instance slot (the
        // client) has an empty key.
        slotPrimaryKeys = ConfigSlotShapes.primaryKeys(cxt)
    }

    /**
     * Whether the client [bound] is bound to **exists**, loaded or not: this node knows of it -- declared anywhere,
     * present here or not -- or it has stored configuration, which a client written and not yet reloaded does. The
     * one answer the admin config endpoints refuse a typo'd id by (issue #685) and a create refuses a taken one by
     * (issue #1054), so the two cannot come to disagree about whether a client is there.
     */
    fun clientExists(bound: KdrCxt): Boolean =
        ClientService.get(bound).known(bound.client) != null || listConfigs(bound).isNotEmpty()

    /** The config slots a bundle may carry -- the config-trait ids (issue #627), for refusing an unknown one. */
    fun knownSlots(): Set<String> = slotPrimaryKeys.keys

    /** Each config slot's primary-key fields (issue #732): how a per-slot patch addresses one entry in a slot. */
    fun configSlotPrimaryKeys(): Map<String, List<String>> = slotPrimaryKeys

    private fun configTable(cxt: KdrCxt): KdrTable = cxt.getGlobalSchema().tables[GCT.gedraConfig]
        ?: throw KdrException("${GCT.gedraConfig} table is not registered in the schema store.")

    /**
     * Stores [config] as a revision of its class, applying the version/publish transition and diffing each slot
     * before stamping it (see the class note). Returns the revision as stored -- the editable latest that an
     * edit landed on or the new row it created.
     *
     * The context is bound to the config's own client before writing, so ownership and audit stamp from the
     * right owner whatever the caller was bound to -- the same move the patch path's `oneClient` makes.
     */
    fun writeConfig(
        cxt: KdrCxt,
        config: GedraConfig,
        impliedDelete: Boolean = true,
        /**
         * Refuse the write when a trial reload of the client with the written revision in place finds a problem it
         * did not already have (issue #843) -- what the write endpoints ask for. Off for a caller writing
         * deliberately (a test storing a flawed config to exercise the forgiving load).
         */
        trial: Boolean = false,
        /** Refuse the write, with a 409, when the config already has a revision: see [ConfigWrite.mustBeNew]. */
        mustBeNew: Boolean = false,
        /** The content is the server's own code's, whoever started it: see [ConfigWrite.authoredInCode]. */
        authoredInCode: Boolean = false,
        /** False for a dry run (issue #1766): the revision is built and judged as the write would be, and not stored. */
        store: Boolean = true,
    ): GedraConfigRow =
        writeConfigs(
            cxt, config.gedraId.client, listOf(ConfigWrite(config, impliedDelete, mustBeNew, authoredInCode)), trial, store,
        ).single()

    /**
     * Stores several configs of one [client] in **one** transaction under the client's lock (issue #843), each as
     * [writeConfig] stores one, and -- with [trial] -- judges them **together**: a client's definition is spread
     * across its configs, so bundles that are sound only as a set (one declaring the client, another the traits its
     * workflows collect) are judged as the set, and a refusal takes them all back. What a bulk import writes per
     * client. A config named twice is refused, since the second would silently replace the first.
     */
    fun writeConfigs(
        cxt: KdrCxt,
        client: String,
        writes: List<ConfigWrite>,
        trial: Boolean = false,
        /** False for a dry run (issue #1766): every revision is built and judged, and none is stored. */
        store: Boolean = true,
    ): List<GedraConfigRow> {
        for (write in writes) {
            if (write.config.gedraId.client != client) {
                throw KdrException.mkInput("Config '${write.config.gedraId}' does not belong to client '$client'.")
            }
            checkWritableConfig(cxt, write.config)
        }
        requireChangeable(cxt, client, "writing its stored configuration")
        val twice = writes.groupBy { it.config.gedraId.revisionClass().fullId }.filterValues { it.size > 1 }.keys
        if (twice.isNotEmpty()) {
            throw KdrException.mkInput("Configs ${twice.sorted()} are each written more than once.")
        }
        val wcxt = boundToClient(cxt, client)
        return underClientLock(wcxt, tranWrite) { sqlCxt, table ->
            val before = LinkedHashMap<String, GedraConfigRow?>()
            val written = writes.map { write ->
                val configId = write.config.gedraId.revisionClass()
                val latest = readLatestUnderLock(wcxt, sqlCxt, table, configId)
                before[configId.fullId] = latest
                if (write.mustBeNew && latest != null) {
                    throw KdrException(
                        "Configuration '${configId.baseId}' of client '$client' already exists; it was to be created, " +
                            "not replaced.",
                        code = EXC.conflict,
                    )
                }
                // Its own file refs are what code-authored content vouches for: every one of them is the code's.
                val vouched = if (write.authoredInCode) gedraConfigToEntries(write.config)[CCT.fileRefDef].orEmpty() else emptyList()
                writeRevisionUnderLock(wcxt, sqlCxt, table, configId, write.config, latest, write.impliedDelete, vouched, store)
            }
            if (trial) trialWritten(wcxt, written, before)
            written
        }
    }

    /**
     * Runs the trial (issue #843) on the revisions as written -- after the slots they carried forward or dropped, so
     * on exactly what a reload would read -- inside the write's transaction, so a refusal rolls the write back.
     *
     * A write is judged with the client's other **latest** revisions, whatever its tier: for a published-only client
     * the latest revisions are its drafts, and judging a draft against the published set would stop an author
     * staging a change that spans two configs. What such a client runs is judged when it changes -- at [publish] and
     * at [setPublishedOnly]. [before] is each written config's revision as it stood, for a client whose drafts
     * nothing runs (`GedraConfigTrial.requireClean`, issue #1171).
     *
     * Theme: #CFGFG.
     */
    private fun trialWritten(wcxt: KdrCxt, written: List<GedraConfigRow>, before: Map<String, GedraConfigRow?>) {
        val names = written.joinToString(", ") { "'${it.configId.baseId}'" }
        GedraConfigTrial.requireClean(
            wcxt, wcxt.client, written, published = false, "Configuration $names was not stored", before,
        )
    }

    /**
     * Runs [block] in a transaction holding [client]'s configuration lock (the one every config write and publish
     * takes), handing it the transaction's SQL context: for what changes what a client runs beside its configuration
     * -- a workflow's parameters (issue #1356) -- so it is ordered with them, and a change spanning both can be made in
     * one transaction. [block] reads and writes on that context's connection; the table caches are pinned inside it.
     */
    fun <T> withClientLock(cxt: KdrCxt, client: String, tranName: String, block: (SqlCxt) -> T): T =
        underClientLock(cxt.mkSubContext(tranName, client), tranName) { sqlCxt, _ -> block(sqlCxt) }

    /**
     * Runs [block] in a config transaction holding [wcxt]'s client's lock on [GCT.gedraConfigClientTran] (issue #843),
     * handing it the transaction's SQL context and the content table, and returns what it returns.
     *
     * The config cache is brought up to date **first**, since it will not refresh inside a transaction: a trial
     * reads the client's other stored configs from it, and should see the ones written since this node last
     * looked. A write that lands on another node between that refresh and this lock is not seen -- a narrow window
     * at the rate configuration changes, and one the next reload reports rather than hides.
     */
    private fun <T> underClientLock(wcxt: KdrCxt, tranName: String, block: (SqlCxt, KdrTable) -> T): T {
        configCache?.checkRefresh(wcxt)
        val sqlCxt = SqlTopicService.mkSqlCxt(wcxt, gedraConfigTopic)
        val table = configTable(wcxt)
        val result = mutableListOf<T>()
        SqlTopicTranProvider.executeTopicTran(sqlCxt, tranName, null, mapOf(PF.client to wcxt.client)) {
            result.add(block(sqlCxt, table))
        }
        return result.single()
    }

    /**
     * Edits the interior slots of one or more of a client's configs (issues #732, #1352), atomically and together:
     * every edit [block] declares ([ConfigPatches.edit]) runs on its config's latest revision read **under the write
     * lock**, in one transaction, so a patch cannot be computed from a stale read and overwrite a concurrent write,
     * and a change spanning configs -- a workflow moved from one to another -- is never half made. Each edited slot
     * set is reassembled -- which validates it as source would -- and written as the whole revision (authoritative),
     * so `buildFinalEntries` re-stamps only the entries the edits changed and the rest keep their accounting. Each
     * follows [writeConfig]'s version/publish rule: it edits the latest editable revision in place, or starts a new
     * one when the latest is published.
     *
     * A config with no revision yet is **created** (version 1, in the client's own namespace), so an edit can move
     * entries into a config of their own. With [trial], one trial judges every written revision together, as
     * [writeConfigs] does, and a refusal takes them all back. Every config must be one client's, each named once.
     * Returns the written revisions in the order the edits were declared.
     *
     * **Stale edits are refused first** (issue #1434): every edit's [ConfigPatch.staleness] is asked of its config's
     * latest revision, read under the lock, before anything is written -- so a caller that says what it read is told
     * of every entry changed since, together, in one 409 ([CFEP.staleCode]), and nothing is stored.
     */
    fun patchConfigs(
        cxt: KdrCxt,
        /** As [writeConfig]'s: refuse an edit whose trial reload finds a new problem (issue #843). */
        trial: Boolean = false,
        block: ConfigPatches.() -> Unit,
    ): List<GedraConfigRow> = patchUnderLock(cxt, trial, store = true, block)

    /**
     * Runs a patch as [patchConfigs] does -- staleness, edits, the write guards, and the trial -- but stores nothing
     * (issue #1434): each revision is built as the save would build it, stamps included, and only the statement that
     * would store it is skipped. Nothing it judges reads its own writes back -- the trial takes the patched revisions
     * in hand, as a save's must, since the transaction pins the config cache to what it was -- so it judges exactly
     * what the save would. Returns the revisions as they would be written. A patch the save would refuse is refused
     * the same way, by the same exception.
     */
    fun dryRunPatchConfigs(cxt: KdrCxt, block: ConfigPatches.() -> Unit): List<GedraConfigRow> =
        patchUnderLock(cxt, trial = true, store = false, block)

    private fun patchUnderLock(
        cxt: KdrCxt,
        trial: Boolean,
        /** False for a dry run: every revision is built, and none is stored. */
        store: Boolean,
        block: ConfigPatches.() -> Unit,
    ): List<GedraConfigRow> {
        val patches = ConfigPatches().apply(block).patches
        if (patches.isEmpty()) throw KdrException.mkInput("A config patch must edit at least one configuration.")
        val ids = patches.map { it.configId.revisionClass() }
        val client = ids.map { it.client }.distinct().singleOrNull()
            ?: throw KdrException.mkInput("A config patch edits one client's configurations; it names ${ids.map { it.client }.distinct().sorted()}.")
        val twice = ids.groupBy { it.fullId }.filterValues { it.size > 1 }.keys
        if (twice.isNotEmpty()) throw KdrException.mkInput("Configs ${twice.sorted()} are each edited more than once in one patch.")
        requireChangeable(cxt, client, "patching its stored configuration")
        val wcxt = boundToClient(cxt, client)
        return underClientLock(wcxt, tranWrite) { sqlCxt, table ->
            val before = LinkedHashMap<String, GedraConfigRow?>()
            val latests = ids.map { readLatestUnderLock(wcxt, sqlCxt, table, it) }
            // Every stale edit, across every config, before anything is written.
            val stale = patches.flatMapIndexed { i, patch -> patch.staleness(latests[i]) }
            if (stale.isNotEmpty()) throw staleEntries(stale)
            val written = patches.mapIndexed { i, patch ->
                val configId = ids[i]
                val latest = latests[i]
                before[configId.fullId] = latest
                val stored = latest?.entriesBySlot()
                val edited = patch.applyEdits(stored ?: emptyMap())
                // Gate and reassemble, exactly as the bundle write does (issue #1051); then write the whole edited
                // set. The gate judges what the edits changed: the revision as it stood is handed to it (#1052).
                val namespace = latest?.resolvedNamespace() ?: clientNamespace(client)
                val config = reassembleForWrite(wcxt, configId.baseId, namespace, client, edited, stored)
                checkWritableConfig(wcxt, config)
                writeRevisionUnderLock(wcxt, sqlCxt, table, configId, config, latest, impliedDelete = true, patch.restoring, store)
            }
            if (trial) trialWritten(wcxt, written, before)
            written
        }
    }

    /**
     * The 409 a patch whose caller read entries that have changed since is refused with (issue #1434): every one
     * named in the message, and listed under [CFEP.conflicts] in its `extraData` with [CFEP.staleCode] as its
     * `errorCode`, so a caller can re-read only those.
     */
    private fun staleEntries(stale: List<StaleEntry>): KdrException =
        KdrException(
            "${stale.size} entr${if (stale.size == 1) "y has" else "ies have"} changed since they were read, so " +
                "nothing was stored: ${stale.joinToString("; ") { it.describe() }}. Read them again, and edit what " +
                "they are now.",
            code = EXC.conflict,
        ).also {
            it.extraData[KdrException.errorCodeKey] = CFEP.staleCode
            it.extraData[CFEP.conflicts] = stale.map { s -> s.toMap() }
        }

    /**
     * The write-time guards a stored config must pass (#292, #696): its types are not in the reserved
     * `kdr.core` namespace and not owned by the `global` client, it authors only into its own
     * `client.<clientId>` namespace (#949), and it carries no `testFeatures` on a non-test node (an explicit write that set them is refused rather than
     * silently stripped -- a bulk clone/restore, #685, strips and logs instead). Run before a write and, for a
     * patch, on the reassembled result.
     */
    /** Why [def]'s routing is another client's, or null: the prefix or domain it claims that a different known client declares. */
    private fun routingClaimedByAnother(cxt: KdrCxt, def: ClientDef): String? {
        val others = ClientService.get(cxt).clients.values.filter { it.clientId != def.clientId }
        def.domainPrefix?.let { prefix ->
            others.firstOrNull { it.domainPrefix.equals(prefix, ignoreCase = true) }?.let {
                return "the domain prefix '$prefix' is client '${it.clientId}''s; a prefix routes to one client."
            }
        }
        def.customDomain?.let { domain ->
            others.firstOrNull { it.customDomain.equals(domain, ignoreCase = true) }?.let {
                return "the domain '$domain' is client '${it.clientId}''s; a domain routes to one client."
            }
        }
        return null
    }

    /** Whether [client] has no definition this node knows and no stored configuration: a write defining it makes it. */
    private fun isNewClient(cxt: KdrCxt, client: String): Boolean =
        ClientService.get(cxt).known(client) == null && listConfigs(boundToClient(cxt, client)).isEmpty()

    private fun checkWritableConfig(cxt: KdrCxt, config: GedraConfig) {
        storedOwnershipProblem(config)?.let { throw KdrException.mkInput(it) }
        // `staticConfig` is a source-only fact (issue #824): a static client takes nothing stored in production, so
        // a stored definition claiming it would describe a client with no definition there at all.
        if (config.client?.staticConfig == true) {
            throw KdrException.mkInput(
                "Config '${config.gedraId}' sets staticConfig, which only a client's definition in code may: a static " +
                    "client takes nothing from the database in production.",
            )
        }
        // A web resources package is named in source code alone (issue #1301): what a client presents itself with
        // is a package a component ships, which a stored definition has no way to vouch for.
        config.client?.webResourcesId?.let { named ->
            throw KdrException.mkInput(
                "Config '${config.gedraId}' names the web resources package '$named', which only a client's " +
                    "definition in code may. A configured client presents the package of the template it extends, if any, " +
                    "and its own images are uploaded on the Clients page.",
            )
        }
        // Who may build a client on which base (issue #1567), held here too, where every stored write passes, so a write
        // path added later cannot skip it: a signed-in caller who is not the platform may change a client's base only to
        // one marked for public use, or -- an administrator of a customer's root -- to a code-defined one of the
        // customer's own (issue #1820). The creates ask first (`ClientService.requireBase`); this is the backstop. Code
        // writing for itself, with nobody signed in, is the server's own and is not held to it.
        config.client?.let { def ->
            if (cxt.userProfile.isLoggedIn && !AdminRules.canSeeAllClients(cxt)) {
                val base = def.extendsFromClientId
                val current = ClientService.getOrNull(cxt)?.known(def.clientId)?.extendsFromClientId
                if (base != null && base != current) {
                    ClientService.get(cxt).requireBase(base, anyBase = false, CustomerAccess.administeredCustomer(cxt)?.customerId)
                }
            }
        }
        // A client authors only into its own namespace (issue #949), which no other owner can hold -- so the rule
        // replaces asking who already claimed the namespace.
        clientNamespaceProblem(config.namespace, config.gedraId.client)?.let {
            throw KdrException.mkInput("Config '${config.gedraId}' cannot be written: $it")
        }
        // A domain prefix or custom domain routes to one client (issue #1026): a stored definition may not claim
        // another known client's, whatever write carries it -- the Clients page's editor, a bundle write or patch.
        // Judged against the definitions this node knows, case-insensitively, since a hostname is.
        config.client?.let { def ->
            routingClaimedByAnother(cxt, def)?.let { throw KdrException.mkInput("Config '${config.gedraId}' cannot be written: $it") }
            // A client coming into being is held to the customers' prefixes (issue #1107), whichever write brings it.
            if (isNewClient(cxt, def.clientId)) {
                newClientPrefixFault(ClientService.get(cxt), def.clientId, def.customerId)
                    ?.let { throw KdrException.mkInput("Config '${config.gedraId}' cannot be written: $it") }
            }
        }
        val testFeatures = config.client?.testFeatures.orEmpty()
        if (!cxt.instanceConfig.isTestInstance && testFeatures.isNotEmpty()) {
            throw KdrException.mkInput(
                "Config '${config.gedraId}' sets testFeatures ${testFeatures.sorted()}, which are honored only " +
                    "on a test instance. This node is not one, so the write is refused.",
            )
        }
    }

    /**
     * Why the caller may not write [config]'s **local file refs** over [latest], the revision as it stands, or null
     * (issue #1154).
     *
     * A local ref is a path on the server, and stored configuration is written through the API by a client's own
     * administrators -- who are that client's people, and not the deployment's. So one is written only by the
     * server's own code, or by an administrator who sees every client. The server's own code is a write with no
     * signed-in caller (a script, a job), and a write that says its content is the code's whoever started it
     * ([ConfigWrite.authoredInCode]: a simulation provisioning a client, which a signed-in caller starts).
     *
     * **Except a client's own ref** (issue #1164, [mayNameLocalFile]): one of the `clientLocal` kind, into a root
     * the deployment opened to clients. Such a ref reads the client's own directory of the root and nothing else,
     * and that is said by the ref's kind and not by the root -- so what a client's own administrator can name is
     * what the deployment put there for that client, and it stays that whatever becomes of the root: closed, it
     * names nothing. An ordinary local ref into the same root is still an operator's to write.
     *
     * Anybody else's write may **carry** a local ref the revision already holds, naming the same file, so that
     * their edit of the same configuration is not refused for something they did not write; it may reword that
     * ref's description; and it may leave the ref out, which removes it. What it may not do is name a file.
     * [vouched] are the entries the server's own code answers for: a code-authored write's own, and the ones a
     * call puts back as its undo (`ConfigPatch.restoring`). They are carried as though the revision held them.
     *
     * Of two stored entries with one id the **first** is the one the revision holds, as a load keeps the first.
     *
     * Asked here, of the revision read under the write's lock, so every write is held to it -- a bundle, a patch,
     * an import -- and none can be judged against a revision another write has since replaced.
     */
    private fun localFileRefProblem(
        cxt: KdrCxt,
        config: GedraConfig,
        latest: GedraConfigRow?,
        vouched: List<Map<String, Any?>>,
    ): String? {
        val local = config.fileRefs.filter { it.source in FREF.localSources && !mayNameLocalFile(cxt, it.source, it.root.orEmpty()) }
        if (local.isEmpty()) return null
        fun pointers(entries: List<Map<String, Any?>>) = entries.map { FileRefDef.fromEntry(it, null, stored = true) }
            .distinctBy { it.refId }.map { it.refId to it.pointer }
        val carried = (pointers(latest?.entriesBySlot()?.get(CCT.fileRefDef).orEmpty()) + pointers(vouched)).toSet()
        val named = local.filter { (it.refId to it.pointer) !in carried }.map { it.refId }
        if (named.isEmpty()) return null
        return "Config '${config.gedraId}' cannot be written: it names a local file for the file ref" +
            "${if (named.size == 1) "" else "s"} ${named.joinToString { "'$it'" }}. A ref to a local file is written " +
            "by an administrator who sees every client. A client's own administrator names one only in the client's " +
            "own directory of a root the deployment has opened to clients (a '${FREF.sourceClientLocal}' ref), and " +
            "otherwise uploads the file."
    }

    /**
     * Whether the caller may write a local ref of the kind [source] into the root [root] at all: the server's own
     * code and an administrator who sees every client, any; anybody else writing the client's configuration, only
     * a client's own ([FREF.sourceClientLocal]) into a root the deployment opened to clients. **Asked of the
     * root's name and never of the disk**, so the answer says nothing of what is there -- a root that is not open
     * is refused the same whether or not there is such a root.
     */
    fun mayNameLocalFile(cxt: KdrCxt, source: String, root: String): Boolean =
        !cxt.userProfile.isLoggedIn || AdminRules.canSeeAllClients(cxt) ||
            (source == FREF.sourceClientLocal && FileRefService.getOrNull(cxt)?.opensToClients(root) == true)

    /**
     * Writes [config] as the current revision of [configId] under an open write transaction, per the version/
     * publish rule (#611): version 1 when the class has no revision, an in-place update while the latest is still
     * editable, or a new version once it is published. The shared tail of [writeConfigs] and [patchConfigs].
     */
    private fun writeRevisionUnderLock(
        wcxt: KdrCxt,
        sqlCxt: SqlCxt,
        table: KdrTable,
        configId: GedraId,
        config: GedraConfig,
        latest: GedraConfigRow?,
        impliedDelete: Boolean,
        /** The file-ref entries the server's own code answers for: see [localFileRefProblem]. */
        vouched: List<Map<String, Any?>> = emptyList(),
        /** False for a dry run (issue #1434): the revision is built, stamps and all, and not stored. */
        store: Boolean = true,
    ): GedraConfigRow {
        localFileRefProblem(wcxt, config, latest, vouched)?.let { throw KdrException(it, code = EXC.notAuthorized) }
        // Default workflow parameters are source code's alone (issue #1386): what the database holds of a workflow's
        // parameters is a scope's own values, in force at once and never published, so there is no slot for defaults.
        if (config.workflowParams.isNotEmpty()) {
            throw KdrException.mkInput(
                "Config '${config.gedraId}' declares default parameters for workflow(s) ${config.workflowParams.keys}, " +
                    "which only code declares. Set a workflow's parameters on the client's page instead.",
            )
        }
        // Refuses a config carrying config traits (they are hardwired, never stored); one raw entry map per slot.
        val newBySlot = gedraConfigToEntries(config)
        val priorByKey = latest?.let { keyStoredEntries(it.entries) } ?: emptyMap()
        return when {
            // Past any revision of a configuration deleted under this name (issue #1461), so no revision id is reused.
            latest == null -> insertRevision(
                wcxt, sqlCxt, table, configId, ConfigCurrentRevisions.firstFreeVersion(wcxt, sqlCxt, table, configId.fullId),
                config.namespace, newBySlot, priorByKey, impliedDelete, null, store,
            )
            !latest.isPublished ->
                updateRevision(wcxt, sqlCxt, table, latest, config.namespace, newBySlot, priorByKey, impliedDelete, store)
            else ->
                insertRevision(wcxt, sqlCxt, table, configId, latest.version + 1, config.namespace, newBySlot, priorByKey, impliedDelete, latest, store)
        }
    }

    /**
     * Publishes the latest revision of each config [configClassIds] names (issues #633, #1352), together: one
     * transaction under the client's lock, judged as one change. Stamps each one's [GC.publishedAt], after which the
     * next write mints a new revision rather than editing it. A config whose latest revision is already published
     * has nothing editable to publish and is returned unchanged -- skipped, not refused, so a group naming one that
     * somebody else published meanwhile still goes ahead. Throws when a config has no revision at all. Every config
     * must be one client's, each named once. Returns the revisions in the order named.
     *
     * For a published-only client, publishing is what changes what the client runs, so with [trial] it is judged
     * the way a write is (issue #843): refused if a trial reload with the newly published revisions live would find
     * a problem the client does not already have. Judged together, so configs that are sound only as a set -- a
     * workflow moved from one to another -- publish as the set, where either alone would be refused. For any other
     * client the revisions are already what it runs, and were judged when written.
     *
     * With [impact] set to [ImpactGate.refuse], it is refused too when making them live would affect the data the
     * client already stores (issue #935, [ConfigImpact]), unless the caller has [ImpactGate.acknowledged] it. As with
     * the trial, only a published-only client's publish can: for any other, the report is empty.
     *
     * Theme: #CFGFG.
     */
    fun publish(
        cxt: KdrCxt,
        configClassIds: List<GedraId>,
        trial: Boolean = false,
        impact: ImpactGate = ImpactGate.unchecked,
    ): List<GedraConfigRow> {
        if (configClassIds.isEmpty()) throw KdrException.mkInput("A publish must name at least one configuration.")
        val ids = configClassIds.map { it.revisionClass() }
        val client = ids.map { it.client }.distinct().singleOrNull()
            ?: throw KdrException.mkInput("A publish names one client's configurations; it names ${ids.map { it.client }.distinct().sorted()}.")
        val twice = ids.groupBy { it.fullId }.filterValues { it.size > 1 }.keys
        if (twice.isNotEmpty()) throw KdrException.mkInput("Configs ${twice.sorted()} are each named more than once in one publish.")
        requireChangeable(cxt, client, "publishing its stored configuration")
        val wcxt = boundToClient(cxt, client)
        val now = wcxt.instanceNow()
        return underClientLock(wcxt, tranPublish) { sqlCxt, table ->
            val newlyPublished = mutableListOf<GedraConfigRow>()
            val rows = ids.map { configId ->
                val latest = readLatestUnderLock(wcxt, sqlCxt, table, configId)
                    ?: throw KdrException.mkInput("There is no config '$configId' to publish.")
                if (latest.isPublished) return@map latest
                val stmt = SqlTopicUtil.mkPartialUpdateStmt(
                    sqlCxt, table, "uGedraConfigPublish",
                    "c:${GC.publishedAt} = :${GC.publishedAt}", "c:${GC.gedraId} = :${GC.gedraId}",
                )
                val bind = mutableMapOf<String, Any?>(GC.gedraId to latest.gedraId.fullId, GC.publishedAt to now)
                SqlTopicUtil.prepForStdUpdate(wcxt, table, bind, latest.updatedAt)
                sqlCxt.sqlDb.executeStatement(wcxt, stmt, bind)
                // The published head this supersedes becomes history (issue #875).
                ConfigCurrentRevisions.refresh(wcxt, sqlCxt, table, configId.fullId)
                readRowUnderLock(wcxt, sqlCxt, table, latest.gedraId).also { newlyPublished.add(it) }
            }
            if (newlyPublished.isNotEmpty()) {
                if (trial && publishedOnly(wcxt, client)) {
                    val names = newlyPublished.joinToString(", ") { "'${it.configId.baseId}'" }
                    GedraConfigTrial.requireClean(wcxt, client, newlyPublished, published = true, "Configuration $names was not published")
                }
                // Judged under the lock, on the revisions just stamped, so no write can land between the report and the publish.
                if (impact == ImpactGate.refuse) ConfigImpact.requireNone(wcxt, client, newlyPublished)
            }
            rows
        }
    }

    /**
     * The safe inverse of [publish] (issue #734): reopens a class for editing by minting a **new** unpublished
     * revision copied from its published head, rather than un-stamping that head. The published revision stays
     * immutable, so anything that named its versioned id (a document's creation lineage, a node that already
     * consumed it) still resolves to exactly the content it always did -- the reason a naive un-stamp was unsafe
     * (#685). The version advances (v3 published -> v4 editable copy); the entries are carried forward whole, so
     * the copy is byte-for-byte the published one until it is edited, and diff-before-stamp keeps each slot's
     * accounting rather than looking freshly authored.
     *
     * Idempotent when the head is already editable (nothing to reopen) -- returned unchanged. Refused for a
     * `publishedOnly` client: it consumes its latest *published* revision, so reopening the head neither changes
     * what it consumes nor is a safe thing to offer (un-stamping there is the prod lockout's whole point). Refused
     * too for a client static here ([isStaticHere]), as every change to its stored configuration is. Throws when
     * the class has no revision. Like publish, nothing a node runs changes until a reload.
     */
    fun revertToEditable(cxt: KdrCxt, configClassId: GedraId): GedraConfigRow {
        val configId = configClassId.revisionClass()
        requireChangeable(cxt, configId.client, "reopening its stored configuration")
        if (publishedOnly(cxt, configId.client)) {
            throw KdrException.mkInput(
                "Client '${configId.client}' consumes only its published configuration, so config " +
                    "'${configId.baseId}' cannot be reopened for editing: its published revision must stay live.",
            )
        }
        val wcxt = boundToClient(cxt, configId.client)
        return underClientLock(wcxt, tranWrite) { sqlCxt, table ->
            val latest = readLatestUnderLock(wcxt, sqlCxt, table, configId)
                ?: throw KdrException.mkInput("There is no config '$configId' to reopen for editing.")
            if (!latest.isPublished) {
                // Already editable: the head is what a write would land on, so there is nothing to reopen.
                return@underClientLock latest
            }
            // Mint version+1 as an unpublished copy of the published head. Its own entries are both the new slots
            // and the diff source, so every slot is unchanged and keeps its stored envelope across the bump.
            val slots = latest.entriesBySlot()
            val priorByKey = keyStoredEntries(latest.entries)
            insertRevision(
                wcxt, sqlCxt, table, configId, latest.version + 1, latest.resolvedNamespace(),
                slots, priorByKey, impliedDelete = true, prior = latest,
            )
        }
    }

    /**
     * Deletes the configuration [configClassId] names (issue #1461), which must be empty: its latest revision and its
     * latest published one hold no entries. So a published configuration is emptied, the empty revision published, and
     * then deleted -- by which time it changes nothing the client runs, and needs no trial or reload to be safe.
     *
     * Refused, under the client's lock, when the configuration's latest revision was stamped other than
     * [expectUpdatedAt] -- what its caller read, to the millisecond -- with a 409 whose `errorCode` is [CFEP.staleCode];
     * when there is no such configuration, with a 404; and when either revision holds entries, with a 400 saying which.
     *
     * Every revision is **disabled**, its `updatedAt` moved so the config cache hears of it, rather than removed: it
     * stops being loaded, listed and read, while an id that named one of its revisions still resolves to what it
     * always held. A configuration made again under the name starts past every revision it had
     * ([ConfigCurrentRevisions.firstFreeVersion]). Refused too for a client static here ([isStaticHere]). Returns the
     * latest revision as it stood.
     */
    fun deleteConfig(cxt: KdrCxt, configClassId: GedraId, expectUpdatedAt: Instant): GedraConfigRow {
        val configId = configClassId.revisionClass()
        val name = configId.baseId
        requireChangeable(cxt, configId.client, "deleting its stored configuration")
        val wcxt = boundToClient(cxt, configId.client)
        return underClientLock(wcxt, tranDelete) { sqlCxt, table ->
            val latest = readLatestUnderLock(wcxt, sqlCxt, table, configId)
                ?: throw KdrException("No configuration '$name' for client '${configId.client}'.", code = EXC.notFound)
            if (latest.updatedAt?.toEpochMilliseconds() != expectUpdatedAt.toEpochMilliseconds()) {
                throw KdrException(
                    "Configuration '$name' was not deleted: it has changed since it was read (written at ${latest.updatedAt}, " +
                        "read as written at $expectUpdatedAt). Read it again.",
                    code = EXC.conflict,
                ).also { it.extraData[KdrException.errorCodeKey] = CFEP.staleCode }
            }
            val enabled = ConfigCurrentRevisions.classRows(wcxt, sqlCxt, table, configId.fullId).filter { it[PF.enabled] == true }
            if (latest.entries.isNotEmpty()) {
                throw KdrException.mkInput(
                    "Configuration '$name' was not deleted: its latest revision (version ${latest.version}) holds " +
                        "${latest.entries.size} entr${if (latest.entries.size == 1) "y" else "ies"}. Remove them first.",
                )
            }
            latestPublishedRow(enabled)?.let { GedraConfigRow.extract(gedraService, it) }?.takeIf { it.entries.isNotEmpty() }?.let {
                throw KdrException.mkInput(
                    "Configuration '$name' was not deleted: its published revision (version ${it.version}) holds " +
                        "${it.entries.size} entr${if (it.entries.size == 1) "y" else "ies"}. Publish the emptied revision first.",
                )
            }
            val stmt = SqlTopicUtil.mkPartialUpdateStmt(
                sqlCxt, table, "uGedraConfigDelete",
                "c:${PF.enabled} = :${PF.enabled}, c:${GC.isCurrent} = :${GC.isCurrent}", "c:${GC.gedraId} = :${GC.gedraId}",
            )
            for (row in enabled) {
                val bind = mutableMapOf(GC.gedraId to row[GC.gedraId], PF.enabled to false, GC.isCurrent to false)
                SqlTopicUtil.prepForStdUpdate(wcxt, table, bind, row[PF.updatedAt].toOptInstant())
                sqlCxt.sqlDb.executeStatement(wcxt, stmt, bind)
            }
            latest
        }
    }

    /**
     * Binds [cxt] to [client] so ownership/audit stamp from the config's own client, or returns it unchanged. Made
     * **before** a transaction, never inside one: a sub-context does not carry the SQL session, so work on it would
     * run outside the transaction.
     */
    private fun boundToClient(cxt: KdrCxt, client: String): KdrCxt =
        if (cxt.client == client) cxt else cxt.mkSubContext("configWrite", client)

    /**
     * The latest revision of the config class [configClassId] names, or null when the caller's client has none
     * (issue #627). The read counterpart of [writeConfig]: it reads the most recent enabled revision -- the
     * editable latest, or, once that is published, the published one -- so an editor opens what a write would
     * land on or descend from. Confined to the caller's client by construction: [configClassId] carries the
     * client, and callers build it from their own scope, so this never reaches another client's row.
     */
    fun readLatest(cxt: KdrCxt, configClassId: GedraId): GedraConfigRow? {
        val configId = configClassId.revisionClass()
        cachedLatest(cxt, configId)?.let { return it }
        configCache?.guardFallback(cxt)
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraConfigTopic)
        val table = configTable(cxt)
        val stmt = latestQuery(sqlCxt, table)
        var row: Map<String, Any?>? = null
        sqlCxt.sqlDb.withSession(cxt) {
            row = sqlCxt.sqlDb.queryStatement(cxt, stmt, mapOf(GC.configId to configId.fullId, PF.client to cxt.client))
                .firstOrNull { it[PF.enabled] == true }
        }
        return row?.let { GedraConfigRow.extract(gedraService, it) }
    }

    /**
     * The latest revision of every config the caller's client owns (issue #627), one row per revision class, most-recently
     * written first. Reads the client's rows -- the config tables are `forClient`, so the client column is the
     * scope -- and reduces to the highest enabled version per class in memory, which is cheap: a client has few
     * configs and few revisions each. The listing surface behind the config catalog.
     */
    fun listConfigs(cxt: KdrCxt): List<GedraConfigRow> {
        cachedList(cxt)?.let { return it }
        configCache?.guardFallback(cxt)
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraConfigTopic)
        val table = configTable(cxt)
        val stmt = SqlStmtUtil.prepareSql(
            sqlCxt, "qGedraConfigsForClient", table.columns,
            "select * from t:${GCT.gedraConfig} where c:${PF.client} = :${PF.client} and c:${GC.isCurrent} = true " +
                "order by c:${GC.configId} asc, c:${GC.version} desc",
        )
        var rows: List<Map<String, Any?>> = emptyList()
        sqlCxt.sqlDb.withSession(cxt) {
            rows = sqlCxt.sqlDb.queryStatement(cxt, stmt, mapOf(PF.client to cxt.client))
        }
        // The rows are ordered class then version-desc, so the first enabled row of each class is its latest.
        // The SQL order groups revisions; the *listing* order is recency, as the doc promises and `listGedras`
        // does -- so the config just written is at the top rather than wherever its name sorts.
        return latestPerClass(rows.filter { it[PF.enabled] == true })
    }

    /**
     * The caller's client's configs whose latest revision is not published (issue #1638), as [listConfigs] orders
     * them: what Home's "Unpublished drafts" card counts. None for a client [isStaticHere], which takes nothing stored
     * and so has nothing to publish, whatever the database holds for it.
     */
    fun unpublishedConfigs(cxt: KdrCxt): List<GedraConfigRow> =
        if (isStaticHere(cxt, cxt.client)) emptyList() else listConfigs(cxt).filter { !it.isPublished }

    /**
     * Every client that has stored configuration (issue #828), from its current revisions -- what a listing of the
     * clients a node knows of adds for one whose configuration never produced a definition. Read with SQL over the
     * `(isCurrent)` index rather than the cache, whose rows are indexed by client but not enumerable by it.
     */
    fun storedClients(cxt: KdrCxt): Set<String> {
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraConfigTopic)
        val table = configTable(cxt)
        val stmt = SqlStmtUtil.prepareSql(
            sqlCxt, "qGedraConfigClients", table.columns,
            "select distinct c:${PF.client} from t:${GCT.gedraConfig} where c:${GC.isCurrent} = true",
        )
        var rows: List<Map<String, Any?>> = emptyList()
        sqlCxt.sqlDb.withSession(cxt) { rows = sqlCxt.sqlDb.queryStatement(cxt, stmt, emptyMap()) }
        return rows.mapNotNull { it[PF.client].toOptStr() }.toSet()
    }

    /**
     * Serves [readLatest] from [configCache], or null when it cannot -- which the caller turns into its SQL
     * query, so the cache only ever saves a round trip and never changes an answer. The class's rows come off
     * the [GCX.configId] index and the pair is reduced by the one shared rule ([GedraConfigCache.revisionsOf]);
     * the caller's client is then checked **per row** on the one row found, exactly the confinement the SQL
     * carries as its `client` predicate, so the cached path has no way to widen a read.
     */
    private fun cachedLatest(cxt: KdrCxt, configId: GedraId): GedraConfigRow? {
        val cache = configCache ?: return null
        cache.checkRefresh(cxt)
        val latest = GedraConfigCache.revisionsOf(cache, configId.fullId)?.latest ?: return null
        if (latest[PF.client].toOptStr() != cxt.client) return null
        return GedraConfigRow.extract(gedraService, latest)
    }

    /**
     * Serves [listConfigs] from [configCache], or null when it cannot. Served from the [GCX.client] index -- an
     * index that already *is* the scope, so no predicate is composed in memory -- and reduced by the same
     * [latestPerClass] the SQL path uses, so the two cannot page or order differently.
     */
    private fun cachedList(cxt: KdrCxt): List<GedraConfigRow>? {
        val cache = configCache ?: return null
        cache.checkRefresh(cxt)
        return latestPerClass(GedraConfigCache.rowsForClient(cache, cxt.client))
    }

    /**
     * The order [listConfigs] returns: most recently written first, with the revision id breaking a tie so the
     * order is **total** (issue #615 review). It has to be total because the two sources feed the sort in
     * different orders -- SQL by `configId asc`, the cache in load order -- and the sort is stable, so two configs
     * written in the same millisecond would otherwise come back in one order from the cache and the other from
     * SQL. The same shape as `GedraDataService.gedraListOrder`, for the same reason.
     */
    private val configListOrder: Comparator<GedraConfigRow> =
        compareByDescending<GedraConfigRow> { it.updatedAt ?: Instant.DISTANT_PAST }
            .thenByDescending { it.gedraId.fullId }

    /**
     * The latest revision of each class among [rows] (by the shared [latestRevisionRow] rule), extracted and
     * ordered by [configListOrder]. The single reduction both [listConfigs] paths run, so the cached listing and
     * the SQL listing are the same computation over different row sources -- which is only enough because the
     * order it applies is total.
     */
    private fun latestPerClass(rows: List<Map<String, Any?>>): List<GedraConfigRow> =
        rows.groupBy { it[GC.configId].toOptStr() ?: "" }
            .filterKeys { it.isNotEmpty() }
            .values
            .mapNotNull { latestRevisionRow(it) }
            .map { GedraConfigRow.extract(gedraService, it) }
            .sortedWith(configListOrder)

    /**
     * The "latest revision of this class" query -- ordered so the first enabled row is the latest, and confined
     * to the caller's own client (issue #627 review). The config id already carries a client, so a same-client
     * read is unchanged; the predicate is defense in depth, so a caller that comes to hold an id built for
     * another client -- a future id-taking endpoint, a lineage id resolved elsewhere -- reads null rather than
     * that client's row, the way `SqlScopeUtil` confines the data reads rather than trusting the id.
     */
    private fun latestQuery(sqlCxt: SqlCxt, table: KdrTable) = SqlStmtUtil.prepareSql(
        sqlCxt, "qGedraConfigLatest", table.columns,
        "select * from t:${GCT.gedraConfig} where c:${GC.configId} = :${GC.configId} " +
            "and c:${PF.client} = :${PF.client} and c:${GC.isCurrent} = true order by c:${GC.version} desc",
    )

    /** The [GCT.gedraConfigControl] table from the schema store, where a client's protection tier is stored (#617). */
    private fun controlTable(cxt: KdrCxt): KdrTable = cxt.getGlobalSchema().tables[GCT.gedraConfigControl]
        ?: throw KdrException("${GCT.gedraConfigControl} table is not registered in the schema store.")

    /**
     * Whether [client] consumes only its published configuration in this node's environment (issue #617): its
     * toggled state -- or, whatever the toggle says, its asking for a Shadow Sandbox ([asksForSandbox], issue #930).
     * The one place the tier collapses to the single question the loader and the reload ask. (`staticConfig` is
     * not a tier: a static client takes nothing stored in production, and outside it toggles like any other -- see
     * [isStaticHere], issue #824.)
     */
    fun publishedOnly(cxt: KdrCxt, client: String): Boolean {
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraConfigTopic)
        return GedraConfigControl.isToggledPublishedOnly(cxt, sqlCxt, controlTable(cxt), client, cxt.instanceConfig.env) ||
            asksForSandbox(cxt, client)
    }

    /**
     * Whether [client]'s definition asks for a Shadow Sandbox -- in source, or in its **published** stored revision
     * (issue #930). Such a client is **published-only**: the sandbox is where its latest revision is previewed, so
     * the client itself runs only what has been published, and nothing an editor saves is live before it is.
     *
     * The published definition decides, not the latest, since the tier is what this chooses between them: a client
     * whose definition asks for a sandbox only in a draft keeps running its latest until that definition is
     * published -- a client with nothing published has nothing to protect, and reading the draft would leave it
     * published-only with no published revision, absent altogether.
     */
    fun asksForSandbox(cxt: KdrCxt, client: String): Boolean {
        val configs = SchemaCollector.get(cxt)?.gedraConfigs?.configs.orEmpty()
        return GedraConfigControl.sourceAsksForSandbox(configs, client) ||
            GedraConfigControl.publishedAsksForSandbox(
                listRevisionRows(cxt, client), client, GedraConfigControl.sourceDefines(configs, client),
            )
    }

    /**
     * When [client]'s protection tier last changed in this node's environment (issue #618), or null if it has
     * never toggled. Part of the sync marker: a tier toggle changes what the client consumes without changing
     * any content row (see [GedraConfigControl.controlMarker]).
     */
    fun tierMarker(cxt: KdrCxt, client: String): Instant? {
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraConfigTopic)
        return GedraConfigControl.controlMarker(cxt, sqlCxt, controlTable(cxt), client, cxt.instanceConfig.env)
    }

    /**
     * Whether [client] takes **nothing** from the database on this node (issue #824): its source definition sets
     * `staticConfig`, and this node is production. There its stored configuration is ignored -- at boot and on a
     * reload -- and every write of it refused, so its definition is exactly what source says, implicitly
     * published. Outside production a static client behaves like any other: that is where its configuration is
     * edited in the database, before the changes are brought into its source component and shipped.
     */
    fun isStaticHere(cxt: KdrCxt, client: String): Boolean =
        cxt.instanceConfig.env == ENV.prod && client in staticClients(cxt)

    /**
     * Refuses [what] -- a change to [client]'s stored configuration -- when the client is [isStaticHere], or the caller
     * is a visitor this deployment does not let change a demo client's configuration (issue #1668,
     * `ClientJoin.configEditRefusal`).
     */
    private fun requireChangeable(cxt: KdrCxt, client: String, what: String) {
        ClientJoin.requireMayEditConfig(cxt, client, what)
        if (isStaticHere(cxt, client)) {
            throw KdrException.mkInput(
                "Client '$client' is statically configured: in production its configuration comes from code " +
                    "alone, so $what is refused. Change it outside production and bring it into code.",
            )
        }
    }

    /** The clients a source-code definition marks `staticConfig`; the source configs are the not-data-loaded ones. */
    private fun staticClients(cxt: KdrCxt): Set<String> {
        val loaded = GedraConfigLoadService.get(cxt).allLoadedKeys()
        val collector = SchemaCollector.get(cxt) ?: return emptySet()
        return GedraConfigControl.staticClients(collector.gedraConfigs.configs.filter { it.configKey !in loaded })
    }

    /**
     * Sets [client]'s published-only state in this node's environment (issue #617), refused for a client that is
     * static here ([isStaticHere], issue #824). Returns the state after the write: [value], except that a client
     * asking for a sandbox stays published-only whatever its toggle says ([asksForSandbox], issue #930).
     *
     * Taken under the client's config lock, since the tier decides which of the client's revisions it runs: a
     * toggle swaps the whole set, from the latest revisions to the published ones or back. So with [trial] it is
     * judged the way a write is (issue #843) -- refused if a trial reload of the set the client would then run finds
     * a problem it does not already have.
     */
    fun setPublishedOnly(cxt: KdrCxt, client: String, value: Boolean, trial: Boolean = false): Boolean {
        requireChangeable(cxt, client, "toggling its published-only tier")
        val wcxt = boundToClient(cxt, client)
        underClientLock(wcxt, tranWrite) { sqlCxt, _ ->
            val env = wcxt.instanceConfig.env
            GedraConfigControl.setPublishedOnly(wcxt, sqlCxt, controlTable(wcxt), client, env, value)
            // Nothing is replaced: the trial judges the set the client would now run, as stored.
            if (trial) {
                val effective = value || asksForSandbox(wcxt, client)
                val state = if (effective) "published-only" else "latest-revision"
                GedraConfigTrial.requireClean(
                    wcxt, client, emptyList(), published = effective, "Client '$client' was not switched to $state",
                )
            }
        }
        return value || asksForSandbox(cxt, client)
    }

    /**
     * The configuration [client] should **consume** now (issue #617), one [GedraConfigRow] per class: its
     * latest revision, or -- when the client is published-only -- its latest *published* revision, and nothing
     * for a class that has none -- and nothing at all for a client static here ([isStaticHere], issue #824). This
     * is the tier-aware read the reload (#616) loads from, distinct from [listConfigs], which serves the editing
     * surface and always shows the latest.
     */
    fun currentConfigs(cxt: KdrCxt, client: String): List<GedraConfigRow> =
        if (isStaticHere(cxt, client)) emptyList() else configsAt(cxt, client, published = publishedOnly(cxt, client))

    /**
     * One [GedraConfigRow] per class of [client]'s configs: the latest [published] revision, or the latest revision
     * of any kind -- nothing for a class with none. [currentConfigs] picks by the client's tier; a trial (issue
     * #843) picks the set it is judging.
     */
    fun configsAt(cxt: KdrCxt, client: String, published: Boolean): List<GedraConfigRow> =
        listRevisionRows(cxt, client).mapNotNull { classRows ->
            val chosen = if (published) latestPublishedRow(classRows) else latestRevisionRow(classRows)
            chosen?.let { GedraConfigRow.extract(gedraService, it) }
        }

    /**
     * Every enabled revision row of [client]'s configs, grouped by class -- the raw material both list reads reduce --
     * in the order of their config ids, the order the boot load reads them in (issue #1741). A reload loads the classes
     * in this order, and the workflows registry and every form's derived state follow it: in any other order, a reload
     * would put a client's workflows in another order than the boot did, and every form's state would read as changed.
     */
    private fun listRevisionRows(cxt: KdrCxt, client: String): List<List<Map<String, Any?>>> {
        // The cache holds every client's rows, so it serves this regardless of which client is asked for; SQL
        // is the fallback on a miss, as everywhere else.
        configCache?.let { cache ->
            cache.checkRefresh(cxt)
            return byConfigId(GedraConfigCache.rowsForClient(cache, client))
        }
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraConfigTopic)
        val table = configTable(cxt)
        val stmt = SqlStmtUtil.prepareSql(
            sqlCxt, "qGedraConfigRowsForClient", table.columns,
            "select * from t:${GCT.gedraConfig} where c:${PF.client} = :${PF.client} and c:${PF.enabled} = true " +
                "and c:${GC.isCurrent} = true",
        )
        var rows: List<Map<String, Any?>> = emptyList()
        sqlCxt.sqlDb.withSession(cxt) { rows = sqlCxt.sqlDb.queryStatement(cxt, stmt, mapOf(PF.client to client)) }
        return byConfigId(rows)
    }

    /** [rows] grouped by class, the classes in config id order, as [listRevisionRows] answers them. */
    private fun byConfigId(rows: List<Map<String, Any?>>): List<List<Map<String, Any?>>> =
        rows.groupBy { it[GC.configId].toOptStr() ?: "" }.filterKeys { it.isNotEmpty() }.toSortedMap().values.toList()

    /**
     * The latest revision of [configId] as it stands inside the transaction, or null when the class has no
     * enabled revision yet. Ordered by version so the first enabled row is the latest; read with
     * `queryStatement` because the lock this transaction holds is on [GCT.gedraConfigClientTran], not on these rows.
     */
    private fun readLatestUnderLock(cxt: KdrCxt, sqlCxt: SqlCxt, table: KdrTable, configId: GedraId): GedraConfigRow? {
        val row = sqlCxt.sqlDb.queryStatement(
            cxt, latestQuery(sqlCxt, table), mapOf(GC.configId to configId.fullId, PF.client to cxt.client),
        ).firstOrNull { it[PF.enabled] == true } ?: return null
        return GedraConfigRow.extract(gedraService, row)
    }

    /** One revision row by its versioned id, read under the lock (used to return a row just written). */
    private fun readRowUnderLock(cxt: KdrCxt, sqlCxt: SqlCxt, table: KdrTable, gedraId: GedraId): GedraConfigRow {
        val row = sqlCxt.sqlDb.queryOneStatement(cxt, SqlTopicUtil.mkTableSelectStmt(sqlCxt, table), mapOf(GC.gedraId to gedraId.fullId))
            ?: throw KdrException("Revision '$gedraId' vanished within its own write transaction.")
        return GedraConfigRow.extract(gedraService, row)
    }

    /**
     * Inserts a fresh, unpublished revision at [version] and returns it as stored. When a new revision is minted
     * after a publish, [prior] is the revision it descends from: its entries are the diff source
     * [buildFinalEntries] reads, and its forward-compatibility [GedraConfigRow.extra] keys are carried onto the
     * new row -- a version bump must not drop what an in-place edit would have kept.
     */
    private fun insertRevision(
        cxt: KdrCxt,
        sqlCxt: SqlCxt,
        table: KdrTable,
        configId: GedraId,
        version: Int,
        namespace: String,
        newBySlot: Map<String, List<Map<String, Any?>>>,
        priorByKey: Map<String, Map<String, Any?>>,
        impliedDelete: Boolean,
        prior: GedraConfigRow?,
        /** False for a dry run (issue #1434): the row is built and returned, and not inserted. */
        store: Boolean = true,
    ): GedraConfigRow {
        val gedraId = gedraService.intern(configId.withRevision(version))
        val data = mutableMapOf<String, Any?>(
            GC.gedraId to gedraId.fullId,
            // Both denormalizations come from the id, never from separate inputs, so the row cannot disagree
            // with its own id (see GC.configId).
            GC.configId to configId.fullId,
            GC.version to version,
            // A newly written revision is the editable latest, so it has no publish time yet -- and is current
            // (issue #875); nothing older stops being so until a publish.
            GC.publishedAt to null,
            GC.isCurrent to true,
        )
        // Stamp the row first, then stamp the entries with the very instant it took, so the row's `updatedAt`
        // column and the entries' own stamps cannot disagree -- the move the patch path makes.
        SqlTopicUtil.prepForStdExecute(cxt, table, data)
        // A new revision is stamped past the one before it (issue #1434), as an in-place edit is, so an entry it changes
        // always moves its stamp -- what a patch's staleness check compares, to the millisecond.
        prior?.updatedAt?.let { data[PF.updatedAt] = SqlTopicUtil.advancePast(data[PF.updatedAt].toOptInstant() ?: cxt.instanceNow(), it) }
        val now = data[PF.updatedAt].toOptInstant() ?: cxt.instanceNow()
        val entries = buildFinalEntries(cxt, configId, newBySlot, priorByKey, now, impliedDelete, prior)
        // Carry the prior revision's unknown keys across the bump, the same forward-compatibility promise an
        // in-place edit keeps through `GedraConfigRow.storedData`.
        val stored = LinkedHashMap<String, Any?>(prior?.extra ?: emptyMap())
        // The namespace, so the boot loader (#614) can reassemble this config faithfully even when it declares
        // no types to recover it from.
        if (namespace.isNotEmpty()) stored[GC.namespace] = namespace
        stored[GD.entries] = entries
        data[GC.data] = stored
        val row = GedraConfigRow.extract(gedraService, data)
        if (store) sqlCxt.sqlDb.executeStatement(cxt, SqlTopicUtil.mkTableInsertStmt(sqlCxt, table), data)
        return row
    }

    /**
     * Rewrites the editable [latest] revision's entries in place at the same version, and returns it as it now
     * stands. A partial update of the one business column ([GC.data]); the audit pair is appended by the shared
     * builder and stamped by [SqlTopicUtil.prepForStdUpdate], its `updatedAt` strictly past the value read
     * under this lock so the config cache (#615) cannot miss the write.
     */
    private fun updateRevision(
        cxt: KdrCxt,
        sqlCxt: SqlCxt,
        table: KdrTable,
        latest: GedraConfigRow,
        namespace: String,
        newBySlot: Map<String, List<Map<String, Any?>>>,
        priorByKey: Map<String, Map<String, Any?>>,
        impliedDelete: Boolean,
        /** False for a dry run (issue #1434): the revision is built and returned as it would stand, and not stored. */
        store: Boolean = true,
    ): GedraConfigRow {
        // The config being written is authoritative on the namespace -- a prior row may predate it being stored.
        latest.namespace = namespace
        val stmt = SqlTopicUtil.mkPartialUpdateStmt(
            sqlCxt, table, "uGedraConfigData",
            "c:${GC.data} = :${GC.data}", "c:${GC.gedraId} = :${GC.gedraId}",
        )
        val bind = mutableMapOf<String, Any?>(GC.gedraId to latest.gedraId.fullId)
        // Take the canonical `now` from the stamp helper before building the entries, so the entries carry the
        // very instant the row's `updatedAt` column will -- strictly past the value read under this lock, so the
        // config cache (#615) cannot miss the write. The move the patch path makes.
        val now = SqlTopicUtil.prepForStdUpdate(cxt, table, bind, latest.updatedAt)
            ?: throw KdrException("${GCT.gedraConfig} must declare ${PF.updatedAt} for a config write to stamp it.")
        val entries = buildFinalEntries(cxt, latest.configId, newBySlot, priorByKey, now, impliedDelete, latest)
        // `storedData` merges the prior revision's unknown keys back in, keeping the forward-compatibility promise.
        bind[GC.data] = latest.storedData(entries)
        if (!store) {
            // As the read below would answer: the same revision, with the entries and the stamp the write would store.
            return GedraConfigRow(latest.gedraId, latest.client).also {
                it.enabled = latest.enabled
                it.entries = entries
                it.namespace = namespace
                it.extra = latest.extra
                it.createdAt = latest.createdAt
                it.updatedAt = now
            }
        }
        sqlCxt.sqlDb.executeStatement(cxt, stmt, bind)
        return readRowUnderLock(cxt, sqlCxt, table, latest.gedraId)
    }

    /**
     * The stored entry list for a revision: one stamped entry per slot the config carries, diffed against the
     * prior revision so an unchanged slot keeps its stored envelope whole (both halves) and a changed one moves
     * only its `updated` half at [now], plus -- when [impliedDelete] is off -- the prior slots the config no
     * longer mentions, carried forward untouched. Two entries of one slot sharing a key are refused rather than
     * silently collapsed, the config twin of the kernel `checkEntryKeys` every data write runs (the builder
     * keeps several slots as plain lists, so a doubled usage or cfact reaches here as two same-key entries).
     */
    private fun buildFinalEntries(
        cxt: KdrCxt,
        configId: GedraId,
        newBySlot: Map<String, List<Map<String, Any?>>>,
        priorByKey: Map<String, Map<String, Any?>>,
        now: Instant,
        impliedDelete: Boolean,
        latest: GedraConfigRow?,
    ): List<Map<String, Any?>> {
        val stampedByKey = LinkedHashMap<String, Map<String, Any?>>()
        for ((slot, rawEntries) in newBySlot) {
            // A slot this node does not read is never written from what a write carries -- a copy of a revision
            // carries it, and this node cannot key its entries -- but taken whole from the stored revision, below.
            if (slot !in slotPrimaryKeys) continue
            val pk = slotPrimaryKeys[slot].orEmpty()
            for (raw in rawEntries) {
                val key = entryKey(slot, pk.map { raw[it] })
                if (stampedByKey.containsKey(key)) {
                    throw KdrException.mkInput(
                        "Config '$configId' carries two '$slot' entries with the same key " +
                            "(${pk.joinToString(", ").ifEmpty { "single-instance" }}). A config slot holds one " +
                            "entry per key, so there would be no way to say afterward which was meant.",
                    )
                }
                val existing = priorByKey[key]
                stampedByKey[key] = if (entryDataUnchanged(existing, raw, nullIsAbsent = false)) {
                    existing!! // unchanged: keep the stored envelope, both halves
                } else {
                    mkStoredEntry(cxt, slot, raw, existing, now)
                }
            }
        }
        // Carry forward the prior revision's slots the new config no longer mentions, unless a write is
        // authoritative (implied delete) -- then a dropped slot really is dropped.
        //
        // **Except a slot this node does not read** (issue #1153), which no write of this node's can mean to
        // delete: it could not have carried it. Every write passes through the model, which keeps only the slots
        // it knows, so without this a node one release behind deletes a newer release's entries from every
        // configuration it edits. Such entries are carried as they are stored, whatever the write says.
        //
        // This protects the slot *after* this one. A node that predates the rule deletes `kdr:fileRefDef` itself
        // -- the slot whose arrival showed the hole -- so the release that adds file refs is finished on every
        // node before the first ref is stored. And an unread slot is one no write of this node's can remove: a
        // slot a later release retires stays in its rows until that release's own migration takes it out.
        val carried = when {
            latest == null -> emptyList()
            impliedDelete -> latest.entries.filter { it[GE.traitId].toOptStr()?.let { slot -> slot !in slotPrimaryKeys } == true }
            else -> latest.entries.filter { keyOfStored(it) !in stampedByKey.keys }
        }
        return stampedByKey.values.toList() + carried
    }

    /**
     * Whether [config]'s latest revision is published and already says exactly what [config] does (issue #1799): every
     * entry the config carries is stored unchanged, and the revision holds no entry the config does not carry. A write
     * of it would add a revision that changes nothing, which a provisioning run on every start can skip. Read without
     * the client's lock, so it answers for the moment it reads: a caller that then writes takes the lock as ever.
     */
    fun publishedAsIs(cxt: KdrCxt, config: GedraConfig): Boolean {
        val latest = readLatest(cxt, config.gedraId) ?: return false
        if (!latest.isPublished) return false
        val prior = keyStoredEntries(latest.entries)
        val seen = mutableSetOf<String>()
        for ((slot, rawEntries) in gedraConfigToEntries(config)) {
            val pk = slotPrimaryKeys[slot] ?: return false
            for (raw in rawEntries) {
                val key = entryKey(slot, pk.map { raw[it] })
                if (!seen.add(key) || !entryDataUnchanged(prior[key], raw, nullIsAbsent = false)) return false
            }
        }
        return prior.keys == seen
    }

    /** Folds stored entries into a map addressed by their slot key -- the diff source a write reads under lock. */
    private fun keyStoredEntries(entries: List<Map<String, Any?>>): Map<String, Map<String, Any?>> {
        val byKey = LinkedHashMap<String, Map<String, Any?>>()
        for (entry in entries) {
            byKey[keyOfStored(entry)] = entry
        }
        return byKey
    }

    /** The slot key of one **stored** entry -- its slot trait id plus that slot's primary-key values. */
    private fun keyOfStored(entry: Map<String, Any?>): String {
        val slot = entry[GE.traitId].toOptStr() ?: return ""
        val pk = slotPrimaryKeys[slot].orEmpty()
        return entryKey(slot, entryKeyValues(entry, slot, pk, stored = true))
    }

    @Suppress("ConstPropertyName")
    companion object {
        const val serviceName = "GedraConfigService"

        /** The transaction that writes a config revision. */
        const val tranWrite = "writeGedraConfig"

        /** The transaction that publishes a config revision. */
        const val tranPublish = "publishGedraConfig"

        /** The transaction that deletes an empty config (issue #1461). */
        const val tranDelete = "deleteGedraConfig"

        fun get(cxt: KdrCxt): GedraConfigService = cxt.instanceConfig.get(serviceName) as? GedraConfigService
            ?: throw KdrException("The $serviceName is not available on this node.")
    }
}

/**
 * What one [GedraConfigService.patchConfigs] call edits (issue #1352): a config each [edit] names, with the function
 * that turns its stored slots into the slots to write. Declared up front and run later, under the write lock.
 */
class ConfigPatches {
    internal val patches = mutableListOf<ConfigPatch>()

    /**
     * Edits the config [configId] names -- creating it when it has no revision, when [applyEdits] is handed no
     * slots. [restoring] and [staleness] are as [ConfigPatch]'s say.
     */
    fun edit(
        configId: GedraId,
        restoring: List<Map<String, Any?>> = emptyList(),
        staleness: (GedraConfigRow?) -> List<StaleEntry> = { emptyList() },
        applyEdits: (Map<String, List<Map<String, Any?>>>) -> Map<String, List<Map<String, Any?>>>,
    ) {
        patches.add(ConfigPatch(configId, restoring, staleness, applyEdits))
    }
}

/** One config's edit in a [ConfigPatches]. */
class ConfigPatch(
    val configId: GedraId,
    /**
     * File-ref entries this edit **puts back** (issue #1154): what the revision held when the call making it began,
     * restored by that call's own undo. A local ref among them may be written by a caller who could not name one
     * (`localFileRefProblem`) -- they are not naming a file, the call is taking back its own change. Only ever what
     * was read from the stored revision; never anything a request carried.
     */
    val restoring: List<Map<String, Any?>>,
    /**
     * The entries this edit addresses that have changed since its caller read them (issue #1434), judged against the
     * config's latest revision under the lock (null when it has none). Empty -- the default -- when the caller said
     * nothing of what it read.
     */
    val staleness: (GedraConfigRow?) -> List<StaleEntry>,
    val applyEdits: (Map<String, List<Map<String, Any?>>>) -> Map<String, List<Map<String, Any?>>>,
)

/**
 * An entry a patch edit addresses that has changed since its caller read it (issue #1434): in configuration [name],
 * slot [slot], the entry whose primary-key fields are [key]. The caller read it at [expected], or as absent when that
 * is null; it is now at [found], or gone when that is null.
 */
class StaleEntry(val name: String, val slot: String, val key: Map<String, Any?>, val expected: Instant?, val found: Instant?) {
    fun describe(): String {
        val what = when {
            expected == null -> "was added since"
            found == null -> "was removed since"
            else -> "was changed since"
        }
        val keyText = key.entries.joinToString(", ") { (k, v) -> "$k $v" }.ifEmpty { "its one entry" }
        return "configuration '$name', slot $slot, entry ($keyText) $what"
    }

    fun toMap(): Map<String, Any?> = buildMap {
        put(CFEP.name, name)
        put(CFEP.slot, slot)
        put(CFEP.key, key)
        expected?.let { put(CFEP.expectUpdatedAt, it) }
        if (expected == null) put(CFEP.expectNew, true)
        found?.let { put(CFEP.updatedAt, it) }
    }
}
