package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.app.DBGK
import com.dynamicruntime.common.context.DebugTagDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.context.timed
import com.dynamicruntime.common.counter.CounterService
import com.dynamicruntime.common.counter.CounterTokens
import com.dynamicruntime.common.counter.counterFieldsOf
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.filekind.DataFileFields
import com.dynamicruntime.common.gedra.workflow.ApprovalEdits
import com.dynamicruntime.common.gedra.workflow.StepAssignees
import com.dynamicruntime.common.gedra.workflow.TraitLocks
import com.dynamicruntime.common.gedra.workflow.TraitReadRules
import com.dynamicruntime.common.gedra.workflow.TraitWriteRules
import com.dynamicruntime.common.gedra.workflow.WorkflowPhases
import com.dynamicruntime.common.gedra.workflow.WorkflowRegistry
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.SchOpts
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.causedBy
import com.dynamicruntime.common.schema.childPath
import com.dynamicruntime.common.schema.coerceAndValidate
import com.dynamicruntime.common.schema.holdsGatedValue
import com.dynamicruntime.common.schema.isPathAtOrBelow
import com.dynamicruntime.common.schema.keepGatedFields
import com.dynamicruntime.common.schema.runWriteFunctions
import com.dynamicruntime.common.schema.SchWriteFault
import com.dynamicruntime.common.schema.validate
import com.dynamicruntime.common.schema.withDefaults
import com.dynamicruntime.common.schema.withoutCleared
import com.dynamicruntime.common.schema.awaitsWriteWithin
import com.dynamicruntime.common.sql.KdrTable
import com.dynamicruntime.common.sql.PF
import com.dynamicruntime.common.sql.SqlCxt
import com.dynamicruntime.common.sql.SqlScopeUtil
import com.dynamicruntime.common.sql.SqlStatement
import com.dynamicruntime.common.sql.SqlStmtUtil
import com.dynamicruntime.common.sql.SqlTopicService
import com.dynamicruntime.common.sql.SqlTopicTranProvider
import com.dynamicruntime.common.sql.SqlTopicUtil
import com.dynamicruntime.common.sql.cache.SqlTableCache
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.startup.ServiceInitializer
import com.dynamicruntime.common.user.ReadScopeRules
import com.dynamicruntime.common.user.ServicePrincipals
import com.dynamicruntime.common.util.fmt
import com.dynamicruntime.common.util.joinAsPhrase
import com.dynamicruntime.common.util.jsonEquals
import com.dynamicruntime.common.util.jsonEqualsInAnyOrder
import com.dynamicruntime.common.util.mkUniqueId
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptInstant
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr
import kotlin.time.Instant

/** The `_debug` tag the gedra listing answers to, and the `_meta` keys it writes under. */
@Suppress("ConstPropertyName")
object GDBG {
    /** `_debug` tag: report the scope the listing ran with. */
    val explainScope = DebugTagDef(
        "explainScope",
        "A forms listing reports the read scope it ran with and the statement that scope chose, under _meta.",
    )

    /**
     * `_debug` tag (issue #600): read gedra state from **SQL** rather than the states cache. Outside a
     * transaction the resident states cache is trusted completely, so a state read never queries; this tag
     * activates the otherwise-dormant SQL path, for diagnosing a suspected stale cache or confirming the two
     * agree. Fenced to a test / env-debug instance, as every `_debug` tag is.
     */
    val stateFromSql = DebugTagDef(
        "stateFromSql",
        "Reads a form's workflow state from the database, past the states cache.",
        DBGK.alter,
    )

    /**
     * `_debug` tag (issue #640): read gedra **data** from SQL rather than the resident `GedraDataCache` -- the
     * companion of `stateFromSql` for the data cache. Outside a transaction that cache is trusted completely (a
     * by-id miss is a definitive "no such gedra", not a reason to query), so this tag activates the
     * otherwise-dormant SQL read `queryGedra` would take, and diverts a cacheable `listGedras` to SQL too, for
     * diagnosing a suspected stale cache or confirming the two agree. Fenced to a test / env-debug instance, as
     * every `_debug` tag is.
     */
    val dataFromSql = DebugTagDef(
        "dataFromSql",
        "Reads forms from the database, past the data cache, by id and in listings.",
        DBGK.alter,
    )

    /** `_meta` key the tag writes under. */
    const val scopeExplained = "scopeExplained"

    /** Under [scopeExplained]: the scope, spelled out. */
    const val scope = "scope"

    /** Under [scopeExplained]: the scope's shape, which is what chose the statement. */
    const val shapeKey = "shapeKey"

    /** Under [scopeExplained]: the prepared statement that ran. */
    const val statement = "statement"

    /** Under [scopeExplained]: rows the query matched, before `limit` capped them. */
    const val rowsMatched = "rowsMatched"
}

/**
 * Storage for gedra **data**: creating one, reading one, listing the ones a caller may see (issue #310),
 * deleting one (#326), and patching several (#337).
 *
 * It holds no state of its own -- the identity space it works in belongs to [GedraService], which the config
 * service will share. Registered by the `common` component; found via [get].
 *
 * ### What is not here yet
 *
 * **Enforcing admin-only and process-only entries.** The patch is supposed to refuse an edit naming one, and
 * cannot: those are directives on the trait wrapper, which does not exist, so there is nowhere for a trait to
 * declare itself either. Said here rather than left as a silence, because a patch that looks as though it
 * honors them and does not is worse than one that plainly cannot yet. (Locked entries are enforced: a workflow
 * declares its trait locks, and `TraitLockGuard` refuses a write to a trait locked for the writer, issue #857.)
 *
 * **Dry runs, and all-or-nothing across gedras.** See "Changing a gedra: the patch" in
 * `docs/design/gedra/entry.md`, and the batch-editing entry in `docs/development/deferred-work.md`.
 *
 * ### Keyed traits (issue #487)
 *
 * A gedra holds at most one entry per trait, **unless** its data type declares a `g-primaryKey` -- then one per
 * distinct value of that key ([checkEntryKeys]). A keyed entry is addressed by `(traitId, data[<keyField>])`,
 * which an edit carries in its own data, so the same rule names an entry to add, merge, replace, or delete.
 */
@Suppress("DuplicatedCode")
class GedraDataService : ServiceInitializer {
    override val serviceName: String = GedraDataService.serviceName

    private lateinit var gedraService: GedraService

    /**
     * The in-memory `GedraData` cache, or null when the table-cache service is absent or caching is switched off
     * (see [GedraDataCache]).
     * Outside a transaction it is trusted completely -- a by-id [queryGedra] treats a miss as a definitive
     * absence rather than querying (issue #640); SQL is reached only when it is absent, when a listing scope has
     * no client key to look a row up by, or when `_debug=dataFromSql` forces it. Its absence costs queries and
     * nothing else.
     */
    var dataCache: SqlTableCache<Map<String, Any?>>? = null

    /**
     * The in-memory `GedraDataStates` cache (issue #598), or null when the table-cache service is absent or caching is off (see
     * [GedraStatesCache]). Consulted first by [readState] and, like [dataCache], only ever saves a round trip.
     */
    var statesCache: SqlTableCache<CachedStateRow>? = null

    override fun checkInit(cxt: KdrCxt) {
        gedraService = GedraService.get(cxt)
        // Registered during this pass so the cache service's own checkReady -- which runs after every
        // service's checkInit -- performs the initial load at startup rather than in a request.
        dataCache = GedraDataCache.register(cxt)
        statesCache = GedraStatesCache.register(cxt)
    }

    /**
     * Serves a by-id lookup from [dataCache], or null. Since the cache holds every row, [queryGedra] trusts that
     * null as a definitive absence (issue #640) rather than re-asking SQL -- it queries only when there is no
     * cache, or when `_debug=dataFromSql` forces it. Null means one of: no cache, no row held, or the scope
     * refuses the row.
     *
     * The scope is applied **per row** by [admitsRow], the way `UserService.queryAdministrableUser` already
     * does it, not by composing a predicate: composing one would be a second implementation of what
     * `SqlScopeUtil` exists to be the only copy of. A row the scope refuses returns null -- the cached path has
     * no way to *widen* an answer, only to refuse one exactly as the SQL `where` would. The refusal is tested on
     * the raw row *before* extracting it, so a denied probe does not pay for an extraction it will throw away.
     */
    private fun cachedGedra(cxt: KdrCxt, fullId: String, scope: ReadScope): GedraDataRow? {
        val cache = dataCache ?: return null
        cache.checkRefresh(cxt)
        val row = cache.snapshot.get(cache.idOf(fullId)) ?: return null
        if (!admitsRow(scope, row.value)) return null
        return GedraDataRow.extract(gedraService, row.value)
    }

    /** Whether [scope] admits [row] (issue #1838): [admitsRow]'s test, on a row already extracted. */
    fun admitsGedra(scope: ReadScope, row: GedraDataRow): Boolean =
        admitsRow(scope, mapOf(PF.client to row.client, PF.org to row.org, PF.userId to row.userId))

    /**
     * Whether a stored gedra [row] is admitted by [scope] -- the exact set `SqlScopeUtil.scopeConditions`
     * composes into the SQL `where`, applied to one row in memory. The by-id read and the listing both go
     * through this, so a cache can no more widen a listing than a lookup, and the two cannot come to disagree
     * about what a scope means -- the same guarantee the shared `scopeConditions` gives the SQL side.
     *
     * It reads the protocol columns exactly as [GedraDataRow.extract] does (`client`/`userId` coerced, an
     * empty `org` normalized to null), so testing the raw row here and the extracted row there is the same
     * test -- which is what lets the by-id path move its check ahead of the extraction.
     *
     * Theme: #RDSCP.
     */
    private fun admitsRow(scope: ReadScope, row: Map<String, Any?>): Boolean {
        if (scope.client != null && row[PF.client].toOptStr() != scope.client) return false
        if (!scope.admitsOrg(row[PF.org].toOptStr()?.ifEmpty { null })) return false
        if (scope.userId != null && row[PF.userId].toOptLong() != scope.userId) return false
        return true
    }

    /**
     * The order [listGedras] returns, made to match its SQL `order by c:updatedAt desc, c:gedraId desc`: most
     * recently written first (issue #562), with the id breaking a tie so the order is *total* (the id's base is
     * the project's time-sortable unique id). It has to be total, or two gedras written in the same millisecond
     * would page in whatever order each side happened to produce, and the cache would disagree with SQL only
     * sometimes.
     *
     * `updatedAt` rather than `createdAt`: a list of documents is read to find the one somebody just worked on,
     * and an edit to an old document should bring it to the top. This is the listing's *default* order; the
     * search will one day take a sort of its own, and this is what it falls back to.
     *
     * A null `updatedAt` sorts **last**, but only defensively: `SqlTopicUtil.prepDates` stamps it on every
     * insert (and every write bumps it), so a stored gedra never has one, which is also why it does not matter
     * that a database's own null ordering under `desc` (H2 and PostgreSQL differ) is not reproduced here -- the
     * case never arises on real rows, so the two cannot be seen to differ.
     */
    private val gedraListOrder: Comparator<Map<String, Any?>> =
        compareByDescending<Map<String, Any?>> { it[PF.updatedAt].toOptInstant() ?: Instant.DISTANT_PAST }
            .thenByDescending { it[GD.gedraId].toOptStr() ?: "" }

    internal fun gedraDataTable(cxt: KdrCxt): KdrTable = cxt.getGlobalSchema().tables[GDT.gedraData]
        ?: throw KdrException("${GDT.gedraData} table is not registered in the schema store.")

    internal fun gedraStatesTable(cxt: KdrCxt): KdrTable = cxt.getGlobalSchema().tables[GDT.gedraDataStates]
        ?: throw KdrException("${GDT.gedraDataStates} table is not registered in the schema store.")

    /**
     * Writes a gedra's **state** entries into the companion [GDT.gedraDataStates] table (issue #596), under the
     * **same `GedraDataTran` lock** its data is written under -- so a later create or import can commit data and2
     * state in one transaction. An upsert: the first write inserts the state row, a later one replaces its
     * entries and advances `updatedAt` (strictly past, so the state cache -- issue #598 -- will see the change,
     * the same reason the patch path uses [SqlTopicUtil.nextUpdatedAt]).
     *
     * Each entry must name a **known** state trait that applies to the gedra's kind ([checkStateTraits]); the set
     * is then **keyed and validated against the global state union** (issue #597) -- the same trait-modeled path a
     * data write takes, so a state entry is a real trait instance rather than a raw map. State is global
     * (decision 3), so it validates against the **global** store whatever [cxt]'s client is. An entry whose
     * address matches one already stored **keeps that entry's identity** -- its `entryId` and its `created` half
     * survive the rewrite, only the `updated` half moves, exactly as the patch path preserves an edited entry.
     * Ownership and audit on the row are stamped from [cxt], exactly as [insertStoredGedra] does, so a state row
     * scopes to the same owner as its gedra; [cxt] is therefore expected to be bound to that owner, as the create
     * and patch paths bind it. Returns the entries as stored (the envelope stamped on).
     */
    fun writeState(cxt: KdrCxt, gedraId: GedraId, entries: List<Map<String, Any?>>): List<Map<String, Any?>> {
        val kind = gedraId.dataType
            ?: throw KdrException.mkInput("'$gedraId' is not a data gedra, so it carries no state.")
        // The declared state traits, read once (state is global, so this is client-independent). Their keys -- each
        // entry type's data `g-primaryKey`, as global compiles it -- drive how the entries are addressed.
        val stateTraits = SchemaService.get(cxt).gedraStateTraits().associateBy { it.traitId }
        val stateTypes = SchemaService.get(cxt).storeFor(null).types
        val pkOf: (String) -> List<String> = { traitId -> traitKeyOf(stateTraits[traitId]?.let { stateTypes[it.typeName] }) }
        // Fail fast, before the lock: every entry names a known state trait that applies to this kind, and no two
        // share an address. Shape validation waits until the entries are stamped, under the lock.
        checkStateTraits(kind, entries, stateTraits)
        checkEntryKeys(entries, pkOf)

        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraDataTopic)
        val table = gedraStatesTable(cxt)
        val now = cxt.instanceNow()
        var stored: List<Map<String, Any?>> = emptyList()
        SqlTopicTranProvider.executeTopicTran(sqlCxt, tranStateWrite, null, mapOf(GD.gedraId to gedraId.fullId)) {
            val existing = readStateRowUnderLock(cxt, sqlCxt, table, gedraId)
            // Preserve each entry's envelope -- its `entryId` and its `created` half -- from the same-key entry
            // already stored, moving only the `updated` half, exactly as the patch path does. So a rewrite that
            // re-sends an unchanged entry (an `externalId` captured once, say) keeps its identity and capture
            // time rather than being re-minted. Read under the lock so the preservation source is current.
            val existingByKey = keyEntries(existing?.get(GD.data).toJsonMapOrEmpty()[GD.entries].toJsonListOfMaps(), pkOf)
            stored = entries.map { entry ->
                val traitId = entry[GE.traitId].toOptStr()!! // present and known: checkStateTraits guaranteed it
                val key = entryKey(traitId, entryKeyValues(entry, traitId, pkOf(traitId)))
                mkStoredEntry(cxt, traitId, entry[GE.data].toJsonMapOrEmpty(), existingByKey[key], now)
            }
            // Now that the envelope is stamped (its fields are `required`), validate each entry's shape against
            // the state union -- a non-conforming entry rejects the whole write, with nothing stored.
            validateEntryShapes(stateUnion(cxt), stored) {
                "These state entries do not conform to their traits: " +
                    it.joinToString("; ") { f -> "${f.path}: ${f.message}" }
            }
            val dataMap = linkedMapOf<String, Any?>(GD.entries to stored)
            if (existing == null) {
                val row = mutableMapOf<String, Any?>(GD.gedraId to gedraId.fullId, GD.data to dataMap)
                // Ownership (client/userId/org) is stamped from [cxt] -- which the write paths bind to the
                // gedra's owner before the state write (a transaction-scoped context, issue #687), so a state row
                // belongs to its gedra's owner rather than to whoever triggered the write.
                SqlTopicUtil.prepForStdExecute(cxt, table, row)
                sqlCxt.sqlDb.executeStatement(cxt, SqlTopicUtil.mkTableInsertStmt(sqlCxt, table), row)
            } else {
                // A partial update of the one business column, `data`. The audit pair is appended to the SET by
                // the shared builder and filled by `prepForStdUpdate` -- so this path names no protocol field,
                // and a new one would reach it without an edit. `updatedAt` advances strictly past the value
                // read under this lock, the same reason the patch path does (see SqlTopicUtil.nextUpdatedAt).
                val stmt = SqlTopicUtil.mkPartialUpdateStmt(
                    sqlCxt, table, "uGedraState",
                    "c:${GD.data} = :${GD.data}", "c:${GD.gedraId} = :${GD.gedraId}",
                )
                val bind = mutableMapOf<String, Any?>(GD.gedraId to gedraId.fullId, GD.data to dataMap)
                SqlTopicUtil.prepForStdUpdate(cxt, table, bind, existing)
                sqlCxt.sqlDb.executeStatement(cxt, stmt, bind)
            }
        }
        return stored
    }

    /**
     * The single global **state** entry union (issue #597), resolved from the **global** store -- state is one
     * union across every gedra kind, and has no per-client variant (decision 3), so unlike [clientUnion] this
     * never reads a client store and takes no kind. Null on a node whose schema has no state union.
     */
    private fun stateUnion(cxt: KdrCxt) =
        SchemaService.get(cxt).storeFor(null).types["${GCFG.globalNamespace}.${GU.stateUnionName}"]

    /**
     * Refuses state entries a write must not carry (issue #597) -- the state analogue of [checkTraitsSupported]:
     * an entry naming no state trait, or one this node does not declare, or one whose `appliesTo` does not name
     * [kind]. Unlike a data write there is no `allowAdditionalTraits` escape hatch, because state is global and
     * component-authored: an unknown state trait id is a caller mistake, not a client extension, so it is
     * refused rather than stored on the union's open default branch (which exists to tolerate an unknown trait
     * on a *read*, not to wave one through on a write). [stateTraits] is the declared set, keyed by trait id.
     */
    private fun checkStateTraits(kind: GedraDataType, entries: List<Map<String, Any?>>, stateTraits: Map<String, GedraTrait>) {
        for (entry in entries) {
            val traitId = entry[GE.traitId].toOptStr()
                ?: throw KdrException.mkInput("A state entry names no '${GE.traitId}'.")
            val trait = stateTraits[traitId]
                ?: throw KdrException.mkInput(
                    "'$traitId' is not a known state trait. State traits are declared globally by components, so " +
                        "a write cannot introduce one -- check for a misspelling.",
                )
            if (kind !in trait.appliesTo) {
                throw KdrException.mkInput(
                    "The state trait '$traitId' does not apply to a ${kind.name} gedra; it applies to " +
                        trait.appliesTo.joinToString(", ") { it.name } + ".",
                )
            }
        }
    }

    /**
     * Validates each of [entries] against [union] (skipped when the node has none), throwing the message
     * [describe] builds from the failures. The shared shape check of the data ([checkStoredEntries]) and state
     * ([writeState]) write paths; [checkEntryKeys] stays each caller's own, since the two key at different points.
     */
    private fun validateEntryShapes(
        union: SchType?,
        entries: List<Map<String, Any?>>,
        describe: (List<SchFailure>) -> String,
    ) {
        union ?: return
        val failures = entries.flatMap { validate(union, it) }
        if (failures.isNotEmpty()) {
            throw KdrException.mkInput(describe(failures))
        }
    }

    /** The state row as it stands inside the transaction, or null if none has been written for this gedra yet. */
    private fun readStateRowUnderLock(cxt: KdrCxt, sqlCxt: SqlCxt, table: KdrTable, gedraId: GedraId): Map<String, Any?>? =
        sqlCxt.sqlDb.queryOneEnabled(cxt, SqlTopicUtil.mkTableSelectStmt(sqlCxt, table), mapOf(GD.gedraId to gedraId.fullId))

    /**
     * Serves a gedra's state entries from the resident [statesCache], or null when the cache is absent, holds no
     * row for the gedra, or the [scope] refuses the row -- which [readStates] reads as **empty state** (the
     * states cache is whole, so a miss is a definitive absence, not a reason to query). The state twin of
     * [cachedGedra] on the read half: [scope] is applied **per row** by [admitsRow], the state row carrying the
     * same ownership columns as a data row, so a caller can no more widen a state read than a data read.
     */
    private fun cachedState(cxt: KdrCxt, gedraId: GedraId, scope: ReadScope): List<Map<String, Any?>>? =
        cachedStateRow(cxt, gedraId, scope)?.let { GedraStatesCache.stateEntriesOf(it.row) }

    /** [cachedState]'s cached row whole, with what the cache pulled out of it as it loaded ([CachedStateRow]). */
    private fun cachedStateRow(cxt: KdrCxt, gedraId: GedraId, scope: ReadScope): CachedStateRow? {
        val cache = statesCache ?: return null
        cache.checkRefresh(cxt)
        val row = cache.snapshot.get(cache.idOf(gedraId.fullId)) ?: return null
        return row.value.takeIf { admitsRow(scope, it.row) }
    }

    /**
     * How many steps still waiting are assigned to each user of [client] (issue #2050), across its forms, by user id; a
     * user with none is absent. Counted by brute force over the resident [statesCache]'s rows of the client, from what
     * the cache pulled out of each as it loaded ([StepAssignees]), so no query is made: what `assignUser` balances its
     * choice by. Inside a write's transaction the count is the cache's, so it does not see that write's own state yet,
     * nor any write not yet committed: forms routed at the same moment, or in a quick burst (a script, an import), are
     * counted alike and may all go to the same user. That is close enough for spreading work over a day, and a burst
     * evens out as the cache catches up. Empty when there is no cache.
     */
    fun openAssignedSteps(cxt: KdrCxt, client: String): Map<Long, Int> {
        val cache = statesCache ?: return emptyMap()
        cache.checkRefresh(cxt)
        val out = HashMap<Long, Int>()
        for (row in GedraStatesCache.rowsForClient(cache, client)) {
            for (id in row.value.assignees.ids) out[id] = (out[id] ?: 0) + 1
        }
        return out
    }

    /**
     * Reads a gedra's state entries (issue #596), **scope-checked exactly as [queryGedra] reads a data row** --
     * the scope half is composed by [SqlScopeUtil], so this and a listing cannot disagree, and a row the [scope]
     * refuses returns empty rather than throwing. Served from the resident [statesCache] (issue #598). Returns
     * the state entries, or empty when the gedra has no state row. A convenience over [readStates] for one gedra.
     */
    fun readState(cxt: KdrCxt, gedraId: GedraId, scope: ReadScope): List<Map<String, Any?>> =
        readStates(cxt, listOf(gedraId), scope)[gedraId.fullId] ?: emptyList()

    /**
     * [readStates] as a caller is shown them (issue #1354): each gedra's state with the per-workflow entries of any
     * workflow that is not live left out ([WorkflowPhases.shownStates]) -- one deleted from its client's configuration,
     * or past its lifetime. The read every caller-facing answer of stored state goes through, so the rule holds by
     * construction rather than by each endpoint remembering it; [includeRetired] reads them as stored (issue #1366,
     * which names the workflows left out with [WorkflowPhases.retiredWorkflows]) but for the entries of a live workflow
     * the caller does not see (issue #1384, [WorkflowPhases.statesWithRetired]). Each gedra is judged against its own
     * client's workflows, so a listing across clients is shown each row's own.
     */
    fun readShownStates(
        cxt: KdrCxt,
        rows: List<GedraDataRow>,
        scope: ReadScope,
        includeRetired: Boolean = false,
    ): Map<String, List<Map<String, Any?>>> {
        val raw = readStates(cxt, rows.map { it.gedraId }, scope)
        val registries = HashMap<String, WorkflowRegistry>()
        return rows.associate { row ->
            val id = row.gedraId
            val registry = registries.getOrPut(id.client) { WorkflowService.get(cxt).forClient(id.client) }
            val states = raw[id.fullId].orEmpty()
            id.fullId to if (includeRetired) {
                WorkflowPhases.statesWithRetired(cxt, registry, states)
            } else {
                // By the form's stored type (issue #1905), which the row holds.
                WorkflowPhases.shownStates(cxt, registry, states, row.entries)
            }
        }
    }

    /** [readShownStates] for one gedra. */
    fun readShownState(cxt: KdrCxt, row: GedraDataRow, scope: ReadScope, includeRetired: Boolean = false): List<Map<String, Any?>> =
        readShownStates(cxt, listOf(row), scope, includeRetired)[row.gedraId.fullId] ?: emptyList()

    /**
     * The state entries of several gedras at once (issue #600), keyed by `gedraId.fullId` -- what the forms
     * listing's `withStates` reads over a page. Every requested id gets an entry, empty when it has no state.
     *
     * **Outside a transaction the resident states cache is trusted completely** -- the general rule for the
     * whole-table caches: a miss is a definitive "no state", not a reason to query, because the cache holds
     * every state row (issue #598). Reading through the cache per id (the same [cachedState] a single read uses,
     * so a batch can no more widen a scope than a single read) is the whole of it. SQL is reached only when
     * there is **no cache to trust** (the disable/edge case) or when
     * `_debug=stateFromSql` ([GDBG.stateFromSql]) forces it for diagnosis; that path reads each id under one
     * shared session. State read inside a write's transaction does not come here -- it goes straight to SQL
     * ([readStateRowUnderLock]), since mid-transaction the cache is not the source of truth.
     */
    fun readStates(cxt: KdrCxt, gedraIds: List<GedraId>, scope: ReadScope): Map<String, List<Map<String, Any?>>> {
        if (gedraIds.isEmpty()) return emptyMap()
        val cache = statesCache
        if (cache != null && !cxt.hasDebugDiagnostic(GDBG.stateFromSql)) {
            return gedraIds.associate { it.fullId to (cachedState(cxt, it, scope) ?: emptyList()) }
        }
        return readStatesFromSql(cxt, gedraIds, scope)
    }

    /**
     * Reads each of [gedraIds]' state from SQL under **one shared session**, scope-checked by [SqlScopeUtil].
     * The dormant path [readStates] takes only when there is no cache to trust or `_debug=stateFromSql` forces
     * it. The scope conditions and binds are the same for every id, so the statement is built once and only
     * `gedraId` varies. Every id gets an entry, empty when it has no state row.
     */
    private fun readStatesFromSql(cxt: KdrCxt, gedraIds: List<GedraId>, scope: ReadScope): Map<String, List<Map<String, Any?>>> {
        val out = LinkedHashMap<String, List<Map<String, Any?>>>()
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraDataTopic)
        val table = gedraStatesTable(cxt)
        val scopeData = mutableMapOf<String, Any?>()
        val conditions = mutableListOf("c:${GD.gedraId} = :${GD.gedraId}")
        conditions.addAll(SqlScopeUtil.scopeConditions(scope, table, scopeData))
        val stmt = SqlStmtUtil.prepareSql(
            sqlCxt, "qGedraStateById${scope.shapeKey}", table.columns,
            "select * from t:${GDT.gedraDataStates} where ${conditions.joinToString(" and ")}",
        )
        sqlCxt.sqlDb.withSession(cxt) {
            for (gedraId in gedraIds) {
                val row = sqlCxt.sqlDb.queryOneEnabled(cxt, stmt, scopeData + mapOf(GD.gedraId to gedraId.fullId))
                out[gedraId.fullId] = row?.get(GD.data).toJsonMapOrEmpty()[GD.entries].toJsonListOfMaps()
            }
        }
        return out
    }

    /**
     * The scoped single-gedra update statement every write path here shares: `update GedraData set
     * [businessSetSql], <the update-protocol stamps> where gedraId = :gedraId and enabled = true and <the
     * scope's own conditions>` -- named `<stmtNamePrefix><shapeKey>`, since the scope's shape changes the SQL
     * and statements are cached by name.
     *
     * The caller passes only its **business** assignments; the audit pair is appended by
     * [SqlTopicUtil.mkPartialUpdateStmt] from the shared `updateStampColumns`, and filled by
     * [SqlTopicUtil.prepForStdUpdate], so a caller here names no protocol field and a new one reaches every
     * write path without an edit.
     *
     * One builder rather than a copy per caller because the where clause **is the write-side authorization**:
     * the patch and the delete must always agree on what "a row this caller may write" means, and a scope
     * dimension added here reaches both at once. [bind] receives the scope's bind values; the caller adds its own.
     */
    internal fun mkScopedGedraUpdate(
        sqlCxt: SqlCxt,
        table: KdrTable,
        scope: ReadScope,
        stmtNamePrefix: String,
        businessSetSql: String,
        bind: MutableMap<String, Any?>,
    ): SqlStatement {
        val conditions = mutableListOf(
            "c:${GD.gedraId} = :${GD.gedraId}",
            "c:${PF.enabled} = true",
        )
        conditions.addAll(SqlScopeUtil.scopeConditions(scope, table, bind))
        return SqlTopicUtil.mkPartialUpdateStmt(
            sqlCxt, table, "$stmtNamePrefix${scope.shapeKey}",
            businessSetSql, conditions.joinToString(" and "),
        )
    }

    /**
     * Runs every registered [GedraCreateCheck] whose feature is on for the owner's client over a gedra about to be created
     * from [stored] (issue #2114). A refusal throws, and the caller writes nothing.
     */
    fun runCreateChecks(
        cxt: KdrCxt,
        kind: GedraDataType,
        stored: List<Map<String, Any?>>,
        creationWorkflowId: com.dynamicruntime.common.gedra.workflow.WfRef?,
        imported: Boolean,
        earlierInImport: List<List<Map<String, Any?>>> = emptyList(),
    ) {
        val checks = SchemaService.get(cxt).createChecks().filter { gedraFeatureEnabled(cxt, cxt.client, it.featureName) }
        if (checks.isEmpty()) return
        val creation = GedraCreation(cxt.client, cxt.userId, kind, stored, creationWorkflowId, imported, earlierInImport)
        checks.forEach { it.check(cxt, creation) }
    }

    /**
     * The order a patch applies kinds in (issue #337): declaration order, which is arbitrary but **fixed**. What
     * matters is that the server chooses it, so a caller cannot reorder the phases by reordering their request.
     *
     * `wfData` used to be hoisted first, because the #381 workflow recorded "has this already been done?" there
     * and had to see a submit before the forms it governed. That machine was retired (issue #533) and nothing
     * now reads a `wfData` gedra during a patch, so the hoist went with it; the replacement design (issue #532)
     * keeps workflow state in a companion table rather than in a gedra's entries.
     */
    private val kindApplyOrder: List<GedraDataType> = GedraDataType.entries

    /**
     * Creates a gedra of [kind] owned by the calling context, with the entries [sent], and returns it as stored.
     *
     * The two tiers are written inside one topic transaction: the root row is what the lock is taken on, and
     * the content row is inserted under it. The root never exists beforehand -- the id was minted a line
     * earlier -- so the first lock attempt always fails and the insert-then-retry path in `SqlTranUtil` is the
     * ordinary case here rather than the exception. That is the shape the layer was built for.
     *
     * Entries arrive carrying a `traitId` and their own `data`, already validated against the manufactured
     * union by the endpoint that took them. What is added here is the stored envelope: an id, a source, and
     * the timestamps. A caller supplies none of it, which is what `g-derived` on those fields says.
     */
    fun createGedra(
        cxt: KdrCxt,
        kind: GedraDataType,
        sent: List<Map<String, Any?>>,
        allowAdditionalTraits: Boolean = false,
        /**
         * The creation workflow that made this gedra, when one did (issue #535): stamped once under
         * [GD.creationWorkflowId], never rewritten. Configuration lineage, not a trait -- see [GedraDataRow].
         */
        creationWorkflowId: com.dynamicruntime.common.gedra.workflow.WfRef? = null,
        /**
         * The caller's own check on the entries as they will be stored, their computed values in them (issue #2111); see
         * [GedraPatchTarget.checkWritten]. Run before a counter gives any id, so a refusal uses up none.
         */
        checkWritten: ((entries: List<Map<String, Any?>>) -> Unit)? = null,
    ): GedraDataRow {
        ServicePrincipals.refuseWrite(cxt, "create a form") // a principal only reads (issue #2033)
        requireEntryKind(kind)
        // Its steps are timed (issue #1990), under a request's timer when it has one.
        // Each entry as its trait's type takes it (issue #2113), with the defaults it leaves out (issue #2087), before anything
        // reads it: its key may be one, and a save-time function is to see what will be stored.
        val entries = cxt.timed("create.coerce") { coerceEntries(cxt, kind, sent) }
        // At most one entry per trait -- or per primary-key value, for a keyed trait (issue #487) -- refused
        // before anything is minted (issue #337). This was not checked when create was written, so a caller
        // could store two entries nothing could address, which is how the patch, and the form, address them. An entry
        // keyed by a field a counter is to fill (issue #1852) has no key yet; it is judged with the rest once it has.
        cxt.timed("create.checkEntries") {
            checkEntryKeys(entries - keyedByEmptyCounter(cxt, kind, entries), pkFieldsOf(cxt, kind))
            checkTraitsSupported(cxt, kind, entries.mapNotNull { it[GE.traitId].toOptStr() }, allowAdditionalTraits)
            // A trait whose write rule a new form cannot meet (issue #2065): no guard runs on a create, so it is asked here.
            TraitWriteRules.requireAtCreation(cxt, cxt.client, entries)
            // And one its maker may not read (issue #2077).
            TraitReadRules.requireAtCreation(cxt, cxt.client, entries)
        }
        // Trait save-time functions (issue #728): calculate or validate each entry's data before anything is
        // minted or locked. A validation throws a 400 from here; a calculation's output is what gets stamped and
        // stored below. `cxt` is bound to the gedra's owner (the create binds it), so its client is the gedra's.
        // Then the caller's `g-visibleWhen` gates (issue #830), on the prepared data as every write path judges it: a
        // new entry has no stored value to keep, so any value but the default in a field whose gate they fail is
        // refused, before anything is minted.
        val gate = cxt.timed("create.gate") { gatedWrite(cxt, kind) }
        // Then the defaults again (issue #2122): the gate leaves out that of a field it hides, and it is stored all the same.
        val defaults = defaultsOf(cxt, kind)
        // Then the trait's `g-onWrite` functions (issue #1501), on the data as it will be stored, as on every write.
        val onWrite = cxt.timed("create.writeFunctions") { writeFunctionsOf(cxt, kind) }
        // And its lists of who wrote it (`g-writers`, issue #1937): on a new entry, the person creating it.
        val writers = writersOf(cxt, kind)
        // The computed values that could not be stored (issue #2176), by the entry's place, for the check to refuse.
        val faults = HashMap<Int, List<SchWriteFault>>()
        val prepared = cxt.timed("create.prepare") {
            entries.mapIndexed { i, entry ->
                val traitId = entry[GE.traitId].toOptStr() ?: return@mapIndexed entry
                val data = prepForSaveData(cxt, kind, traitId, entryDataOf(entry, traitId), cxt.client)
                val gated = defaults(traitId, gate.write(traitId, null, data))
                val written = onWrite(traitId, gated, null)
                faults[i] = written.faults
                entry + (GE.data to writers(traitId, null, written.data))
            }
        }
        // Interned as it is minted, so every later reader of this gedra shares one instance. The cache does
        // not yet hold every extant id, so this buys identity and cheap keys and not existence -- see
        // GedraService.gedraIds.
        cxt.timed("create.intern") { gedraService.intern(cxt.mkGedraId(kind, cxt.client, GedraIdContext.ui)) }
        val now = cxt.instanceNow()
        val stored = prepared.map {
            it.asStoredEntry(
                // Long, and deliberately: a per-gedra counter would be shorter and would bring a high-water
                // mark to maintain so that a deleted entry's number is never handed out again. This carries
                // its own creation time and never repeats.
                entryId = cxt.mkUniqueId(),
                // A direct call to an endpoint means a person is accountable for the value.
                source = GSRC.user,
                createdAt = now,
                // The actor rather than the owner (issue #325). They are the same person here -- a "create"
                // makes the caller the owner -- and are not once an administrator edits somebody else's
                // document, which is the case the field exists for.
                createdBy = cxt.userProfile.userId,
            )
        }

        // Against the schema of the client this is being stored **in** (issue #379), which the patch path
        // already did and this one did not -- so a client's narrowing reached an edit and not a creation, and
        // the same payload was kept or refused depending on which call made it.
        //
        // After the envelope is built, not before: what is checked is the entry as it will be stored, and the
        // union requires the fields `asStoredEntry` adds.
        //
        // A counter's field an entry leaves out is given its id by the server (issue #1852), issued only once nothing
        // before the write can refuse the create, so a refused one uses up no id: the check first, excusing the fields
        // the server fills, then the plan's room for the form and the components' create checks (issue #2114), which so see
        // such a field still empty. Then the ids, the `g-onWrite` functions again over the
        // data that now holds them (a value computed from an id), and the whole check on what will be stored. The
        // write's claim hook takes the tokens as it takes a page's. A save-time function has run by then, so it sees an
        // id only when the caller sent it.
        val slots = cxt.timed("create.counterSlots") { leftOutCounterSlots(cxt, kind, stored, gate) }
        if (slots.isEmpty()) {
            cxt.timed("create.check") {
                checkStoredEntries(cxt, kind, stored, faults = faults)
                checkWritten?.invoke(stored)
            }
            return cxt.timed("create.insert") { insertStoredGedra(cxt, kind, stored, creationWorkflowId) }
        }
        cxt.timed("create.check") {
            val excused = slots.map { it.entryIndex to childPath(GE.data, it.field) }.toSet()
            checkStoredEntries(cxt, kind, stored, excused = excused, faults = faults)
            checkWritten?.invoke(stored)
        }
        if (kind == GedraDataType.formDoc) cxt.timed("create.planLimit") { PlanLimits.requireRoomForForm(cxt, cxt.client) }
        cxt.timed("create.checks") { runCreateChecks(cxt, kind, stored, creationWorkflowId, imported = false) }
        val given = slots.map { it.entryIndex }.toSet()
        val filled = cxt.timed("create.counterIds") { fillCounterIds(cxt, stored, slots) }.mapIndexed { i, entry ->
            if (i !in given) return@mapIndexed entry
            val written = onWrite(entry[GE.traitId].toOptStr().orEmpty(), entry[GE.data].toJsonMapOrEmpty(), null)
            faults[i] = written.faults
            entry + (GE.data to written.data)
        }
        cxt.timed("create.check") {
            checkStoredEntries(cxt, kind, filled, faults = faults)
            checkWritten?.invoke(filled)
        }
        return cxt.timed("create.insert") { insertStoredGedra(cxt, kind, filled, creationWorkflowId, checked = true) }
    }

    /** A counter's field an entry of a create leaves out (issue #1852): which entry, which field, and which counter. */
    private class CounterSlot(val entryIndex: Int, val field: String, val counterId: String)

    /**
     * The counter fields [entries] of a create leave out -- no value, or a blank one -- in the order they appear, for the
     * server to fill. Not one the form is not to hold: a field the type's condition forbids for these answers, or one
     * whose `g-visibleWhen` the caller fails ([gate]). And not one whose counter issues no ids, because it is disabled or
     * the client does not have it: the field stays empty, and the check refuses a form that requires it.
     */
    private fun leftOutCounterSlots(
        cxt: KdrCxt,
        kind: GedraDataType,
        entries: List<Map<String, Any?>>,
        gate: GatedWrite,
    ): List<CounterSlot> {
        val union = clientUnion(cxt, kind) ?: return emptyList()
        val counters = CounterService.getOrNull(cxt) ?: return emptyList()
        return entries.flatMapIndexed { i, entry ->
            val type = entry[GE.traitId].toOptStr()?.let { traitDataTypeIn(union, it) } ?: return@flatMapIndexed emptyList()
            val data = entry[GE.data].toJsonMapOrEmpty()
            val forbidden = type.condition?.let { it.forbiddenWhen(it.holds(type, data)) }.orEmpty()
            counterFieldsOf(type).filter { (field, counterId) ->
                data[field].toOptStr().isNullOrBlank() && field !in forbidden &&
                    type.properties[field]?.visibleWhen?.let(gate::offers) != false && counters.issues(cxt.client, counterId)
            }.map { (field, counterId) -> CounterSlot(i, field, counterId) }
        }
    }

    /**
     * The [entries] of a create keyed by a counter's field they leave out (issue #1852): they have no key until the server
     * gives it, so a check of keys before then leaves them out.
     */
    private fun keyedByEmptyCounter(cxt: KdrCxt, kind: GedraDataType, entries: List<Map<String, Any?>>): Set<Map<String, Any?>> {
        val union = clientUnion(cxt, kind) ?: return emptySet()
        return entries.filter { entry ->
            val type = entry[GE.traitId].toOptStr()?.let { traitDataTypeIn(union, it) } ?: return@filter false
            val data = entry[GE.data].toJsonMapOrEmpty()
            counterFieldsOf(type).keys.any { it in type.primaryKey && data[it].toOptStr().isNullOrBlank() }
        }.toSet()
    }

    /**
     * [entries] with each of [slots] given the next id of its counter, from [cxt]'s client -- the gedra's -- issued to the
     * acting user, and the tokens put beside any the request sent, for the claim hook. Each id in its own short
     * transaction, never the write's ([CounterService.issue]); a create refused after this leaves gaps, as a page left
     * without saving does.
     */
    private fun fillCounterIds(cxt: KdrCxt, entries: List<Map<String, Any?>>, slots: List<CounterSlot>): List<Map<String, Any?>> {
        val counters = CounterService.get(cxt)
        val out = entries.toMutableList()
        val tokens = mutableListOf<String>()
        for (slot in slots) {
            val issued = counters.issue(cxt, cxt.client, slot.counterId)
            val entry = out[slot.entryIndex]
            out[slot.entryIndex] = entry + (GE.data to (entry[GE.data].toJsonMapOrEmpty() + (slot.field to issued.value)))
            tokens.add(issued.token)
        }
        CounterTokens.add(cxt, tokens)
        return out
    }

    /**
     * Refuses [kind] when a gedra of it holds no entries (issue #1837): a data file, whose record its own service
     * writes, is not created, patched, or imported as a form is.
     */
    private fun requireEntryKind(kind: GedraDataType) {
        if (!kind.carriesEntries) {
            throw KdrException.mkInput("A ${kind.name} gedra holds no entries, so it is not created, patched, or imported with them.")
        }
    }

    /**
     * Inserts one gedra whose entries are **already stored envelopes** -- id, source, timestamps, and actor all
     * stamped -- and returns the row as read back. The shared tail of every create path (issue #545): [create-
     * Gedra] stamps a fresh envelope per entry and calls this; the import path stamps its own (preserving an
     * entry id when asked) and calls this. It mints the gedra id, writes the row with ownership and audit taken
     * from the context, and extracts the result from the very map written, so the caller cannot be handed
     * something that differs from what is stored.
     *
     * It does **not** validate: the caller has already run [checkStoredEntries] (or, for import, partitioned the
     * entries against the same union), so re-checking here would either duplicate that or, worse, invite a path
     * that skips it. Keeping the checks with the caller is what lets import forgive an entry this must never see.
     */
    private fun insertStoredGedra(
        cxt: KdrCxt,
        kind: GedraDataType,
        stored: List<Map<String, Any?>>,
        creationWorkflowId: com.dynamicruntime.common.gedra.workflow.WfRef?,
        imported: Boolean = false,
        /** Whether the create checks have run already: before a counter's ids were issued, so a refusal used none. */
        checked: Boolean = false,
    ): GedraDataRow {
        // What the client's plan allows (issue #1109): every create of a form passes here, an import's too.
        if (kind == GedraDataType.formDoc) cxt.timed("create.planLimit") { PlanLimits.requireRoomForForm(cxt, cxt.client) }
        // And the components' create checks (issue #2114), on what will be stored, before anything is.
        if (!checked) cxt.timed("create.checks") { runCreateChecks(cxt, kind, stored, creationWorkflowId, imported) }
        val gedraId = gedraService.intern(cxt.mkGedraId(kind, cxt.client, GedraIdContext.ui))
        // Run the whole write on a transaction-scoped context created before the transaction (issue #687), so it
        // owns the transaction's session and a post-write hook that rebinds the owner and writes state reuses
        // that session rather than deadlocking on a second connection. It starts as the actor (the creator, whose
        // data this is), which is exactly what the data insert should be stamped with.
        val txCxt = cxt.mkTransactionSubContext(tranCreate)
        val sqlCxt = SqlTopicService.mkSqlCxt(txCxt, gedraDataTopic)
        val table = gedraDataTable(txCxt)
        val stmt = SqlTopicUtil.mkTableInsertStmt(sqlCxt, table)
        // The stored `data` map: the entries, and -- when a creation workflow made this gedra -- its
        // reference beside them, the one key promoted out of `extra` on read (issue #535).
        val dataMap = LinkedHashMap<String, Any?>()
        creationWorkflowId?.let { dataMap[GD.creationWorkflowId] = it.text }
        dataMap[GD.entries] = stored
        val data = mutableMapOf<String, Any?>(
            GD.gedraId to gedraId.fullId,
            GD.gedraKind to kind.name,
            GD.data to dataMap,
        )
        // Ownership and audit come from the context, never from the caller: `client`, `org` and `userId` from
        // the bound owner, `createdBy`/`updatedBy` from the actor, and `enabled` true.
        SqlTopicUtil.prepForStdExecute(txCxt, table, data)
        // Extracted from the stamped map, so a deriver reads exactly what is stored, and this is also returned.
        val row = GedraDataRow.extract(gedraService, data)
        // The id was minted above, so its lock row is inserted first rather than after a lock that cannot succeed.
        SqlTopicTranProvider.executeTopicTran(sqlCxt, tranCreate, null, mapOf(GD.gedraId to gedraId.fullId), freshKey = true) {
            sqlCxt.sqlDb.executeStatement(txCxt, stmt, data)
            // The post-write hooks (issue #675), run on the SAME GedraDataTran lock so whatever they write commits
            // with the data. The built-in one records this form's initial derived state -- a core details workflow's
            // "unfinished", say -- so it lands even on a plain API create or a bad import, not only in an
            // interactive workflow step. Import reaches here per doc, so every imported doc runs them too.
            fireWriteHooks(txCxt, sqlCxt, row, priorEntries = emptyList())
        }
        return row
    }

    /**
     * The **derived** state for a gedra (issue #599): every registered [GedraStateDeriver] that applies to the
     * row's kind and whose opt-in feature is enabled for its client, run and concatenated. Run by
     * [insertStoredGedra] inside the data write's transaction, so state lands even on a plain create/import.
     *
     * [existingState] is the state as it stands before this recompute, handed on through [GedraStateContext]
     * (issue #794) so a derivation can stay in step with an asserted fact beside it -- a workflow the form is
     * engaged with keeps its derived entry even when nothing else would emit one.
     *
     * The derivers run **in registration order, each seeing what the earlier ones produced**
     * ([GedraStateContext.derivedThisPass], issue #783), so a projection built on another's output -- eligibility
     * on the core details workflow's cfacts -- is current with this write rather than one behind it.
     *
     * The form's one [GT.cfacts] set is **merged from contributions** (issue #784): any deriver may emit a [GT.cfacts]
     * entry -- the core details workflow its facts, the per-workflow deriver its engaged workflows' singletons -- and
     * they are folded into one entry here ([mergeCfactContributions]), so no producer clobbers another's.
     */
    private fun computeDerivedState(
        cxt: KdrCxt,
        row: GedraDataRow,
        existingState: List<Map<String, Any?>>,
    ): List<Map<String, Any?>> {
        val derived = mutableListOf<Map<String, Any?>>()
        SchemaService.get(cxt).stateDerivers()
            .filter { row.kind in it.appliesTo && featureEnabled(cxt, it.featureName) }
            .forEach { deriver ->
                val context = GedraStateContext(row, existingState, derived.toList())
                // Each deriver its own span when timed (issue #2002), named by its class, which is looked up only then.
                val out = if (cxt.timer == null) {
                    deriver.derive(cxt, context)
                } else {
                    cxt.timed("derive", deriver::class.simpleName) { deriver.derive(cxt, context) }
                }
                derived.addAll(out)
            }
        return mergeCfactContributions(derived)
    }

    /** Fires the registered post-write hooks (issue #675) after a data write, inside its transaction. */
    private fun fireWriteHooks(
        cxt: KdrCxt,
        sqlCxt: SqlCxt,
        row: GedraDataRow,
        priorEntries: List<Map<String, Any?>>,
        grant: GedraWriteGrant? = null,
        removedTraits: Set<String> = emptySet(),
    ) {
        val write = GedraWriteContext(sqlCxt, row, priorEntries, grant, removedTraits)
        for (hook in SchemaService.get(cxt).writeHooks()) {
            // Each hook its own span when timed (issue #1990), named by its class, which is looked up only then.
            if (cxt.timer == null) hook.afterWrite(cxt, write) else cxt.timed("hook", hook::class.simpleName) { hook.afterWrite(cxt, write) }
        }
    }

    /**
     * Recomputes a gedra's **derived** state from [row]'s current data, **inside an open write transaction**
     * ([sqlCxt] holds the `GedraDataTran` lock), preserving its **asserted** state (issue #675). [row] must be the
     * data as read or written **under this lock**, never a copy from before it (issue #862). This is the body
     * of the built-in [DerivedStateWriteHook], so it runs on every create / patch / import -- state follows the
     * data on every path, and commits with it.
     *
     * The asserted entries to keep are read **under this transaction's lock** ([readStateRowUnderLock]), not from
     * the resident cache, which is not the source of truth mid-transaction and could lag another node -- reading
     * it here would be exactly the cross-node asserted-loss the in-transaction design closes. Asserted state (an
     * approval, an external sync marker) is not a function of the data, so a data write must never recompute it
     * away (the design's "recomputation vs external assertion").
     *
     * [cxt] is the transaction-scoped context the write runs on (issue #687). It is rebound to the gedra's owner
     * and client **first**, so the whole recompute runs in the gedra's scope, not the triggering actor's: the
     * derivers' client-feature gating (`featureEnabled` reads `cxt.client`) and the state write's ownership both
     * key off the gedra rather than off whoever happened to trigger the write (an admin patching another user's
     * form, or a cross-client standalone recompute). Derived state is a recomputable projection, so a deriver
     * whose output does not validate must not fail an otherwise-valid write: the `KdrException` is logged and the
     * state left as it was. A deriver's own programming error is not caught -- it should surface.
     */
    fun recomputeDerivedStateUnderLock(
        cxt: KdrCxt,
        sqlCxt: SqlCxt,
        row: GedraDataRow,
        /** Skip the write when the recompute would store what is already there (the batch job's case, #793). */
        skipIfUnchanged: Boolean = false,
    ): StateRecompute {
        // Bind to the gedra's owner and client before anything reads `cxt`, so the derivation, its feature
        // gating, and the state write all run in the gedra's scope. Safe: `cxt` is the transaction-scoped
        // context this write runs on, discarded when the transaction ends.
        cxt.bindTransactionOwner(row.userId, row.client, row.org)
        val existing = readStateRowUnderLock(cxt, sqlCxt, gedraStatesTable(cxt), row.gedraId)
        val existingEntries = existing?.get(GD.data).toJsonMapOrEmpty()[GD.entries].toJsonListOfMaps()
        val stateClassOf = SchemaService.get(cxt).gedraStateTraits().associate { it.traitId to it.stateClass }
        val preservedAsserted = existingEntries.filter {
            stateClassOf[it[GE.traitId].toOptStr()] == StateTraitClass.asserted
        }
        val recomputed = preservedAsserted + computeDerivedState(cxt, row, existingEntries)
        // Skip an empty write on a gedra that has no state row yet (a client with no derivers), but do write --
        // to clear or update -- when a state row already exists.
        if (recomputed.isEmpty() && existing == null) return StateRecompute(StateRecomputeOutcome.unchanged)
        if (skipIfUnchanged && sameState(recomputed, existingEntries)) return StateRecompute(StateRecomputeOutcome.unchanged)
        return try {
            writeState(cxt, row.gedraId, recomputed)
            StateRecompute(StateRecomputeOutcome.written)
        } catch (e: KdrException) {
            LogGedra.warn(cxt) { "Skipped invalid derived state for '${row.gedraId.fullId}': ${e.message}" }
            StateRecompute(StateRecomputeOutcome.invalid, e.message)
        }
    }

    /**
     * Whether [row]'s stored state is already what a recompute would make it (issue #793), judged **outside any
     * lock**, from the resident caches: the batch job's cheap first look, which lets it skip the lock for the
     * common case of a form whose state is current. A form it finds out of date is then recomputed under the lock
     * ([recomputeDerivedState]), which decides again from the data as it stands there.
     */
    fun derivedStateCurrent(cxt: KdrCxt, row: GedraDataRow): Boolean {
        // In the gedra's own client, as the recompute runs: the derivers' feature gating reads `cxt.client`.
        val gedraCxt = cxt.mkSubContext("stateCheck", row.client).also { it.userId = row.userId }
        val existing = readState(gedraCxt, row.gedraId, ReadScope.unrestricted)
        val stateClassOf = SchemaService.get(cxt).gedraStateTraits().associate { it.traitId to it.stateClass }
        val asserted = existing.filter { stateClassOf[it[GE.traitId].toOptStr()] == StateTraitClass.asserted }
        return sameState(asserted + computeDerivedState(gedraCxt, row, existing), existing)
    }

    /**
     * Whether two state entry lists hold the same entries, by trait and data alone: the envelope a stored entry
     * carries (its id and stamps) is not part of what a recompute decides. Compared as JSON values
     * ([jsonEqualsInAnyOrder]), so neither a number stored as a `Long` and derived as an `Int`, nor a deriver writing its
     * keys in another order, is a difference.
     *
     * **In any order** (issue #1741): the entries of one trait are told apart by their data (a workflow's by its id),
     * never by position, and the order a deriver emits them in follows the order configuration was loaded in. A
     * reload once loaded it in another order than the boot, and every form then read as changed and was rewritten.
     */
    private fun sameState(a: List<Map<String, Any?>>, b: List<Map<String, Any?>>): Boolean {
        fun essence(entries: List<Map<String, Any?>>) = entries.map { mapOf(GE.traitId to it[GE.traitId], GE.data to it[GE.data]) }
        return jsonEqualsInAnyOrder(essence(a), essence(b))
    }

    /**
     * Recomputes a gedra's derived state **outside any open write transaction** (issue #675) -- for a standalone
     * caller such as a batch job or a test, where the write paths' in-transaction [DerivedStateWriteHook] is not
     * in play. [scope] is checked by reading the gedra through the cache; the recompute itself is the
     * row-taking overload's, which derives from the data as it stands under the lock.
     */
    fun recomputeDerivedState(cxt: KdrCxt, gedraId: GedraId, scope: ReadScope): StateRecompute {
        val gone = StateRecompute(StateRecomputeOutcome.gone)
        val kind = gedraId.dataType ?: return gone
        val row = queryGedra(cxt, gedraId.fullId, kind, scope) ?: return gone
        return recomputeDerivedState(cxt, row)
    }

    /**
     * Recomputes the derived state of the gedra [row] names, for a caller that has already read it and checked
     * its scope -- a batch job walking rows from the cache, say, which can decide cheaply from its copy whether
     * anything needs doing before it asks for this.
     *
     * [row] only names the gedra. The derivation reads the data **again under the lock** (issue #862): [row] was
     * read outside it, and an edit committing in between has already stored state derived from its new data,
     * which a recompute from the older copy would overwrite until the gedra's next write. A gedra deleted in
     * between is skipped -- there is nothing left to derive for.
     */
    fun recomputeDerivedState(cxt: KdrCxt, row: GedraDataRow, skipIfUnchanged: Boolean = false): StateRecompute {
        var result = StateRecompute(StateRecomputeOutcome.gone)
        // A transaction-scoped context created before the transaction (issue #687): it owns the session and the
        // recompute rebinds its owner to the gedra's, so a standalone recompute owns state the same way the write
        // hook does.
        val txCxt = cxt.mkTransactionSubContext(tranRecompute)
        val sqlCxt = SqlTopicService.mkSqlCxt(txCxt, gedraDataTopic)
        SqlTopicTranProvider.executeTopicTran(sqlCxt, tranRecompute, null, mapOf(GD.gedraId to row.gedraId.fullId)) {
            val current = readDataRowUnderLock(txCxt, sqlCxt, gedraDataTable(txCxt), row.gedraId)
            if (current != null) {
                // In the gedra's scope from the start, as the state recompute binds it: the refresh writes the gedra's data.
                txCxt.bindTransactionOwner(current.userId, current.client, current.org)
                // The computed values first (issue #1501). Stored, they are a data write like any other, so the
                // post-write hooks follow it -- the built-in one deriving the state from the data as now stored.
                val prior = current.entries
                result = if (refreshComputedData(txCxt, sqlCxt, current)) {
                    fireWriteHooks(txCxt, sqlCxt, current, prior)
                    StateRecompute(StateRecomputeOutcome.written)
                } else {
                    recomputeDerivedStateUnderLock(txCxt, sqlCxt, current, skipIfUnchanged)
                }
            }
        }
        return result
    }

    /**
     * Whether [row]'s stored data already holds what its traits' `g-onWrite` functions would compute from it now
     * (issue #1501), judged outside any lock: the batch job's cheap first look, beside [derivedStateCurrent]. A value
     * goes stale when the function changes rather than the data -- a published script -- which no write catches.
     *
     * Recomputed values the entries would not validate with count as current: they are left as stored (and logged
     * when a write or a recompute reaches the form), so the job does not take such a form up again on every run.
     */
    fun computedDataCurrent(cxt: KdrCxt, row: GedraDataRow): Boolean {
        val kind = row.gedraId.dataType ?: return true
        val gedraCxt = cxt.mkSubContext("computedData", row.client).also { it.userId = row.userId }
        val states by lazy { readState(gedraCxt, row.gedraId, ReadScope.unrestricted) }
        val recomputed = recomputedEntries(gedraCxt, row) { states } ?: return true
        return try {
            checkStoredEntries(gedraCxt, kind, recomputed, before = row.entries)
            false
        } catch (_: KdrException) {
            true
        }
    }

    /**
     * [row]'s entries with each trait's `g-onWrite` functions run again over its stored data (issue #1501), or null
     * when every entry comes out as stored; an unchanged entry is handed back as it was. [cxt] is in the gedra's own
     * client, whose types the functions belong to.
     *
     * An entry held on the gedra's [states] ([heldTraits]) is as stored too, so that it keeps no other trait's values from
     * being refreshed, as it would if it were left to the write guards. Once nothing holds it, it comes out changed again,
     * and the next recompute refreshes it. A computed value its field would not take, or that cannot be worked out, is left as
     * stored on its own ([runWriteFunctions]).
     */
    private fun recomputedEntries(
        cxt: KdrCxt,
        row: GedraDataRow,
        states: () -> List<Map<String, Any?>>,
    ): List<Map<String, Any?>>? {
        val kind = row.gedraId.dataType ?: return null
        val onWrite = writeFunctionsOf(cxt, kind)
        val changed = LinkedHashSet<String>()
        val out = row.entries.map { entry ->
            val traitId = entry[GE.traitId].toOptStr() ?: return@map entry
            val data = entry[GE.data].toJsonMapOrEmpty()
            val next = onWrite(traitId, data, data).data
            if (entryDataUnchanged(entry, next)) {
                entry
            } else {
                changed.add(traitId)
                entry + (GE.data to next)
            }
        }
        if (changed.isEmpty()) return null
        val held = heldTraits(cxt, row, changed, states)
        if (held.containsAll(changed)) return null
        return out.mapIndexed { i, entry -> if (entry[GE.traitId].toOptStr() in held) row.entries[i] else entry }
    }

    /**
     * Those of [traitIds] that may not be written on [row] now, by its [states]: by the trait's write rule (issue #2065),
     * or because a workflow has locked it for [cxt]'s caller (issue #2175).
     */
    private fun heldTraits(
        cxt: KdrCxt,
        row: GedraDataRow,
        traitIds: Set<String>,
        states: () -> List<Map<String, Any?>>,
    ): Set<String> {
        val ruledOut = TraitWriteRules.unmet(cxt, row.client, traitIds, states).map { it.traitId }.toSet()
        return ruledOut + TraitLocks.heldTraits(cxt, row, traitIds, states)
    }

    /**
     * Stores [row]'s data again with its traits' `g-onWrite` functions re-run over it (issue #1501), **under the open
     * write transaction** ([sqlCxt]) with [cxt] bound to the gedra, and says whether anything was stored; [row]'s
     * entries then hold what is stored. A changed entry is stamped as an edit's is, by [cxt]'s acting user -- the
     * job, or whoever recalculated the client's forms.
     *
     * An entry held by its trait's write rule or by a workflow's lock is left as stored on its own, and the others are
     * refreshed ([recomputedEntries]). The registered write guards then judge the rest as they judge an edit, with no
     * override, and one that refuses leaves all of them as stored. Recomputed values that would not validate are logged
     * and left unstored, as derived state is. A problem the stored entries already have is not theirs
     * ([checkStoredEntries]), and keeps none of them from being stored.
     */
    private fun refreshComputedData(cxt: KdrCxt, sqlCxt: SqlCxt, row: GedraDataRow): Boolean {
        val statesNow by lazy {
            readStateRowUnderLock(cxt, sqlCxt, gedraStatesTable(cxt), row.gedraId)
                ?.get(GD.data).toJsonMapOrEmpty()[GD.entries].toJsonListOfMaps()
        }
        val recomputed = recomputedEntries(cxt, row) { statesNow } ?: return false
        val kind = row.gedraId.dataType ?: return false
        val changedTraits = recomputed.filterIndexed { i, entry -> entry !== row.entries[i] }
            .mapNotNull { it[GE.traitId].toOptStr() }.toSet()
        val guarded = GedraGuardedWrite(row, changedTraits, overrideReason = null, entries = recomputed) { statesNow }
        try {
            SchemaService.get(cxt).writeGuards().forEach { it.check(cxt, guarded) }
        } catch (e: KdrException) {
            LogGedra.info(cxt) { "Left the computed values of '${row.gedraId.fullId}' as stored for now: ${e.message}" }
            return false
        }
        val table = gedraDataTable(cxt)
        val bind = mutableMapOf<String, Any?>()
        val stmt = mkScopedGedraUpdate(sqlCxt, table, ReadScope.unrestricted, "uGedraDataRecompute", "c:${GD.data} = :${GD.data}", bind)
        val now = checkNotNull(SqlTopicUtil.prepForStdUpdate(cxt, table, bind, row.updatedAt)) {
            "${GDT.gedraData} must declare ${PF.updatedAt} for a recompute to stamp it."
        }
        val entries = recomputed.mapIndexed { i, entry ->
            val prior = row.entries[i]
            if (entry === prior) {
                entry
            } else {
                mkStoredEntry(cxt, entry[GE.traitId].toOptStr().orEmpty(), entry[GE.data].toJsonMapOrEmpty(), prior, now)
            }
        }
        try {
            checkStoredEntries(cxt, kind, entries, before = row.entries)
        } catch (e: KdrException) {
            LogGedra.warn(cxt) { "Skipped recomputed values for '${row.gedraId.fullId}' that do not validate: ${e.message}" }
            return false
        }
        bind[GD.gedraId] = row.gedraId.fullId
        bind[GD.data] = row.storedData(entries)
        // Zero rows: the gedra went between the read under the lock and this write, so nothing was stored.
        if (sqlCxt.sqlDb.executeStatement(cxt, stmt, bind) == 0) return false
        row.entries = entries
        return true
    }

    /**
     * Changes [row]'s state by [change] -- a read-modify-write of the whole entry set -- and recomputes its derived
     * state after, **all under one lock** (issue #794): the way an act *asserts* state (engaging a form with a
     * workflow, say) without racing another. [change] is handed the entries as they stand under the lock --
     * **freshly recomputed** first -- and answers with the complete set to store.
     *
     * Why recompute *before* the change as well as after (issue #783 review): stored derived state is current with the
     * last data write, not with configuration. A change that decides from derived state -- the engage gate reads the
     * form's cfacts -- would otherwise decide against facts the form no longer has (a core details workflow that gained
     * a required trait since) or has never had stored (a form older than its client's core details workflow), and the
     * recompute after the change would then store the opposite verdict beside it. The recompute after stays, because
     * the change itself can alter what is derived (an engaged workflow keeps a derived entry).
     *
     * Why not `readState` then [writeState]: the read would come from the resident cache, outside any lock, so
     * two acts on one form at once -- or one landing within another node's cache throttle -- would each write
     * back a set missing the other's change, and an asserted fact would be silently lost. The same reason
     * [recomputeDerivedStateUnderLock] reads its asserted entries under the lock.
     *
     * The context is bound to the gedra's owner first, as the recompute binds it, so a state row this write
     * *creates* belongs to the form's owner rather than to whoever acted; the actor stays in the audit fields.
     * [row] is read by the caller (scope-checked there) and only names the form: the recomputes derive from the
     * data **read again under the lock** (issue #862), since an edit committing after the caller's read would
     * otherwise have its fresh state overwritten by state derived from the older copy -- and [change] would
     * decide against it. A form deleted in between refuses the act. Returns the state entries as they stand
     * afterwards.
     */
    fun changeState(
        cxt: KdrCxt,
        row: GedraDataRow,
        change: (List<Map<String, Any?>>) -> List<Map<String, Any?>>,
    ): List<Map<String, Any?>> = changeStateAndData(cxt, row) { _, states -> GedraStateChange(change(states)) }

    /**
     * [changeState] for an act that may also remove traits from the form (issue #2067): [change] is handed the row as it
     * stands under the lock beside its state, and answers with the state to store and the traits to remove. Both are
     * written in the one transaction, so neither happens without the other. The removal is the server's, part of an act
     * judged by its own rule, so the write guards -- a trait's lock or write rule -- are not asked about it, and the
     * post-write hooks are told it is ([GedraWriteContext.removedTraits]). It is stamped with whoever acted.
     */
    fun changeStateAndData(
        cxt: KdrCxt,
        row: GedraDataRow,
        change: (current: GedraDataRow, states: List<Map<String, Any?>>) -> GedraStateChange,
    ): List<Map<String, Any?>> {
        ServicePrincipals.refuseWrite(cxt, "change a form's state") // a principal only reads (issue #2033)
        val txCxt = cxt.mkTransactionSubContext(tranStateChange)
        val sqlCxt = SqlTopicService.mkSqlCxt(txCxt, gedraDataTopic)
        val table = gedraStatesTable(txCxt)
        fun entriesUnderLock(): List<Map<String, Any?>> =
            readStateRowUnderLock(txCxt, sqlCxt, table, row.gedraId)?.get(GD.data)
                .toJsonMapOrEmpty()[GD.entries].toJsonListOfMaps()
        var result: List<Map<String, Any?>> = emptyList()
        SqlTopicTranProvider.executeTopicTran(sqlCxt, tranStateChange, null, mapOf(GD.gedraId to row.gedraId.fullId)) {
            val current = readDataRowUnderLock(txCxt, sqlCxt, gedraDataTable(txCxt), row.gedraId)
                ?: throw KdrException("The gedra '${row.gedraId}' is no longer there.", code = EXC.notFound)
            txCxt.bindTransactionOwner(current.userId, current.client, current.org)
            recomputeDerivedStateUnderLock(txCxt, sqlCxt, current)
            val changed = change(current, entriesUnderLock())
            writeState(txCxt, row.gedraId, changed.states)
            val prior = current.entries
            if (removeTraitsUnderLock(txCxt, sqlCxt, current, changed.removesTraits)) {
                // A data write like any other, so the hooks follow it, the built-in one deriving the state from what is left.
                fireWriteHooks(txCxt, sqlCxt, current, prior, removedTraits = changed.removesTraits)
            } else {
                recomputeDerivedStateUnderLock(txCxt, sqlCxt, current)
            }
            result = entriesUnderLock()
        }
        return result
    }

    /**
     * Stores [row]'s data without its entries of [traitIds] (issue #2067), **under the open write transaction** ([sqlCxt])
     * with [cxt] bound to the gedra, and says whether it held any; [row]'s entries are then what is stored.
     */
    private fun removeTraitsUnderLock(cxt: KdrCxt, sqlCxt: SqlCxt, row: GedraDataRow, traitIds: Set<String>): Boolean {
        val kept = row.entries.filterNot { it[GE.traitId].toOptStr() in traitIds }
        if (kept.size == row.entries.size) return false
        val table = gedraDataTable(cxt)
        val bind = mutableMapOf<String, Any?>()
        val stmt = mkScopedGedraUpdate(sqlCxt, table, ReadScope.unrestricted, "uGedraDataRemove", "c:${GD.data} = :${GD.data}", bind)
        checkNotNull(SqlTopicUtil.prepForStdUpdate(cxt, table, bind, row.updatedAt)) {
            "${GDT.gedraData} must declare ${PF.updatedAt} for a removal to stamp it."
        }
        bind[GD.gedraId] = row.gedraId.fullId
        bind[GD.data] = row.storedData(kept)
        if (sqlCxt.sqlDb.executeStatement(cxt, stmt, bind) == 0) {
            throw KdrException("The gedra '${row.gedraId}' is no longer there.", code = EXC.notFound)
        }
        row.entries = kept
        return true
    }

    /**
     * Whether a deriver's opt-in [featureName] is on: a null feature always runs; a named one runs only when the
     * gedra's client lists it in [ClientDef.testFeatures] (issue #599). So a demo derivation stays off clients
     * that did not ask for it. The **test-instance** half of the gate lives at the boundary now (issue #696):
     * `ClientService` strips `testFeatures` from a non-test node's present definition, so `present(...)` already
     * carries none there and the membership test is simply false -- no explicit `isTestInstance` check needed.
     */
    // The state recompute binds [cxt] to the gedra's owner before this runs, so `cxt.client` is the gedra's
    // client -- exactly what the shared gate keys off (issue #712 review).
    private fun featureEnabled(cxt: KdrCxt, featureName: String?): Boolean =
        gedraFeatureEnabled(cxt, cxt.client, featureName)

    /**
     * The cfact names a form's stored state asserts (issue #599) -- read from its [GT.cfacts] state entries'
     * [GT.facts], and **narrowed to the cfacts the caller's registry still declares**. The read half of the
     * state→cfact bridge: these are the `targetFacts` a form contributes to `CFactRegistry.assemble`, which
     * refuses an undeclared name. State is durable, so a name a component or client once declared may since be
     * gone (a component removed, a cfact renamed), and a form read under another client's registry may name a
     * cfact that client never declared -- an unknown fact cannot be present, so it is dropped rather than made
     * to throw. Reads through [readState], so it is cache-first and scope-checked exactly as any other state
     * read; a caller the [scope] refuses sees an empty set, never another form's cfacts.
     */
    fun formCfacts(cxt: KdrCxt, gedraId: GedraId, scope: ReadScope): Set<String> {
        val declared = SchemaService.get(cxt).cfactsFor(cxt.client).names
        return readState(cxt, gedraId, scope)
            .filter { it[GE.traitId].toOptStr() == GT.cfacts }
            .flatMap { (it[GE.data].toJsonMapOrEmpty()[GT.facts] as? List<*>).orEmpty().mapNotNull { f -> f.toOptStr() } }
            .filter { it in declared }
            .toSet()
    }

    /**
     * The cfacts present for [cxt] **about the form** [gedraId] (issue #599): the request-scoped cfacts unioned
     * with the form's stored-state cfacts ([formCfacts]) as `targetFacts`. This is the state→cfact bridge whole
     * -- assembled in one call, for tests (`CfactCalcTest`). The workflow-eligibility path builds its own fact set
 * (`WorkflowEligibility`), which adds what the form's other workflows contribute.
     * It cannot throw on a stale stored cfact, because [formCfacts] has already dropped any name the registry
     * does not declare -- the guarantee `assemble` needs.
     */
    fun assembleFormCfacts(cxt: KdrCxt, gedraId: GedraId, scope: ReadScope): Set<String> =
        SchemaService.get(cxt).cfactsFor(cxt.client).assemble(cxt, formCfacts(cxt, gedraId, scope))

    /**
     * Imports form documents on behalf of the owner bound to [cxt] (issue #545). Each [docs] entry is a copied
     * document -- as a search returns one -- from which only the trait entries matter; everything else (ids,
     * timestamps, actor, source, workflow lineage) is discarded, so an import is portable between users and
     * clients. The bound owner (`cxt.client`/`cxt.userId`) is the target user, set by the endpoint on a sub
     * context; the actor stamped into `createdBy` stays the caller.
     *
     * Two kinds of per-entry fault are handled, and [opts] says which to forgive: a trait the *target* client
     * does not support ([GedraImportOptions.forgiveUnknownTraits], default on), and an entry that fails
     * validation against its trait's schema ([GedraImportOptions.forgiveInvalidEntries], default off). A forgiven
     * fault throws the entry away and is counted in the result; an unforgiven one throws, and since nothing has
     * been written yet the whole import is rejected. Status traits are not a concern -- they live in another
     * table and are never carried in a document's entries.
     *
     * A field a counter fills is left out of the copy (issue #1849): its id is the form's it came from.
 *
 * Every surviving entry is stamped fresh (`source = user`, the caller as actor, now as the timestamps) and
     * gets a new entry id unless [GedraImportOptions.preserveEntryIds] is set, which the endpoint permits only
     * from an env-authed channel. A document reduced to no surviving entries creates nothing.
     */
    fun importGedras(
        cxt: KdrCxt,
        kind: GedraDataType,
        docs: List<Map<String, Any?>>,
        opts: GedraImportOptions,
    ): GedraImportResult {
        ServicePrincipals.refuseWrite(cxt, "import forms") // a principal only reads (issue #2033)
        requireEntryKind(kind)
        val union = clientUnion(cxt, kind)
        val variants = union?.variants
        val gate = gatedWrite(cxt, kind)
        val coerced = coercionOf(cxt, kind)
        val defaults = defaultsOf(cxt, kind)
        val onWrite = writeFunctionsOf(cxt, kind)
        val writers = writersOf(cxt, kind)
        val now = cxt.instanceNow()
        val actor = cxt.userProfile.userId
        // Aggregated across every document, since the result reports one count per (category, trait).
        val discards = LinkedHashMap<Pair<String, String>, Int>()
        fun discard(category: String, traitId: String) {
            discards[category to traitId] = (discards[category to traitId] ?: 0) + 1
        }
        // One document's survivors and the traits excluded from it, computed in the validate phase and written
        // in the insert phase.
        val plans = mutableListOf<Pair<List<Map<String, Any?>>, List<String>>>()
        // The unique values the documents planned so far hold (issue #1851), by claim kind and key.
        val importedUnique = HashSet<Pair<String, String>>()

        // Phase one -- validate everything, write nothing. An unforgivable fault throws here, before any insert,
        // which is what makes "reject the entire call" true across documents rather than only within one: a bad
        // trait in the last document does not leave the first already stored.
        for (doc in docs) {
            val survivors = mutableListOf<Map<String, Any?>>()
            val excluded = LinkedHashSet<String>()
            val sent = doc[GDF.entries].toJsonListOfMaps()
            // The read rules of every trait it has (issue #2077), for whoever imports: an administrator passes them. No option
            // forgives a refusal: the entry is not invalid but not allowed. Before any entry's unique values are asked
            // about, whose answer would say what is stored (issue #2159).
            TraitReadRules.requireAtCreation(cxt, cxt.client, sent)
            for (entry in sent) {
                val traitId = (entry[GE.traitId] as? String)?.ifBlank { null }
                if (traitId == null) {
                    if (!opts.forgiveInvalidEntries) {
                        throw KdrException.mkInput("An imported entry carries no '${GE.traitId}'.")
                    }
                    discard(GIF.invalidEntry, "")
                    continue
                }
                if (variants != null && !variants.isKnown(traitId)) {
                    if (!opts.forgiveUnknownTraits) {
                        throw KdrException.mkInput(
                            "The client '${cxt.client}' does not support the imported trait '$traitId'.",
                        )
                    }
                    discard(GIF.unknownTrait, traitId)
                    excluded.add(traitId)
                    continue
                }
                // Strip to the trait and its data, then stamp a fresh envelope -- so an incoming source,
                // timestamp, actor, or workflow field is dropped rather than carried across the import.
                // The entry's data, which the endpoint does not check per entry (its `data` input is free-form): absent
                // or not an object is an invalid entry (issue #818) -- forgiven and counted when asked, fatal otherwise.
                val entryData = try {
                    entryDataOf(entry, traitId)
                } catch (e: KdrException) {
                    if (!opts.forgiveInvalidEntries) {
                        throw e
                    }
                    discard(GIF.invalidEntry, traitId)
                    excluded.add(traitId)
                    continue
                }
                // An id a counter issued belongs to the form it was stored on (issue #1849): the copy is a new form, so
                // it is given none, and a counter's field it is required to have fails the entry as any missing field does.
                val counted = traitDataTypeIn(union, traitId)?.let(::counterFieldsOf).orEmpty()
                val kept = entryData - counted.keys
                val slim = linkedMapOf<String, Any?>(GE.traitId to traitId, GE.data to kept)
                // The files its fields name stay behind (issue #1838): they are another client's, or another deployment's,
                // and do not travel with an export, so the rest of the entry is kept and the entry is counted. One that
                // cannot stand without them -- a file field it requires -- is left out under the same count, whatever
                // `forgiveInvalidEntries` says: what it lacks is what an import never carries, not a fault in what was sent.
                var strippedFiles = false
                traitDataTypeIn(union, traitId)?.let { dataType ->
                    if (DataFileFields.holdsFiles(dataType) && DataFileFields.collect(dataType, kept).isNotEmpty()) {
                        slim[GE.data] = DataFileFields.strip(dataType, kept)
                        discard(GIF.dataFile, traitId)
                        strippedFiles = true
                    }
                }
                // As its trait's type takes it (issue #2113), with the defaults of what it must have and leaves out (issue
                // #2087), as on a create; once the files are out, so that what is left has them (issue #2122). What cannot be
                // taken stays as it was sent, for the check below to find.
                slim[GE.data] = coerced(traitId, slim[GE.data].toJsonMapOrEmpty(), false)
                // Trait save-time functions (issue #728) run on an import too, so it cannot store what a create
                // or a patch would refuse. A rejection is treated exactly like the schema failure below --
                // forgiven and counted when `forgiveInvalidEntries` is set, fatal to the whole import otherwise
                // (the default), so validation is a guarantee about stored data on every write path.
                try {
                    slim[GE.data] = prepForSaveData(cxt, kind, traitId, slim[GE.data].toJsonMapOrEmpty(), cxt.client)
                } catch (e: KdrException) {
                    if (strippedFiles) {
                        excluded.add(traitId)
                        continue
                    }
                    if (!opts.forgiveInvalidEntries) {
                        throw e
                    }
                    discard(GIF.invalidEntry, traitId)
                    excluded.add(traitId)
                    continue
                }
                // The caller's `g-visibleWhen` gates (issue #830), on the prepared data as on a create: an import makes
                // new forms, so a gated value from someone the gate refuses refuses the whole import -- outside the
                // forgiving `try` above, since it is a permission rather than a malformed entry.
                // Then the defaults the gate left out, as on a create (issue #2122).
                slim[GE.data] = defaults(traitId, gate.write(traitId, null, slim[GE.data].toJsonMapOrEmpty()))
                // The trait's `g-onWrite` functions (issue #1501), so an import stores what a create would, and its lists of who
                // wrote it (`g-writers`, issue #1937): the person importing, never whoever the copy says.
                val written = onWrite(traitId, slim[GE.data].toJsonMapOrEmpty(), null)
                slim[GE.data] = writers(traitId, null, written.data)
                val entryId = if (opts.preserveEntryIds) {
                    (entry[GE.entryId] as? String)?.ifBlank { null } ?: cxt.mkUniqueId()
                } else {
                    cxt.mkUniqueId()
                }
                val stored = slim.asStoredEntry(entryId = entryId, source = GSRC.user, createdAt = now, createdBy = actor)
                val invalid = if (union != null) validate(union, stored) else emptyList()
                val failures = invalid.withFaults(written.faults).map { (failure, _) -> failure }
                if (failures.isNotEmpty()) {
                    if (strippedFiles) {
                        excluded.add(traitId)
                        continue
                    }
                    if (!opts.forgiveInvalidEntries) {
                        throw KdrException.mkInput(
                            "An imported entry for trait '$traitId' is invalid: " +
                                failures.joinToString("; ") { "${it.path}: ${it.message}" },
                        )
                    }
                    discard(GIF.invalidEntry, traitId)
                    excluded.add(traitId)
                    continue
                }
                // A value one of the owner's forms already holds (issue #1851), or an earlier document of this import does, is an
                // invalid entry like any other. The write's own check decides a race.
                val shared = UniqueClaims.slotsOf(union, listOf(stored)).values.filter { slot ->
                    (slot.claimKind to slot.key) in importedUnique ||
                        UniqueClaims.heldElsewhere(cxt, cxt.client, cxt.userId, slot) != null
                }
                if (shared.isNotEmpty()) {
                    if (!opts.forgiveInvalidEntries) {
                        throw KdrException.mkInput(
                            "An imported entry for trait '$traitId' is invalid: " +
                                shared.first().let { "${GE.data}.${it.shownAt}: " + UniqueClaims.takenText(cxt, cxt.userId, it, null) },
                        )
                    }
                    discard(GIF.invalidEntry, traitId)
                    excluded.add(traitId)
                    continue
                }
                survivors.add(stored)
                UniqueClaims.slotsOf(union, listOf(stored)).values.forEach { importedUnique.add(it.claimKind to it.key) }
            }
            if (survivors.isEmpty()) {
                continue
            }
            // At most one entry per trait (or per primary-key value) among the survivors, the same invariant a
            // direct create enforces -- an unforgivable structural fault, so it rejects the whole import (still
            // in the validate phase, so nothing has been written).
            checkEntryKeys(survivors, pkFieldsOf(cxt, kind))
            // Its type (issue #1902), which the write hook holds too: here so that a later document's refusal leaves no
            // earlier one stored. A permission, so no option forgives it.
            ftypeOf(survivors)?.let { FTypeService.get(cxt).requireAllowed(cxt, cxt.client, null, it) }
            // And its traits' write rules (issue #2065), as on a create: an imported form is a new one, with no facts. No
            // option forgives this either, since the entry is not invalid but not allowed.
            TraitWriteRules.requireAtCreation(cxt, cxt.client, survivors)
            // And the components' create checks (issue #2114), here as well as at the write, so a refused document leaves
            // no earlier one of the import stored: each is handed the documents validated before it, which are not stored
            // yet, as a clash with one of them is a clash all the same. No option forgives a refusal: the form is not
            // invalid but not allowed.
            runCreateChecks(cxt, kind, survivors, null, imported = true, earlierInImport = plans.map { it.first })
            plans.add(survivors to excluded.toList())
        }

        // Phase two -- everything validated, so insert. (Not atomic across documents yet: each is its own topic
        // transaction. What phase one buys is that a *validation* fault never leaves a partial import; a mid-
        // insert infrastructure failure is a separate, larger concern, noted with the patch's own.)
        val imported = plans.map { (survivors, excluded) ->
            GedraImportedDoc(insertStoredGedra(cxt, kind, survivors, null, imported = true).gedraId.fullId, excluded)
        }
        return GedraImportResult(
            imported,
            discards.map { (key, count) -> GedraImportDiscard(key.first, key.second, count) },
        )
    }

    /**
     * The gedra [fullId] names, or null when the caller may not see it -- because it does not exist, because
     * it is disabled, because it is not of [kind], or because it lies outside [scope].
     *
     * **Out of scope reads as absent**, and the caller turns that into a 404. A 403 would confirm that the id
     * belongs to a real gedra in somebody else's client, which is exactly what an id-guessing caller is
     * fishing for. `UserService.queryAdministrableUser` makes the same choice for the same reason.
     *
     * A *malformed* id is different and does fault, as a 400: it is a broken request rather than a thing the
     * caller cannot have. The kind is checked before the query rather than in it, because the id carries the
     * kind -- there is no reason to ask the database about a form-document id that plainly names a user.
     */
    fun queryGedra(cxt: KdrCxt, fullId: String, kind: GedraDataType, scope: ReadScope): GedraDataRow? {
        val gedraId = gedraService.readId(fullId)
        checkPathClient(cxt, gedraId)
        if (gedraId.dataType != kind) {
            return null
        }
        // Outside a transaction the resident cache is trusted completely: it holds every row, so a miss is a
        // definitive absence, not a reason to query. This is a pre-transaction read -- `deleteGedra` and the
        // patch admit phase re-read under the lock with SQL -- so trusting it here touches no under-lock read.
        // SQL is reached only when there is no cache to trust or `_debug=dataFromSql` forces it for diagnosis.
        val cache = dataCache
        if (cache != null && !cxt.hasDebugDiagnostic(GDBG.dataFromSql)) {
            return cachedGedra(cxt, gedraId.fullId, scope)
        }
        return queryGedraFromSql(cxt, gedraId, scope)
    }

    /**
     * The gedras [fullIds] name, of [kind] and within [scope], keyed by full id (issue #981) -- the batch counterpart of
     * [queryGedra], for a caller holding many ids at once (a report run). An id that is absent, deleted, of another
     * kind, or outside the scope is simply not in the answer. Cache-first, each row scope-checked as a single read is;
     * SQL only when there is no cache to trust or `_debug=dataFromSql` forces it.
     *
     * No path-client check: the caller passes the scope it has already decided -- a report run's is the client it was
     * asked about, which an `allClients` administrator may name.
     */
    fun readGedras(cxt: KdrCxt, kind: GedraDataType, fullIds: List<String>, scope: ReadScope): Map<String, GedraDataRow> {
        val useCache = dataCache != null && !cxt.hasDebugDiagnostic(GDBG.dataFromSql)
        val out = LinkedHashMap<String, GedraDataRow>()
        for (fullId in fullIds) {
            val gedraId = gedraService.readId(fullId)
            if (gedraId.dataType != kind) continue
            val row = if (useCache) cachedGedra(cxt, gedraId.fullId, scope) else queryGedraFromSql(cxt, gedraId, scope)
            if (row != null) out[fullId] = row
        }
        return out
    }

    /**
     * Reads the gedra [gedraId] names from SQL, scope-checked by [SqlScopeUtil], or null when the scope refuses
     * it or no enabled row matches. The dormant path [queryGedra] takes only when there is no cache to trust or
     * `_debug=dataFromSql` ([GDBG.dataFromSql]) forces it -- the by-id counterpart of [readStatesFromSql].
     */
    private fun queryGedraFromSql(cxt: KdrCxt, gedraId: GedraId, scope: ReadScope): GedraDataRow? {
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraDataTopic)
        val table = gedraDataTable(cxt)
        val data = mutableMapOf<String, Any?>(GD.gedraId to gedraId.fullId)
        val conditions = mutableListOf("c:${GD.gedraId} = :${GD.gedraId}")
        // The scope half is composed rather than spelled out, so this and the listing cannot disagree about
        // what a scope means. A dimension the table cannot express throws here rather than widening the answer.
        conditions.addAll(SqlScopeUtil.scopeConditions(scope, table, data))
        val stmt = SqlStmtUtil.prepareSql(
            sqlCxt, "qGedraDataById${scope.shapeKey}", table.columns,
            "select * from t:${GDT.gedraData} where ${conditions.joinToString(" and ")}",
        )
        var row: Map<String, Any?>? = null
        sqlCxt.sqlDb.withSession(cxt) {
            row = sqlCxt.sqlDb.queryOneEnabled(cxt, stmt, data)
        }
        return row?.let { GedraDataRow.extract(gedraService, it) }
    }

    /**
     * Deletes the gedra [fullId] names, returning whether there was one to delete (issue #326).
     *
     * ### A soft delete, and why that is the "delete"
     *
     * The row is marked not [PF.enabled] rather than removed. That is what `enabled` is for -- the SQL layer
     * calls a row whose flag is not `true` one that is *not there*, and every application read already goes
     * through that rule, so nothing has to learn about deletion to honor it. Keeping the row is also what makes
     * the harder cases possible later: a gedra referenced by a workflow, or wanted by an audit, is worse gone
     * than disabled, and a purge that really removes bytes is a different operation with different authority.
     *
     * False is returned for a gedra that is absent, already deleted, of the wrong [kind], or outside [scope] --
     * the same four-into-one that [queryGedra] does, and for the same reason: a caller who may not see
     * something must not be able to learn it exists by trying to delete it.
     *
     * ### Why the existence check comes before the transaction
     *
     * The "write" goes through a topic transaction, because coordinating changes to one gedra is what the root
     * table is *for*, and a delete that reached a file store later would have to. But `executeTopicTran`
     * inserts the lock row when it is missing, so entering it with an id that names nothing would mint a root
     * row for a gedra that never existed -- a delete quietly creating something. Checking first means the
     * transaction is only ever entered for a gedra that is really there.
     *
     * The gap between the check and the "write" is harmless: the update is itself scoped and requires the row to
     * still be enabled, so a second concurrent delete changes no rows and simply reports nothing to do.
     */
    fun deleteGedra(cxt: KdrCxt, fullId: String, kind: GedraDataType, scope: ReadScope): Boolean {
        ServicePrincipals.refuseWrite(cxt, "delete a form") // a principal only reads (issue #2033)
        val row = queryGedra(cxt, fullId, kind, scope) ?: return false

        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraDataTopic)
        val table = gedraDataTable(cxt)
        val data = mutableMapOf<String, Any?>(GD.gedraId to row.gedraId.fullId)
        // The one business column of a delete is `enabled = false`; the audit pair is appended to the SET by
        // the shared builder and stamped by `prepForStdUpdate` under the lock below, so this path names no
        // protocol field. `prepForStdExecute` is deliberately not used here: it stamps `enabled` true
        // unconditionally, which is right for a "create" that revives a disabled row and exactly wrong here --
        // the "write" would succeed and leave the gedra live. `UserService.updateUser` defends the same field
        // for the same reason; this states it in the SQL instead, so there is nothing to defend. The shared
        // builder also carries the enabled = true *condition*, which is what makes the returned count mean
        // something here: already-deleted is not deleted again.
        val stmt = mkScopedGedraUpdate(sqlCxt, table, scope, "uGedraDataDelete", "c:${PF.enabled} = false", data)
        val selectStmt = SqlTopicUtil.mkTableSelectStmt(sqlCxt, table)
        var changed = 0
        SqlTopicTranProvider.executeTopicTran(sqlCxt, tranDelete, null, mapOf(GD.gedraId to row.gedraId.fullId)) {
            // Stamp the audit pair from the row's *current* value, read here under the lock, so `updatedAt` is
            // strictly past it. A delete that did not advance it would be permanently invisible to the gedra
            // cache: the cache skips a row at or before the version it holds, and a disabled gedra never gets a
            // later write to correct that, so it would stay readable from the cache forever. The `row` read
            // before the transaction cannot be trusted for the bump -- it may have come from the cache, which is
            // exactly what might be behind. A row gone or already disabled here reads as null, and nextUpdatedAt
            // falls back to now, which is harmless: the enabled-only update then matches nothing and the delete
            // reports nothing to do.
            val current = sqlCxt.sqlDb.queryOneEnabled(cxt, selectStmt, mapOf(GD.gedraId to row.gedraId.fullId))
            var deleted: GedraDataRow? = null
            // The write guards (issue #857), under the same lock: deleting a gedra removes every trait it holds, so a
            // guard refusing a change to any of them -- a trait lock -- refuses the delete too. There is no override.
            current?.let { raw ->
                val held = GedraDataRow.extract(gedraService, raw)
                deleted = held
                val guarded = GedraGuardedWrite(
                    held, held.entries.mapNotNull { it[GE.traitId].toOptStr() }.toSet(), null, deletesGedra = true,
                ) {
                    readStateRowUnderLock(cxt, sqlCxt, gedraStatesTable(cxt), held.gedraId)
                        ?.get(GD.data).toJsonMapOrEmpty()[GD.entries].toJsonListOfMaps()
                }
                SchemaService.get(cxt).writeGuards().forEach { it.check(cxt, guarded) }
            }
            SqlTopicUtil.prepForStdUpdate(cxt, table, data, current)
            changed = sqlCxt.sqlDb.executeStatement(cxt, stmt, data)
            // What the hooks let go of with it (issue #1851), in the delete's own transaction.
            if (changed > 0) deleted?.let { held -> SchemaService.get(cxt).writeHooks().forEach { it.afterDelete(cxt, sqlCxt, held) } }
        }
        return changed > 0
    }


    /**
     * Applies a patch across several gedras and reports what became of each edit (issue #337).
     *
     * ### Two phases, and the first one is the whole security story
     *
     * **Admit everything before writing anything.** Every target is resolved, checked against the kind it was
     * grouped under, and read through [queryGedra] with [scope] -- so a caller who may not reach one of them
     * has the *whole* call refused rather than discovering it partway through, with some gedras already
     * changed. It is also why the refusal names the id but never says why: absent, disabled, wrong kind, and
     * out of scope answer alike, so a patch reveals no more than a read would.
     *
     * **Then apply, one topic transaction per target.** Atomicity is per target: each succeeds or fails alone,
     * and the answer says which. That is the arrangement rather than a first cut -- recovery from a partial
     * patch is by **replay**, which is safe because every edit is idempotent by value: a `deleteOrNoOp` of an
     * absent entry is a no-op, an `addOrMerge` refolded over its own result is unchanged, and an
     * `addOrReplace` takes the supplied entry whole (see `applyEdit`). A retry re-applies what already landed
     * and changes nothing but the audit stamps. See "Changing a gedra: the patch" in `docs/design/gedra/entry.md`.
     *
     * Kinds are applied in a fixed order the server chooses (`kindApplyOrder`) rather than the request's, so a
     * caller cannot reorder the phases by reordering their targets.
     *
     * The row is read again inside the transaction. The admit-phase read cannot be reused: it happened outside
     * the lock, and a merge has to work from what is stored now rather than from what was stored a moment ago.
     *
     * A refusal while applying, with more than one target, carries under its extra data the targets that committed
     * ([GPF.committed]), the one refused ([GPF.refused]), and those not attempted ([GPF.notAttempted]) (issue #1307).
     */
    fun patchGedras(
        cxt: KdrCxt,
        targetsByKind: Map<GedraDataType, List<GedraPatchTarget>>,
        scope: ReadScope,
        allowAdditionalTraits: Boolean = false,
    ): List<GedraPatchResult> {
        ServicePrincipals.refuseWrite(cxt, "change a form") // a principal only reads (issue #2033)
        targetsByKind.keys.forEach { requireEntryKind(it) }
        val ordered = kindApplyOrder.mapNotNull { kind -> targetsByKind[kind]?.let { kind to it } }
        val patchCxt = cxt.mkSubContext("patch", oneClient(cxt, ordered))
        // Admit, check and prepare every target before writing anything (the whole security story, issue #337):
        // the `.map` is realized in full before the apply below, so a refusal -- a scope miss, an unsupported
        // trait, or a save-time validation (issue #728) -- rejects the whole patch with nothing written.
        val prepared = ordered.map { (kind, targets) ->
            kind to targets.map { sent ->
                admit(patchCxt, kind, sent, scope)
                // As their types take them (issue #2113) before anything reads them: a key sent two ways is one key.
                val target = coerceTarget(patchCxt, kind, sent)
                checkEditAddresses(patchCxt, kind, target)
                // Only what this call writes: a delete removes a trait rather than storing one, so it is
                // always allowed -- which is what lets an unsupported entry be cleaned up without the flag.
                checkTraitsSupported(
                    patchCxt,
                    kind,
                    target.edits.filterNot { it.action == GedraEditAction.deleteOrNoOp }.map { it.traitId },
                    allowAdditionalTraits,
                )
                prepTargetForSave(patchCxt, kind, target)
            }
        }
        // Applied in order, one transaction per target: a refusal partway through leaves the earlier targets
        // committed. With more than one target, the refusal says so (issue #1307) -- which landed, with their outcomes,
        // which target it is for, and which were never attempted -- since its own message (a trait lock's names the
        // trait and the workflow) does not name the gedra. A patch of one target is refused exactly as before.
        val queue = prepared.flatMap { (kind, targets) -> targets.map { kind to it } }
        val committed = ArrayList<GedraPatchResult>(queue.size)
        for ((i, step) in queue.withIndex()) {
            val (kind, target) = step
            try {
                committed += applyToOne(patchCxt, kind, target, scope)
            } catch (e: KdrException) {
                if (queue.size > 1) {
                    e.extraData[GPF.committed] = committed.map { it.toJsonMap() }
                    e.extraData[GPF.refused] = target.gedraId.fullId
                    e.extraData[GPF.notAttempted] = queue.drop(i + 1).map { it.second.gedraId.fullId }
                }
                throw e
            }
        }
        return committed
    }

    /**
     * [target] with the data of each of its edits as its trait's type takes it ([coercionOf], issue #2113), a delete's too,
     * since it names its entry by key. The field its [GedraPatchTarget.grant] names is kept even where only the server sets it:
     * the server is who is writing it. [cxt] is the patch's one-client sub-context, so its client is the gedra's.
     */
    private fun coerceTarget(cxt: KdrCxt, kind: GedraDataType, target: GedraPatchTarget): GedraPatchTarget {
        val coerced = coercionOf(cxt, kind)
        return target.withEdits(
            target.edits.map { edit ->
                val sent = edit.data ?: return@map edit
                // A replacement is the whole entry. A merge is a fragment, since the stored entry may hold what it leaves out,
                // and a delete is the key alone.
                val data = coerced(edit.traitId, sent, edit.action != GedraEditAction.addOrReplace)
                val granted = target.grant?.takeIf { it.traitId == edit.traitId }?.field
                edit.withData(if (granted in sent && granted !in data) data + sent.filterKeys { it == granted } else data)
            },
        )
    }

    /**
     * Runs the trait save-time functions (issue #728) over each of [target]'s non-delete edits, returning the
     * target with their data prepared -- validated (a throw rejects the patch) or transformed (a calculation).
     * Runs in the admit phase, before any lock, so a merge edit sees only its own fragment, not the merged
     * result (see [GedraPrepForSaveFn]). [cxt] is the patch's one-client sub-context, so its client is the gedra's.
     */
    private fun prepTargetForSave(cxt: KdrCxt, kind: GedraDataType, target: GedraPatchTarget): GedraPatchTarget =
        target.withEdits(
            target.edits.map { edit ->
                val data = edit.data
                if (edit.action == GedraEditAction.deleteOrNoOp || data == null) {
                    edit
                } else {
                    edit.withData(prepForSaveData(cxt, kind, edit.traitId, data, cxt.client))
                }
            },
        )

    /**
     * Refuses a gedra outside the client the **path** named (issue #387).
     *
     * Only ever fires on a client endpoint: on the shared surface `cxt.clientFromPath` is null and this does
     * nothing, so an `allClients` holder reaches across clients there exactly as before.
     *
     * It is what makes a client endpoint's guarantee structural rather than incidental. Scope already stops
     * most cross-client reach, but scope is about who the caller is; this is about where the request was
     * addressed, and the two stop agreeing precisely for the caller whose scope is wide enough not to be
     * stopped. Refused as bad input rather than as "not found", because the request contradicts itself: the
     * path said one client and the id says another, and either half could be the mistake.
     *
     * Theme: #CLCPY.
     */
    private fun checkPathClient(cxt: KdrCxt, gedraId: GedraId) {
        val confined = cxt.clientFromPath ?: return
        if (gedraId.client != confined) {
            throw KdrException.mkInput(
                "'$gedraId' belongs to the client '${gedraId.client}', and this endpoint is the one for " +
                    "'$confined'. Use that client's own endpoint, or the shared one.",
            )
        }
    }

    /**
     * The one client every target belongs to, which the whole patch is then bound to (issue #356).
     *
     * **A patch may not span clients.** Each target names its own gedra, so a caller holding `allClients`
     * could otherwise reach into several at once -- and a client's schema is a property of where the data
     * lives, so a patch spanning two would have two different sets of rules running inside one transaction.
     * Refusing is both simpler to reason about and simpler to say: split it into a patch per client.
     *
     * The answer binds a sub context, so everything downstream -- validating against the right variant, and
     * any later client-specific logic -- reads `cxt.client` and is correct without being handed the client.
     * For a caller without `allClients` this changes nothing: their scope confines them to their own client,
     * so the only client they can name is the one they were already bound to.
     *
     * Note what it does **not** do: choosing a client here never grants reach. `admit` still runs the scope
     * check and the existence check against every target, so naming a gedra in somebody else's client answers
     * 404 rather than borrowing that client's rules.
     */
    private fun oneClient(cxt: KdrCxt, ordered: List<Pair<GedraDataType, List<GedraPatchTarget>>>): String {
        ordered.forEach { (_, targets) -> targets.forEach { checkPathClient(cxt, it.gedraId) } }
        val clients = ordered.flatMap { (_, targets) -> targets.map { it.gedraId.client } }.distinct()
        if (clients.size > 1) {
            throw KdrException.mkInput(
                "A patch targets one client at a time, and this one names ${clients.joinToString(", ")}. " +
                    "A client's schema belongs to where the data lives, so a patch spanning two would apply " +
                    "two sets of rules inside one transaction. Send a patch per client.",
            )
        }
        return clients.firstOrNull() ?: cxt.client
    }

    /**
     * Refuses a target the caller may not reach, or that contradicts the kind it was filed under.
     *
     * One scoped query per target, and it stays one even for a caller who is confined by nothing. The scope is
     * a clause on a query that has to happen anyway: a patch must know the gedra **exists** before entering a
     * transaction for it, because `executeTopicTran` inserts the lock row when it is missing and would
     * otherwise mint a root row for a gedra that never was -- the same trap the delete guards.
     *
     * So the obvious saving is not one. Skipping the check for an `allClients` administrator, or reading
     * ownership out of the id's client segment for a client-scoped one, removes a `where` clause and no round
     * trip: the id says who *would* own the row, never whether there is one. What removes the round trip is
     * the table cache, and until it exists this is a database query per target, which is the right cost for a
     * surface where nearly every caller is an ordinary user confined to their own rows.
     */
    private fun admit(cxt: KdrCxt, kind: GedraDataType, target: GedraPatchTarget, scope: ReadScope) {
        if (target.gedraId.dataType != kind) {
            // The id carries its kind, so a row filed under the wrong group is a request that disagrees with
            // itself. Refused rather than believed, because either half could be the mistake.
            throw KdrException.mkInput(
                "'${target.gedraId}' is a ${target.gedraId.dataType?.name} gedra but was sent under " +
                    "'${kind.name}'. A gedra id already says what kind it is, so the two have to agree.",
            )
        }
        // Reach first (issue #1293): the edits below are judged by how the id's client declares its traits, which a
        // caller who cannot reach the form must not learn by how their patch is refused.
        if (queryGedra(cxt, target.gedraId.fullId, kind, scope) == null) {
            throw KdrException("No ${kind.name} gedra '${target.gedraId}'.", code = EXC.notFound)
        }
    }

    /** Refuses two edits of [target] that name one entry, by their data as it is coerced ([coerceTarget]). */
    private fun checkEditAddresses(cxt: KdrCxt, kind: GedraDataType, target: GedraPatchTarget) {
        // One edit per entry, not per trait: two edits may name two *different* entries of one keyed trait --
        // which is the whole point of a primary key (issue #487) -- but naming one entry twice is still
        // contradictory, a "replace" written twice or a delete racing a merge, with no honest reading. The
        // address is what has to be unique among a target's edits, and for an unkeyed trait the address is the
        // trait, so this stays the one-per-trait rule there.
        val pkFieldsOf = pkFieldsOf(cxt, kind)
        val seenKeys = mutableSetOf<String>()
        for (edit in target.edits) {
            val pkFields = pkFieldsOf(edit.traitId)
            val key = entryKey(edit.traitId, pkFields.map { edit.data?.get(it) })
            if (!seenKeys.add(key)) {
                throw KdrException.mkInput(
                    if (pkFields.isEmpty()) {
                        "The target '${target.gedraId}' asks two things of trait '${edit.traitId}'. A gedra " +
                            "holds one entry per trait, so there is no way to say which of the two was meant."
                    } else {
                        "The target '${target.gedraId}' asks two things of the same '${edit.traitId}' entry " +
                            "(${pkFields.joinToString(", ")} = " +
                            "${pkFields.joinToString(", ") { canonicalKey(edit.data?.get(it)) }}). Two edits " +
                            "may name different entries of a keyed trait, but not one entry twice."
                    },
                )
            }
        }
    }

    /** Applies one target's edits inside its own topic transaction and reports each outcome. */
    private fun applyToOne(
        cxt: KdrCxt,
        kind: GedraDataType,
        target: GedraPatchTarget,
        scope: ReadScope,
    ): GedraPatchResult {
        // Run the whole target on a transaction-scoped context created before the transaction (issue #687): it
        // owns the transaction's session, so the post-write hook's state write reuses it instead of deadlocking
        // on a second connection, and the hook can rebind its owner to the gedra's. It starts as the actor, so
        // the data update stamps the actor into `updatedBy` before any rebind.
        val txCxt = cxt.mkTransactionSubContext(tranPatch)
        val sqlCxt = SqlTopicService.mkSqlCxt(txCxt, gedraDataTopic)
        val table = gedraDataTable(txCxt)
        // The scope rides on the "write" as well as on the admit-phase read, exactly as the delete's does. It is
        // belt and braces -- admitting already refused anything out of reach -- and it costs one clause to
        // make the "write" itself unable to touch a row the caller may not, rather than relying on an earlier
        // phase having been correct.
        val bind = mutableMapOf<String, Any?>()
        val stmt = mkScopedGedraUpdate(sqlCxt, table, scope, "uGedraDataPatch", "c:${GD.data} = :${GD.data}", bind)
        val outcomes = mutableListOf<GedraEditOutcome>()
        SqlTopicTranProvider.executeTopicTran(
            sqlCxt, tranPatch, null, mapOf(GD.gedraId to target.gedraId.fullId),
        ) {
            // Read under the lock: the admit-phase read was for permission, and a merge needs current data.
            val row = readForPatch(txCxt, sqlCxt, table, target.gedraId)
            // The caller's own check on the form as it stands now (issue #856), on the same lock an engagement change
            // takes -- so nothing can move the form's state between the check and the write.
            val statesNow by lazy {
                readStateRowUnderLock(txCxt, sqlCxt, gedraStatesTable(txCxt), target.gedraId)
                    ?.get(GD.data).toJsonMapOrEmpty()[GD.entries].toJsonListOfMaps()
            }
            target.underLock?.let { check -> check(row, statesNow) }
            // A trait hidden from the caller, named at all (issue #2159): before the form's entries are read for the edits,
            // since whether one changes anything, or finds its entry, would say what is stored. Theme: #RDRUL.
            TraitReadRules.requireEdit(txCxt, row, target.edits.mapTo(LinkedHashSet()) { it.traitId }, target.grant) { statesNow }
            // Keyed by trait -- plus its primary-key value when the trait declares one (issue #487) -- because
            // that is how an edit names an entry, and the address is unique. Order is preserved so an unrelated
            // entry does not move when its neighbor changes.
            val pkFieldsOf = pkFieldsOf(txCxt, kind)
            requireAddressable(txCxt, row, target.edits, pkFieldsOf) { statesNow }
            val byKey = keyEntries(row.entries, pkFieldsOf)
            // Stamp the row's audit pair via the shared helper and take back the `updatedAt` it chose. It is
            // strictly past the row's current value (read under this lock), not merely "now": the gedra cache
            // reloads by walking updatedAt forward and skips a row stamped at or before the version it holds, so
            // a re-edit landing in the same millisecond as the last would otherwise be invisible to the cache
            // until the gedra's next write (see SqlTopicUtil.nextUpdatedAt). The entries carry that same instant
            // as their own `updated`, so the row column and the in-JSON stamp cannot disagree.
            val now = checkNotNull(SqlTopicUtil.prepForStdUpdate(txCxt, table, bind, row.updatedAt)) {
                "${GDT.gedraData} must declare ${PF.updatedAt} for a patch to stamp it."
            }
            // The caller's `g-visibleWhen` gates (issue #830), judged per edit against the entry as stored under this lock.
            val gate = gatedWrite(txCxt, kind)
            val defaults = defaultsOf(txCxt, kind)
            val onWrite = writeFunctionsOf(txCxt, kind)
            val writers = writersOf(txCxt, kind)
            val union = clientUnion(txCxt, kind)
            // The computed values the edits leave with nothing that can be stored (issue #2176), by the entry's key.
            val faults = HashMap<String, List<SchWriteFault>>()
            for (edit in target.edits) {
                outcomes.add(
                    GedraEditOutcome(
                        edit.traitId,
                        applyEdit(
                            txCxt, edit, byKey, pkFieldsOf(edit.traitId), now, gate, defaults, onWrite, writers,
                            traitDataTypeIn(union, edit.traitId), faults,
                        ),
                    ),
                )
            }
            keepHeldAsStored(txCxt, row, byKey, pkFieldsOf, outcomes) { statesNow }
            // The registered guards (issue #857) -- a trait lock, say -- on the same lock, once the edits are folded in
            // memory and before anything is written. They judge the traits the edits actually **change** (an edit
            // that leaves its entry as stored is not applied), so re-sending a stored value never trips a lock. Each
            // may refuse (a throw) or hand back state to record with the write (a permitted override's trail).
            val changedTraits = outcomes.filter { it.applied }.map { it.traitId }.toSet()
            val guarded = GedraGuardedWrite(
                row, changedTraits, target.overrideReason, grant = target.grant, entries = byKey.values.toList(),
            ) { statesNow }
            // What a write the server sanctions records with it (issue #1937) -- the trail's event -- follows the guards'.
            val answers = SchemaService.get(txCxt).writeGuards().mapNotNull { it.check(txCxt, guarded) }
            val stateChanges = answers.map { it.stateChange } +
                listOfNotNull(target.grant?.stateChange?.takeIf { _ -> changedTraits.isNotEmpty() })
            // What an approval this write reverses takes with it (issue #2067), whatever the edits did to it. An edit of a
            // trait the gedra did not hold has then changed nothing.
            val removed = answers.flatMapTo(LinkedHashSet()) { it.removesTraits }
            if (removed.isNotEmpty()) {
                byKey.values.removeAll { it[GE.traitId].toOptStr() in removed }
                val had = row.entries.mapNotNullTo(HashSet()) { it[GE.traitId].toOptStr() }
                outcomes.replaceAll { if (it.traitId in removed) GedraEditOutcome(it.traitId, applied = it.traitId in had) else it }
            }
            val entries = byKey.values.toList()
            val faultsAt = byKey.keys.withIndex().associate { (i, key) -> i to faults[key].orEmpty() }
            checkStoredEntries(txCxt, kind, entries, before = row.entries, faults = faultsAt)
            target.checkWritten?.let { check ->
                fun keyOf(edit: GedraEdit) = entryKey(edit.traitId, pkFieldsOf(edit.traitId).map { edit.data?.get(it) })
                check(target.edits.mapNotNull { byKey[keyOf(it)] })
            }
            bind[GD.gedraId] = target.gedraId.fullId
            bind[GD.data] = row.storedData(entries)
            val changed = sqlCxt.sqlDb.executeStatement(txCxt, stmt, bind)
            // Zero rows means the gedra stopped being writable between admitting and applying -- deleted, or
            // moved out of reach. Silence here would report edits as applied that were not, which is the one
            // outcome the answer must never contain.
            if (changed == 0) {
                throw KdrException(
                    "The gedra '${target.gedraId}' could no longer be written when the patch reached it.",
                    code = EXC.notFound,
                )
            }
            // What the guards asked to record with the write (issue #857), as the gedra's owner -- as every state write
            // is -- before the hooks, whose recompute keeps it: it is asserted state.
            if (stateChanges.isNotEmpty()) {
                txCxt.bindTransactionOwner(row.userId, row.client, row.org)
                writeState(txCxt, target.gedraId, stateChanges.fold(statesNow) { acc, change -> change(acc) })
            }
            // The post-write hooks (issue #675), on the same lock the patch holds: the built-in one recomputes
            // this form's derived state from the patched data, so state follows the edit on the raw patch path
            // exactly as on the core details save. `row` carries the post-edit entries so a deriver reads what is stored.
            val prior = row.entries
            row.entries = entries
            fireWriteHooks(txCxt, sqlCxt, row, prior, target.grant, removed)
        }
        return GedraPatchResult(target.gedraId, outcomes)
    }

    /** The row as it stands inside the transaction; absent here means it went between admitting and applying. */
    internal fun readForPatch(
        cxt: KdrCxt,
        sqlCxt: SqlCxt,
        table: KdrTable,
        gedraId: GedraId,
    ): GedraDataRow =
        readDataRowUnderLock(cxt, sqlCxt, table, gedraId)
            ?: throw KdrException("No gedra '$gedraId'.", code = EXC.notFound)

    /**
     * The data row as it stands inside the transaction, or null if it is gone (deleted, or never there). What a
     * derivation under the lock must work from, rather than a copy read before the lock was taken (issue #862).
     */
    private fun readDataRowUnderLock(cxt: KdrCxt, sqlCxt: SqlCxt, table: KdrTable, gedraId: GedraId): GedraDataRow? =
        sqlCxt.sqlDb.queryOneEnabled(cxt, SqlTopicUtil.mkTableSelectStmt(sqlCxt, table), mapOf(GD.gedraId to gedraId.fullId))
            ?.let { GedraDataRow.extract(gedraService, it) }

    /**
     * Puts back as stored each entry of [byKey] that may not be written now ([heldTraits]) and the edits change only in what
     * the server fills, its [outcomes] then saying nothing was applied. A page sends back what it was given, and a
     * computed value gone stale since would otherwise read as a change to the trait, and refuse the whole patch. A change a
     * person made is left for the guard of the rule or the lock to judge.
     */
    private fun keepHeldAsStored(
        cxt: KdrCxt,
        row: GedraDataRow,
        byKey: MutableMap<String, Map<String, Any?>>,
        pkFieldsOf: (String) -> List<String>,
        outcomes: MutableList<GedraEditOutcome>,
        states: () -> List<Map<String, Any?>>,
    ) {
        val changed = outcomes.filter { it.applied }.map { it.traitId }.toSet()
        if (changed.isEmpty()) return
        val held = heldTraits(cxt, row, changed, states)
        if (held.isEmpty()) return
        val stored = keyEntries(row.entries, pkFieldsOf)
        fun keysOf(traitId: String, of: Map<String, Map<String, Any?>>) = of.filterValues { it[GE.traitId].toOptStr() == traitId }.keys
        // The same entries, by key as well as by what a person supplies: a key may itself be a counter's.
        val untouched = (held - ApprovalEdits.editedTraits(cxt, row, byKey.values.toList(), held))
            .filterTo(HashSet()) { keysOf(it, byKey) == keysOf(it, stored) }
        if (untouched.isEmpty()) return
        for ((key, entry) in stored) {
            if (entry[GE.traitId].toOptStr() in untouched) byKey[key] = entry
        }
        outcomes.replaceAll { if (it.traitId in untouched) GedraEditOutcome(it.traitId, applied = false) else it }
    }

    /**
     * Applies one edit to the entries held by trait, returning whether anything changed. A config patch applies
     * the same actions by the same addressing rule in `applyConfigSlotEdits`; the two share their core -- the
     * actions ([applyTo]) and the key an edit must carry ([missingKeyFields]) -- in the kernel (issue #909).
     *
     * The entry an edit names is its `(traitId, primary-key values)` -- the trait alone for a single-instance
     * trait, or the trait plus the key values carried in the edit's own data for a keyed one (issue #487). A
     * supplied [GedraEdit.entryId] never chooses the entry; it is a staleness check on the entry that address
     * resolves to. Treating a mismatch as an error costs nothing and tells a caller working from an older copy
     * so, rather than letting it overwrite whatever replaced the entry it was written against.
     */
    private fun applyEdit(
        cxt: KdrCxt,
        edit: GedraEdit,
        byKey: MutableMap<String, Map<String, Any?>>,
        pkFields: List<String>,
        now: Instant,
        /** The caller's `g-visibleWhen` gates over the entry's data (issue #830); see [gatedWrite]. */
        gate: GatedWrite,
        /** The defaults the merged data leaves out (issue #2087); see [defaultsOf]. */
        defaults: (traitId: String, data: Map<String, Any?>) -> Map<String, Any?>,
        /** The trait's `g-onWrite` functions over the merged data (issue #1501); see [writeFunctionsOf]. */
        onWrite: (traitId: String, data: Map<String, Any?>, stored: Map<String, Any?>?) -> WrittenData,
        /** The trait's lists of who wrote it (`g-writers`, issue #1937); see [writersOf]. */
        writers: (traitId: String, existing: Map<String, Any?>?, data: Map<String, Any?>) -> Map<String, Any?>,
        /** The trait's data type in the caller's client, or null for a trait it does not have. */
        dataType: SchType?,
        /** Where the computed values that cannot be stored go (issue #2176), by the entry's key. */
        faults: MutableMap<String, List<SchWriteFault>>,
    ): Boolean {
        // The entry an edit names: its trait, plus its primary-key values when the trait declares a key (issue
        // #487). The key rides in the edit's own data -- a delete of a keyed trait carries a minimal `{key:
        // value}` -- so one addressing rule covers every action. An edit that omits a key field names no entry.
        missingKeyFields(pkFields, edit.data).firstOrNull()?.let { field ->
            throw KdrException.mkInput(
                "The edit to '${edit.traitId}' targets a trait keyed by '$field', but supplies no value for it, " +
                    "so it names no entry.",
            )
        }
        // The map key [entryKey] mints from the key values is the data side's form of `addressesEntry`: the same
        // values compared the same way ([canonicalKey]), looked up rather than scanned for.
        val key = entryKey(edit.traitId, pkFields.map { edit.data?.get(it) })
        val existing = byKey[key]
        val existingId = existing?.get(GE.entryId).toOptStr()
        if (edit.entryId != null && edit.entryId != existingId) {
            if (existing == null && edit.action == GedraEditAction.deleteOrNoOp) {
                return false // asked to remove a named entry that is not there; that is the "no op" half
            }
            throw KdrException.mkInput(
                "The edit to '${edit.traitId}' names entry '${edit.entryId}', but the gedra holds " +
                    (existingId?.let { "'$it'" } ?: "no matching entry") +
                    ". The copy this edit was written against is out of date.",
            )
        }
        val supplied = edit.data ?: if (edit.action == GedraEditAction.deleteOrNoOp) {
            emptyMap()
        } else {
            throw KdrException.mkInput(
                "The ${edit.action.name} of '${edit.traitId}' carries no data. Only a " +
                    "${GedraEditAction.deleteOrNoOp.name} may leave it out.",
            )
        }
        val existingData = existing?.get(GE.data)?.toJsonMapOrEmpty()
        val assembled = when (val result = edit.action.applyTo(existingData, supplied, edit.owns)) {
            KeyedEdit.NoOp -> return false
            KeyedEdit.Remove -> {
                // Deleting the entry would take a value the caller's gate hides with it (issue #830).
                gate.checkRemoval(edit.traitId, existingData.orEmpty())
                byKey.remove(key)
                return true
            }
            is KeyedEdit.Put -> result.data
        }
        // What the edit's answers rule out of the fields it keeps (issue #2140), for an edit that asks for it.
        fun settled(data: Map<String, Any?>, written: Boolean) =
            if (edit.dropsRuledOut && dataType != null) withoutRuledOut(dataType, data, edit.owns.orEmpty(), written) else data
        // A field the caller's gate hides keeps its stored value (issue #830): left out by a replace from a form that
        // hid it, or sent back unchanged, it stays as it was; a change to it refuses the patch. Before the diff, so an
        // edit that differs only there reads as no change.
        // Then the defaults of what the merged result must have and leaves out (issue #2087), which an edit's own data, a
        // fragment, cannot be given: the entry may hold a value for it.
        // Then the trait's `g-onWrite` functions (issue #1501), on the merged result -- which only exists here, under the
        // lock -- and before the diff, so an edit whose computed values come out as stored still changes nothing.
        // Last, who wrote it (issue #1937): judged on everything else, so an edit changing nothing adds nobody.
        val gated = gate.write(edit.traitId, existingData, settled(assembled, written = false))
        val computed = onWrite(edit.traitId, defaults(edit.traitId, gated), existingData)
        // A computed value may rule a field out too, known only now; the gate still keeps what it hides. The functions then
        // run again without it (issue #2177), as they would at the next recompute.
        val ruled = settled(computed.data, written = true)
        val written = if (ruled == computed.data) {
            computed
        } else {
            onWrite(edit.traitId, gate.write(edit.traitId, existingData, ruled), existingData)
        }
        faults[key] = written.faults
        val data = writers(edit.traitId, existingData, written.data)
        // Diff before stamp (issue #626): an update whose data equals what is stored changes nothing, so the
        // entry -- and its `updated` stamps -- is left as it is, and the edit reports not-applied. Covers a
        // `replace` with identical data and a `merge` that resolves to it. `GedraEditOutcome.applied` then means
        // "changed anything", which is what its schema already documents (and what #592 could not rely on).
        if (entryDataUnchanged(existing, data)) {
            return false
        }
        byKey[key] = mkStoredEntry(cxt, edit.traitId, data, existing, now)
        return true
    }

    /**
     * Refuses trait ids this client does not support, unless the caller asked to write outside its schema
     * (issue #379).
     *
     * Which traits are supported is read off the client's own union rather than recomputed: every branch
     * carries its trait id as a `const`, so `SchVariants.isKnown` is the same answer the validator selects
     * with. Nothing new has to be carried to the request for this.
     *
     * Checked against **what this call writes**, never the whole gedra. A document holding an entry written
     * before -- or under the flag -- stays editable without it, which it would not if the merged set were
     * checked: one legacy entry would make the document permanently unpatchable.
     */
    private fun checkTraitsSupported(
        cxt: KdrCxt,
        kind: GedraDataType,
        traitIds: List<String>,
        allowAdditional: Boolean,
    ) {
        if (allowAdditional || traitIds.isEmpty()) {
            return
        }
        val union = clientUnion(cxt, kind)?.variants ?: return
        val unsupported = traitIds.filterNot { union.isKnown(it) }.distinct()
        if (unsupported.isNotEmpty()) {
            throw KdrException.mkInput(
                "The client '${cxt.client}' does not support " +
                    "${unsupported.joinToString(", ") { "'$it'" }}. Either the trait is misspelled or it " +
                    "belongs to another client; to store it anyway, send " +
                    "'${GDF.allowAdditionalTraits}'.",
            )
        }
    }

    /**
     * Per trait id, the ordered fields of its primary key (issue #487), for [cxt]'s client and [kind] -- empty
     * when the trait is single-instance or is not one this client carries for this kind. Read off the client's
     * compiled entry union, from each trait's data type's `g-primaryKey` (issue #1521), so an entry keys the way
     * the schema that validated it declares, and a reload's types take effect with it.
     */
    internal fun pkFieldsOf(cxt: KdrCxt, kind: GedraDataType): (String) -> List<String> {
        val union = SchemaService.get(cxt).storeFor(cxt.client).types["${GCFG.globalNamespace}.${GU.unionName(kind)}"]
        return { traitId -> traitKeyIn(union, traitId) }
    }

    /**
     * Folds stored [entries] into a map addressed by [entryKey] -- trait id, plus primary-key values for a keyed trait. One
     * no edit can address is held too ([entryKeysOf]), since the map is what a patch stores.
     */
    private fun keyEntries(
        entries: List<Map<String, Any?>>,
        pkFieldsOf: (String) -> List<String>,
    ): LinkedHashMap<String, Map<String, Any?>> {
        val byKey = LinkedHashMap<String, Map<String, Any?>>()
        for ((entry, held) in entries.zip(entryKeysOf(entries, pkFieldsOf))) {
            if (entry[GE.traitId].toOptStr() != null) byKey[held.key] = entry
        }
        return byKey
    }

    /** The map key an entry is held under, and whether it is the entry's own [entryKey], by which an edit addresses it. */
    private class HeldKey(val key: String, val addressed: Boolean)

    /**
     * The map key each of [entries] is held under, in their order: its [entryKey]. An entry stored before its trait was keyed
     * as it is now (issue #2164) may have none, lacking a value of the key, or have that of an entry before it. It is given one
     * by its place among its trait's entries like it, so that none is lost. No [entryKey] can equal it: those go on from the
     * trait id with a digit.
     */
    private fun entryKeysOf(entries: List<Map<String, Any?>>, pkFieldsOf: (String) -> List<String>): List<HeldKey> {
        val seen = HashSet<String>()
        val unaddressed = HashMap<String, Int>()
        return entries.map { entry ->
            val traitId = entry[GE.traitId].toOptStr().orEmpty()
            val own = entryKeyValuesOrNull(entry, pkFieldsOf(traitId))?.let { entryKey(traitId, it) }
            if (own != null && seen.add(own)) {
                HeldKey(own, addressed = true)
            } else {
                HeldKey("$traitId|unaddressed:${unaddressed.merge(traitId, 1, Int::plus)}", addressed = false)
            }
        }
    }

    /**
     * Refuses an edit of a trait [row] holds an entry of that no edit can address ([entryKeysOf], issue #2164): the edit
     * cannot say whether it means that entry, and one that gives its answers with a key would store them a second time. An
     * edit of another trait leaves the entry as stored and is told nothing of it, whoever makes it.
     *
     * The refusal says what is wrong, to a caller who may read the trait. One who may not has been refused already
     * ([TraitReadRules.requireEdit]), but for a write the server sanctions for them, such as taking a step: that is told only
     * that the form needs an administrator, and the same where the edit itself lacks the trait's key, which would otherwise
     * tell a form with such an entry from one without. [states] is the form's state.
     *
     * Theme: #RDRUL.
     */
    private fun requireAddressable(
        cxt: KdrCxt,
        row: GedraDataRow,
        edits: List<GedraEdit>,
        pkFieldsOf: (String) -> List<String>,
        states: () -> List<Map<String, Any?>>,
    ) {
        val held = entryKeysOf(row.entries, pkFieldsOf)
        val hidden by lazy {
            if (TraitReadRules.isServer(cxt)) emptySet() else TraitReadRules.hidden(cxt, row.client, row.userId, states)
        }
        for (edit in edits) {
            val traitId = edit.traitId
            val pkFields = pkFieldsOf(traitId)
            val entry = row.entries.filterIndexed { i, it -> !held[i].addressed && it[GE.traitId].toOptStr() == traitId }.firstOrNull()
            if (entry == null && missingKeyFields(pkFields, edit.data).isEmpty()) continue
            if (traitId in hidden) {
                throw KdrException.mkInput(
                    "This can't be saved until an administrator corrects a problem with this form or with how it is set up.",
                )
            }
            if (entry == null) continue // the edit's own mistake, which applying it says
            entryKeyValues(entry, traitId, pkFields, stored = true) // refuses one that lacks a value of the key
            val alike = if (pkFields.isEmpty()) "" else " with the same ${joinAsPhrase(pkFields.map { "'$it'" })}"
            throw KdrException.mkInput(
                "This gedra holds more than one '$traitId' entry$alike, stored before the trait's key was changed, so an edit " +
                    "cannot say which of them it means -- which is why '$traitId' cannot be edited here. Changing the key of " +
                    "a trait that already has data is a migration: delete and recreate the gedra, or correct those entries.",
            )
        }
    }

    /**
     * The caller's `g-visibleWhen` gates over trait data of [kind] (issue #830), for one write: given a trait, the entry's
     * stored data (null for a new entry) and the data being written, the data to store -- see [keepGatedFields] -- or
     * a 403 naming each gated field the caller tried to change -- and, for a delete, whether removing an entry would
     * take such a value with it (also a 403). `g-visibleWhen` hides a field on the page; this is
     * the other half, so a caller cannot write through the API what the page would not offer them.
     *
     * The gates are judged against the caller's request facts (`CFactRegistry.assemble`) in [cxt]'s client -- the
     * data's, as [clientUnion] reads it -- which is the set the page's delivered cfacts are drawn from, so the page
     * and this agree. Facts are assembled only once a gated field is met, and each expression answered once.
     */
    private fun gatedWrite(cxt: KdrCxt, kind: GedraDataType): GatedWrite {
        val union = clientUnion(cxt, kind)
        val registry by lazy { SchemaService.get(cxt).cfactsFor(cxt.client) }
        val present by lazy { registry.assemble(cxt) }
        val answers = HashMap<String, Boolean>()
        val allows = { expression: String -> answers.getOrPut(expression) { registry.parse(expression).matches(present) } }
        fun dataTypeOf(traitId: String) = traitDataTypeIn(union, traitId)
        fun refuse(traitId: String, paths: List<String>): Nothing = throw KdrException(
            "You may not change ${paths.joinToString(", ") { "'$it'" }} of '$traitId': " +
                "${if (paths.size == 1) "it is" else "they are"} not offered to you, so " +
                "${if (paths.size == 1) "it keeps its" else "they keep their"} stored value.",
            code = EXC.notAuthorized,
        )
        return object : GatedWrite {
            override fun write(traitId: String, stored: Map<String, Any?>?, incoming: Map<String, Any?>): Map<String, Any?> {
                val dataType = dataTypeOf(traitId) ?: return incoming
                val gated = keepGatedFields(dataType, stored, incoming, allows)
                if (gated.refused.isNotEmpty()) refuse(traitId, gated.refused)
                return gated.data
            }

            override fun offers(expression: String): Boolean = allows(expression)

            override fun checkRemoval(traitId: String, stored: Map<String, Any?>) {
                val dataType = dataTypeOf(traitId) ?: return
                if (holdsGatedValue(dataType, stored, allows)) {
                    throw KdrException(
                        "You may not delete this '$traitId' entry: it holds a value that is not offered to you, " +
                            "which would go with it.",
                        code = EXC.notAuthorized,
                    )
                }
            }
        }
    }

    /** The data type of [traitId] in [cxt]'s client, for gedras of [kind], or null for a trait it does not have. */
    internal fun dataTypeOf(cxt: KdrCxt, kind: GedraDataType, traitId: String): SchType? = traitDataTypeIn(clientUnion(cxt, kind), traitId)

    /**
     * Whether [cxt]'s caller is offered [field] of [traitId]'s data: it has no `g-visibleWhen` gate, or the caller passes
     * it. For a read that answers about one field by name.
     */
    fun offersField(cxt: KdrCxt, kind: GedraDataType, traitId: String, field: String): Boolean {
        val gate = traitDataTypeIn(clientUnion(cxt, kind), traitId)?.properties?.get(field)?.visibleWhen ?: return true
        return gatedWrite(cxt, kind).offers(gate)
    }

    /**
     * Trait data of [kind] as a client's own endpoint takes it from a request (issue #2113), given the trait, the data sent,
     * and whether that is a fragment, a merge's, rather than the whole: coerced by the trait's data type in [cxt]'s client, as
     * [clientUnion] reads it. Text is trimmed, a blank is left out, `"5"` is a number where the type says so, a day or a moment
     * has its one form, what only the server sets is dropped, and the defaults of what the data must have are filled in. A
     * fragment is given no defaults, and a blank in it stays, as null, since the entry may hold a value for either.
     *
     * The shared endpoint and an import take a client's trait as plain JSON, so it is done here, where every write passes, and
     * each stores the same data. Done again to data an endpoint coerced, it changes nothing. A value the type cannot take is
     * left as it was sent, and [checkStoredEntries] refuses it. The data unchanged for a trait this client does not have.
     */
    private fun coercionOf(
        cxt: KdrCxt,
        kind: GedraDataType,
    ): (traitId: String, data: Map<String, Any?>, fragment: Boolean) -> Map<String, Any?> {
        val union = clientUnion(cxt, kind)
        val whole = SchOpts(forInput = true, keepAdditionalProperties = true, zone = cxt.clientTimeZone)
        return { traitId, data, fragment ->
            traitDataTypeIn(union, traitId)
                ?.let { coerceAndValidate(it, data, whole.withSkipCompleteness(fragment)).value.toJsonMapOrEmpty() } ?: data
        }
    }

    /**
     * Trait data of [kind] with the defaults of the properties it must have and leaves out (issue #2087), given the trait
     * and the data, by the trait's data type in [cxt]'s client, as [clientUnion] reads it ([withDefaults]), and without what a
     * merge cleared ([withoutCleared]). For data that is already coerced ([coercionOf]) and has changed since: gated, or merged
     * from an edit. The data unchanged for a trait this client does not have.
     */
    private fun defaultsOf(cxt: KdrCxt, kind: GedraDataType): (String, Map<String, Any?>) -> Map<String, Any?> {
        val union = clientUnion(cxt, kind)
        return { traitId, data -> traitDataTypeIn(union, traitId)?.let { withDefaults(it, withoutCleared(it, data)) } ?: data }
    }

    /**
     * [entries] of [kind], each sent whole, as their traits' types take them ([coercionOf]). One with no data is as it was
     * sent, for whoever reads it to refuse. Never for a patch's edits, whose data may be a fragment.
     */
    internal fun coerceEntries(cxt: KdrCxt, kind: GedraDataType, entries: List<Map<String, Any?>>): List<Map<String, Any?>> {
        val coerced = coercionOf(cxt, kind)
        return entries.map { entry ->
            val traitId = entry[GE.traitId].toOptStr()
            val data = entry[GE.data] as? Map<*, *>
            if (traitId == null || data == null) entry else entry + (GE.data to coerced(traitId, data.toJsonMapOrEmpty(), false))
        }
    }

    /**
     * Trait data of [kind] as its `g-onWrite` functions leave it (issue #1501), given the trait, the data a write would
     * store, and the entry's data as stored before it, or null for a new entry (issue #2032): the functions of the
     * trait's data type in [cxt]'s client -- the data's, as [clientUnion] reads it -- run in order. The data unchanged
     * for a trait whose type declares none, or that this client does not carry.
     *
     * Then the defaults a condition on a computed value asks for (issue #2111), of the data or of an object in it, which
     * could not be read until now. When that fills one in, the functions run once more over the data that has it (issue
     * #2177), as the next recompute would: a function that reads the default would otherwise be a write late, and
     * `stampWhen` would by then take its condition for true already. They are given the stored data brought up to date in
     * the same way, so a default only the configuration has added is no event at a recompute.
     *
     * With the data, the computed values that could not be stored and that the write is to answer for (issue #2176), of the
     * last run, whose data it is. None at a recompute.
     */
    private fun writeFunctionsOf(cxt: KdrCxt, kind: GedraDataType): (String, Map<String, Any?>, Map<String, Any?>?) -> WrittenData {
        val union = clientUnion(cxt, kind)
        val schema = SchemaService.get(cxt)
        // Worked out once for each trait written, since it walks the whole type.
        val awaiting = HashMap<String, Boolean>()
        return { traitId, data, stored ->
            val dataType = traitDataTypeIn(union, traitId)
            val functions = dataType?.let { schema.writeFunctionsFor(cxt, it) }.orEmpty()
            fun run(over: Map<String, Any?>, before: Map<String, Any?>?): WrittenData {
                if (functions.isEmpty()) return WrittenData(over, emptyList())
                val faults = mutableListOf<SchWriteFault>()
                return WrittenData(runWriteFunctions(cxt, functions, over, before, faults), faults)
            }
            val computed = run(data, stored)
            if (dataType != null && awaiting.getOrPut(traitId) { awaitsWriteWithin(dataType) }) {
                fun filled(computed: Map<String, Any?>) = withDefaults(dataType, computed, written = true)
                val whole = filled(computed.data)
                if (whole === computed.data) {
                    computed
                } else {
                    // A recompute passes the stored data as both, and does so here too.
                    val before = if (stored === data) whole else stored?.let { filled(run(it, it).data) }
                    run(whole, before).let { WrittenData(filled(it.data), it.faults) }
                }
            } else {
                computed
            }
        }
    }

    /** An entry's data as its trait's write functions leave it, and the computed values they could not store (issue #2176). */
    private class WrittenData(val data: Map<String, Any?>, val faults: List<SchWriteFault>)

    /**
     * What to refuse an entry for that has these failures and the [faults] of its computed values (issue #2176), each with the
     * value to say of it, if any. A fault that only follows from an answer refused here is left out, since the answer is what
     * there is to correct. So is any failure of a field missing or not allowed: without its computed values, an entry lacks
     * fields nobody fills in, and a condition that reads one is judged by its absence.
     */
    private fun List<SchFailure>.withFaults(faults: List<SchWriteFault>): List<Pair<SchFailure, Any?>> {
        if (faults.isEmpty()) return map { it to null }
        val wrong = filter { it.code != SchFailCode.missingRequired && it.code != SchFailCode.notAllowed }
        val own = faults.filterNot { fault ->
            fault.reads.any { read -> wrong.any { isPathAtOrBelow(it.path, childPath(GE.data, read)) } }
        }
        return wrong.map { it to null } + own.map { it.failure.copy(path = childPath(GE.data, it.failure.path)) to it.value }
    }

    /**
     * Trait data of [kind] with its `g-writers` lists kept (issue #1937): given the trait, the entry's data as stored
     * (null for a new entry), and the data a write would store, each such top-level field of the trait's data type holds
     * the people it held -- whatever the write supplied, since no caller sets it -- and, when the write changes the rest
     * of the data and is a person's, them too. A system write, or one changing nothing else, adds nobody, so a re-sent
     * entry stays unchanged and a recompute never touches it. The data unchanged for a trait whose type has no such field.
     */
    private fun writersOf(
        cxt: KdrCxt,
        kind: GedraDataType,
    ): (String, Map<String, Any?>?, Map<String, Any?>) -> Map<String, Any?> {
        val union = clientUnion(cxt, kind)
        val person = cxt.userProfile.takeIf { it.isRowBacked }?.userId?.toString()
        return { traitId, existing, data ->
            val fields = traitDataTypeIn(union, traitId)?.properties.orEmpty().filterValues { it.valueType.writers }.keys
            if (fields.isEmpty()) {
                data
            } else {
                val changed = existing == null || !jsonEquals(existing, data, ignoreKeys = fields)
                var out = data - fields
                for (field in fields) {
                    val prior = existing?.get(field).toJsonListOrEmpty().mapNotNull { it.toOptStr() }
                    val held = if (changed && person != null && person !in prior) prior + person else prior
                    if (held.isNotEmpty()) out = out + (field to held)
                }
                out
            }
        }
    }

    /**
     * [client]'s entry union for [kind] (issue #1838), or null on a node with no compiled schema for it: what the files a
     * stored entry names are read by. The store [cxt] has pinned when it is bound to [client] -- a write's, so its links
     * are read by the very types its entries were validated against -- else the client's current one, for a read whose
     * caller is of another client.
     */
    fun entryUnion(cxt: KdrCxt, client: String, kind: GedraDataType): SchType? {
        val store = if (cxt.client == client) cxt.getClientSchema() else SchemaService.get(cxt).storeFor(client)
        return store.types["${GCFG.globalNamespace}.${GU.unionName(kind)}"]
    }

    /** The entry union as [cxt]'s client sees it, or null on a node with no compiled schema for it. */
    private fun clientUnion(cxt: KdrCxt, kind: GedraDataType) =
        cxt.getClientSchema()
            .types["${GCFG.globalNamespace}.${GU.unionName(kind)}"]

    /**
     * Checks what is about to be stored against the schema of the client it is being stored **in** (issue
     * #356) -- `cxt.client`, which the caller has bound to the data's own client. Against the entry union, so
     * what is checked is the **stored** shape rather than the "sent" one.
     *
     * This is the strict half of case (a). An endpoint's *published* input type stays global, so the form
     * shows global traits and `RequestService`'s path-keyed type caches stay sound; a client's own trait
     * arrives on the union's default branch as plain JSON and would pass unexamined. Here it is checked
     * properly, against the definitions its own client declared, having been coerced by them ([coercionOf]).
     * Permissive at the edge, strict where it is stored.
     *
     * The variant is the **data's**, never the caller's, and the distinction only shows for a caller holding
     * `allClients`: a client narrows a type so that data living there is valid for that client's users, which
     * is a fact about the destination rather than about who did the writing. For everybody else the two are
     * the same client, since their scope confines them to it.
     *
     * The edit was already validated on the way in, so why again? Two reasons, and this is now the **only**
     * place either is caught. A **merge** produces something neither half was: the stored data and the supplied
     * keys each satisfied the trait alone, and their union may not -- a stored `approved: true` beside a newly
     * merged `rejectionReason` is two valid halves making one invalid entry. And **completeness** is settled
     * here at all because an edit's `data` is a fragment on the way in (`g-optionalContents`, issue #487):
     * its fields are type-checked, but its `required` is not, so an edit may carry only what it changes -- a
     * delete its key, a merge its page's fields. So the assembled result is validated with `required` on, which
     * catches an incomplete add or a merge that leaves a required field unfilled; a delete leaves no entry to
     * check. This is what lets a keyed trait with a required non-key field be deleted by its key alone, which
     * the old on-the-way-in `required` check refused.
     *
     * **A write is judged by what it changes** (issue #2139). [before] is the form as stored; empty for a create. An entry
     * the write leaves as it was is not judged at all, and one it changed is refused only for a problem it caused: one the
     * stored entry did not have, or in a value the write set ([causedBy]). A rule tightened over stored data would otherwise
     * refuse every edit of a form holding an old answer, naming a field the person may not have on their page. The old
     * problem is not lost: the form's state is worked out again after the write, and reads as invalid. So an entry stored
     * before its trait was keyed as it is now (issue #2164) may go on without a key, or with another's, though no new one may.
     *
     * **An entry whose computed value cannot be stored is refused too** ([faults], issue #2176), as [withFaults] says.
     */
    private fun checkStoredEntries(
        cxt: KdrCxt,
        kind: GedraDataType,
        entries: List<Map<String, Any?>>,
        before: List<Map<String, Any?>> = emptyList(),
        /**
         * Missing fields not to refuse, by entry index and path (`data.number`): a counter's that the server fills once
         * the check has passed (issue #1852). Anything else wrong with them is still refused.
         */
        excused: Set<Pair<Int, String>> = emptySet(),
        /** The computed values the write could not store and answers for, by entry index ([writeFunctionsOf]). */
        faults: Map<Int, List<SchWriteFault>> = emptyMap(),
    ) {
        val pkFieldsOf = pkFieldsOf(cxt, kind)
        val storedAt = if (before.isEmpty()) emptyMap() else keyEntries(before, pkFieldsOf)
        val keys = if (storedAt.isEmpty()) emptyList() else entryKeysOf(entries, pkFieldsOf)
        // One with no key of its own in the form as stored is not this write's doing.
        val judged = if (storedAt.isEmpty()) entries else entries.filterIndexed { i, _ -> keys[i].addressed || keys[i].key !in storedAt }
        // A key the server has yet to fill is judged once it has (issue #1852).
        checkEntryKeys(if (excused.isEmpty()) judged else judged - keyedByEmptyCounter(cxt, kind, entries), pkFieldsOf)
        val union = clientUnion(cxt, kind) ?: return
        val failures = entries.flatMapIndexed { i, entry ->
            val stored = if (storedAt.isEmpty()) null else storedAt[keys[i].key]
            if (stored === entry) return@flatMapIndexed emptyList()
            validate(union, entry).filterNot { it.code == SchFailCode.missingRequired && (i to it.path) in excused }
                .causedBy(stored, entry) { validate(union, stored) }
                .withFaults(faults[i].orEmpty())
                .map { (failure, value) ->
                    EntryFailure.of(union, entry, failure, more = value?.let { mapOf(UNQ.value to it.fmt()) }.orEmpty())
                }
        }
        if (failures.isNotEmpty()) {
            throw entryFailuresException("The patch would leave ${failures.size} problem(s) in the stored entries:", failures)
        }
    }

    /** The map key [entry] is addressed by ([entryKey]), a key field it leaves out read as empty. */
    private fun addressOf(entry: Map<String, Any?>, pkFieldsOf: (String) -> List<String>): String {
        val traitId = entry[GE.traitId].toOptStr().orEmpty()
        val data = entry[GE.data].toJsonMapOrEmpty()
        return entryKey(traitId, pkFieldsOf(traitId).map { data[it] })
    }

    /**
     * The [failures] of a request's input that its edits of the form [gedraId] are to answer for (issue #2139): all but those
     * in an entry the form already has the same way, which sending it back unchanged does not cause ([causedBy]). [sent] is
     * each entry the request edits, by the path its failures start with. An endpoint of a client's own validates trait data
     * as it arrives, before the form is read, so what [checkStoredEntries] would let through is let through here first;
     * under the lock it judges the write all the same.
     *
     * Read as the caller reads the form, so a problem in a trait hidden from them, or in a form out of their reach, stands:
     * excusing one would say what is stored there.
     *
     * Themes: #RDRUL, #RDSCP.
     */
    fun failuresOfEdits(
        cxt: KdrCxt,
        kind: GedraDataType,
        gedraId: String?,
        sent: Map<String, Map<String, Any?>>,
        failures: List<SchFailure>,
    ): List<SchFailure> {
        // Before the form is read: a patch may name many, and most have no part in a failure.
        if (gedraId == null || failures.none { f -> sent.keys.any { isPathAtOrBelow(f.path, it) } }) return failures
        val row = try {
            queryGedra(cxt, gedraId, kind, ReadScopeRules.forCaller(cxt))
        } catch (_: KdrException) {
            null // an id that names no form is refused by the write, or with these failures
        } ?: return failures
        val clientCxt = cxt.mkSubContext("storedProblems", row.client)
        val union = clientUnion(clientCxt, kind) ?: return failures
        val pkFieldsOf = pkFieldsOf(clientCxt, kind)
        val storedAt = TraitReadRules.shown(cxt, row).entries.associateBy { addressOf(it, pkFieldsOf) }
        val excused = HashSet<SchFailure>()
        for ((at, entry) in sent) {
            val here = failures.filter { isPathAtOrBelow(it.path, at) }
            if (here.isEmpty()) continue
            val stored = storedAt[addressOf(entry, pkFieldsOf)] ?: continue
            val inEntry = here.associateBy { it.copy(path = it.path.removePrefix(at).removePrefix(".")) }
            val caused = inEntry.keys.toList().causedBy(stored, entry) { validate(union, stored) }.toSet()
            inEntry.filterKeys { it !in caused }.values.forEach { excused.add(it) }
        }
        return failures.filterNot { it in excused }
    }

    /**
     * Serves [listGedras] from [dataCache], or returns null when it cannot -- a **genuine** SQL fallback, unlike
     * the by-id [cachedGedra] whose miss [queryGedra] now trusts as an absence: a listing scope with no client
     * key is structurally uncacheable (below), not merely missing. Either way the cache only narrows to the rows
     * SQL would return and never widens.
     *
     * **It can only serve a scope that names a client.** The `clientKind` index is keyed by client (issue
     * #363: cache by client, and by kind within a client), so a scope with no client -- an `allClients`
     * administrator reading every client, or an ordinary user whose scope carries only a `userId` -- has no
     * key to look up and falls back to SQL. That is not a gap the index should close: a user's *own* gedras
     * are reached by building their derived id and hitting the primary-key map, which is why there is no
     * `userId` index; the listing shape the index exists for is the client-wide one an administrator runs.
     *
     * The result **equals the SQL path** for the shapes it serves, step for step. `rowsForClientKind` is the
     * cache's copy of the SQL `where` for a client-scoped listing (both are client+kind, enabled only --
     * disabled rows are tombstones the index omits); [admitsRow] narrows an organization scope the way the
     * SQL `org` predicate would; the sort is the SQL `order by`; and [limit] caps the ordered, scoped list
     * last -- exactly where `listGedras` applies it, since its SQL carries no `limit` either. Extraction comes
     * after the cap, so only the rows actually returned are built, which the SQL path (extracting its whole
     * matched set) does not bother to do.
     */
    private fun cachedListGedras(
        cxt: KdrCxt,
        kind: GedraDataType,
        scope: ReadScope,
        limit: Int,
        offset: Int,
        rowFilter: ((GedraDataRow) -> Boolean)?,
        sort: GedraSort?,
        stateFilter: GedraStateFilter?,
        shownAs: ((List<GedraDataRow>) -> List<GedraDataRow>)?,
    ): GedraListPage? {
        val cache = dataCache ?: return null
        val client = scope.client ?: return null
        cache.checkRefresh(cxt)
        val matched = GedraDataCache.rowsForClientKind(cache, client, kind.name).asSequence()
            .map { it.value }
            .filter { admitsRow(scope, it) }
            .sortedWith(gedraListOrder)
            .toList()
        // No search: extraction is deferred past the page window, so only the rows actually returned are built,
        // and `numAvailable` is the whole scope-matched set. `rowsMatched` means what the SQL path's does --
        // how many rows the scope admitted, not how many the page returned.
        if (rowFilter == null && sort == null && stateFilter == null) {
            explainScope(cxt, scope, "cache:${GDX.clientKind}", matched.size)
            val page = shown(matched.asSequence().drop(offset).take(limit).map { GedraDataRow.extract(gedraService, it) }.toList(), shownAs)
            return GedraListPage(page, matched.size)
        }
        // A search or a chosen sort runs in memory over the client+kind index before paging (issues #538, #666):
        // every scope-matched row is extracted so its display value can be tested and ordered, `numAvailable` is
        // the count that survived, and the page and its total are both over that set. A sort re-orders the
        // matched-and-filtered rows in place of the default; the same shape filters/orders the SQL path's rows.
        val extracted = shown(applyStateFilter(cxt, matched, scope, stateFilter).map { GedraDataRow.extract(gedraService, it) }, shownAs)
        val filtered = (rowFilter?.let { extracted.filter(it) } ?: extracted).toList()
        val ordered = sort?.let { orderBySort(filtered, it) } ?: filtered
        explainScope(cxt, scope, "cache:${GDX.clientKind}", ordered.size)
        val page = ordered.asSequence().drop(offset).take(limit).toList()
        return GedraListPage(page, ordered.size)
    }

    /**
     * Every gedra of [kind] within [scope], most recently written first (issue #562), capped at [limit].
     *
     * Scope and the enabled flag are both SQL, so the rows that come back are already the rows the caller may
     * see; [limit] is applied afterward, which makes it a cap on what is returned rather than an exact page.
     * That is the arrangement #310 asked for on the way to holding this data in memory, and it is `listUsers`'
     * arrangement too.
     *
     * A client-scoped listing is served from [dataCache] first ([cachedListGedras]); the SQL below is the
     * fall-back for that and the whole answer for a scope the cache cannot key on.
     *
     * [shownAs], when given, is how the caller is shown the rows (issue #2078, a trait's read rule): applied to them all
     * once they are extracted, before [rowFilter] or [sort] reads one, so a search or a sort can no more find a form by a value
     * the caller is not shown than the page can show it. Theme: #RDRUL.
     *
     * The prepared statement is named for the kind **and** the scope's shape, because both change the SQL.
     * Statements are cached by name, so two shapes sharing one name would serve whichever query ran first --
     * and the failure would be a listing quietly scoped to somebody else's width.
     */
    fun listGedras(
        cxt: KdrCxt,
        kind: GedraDataType,
        scope: ReadScope,
        limit: Int,
        offset: Int = 0,
        rowFilter: ((GedraDataRow) -> Boolean)? = null,
        sort: GedraSort? = null,
        stateFilter: GedraStateFilter? = null,
        shownAs: ((List<GedraDataRow>) -> List<GedraDataRow>)? = null,
    ): GedraListPage {
        // `_debug=dataFromSql` bypasses the cache for diagnosis, the same tag `queryGedra` honors; the SQL below
        // is then taken for every scope, not only the no-client shapes the cache cannot key on.
        if (!cxt.hasDebugDiagnostic(GDBG.dataFromSql)) {
            cachedListGedras(cxt, kind, scope, limit, offset, rowFilter, sort, stateFilter, shownAs)?.let { return it }
            dataCache?.guardFallback(cxt)
        }
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraDataTopic)
        val table = gedraDataTable(cxt)
        val data = mutableMapOf<String, Any?>(GD.gedraKind to kind.name)
        val conditions = mutableListOf("c:${GD.gedraKind} = :${GD.gedraKind}")
        conditions.addAll(SqlScopeUtil.scopeConditions(scope, table, data))
        // A disabled row is one that is not there. A literal rather than a bind: it is a constant of the query
        // rather than an input to it, and binding it would suggest a caller could choose.
        conditions.add("c:${PF.enabled} = true")
        val stmt = SqlStmtUtil.prepareSql(
            sqlCxt, "qGedraData${GU.gedraName(kind)}${scope.shapeKey}", table.columns,
            // Most recently written first (issue #562), with the id as the tiebreak so the order is *total*.
            // Two documents written in the same millisecond share an `updatedAt`, and without a second key
            // their relative order would be whatever the database felt like -- which is the sort of thing that
            // shows up as a test that usually passes. The id works as one because its base is the project's
            // time-sortable unique id. Must stay in step with `gedraListOrder`, the cache's copy of this order.
            "select * from t:${GDT.gedraData} where ${conditions.joinToString(" and ")} " +
                "order by c:${PF.updatedAt} desc, c:${GD.gedraId} desc",
        )
        var rows: List<Map<String, Any?>> = emptyList()
        sqlCxt.sqlDb.withSession(cxt) {
            rows = sqlCxt.sqlDb.queryStatement(cxt, stmt, data)
        }
        // `rows` is the whole scoped, ordered set (the SQL carries no limit). Without a search, the page window
        // is applied here -- the same place `limit` always was -- and extraction is after it, so only the
        // returned rows are built; `numAvailable` is the whole set, matching the cache path.
        if (rowFilter == null && sort == null && stateFilter == null) {
            explainScope(cxt, scope, stmt.name, rows.size)
            val page = rows.asSequence()
                .drop(offset)
                .take(limit)
                .map { GedraDataRow.extract(gedraService, it) }
                .toList()
                .let { shown(it, shownAs) }
            return GedraListPage(page, rows.size)
        }
        // The SQL fallback filters and sorts after its query (issues #538, #666): a display value is not a
        // column, so neither a `where` nor an `order by` can reach it. Every scoped row is extracted, filtered,
        // ordered, then paged -- the stated in-memory ceiling, the same shape the cache path applies.
        val extracted = shown(applyStateFilter(cxt, rows, scope, stateFilter).map { GedraDataRow.extract(gedraService, it) }, shownAs)
        val filtered = (rowFilter?.let { extracted.filter(it) } ?: extracted).toList()
        val ordered = sort?.let { orderBySort(filtered, it) } ?: filtered
        explainScope(cxt, scope, stmt.name, ordered.size)
        val page = ordered.asSequence().drop(offset).take(limit).toList()
        return GedraListPage(page, ordered.size)
    }

    /** [rows] as [shownAs] shows them to the caller, when given: all at once, so what it reads for them is read in a batch. */
    private fun shown(rows: List<GedraDataRow>, shownAs: ((List<GedraDataRow>) -> List<GedraDataRow>)?): List<GedraDataRow> =
        shownAs?.invoke(rows) ?: rows

    /**
     * Narrows the **stored** [rows] to those whose state entries satisfy [stateFilter] (issue #695, the
     * status filter) -- a predicate over a row's state rather than over the row, since the status lives in
     * the states table. Runs on the raw rows, **before** extraction, on both listing paths: it needs only each
     * row's id, which the stored map carries, so a status-only filter extracts just the survivors rather than
     * every scope-matched row (the trait filter and the sort, which read display values, still extract what
     * reaches them). Before sort and paging, so the page and its `numAvailable` are over the matched set. One
     * batch [readStates] over the rows, read with the same [scope] that admitted them: outside a transaction the
     * states cache is whole and trusted, so this is a map lookup per row, and a row with no state row gets an
     * empty list -- which a status filter matches nothing against. The predicate is generic over the entries, so
     * a second form-singleton status composes with this one. The filter is handed every row first
     * ([GedraStateFilter.prepare]), so what it needs about their owners is read once for them all.
     */
    private fun applyStateFilter(
        cxt: KdrCxt,
        rows: List<Map<String, Any?>>,
        scope: ReadScope,
        stateFilter: GedraStateFilter?,
    ): List<Map<String, Any?>> {
        val test = stateFilter ?: return rows
        if (rows.isEmpty()) return rows
        val ids = rows.map { gedraService.readId(it[GD.gedraId].toOptStr() ?: "") }
        // Off the cache, each row's state comes with its assignees pulled out (issue #1937), for a filter to compare first.
        val cached = if (statesCache != null && !cxt.hasDebugDiagnostic(GDBG.stateFromSql)) {
            ids.associate { it.fullId to cachedStateRow(cxt, it, scope) }
        } else {
            null
        }
        val stateRows = rows.mapIndexed { i, row ->
            GedraStateRow(ids[i], row[PF.userId].toOptLong(), cached?.get(ids[i].fullId)?.assignees)
        }
        @Suppress("IfThenToElvis")
        val states = if (cached != null) {
            cached.mapValues { (_, row) -> row?.let { GedraStatesCache.stateEntriesOf(it.row) }.orEmpty() }
        } else {
            readStates(cxt, ids, scope)
        }
        test.prepare(stateRows)
        return rows.filterIndexed { i, _ -> test.keeps(stateRows[i], states[stateRows[i].gedraId.fullId].orEmpty()) }
    }

    /**
     * A chosen sort over a gedra listing (issue #666): [keyOf] gives the row's value for the sort column (a
     * display value, or a protocol date as text), compared as [kind] in the [descending] direction -- in the order of
     * the column's [choices] when it has some (issue #1500). Composed with the id tiebreak so the order stays total;
     * the default order applies when no sort is chosen.
     *
     * [prepare], when set, is handed the whole matched set once before any key is read -- the hook a sort key
     * that needs a batch read (the owner name, issue #666) uses to resolve every row in one query instead of one
     * per [keyOf] call.
     */
    class GedraSort(
        val kind: UsageKind,
        val descending: Boolean,
        val prepare: ((List<GedraDataRow>) -> Unit)? = null,
        val choices: List<SchOption> = emptyList(),
        val keyOf: (GedraDataRow) -> String,
    ) {
        /** [choices] by place, built once for the sort's comparisons. */
        val choiceRanks: Map<String, Int> = choiceRanks(choices)
    }

    /** [rows] ordered by [sort] (issue #666): [GedraSort.prepare] run once over the whole set, then each row's key
     *  computed **once** and compared by kind and direction, with the id descending as the total tiebreak (as the
     *  default order ends). */
    private fun orderBySort(rows: List<GedraDataRow>, sort: GedraSort): List<GedraDataRow> {
        sort.prepare?.invoke(rows)
        return rows.map { it to sort.keyOf(it) }
            .sortedWith(
                Comparator { a, b ->
                    val c = compareForSort(a.second, b.second, sort.kind, sort.descending, sort.choiceRanks)
                    if (c != 0) c else b.first.gedraId.fullId.compareTo(a.first.gedraId.fullId)
                },
            )
            .map { it.first }
    }

    /** One page of a gedra listing: the [rows] returned, and [numAvailable] -- how many the scope admits in all. */
    class GedraListPage(val rows: List<GedraDataRow>, val numAvailable: Int)

    /**
     * The state entries of **every live gedra** of [kind] that [scope] admits (issue #791), keyed by gedra id --
     * what a listing's summary is computed over, which is everything the caller may see rather than one page.
     *
     * Only the ids come from the data rows: a deleted gedra keeps its state row (a delete disables the data row
     * alone), so the live set is read from the data side and the states are then read for exactly those ids,
     * each scope-checked again as [readStates] always does. A client-carrying scope is served from the data
     * cache's client+kind index, as [listGedras] is; any other scope asks SQL for the ids alone, under the same
     * [SqlScopeUtil] conditions -- a narrow query, since an ordinary user's scope is their own forms, and the
     * all-clients scope is an administrator's.
     */
    fun statesInScope(cxt: KdrCxt, kind: GedraDataType, scope: ReadScope): Map<GedraId, List<Map<String, Any?>>> {
        val ids = liveIdsInScope(cxt, kind, scope).associateWith { GedraId.parse(it) }
        return readStates(cxt, ids.values.toList(), scope).mapKeys { (fullId, _) -> ids.getValue(fullId) }
    }

    /**
     * [statesInScope] with each gedra's owner (issue #1600): what a pass asking whether the caller is a form's owner --
     * the workflow pages' "mine" counts -- reads. In no particular order; a gedra with no state entries is left out.
     */
    fun stateRowsInScope(cxt: KdrCxt, kind: GedraDataType, scope: ReadScope): List<Pair<GedraStateRow, List<Map<String, Any?>>>> {
        val rows = liveRowsInScope(cxt, kind, scope).map { (id, owner) -> GedraStateRow(GedraId.parse(id), owner) }
        val states = readStates(cxt, rows.map { it.gedraId }, scope)
        return rows.mapNotNull { row -> states[row.gedraId.fullId]?.let { row to it } }
    }

    /** The full ids of [client]'s live gedras of [kind], from the cache: what a batch job walks (issue #793). */
    fun liveGedraIds(cxt: KdrCxt, kind: GedraDataType, client: String): List<String> =
        liveIdsInScope(cxt, kind, ReadScope.ofClient(client))

    /**
     * How many live gedras of [kind] [client] holds (issue #904) -- what the clients overview shows for its forms.
     * Client-wide, from the same cache index [liveGedraIds] reads (or its SQL fallback); the ids are in hand
     * anyway, and at the sizes a client holds a count query would save nothing worth a second path.
     */
    fun countLiveGedras(cxt: KdrCxt, kind: GedraDataType, client: String): Int = liveGedraIds(cxt, kind, client).size

    /**
     * Whether [client] holds any live gedra of [kind] (issue #1639) -- a new client's checklist's "a first form". From the
     * cache's client-and-kind index without reading out a single id, else as [liveGedraIds] reads them.
     */
    fun hasLiveGedras(cxt: KdrCxt, kind: GedraDataType, client: String): Boolean {
        val cache = dataCache
        if (cache != null && !cxt.hasDebugDiagnostic(GDBG.dataFromSql)) {
            cache.checkRefresh(cxt)
            return GedraDataCache.rowsForClientKind(cache, client, kind.name).isNotEmpty()
        }
        return liveGedraIds(cxt, kind, client).isNotEmpty()
    }

    /**
     * The full ids of the live gedras of [kind] that [scope] admits (issue #981) -- [liveGedraIds] for a scope narrower
     * than a whole client, such as an administrator confined to their organization.
     */
    fun liveGedraIdsInScope(cxt: KdrCxt, kind: GedraDataType, scope: ReadScope): List<String> = liveIdsInScope(cxt, kind, scope)

    /** The full ids of the live gedras of [kind] that [scope] admits, from the cache when it can key on the scope. */
    private fun liveIdsInScope(cxt: KdrCxt, kind: GedraDataType, scope: ReadScope): List<String> =
        liveRowsInScope(cxt, kind, scope).map { it.first }

    /** [liveIdsInScope], each id with its owner's user id. */
    private fun liveRowsInScope(cxt: KdrCxt, kind: GedraDataType, scope: ReadScope): List<Pair<String, Long?>> {
        val cache = dataCache
        val client = scope.client
        if (cache != null && client != null && !cxt.hasDebugDiagnostic(GDBG.dataFromSql)) {
            cache.checkRefresh(cxt)
            return GedraDataCache.rowsForClientKind(cache, client, kind.name)
                .map { it.value }
                .filter { admitsRow(scope, it) }
                .mapNotNull { row -> row[GD.gedraId].toOptStr()?.let { it to row[PF.userId].toOptLong() } }
        }
        if (!cxt.hasDebugDiagnostic(GDBG.dataFromSql)) dataCache?.guardFallback(cxt)
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, gedraDataTopic)
        val table = gedraDataTable(cxt)
        val data = mutableMapOf<String, Any?>(GD.gedraKind to kind.name)
        val conditions = mutableListOf("c:${GD.gedraKind} = :${GD.gedraKind}")
        conditions.addAll(SqlScopeUtil.scopeConditions(scope, table, data))
        conditions.add("c:${PF.enabled} = true")
        val stmt = SqlStmtUtil.prepareSql(
            sqlCxt, "qGedraIdOwners${GU.gedraName(kind)}${scope.shapeKey}", table.columns,
            "select c:${GD.gedraId}, c:${PF.userId} from t:${GDT.gedraData} where ${conditions.joinToString(" and ")}",
        )
        var rows: List<Map<String, Any?>> = emptyList()
        sqlCxt.sqlDb.withSession(cxt) {
            rows = sqlCxt.sqlDb.queryStatement(cxt, stmt, data)
        }
        return rows.mapNotNull { row -> row[GD.gedraId].toOptStr()?.let { it to row[PF.userId].toOptLong() } }
    }

    /**
     * Reports, under `_meta`, which scope the listing actually ran with -- the fact the response cannot show,
     * since a correctly and an incorrectly scoped listing differ only in rows the caller never sees.
     *
     * The same argument as `_debug=explainAccess`: without it, a scoping bug surfaces as a count one lower (or
     * higher) than expected, which is not something anybody notices.
     */
    private fun explainScope(cxt: KdrCxt, scope: ReadScope, statementName: String, rowCount: Int) {
        // Fenced to a test node or ENV DEBUG (issue #517): it names the SQL statement and the scope shape, and
        // shares the one diagnostic gate its `explain*` siblings use so the vocabulary cannot drift.
        if (!cxt.hasDebugDiagnostic(GDBG.explainScope)) {
            return
        }
        cxt.request?.responseMeta?.put(
            GDBG.scopeExplained,
            linkedMapOf<String, Any?>(
                GDBG.scope to scope.toString(),
                GDBG.shapeKey to scope.shapeKey,
                GDBG.statement to statementName,
                GDBG.rowsMatched to rowCount,
            ),
        )
    }

    @Suppress("ConstPropertyName")
    companion object {
        const val serviceName = "GedraDataService"

        /** Name of the "create" transaction; it prefixes the generated transaction id. */
        const val tranCreate = "createGedra"

        /** Name of the "delete" transaction; it prefixes the generated transaction id. */
        const val tranDelete = "deleteGedra"

        /** Name of the "patch" transaction; it prefixes the generated transaction id. */
        const val tranPatch = "patchGedra"

        /** Name of the state-write transaction (issue #596); it prefixes the generated transaction id. */
        const val tranStateWrite = "writeGedraState"

        /** Name of the standalone derived-state recompute transaction (issue #675); prefixes the transaction id. */
        const val tranRecompute = "recomputeGedraState"

        /** Name of the locked read-modify-write of state (issue #794); prefixes the transaction id. */
        const val tranStateChange = "changeGedraState"

        /** The service; throws naming it on a node that does not run it. */
        fun get(cxt: KdrCxt): GedraDataService = cxt.instanceConfig.get(serviceName) as? GedraDataService
            ?: throw KdrException("The $serviceName is not available on this node.")
    }
}

/**
 * Options for [GedraDataService.importGedras] (issue #545). Each forgiveness flag turns a class of per-entry
 * fault from a whole-import rejection into a silent, reported discard; [preserveEntryIds] keeps incoming entry
 * ids instead of minting fresh ones, which the endpoint allows only from an env-authed channel.
 */
class GedraImportOptions(
    val forgiveUnknownTraits: Boolean = true,
    val forgiveInvalidEntries: Boolean = false,
    val preserveEntryIds: Boolean = false,
)

/** One thrown-away group in an import result: [count] entries of trait [traitId] discarded for [category]. */
class GedraImportDiscard(val category: String, val traitId: String, val count: Int) {
    fun toJsonMap(): Map<String, Any?> = linkedMapOf(GIF.category to category, GE.traitId to traitId, GIF.count to count)
}

/** One document an import created: its assigned [gedraId] and the trait ids excluded from it. */
class GedraImportedDoc(val gedraId: String, val excludedTraits: List<String>) {
    fun toJsonMap(): Map<String, Any?> = linkedMapOf(GDF.gedraId to gedraId, GIF.excludedTraits to excludedTraits)
}

/** What an import did: the [imported] documents and the [discarded] groups (issue #545). */
class GedraImportResult(val imported: List<GedraImportedDoc>, val discarded: List<GedraImportDiscard>) {
    fun toJsonMap(): Map<String, Any?> = linkedMapOf(
        GIF.imported to imported.map { it.toJsonMap() },
        GIF.discarded to discarded.map { it.toJsonMap() },
    )
}

/**
 * One stored row as a listing's state filter is handed it (issue #1597): its id, the user who owns it (null when it names
 * none), and the users its steps are assigned to (issue #1937), when its state came off the states cache.
 */
class GedraStateRow(val gedraId: GedraId, val ownerUserId: Long?, val assignees: StepAssignees? = null)

/**
 * A listing's filter over each row's **state** (issues #695, #792): given the row -- its id, whose client says which
 * client's configuration its state is read against, and its owner (issue #1637, for a filter that asks whether the
 * caller is the owner) -- and its state entries, whether the row stays.
 */
fun interface GedraStateFilter {
    /** Whether [row], whose state entries are [states], stays. */
    fun keeps(row: GedraStateRow, states: List<Map<String, Any?>>): Boolean

    /**
     * Handed every row about to be judged, before [keeps] is asked of any (issue #1597), so a filter that needs
     * something about the rows -- their owners' identities, for `kdr:isOwner` -- reads it for them all in one batch.
     */
    fun prepare(rows: List<GedraStateRow>) {}
}

/** A filter keeping a row that every one of [filters] keeps, or null when there are none. */
fun allOfStateFilters(filters: List<GedraStateFilter>): GedraStateFilter? = when (filters.size) {
    0 -> null
    1 -> filters.single()
    else -> object : GedraStateFilter {
        override fun keeps(row: GedraStateRow, states: List<Map<String, Any?>>): Boolean = filters.all { it.keeps(row, states) }

        override fun prepare(rows: List<GedraStateRow>) = filters.forEach { it.prepare(rows) }
    }
}

/** One write's `g-visibleWhen` rule over trait data (issue #830); see `GedraDataService.gatedWrite`. */
interface GatedWrite {
    /**
     * The data to store for [traitId], given its [stored] data (null for a new entry) and the data [incoming];
     * throws when the caller changed a value its gate hides.
     */
    fun write(traitId: String, stored: Map<String, Any?>?, incoming: Map<String, Any?>): Map<String, Any?>

    /** Whether the caller passes a gate's [expression], and so is offered the field it gates. */
    fun offers(expression: String): Boolean

    /** Throws when removing the [traitId] entry holding [stored] would take a value the caller's gate hides. */
    fun checkRemoval(traitId: String, stored: Map<String, Any?>)
}

/** The data type of [traitId]'s entries in [union], an entry union, or null when it carries no such trait. */
fun traitDataTypeIn(union: SchType?, traitId: String): SchType? =
    union?.variants?.select(traitId)?.properties?.get(GE.data)?.valueType

/**
 * An entry's `data` as a write takes it (issue #818): the object it carries, or a 400 -- absent `data` is not `{}`,
 * and a value that is not an object is not data at all. An explicit `{}` is data ("these fields, none of them") and
 * is taken. [missingHint] is appended to the absent case's message: what the caller probably meant instead (on an
 * edit, a delete).
 */
fun entryDataOf(entry: Map<String, Any?>, traitId: String, missingHint: String = ""): Map<String, Any?> =
    when (val raw = entry[GE.data]) {
        null -> throw KdrException.mkInput("The '$traitId' entry carries no ${GE.data}.$missingHint")
        is Map<*, *> -> raw.toJsonMapOrEmpty()
        else -> throw KdrException.mkInput(
            "The '$traitId' entry's ${GE.data} is not an object: an entry's data is its trait's fields, by name.",
        )
    }

/** What a derived-state recompute did (issue #793). */
@Suppress("EnumEntryName")
enum class StateRecomputeOutcome {
    /** The recomputed state was written. */
    written,

    /** Nothing needed writing: the state was already current, or there was none to write. */
    unchanged,

    /** The derivers produced state that does not validate, so the stored state was left as it was. */
    invalid,

    /** The gedra is gone -- deleted, or never there -- so there was nothing to derive for. */
    gone,
}

/**
 * What an act on a gedra asks to be stored (issue #2067), from [GedraDataService.changeStateAndData]: its complete [states],
 * and the traits whose entries go from its data ([removesTraits]).
 */
class GedraStateChange(val states: List<Map<String, Any?>>, val removesTraits: Set<String> = emptySet())

/** The outcome of a derived-state recompute, and for an [StateRecomputeOutcome.invalid] one, why. */
class StateRecompute(val outcome: StateRecomputeOutcome, val message: String? = null)
