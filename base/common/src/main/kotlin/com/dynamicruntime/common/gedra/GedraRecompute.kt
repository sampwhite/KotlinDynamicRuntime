package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.context.timed
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.schema.runWriteFunctions
import com.dynamicruntime.common.schema.validate
import com.dynamicruntime.common.sql.PF
import com.dynamicruntime.common.sql.SqlCxt
import com.dynamicruntime.common.sql.SqlTopicService
import com.dynamicruntime.common.sql.SqlTopicTranProvider
import com.dynamicruntime.common.sql.SqlTopicUtil
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.ServicePrincipals
import com.dynamicruntime.common.util.jsonEqualsInAnyOrder
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * What a gedra's stored values are worked out to be, worked out again (issue #2197): its **derived state** (issue #599), by the
 * registered derivers, and the **computed values** in its data (issue #1501), by its traits' `g-onWrite` functions. Run for
 * every write by [DerivedStateWriteHook], and on its own by the batch job. An act that changes a form's asserted state goes
 * through here too ([changeState]), since the derived state is worked out before and after it.
 *
 * These run transactions of their own, or in the one they are handed, and read and write the gedra's rows through
 * [GedraDataService].
 */
object GedraRecompute {
    /** Name of the standalone derived-state recompute transaction (issue #675); prefixes the transaction id. */
    const val tranRecompute = "recomputeGedraState"

    /** Name of the locked read-modify-write of state (issue #794); prefixes the transaction id. */
    const val tranStateChange = "changeGedraState"

    /**
     * The **derived** state for a gedra (issue #599): every registered [GedraStateDeriver] that applies to the
     * row's kind and whose opt-in feature is enabled for its client, run and concatenated. Run by
     * [GedraDataService.insertStoredGedra] inside the data write's transaction, so state lands even on a plain create/import.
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

    /**
     * Recomputes a gedra's **derived** state from [row]'s current data, **inside an open write transaction**
     * ([sqlCxt] holds the `GedraDataTran` lock), preserving its **asserted** state (issue #675). [row] must be the
     * data as read or written **under this lock**, never a copy from before it (issue #862). This is the body
     * of the built-in [DerivedStateWriteHook], so it runs on every create / patch / import -- state follows the
     * data on every path, and commits with it.
     *
     * The asserted entries to keep are read **under this transaction's lock** ([GedraDataService.readStateRowUnderLock]), not from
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
        val service = GedraDataService.get(cxt)
        // Bind to the gedra's owner and client before anything reads `cxt`, so the derivation, its feature
        // gating, and the state write all run in the gedra's scope. Safe: `cxt` is the transaction-scoped
        // context this write runs on, discarded when the transaction ends.
        cxt.bindTransactionOwner(row.userId, row.client, row.org)
        val existing = service.readStateRowUnderLock(cxt, sqlCxt, service.gedraStatesTable(cxt), row.gedraId)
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
            service.writeState(cxt, row.gedraId, recomputed)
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
        val service = GedraDataService.get(cxt)
        // In the gedra's own client, as the recompute runs: the derivers' feature gating reads `cxt.client`.
        val gedraCxt = cxt.mkSubContext("stateCheck", row.client).also { it.userId = row.userId }
        val existing = service.readState(gedraCxt, row.gedraId, ReadScope.unrestricted)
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
        val service = GedraDataService.get(cxt)
        val gone = StateRecompute(StateRecomputeOutcome.gone)
        val kind = gedraId.dataType ?: return gone
        val row = service.queryGedra(cxt, gedraId.fullId, kind, scope) ?: return gone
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
        val service = GedraDataService.get(cxt)
        var result = StateRecompute(StateRecomputeOutcome.gone)
        // A transaction-scoped context created before the transaction (issue #687): it owns the session and the
        // recompute rebinds its owner to the gedra's, so a standalone recompute owns state the same way the write
        // hook does.
        val txCxt = cxt.mkTransactionSubContext(tranRecompute)
        val sqlCxt = SqlTopicService.mkSqlCxt(txCxt, gedraDataTopic)
        SqlTopicTranProvider.executeTopicTran(sqlCxt, tranRecompute, null, mapOf(GD.gedraId to row.gedraId.fullId)) {
            val current = service.readDataRowUnderLock(txCxt, sqlCxt, service.gedraDataTable(txCxt), row.gedraId)
            if (current != null) {
                // In the gedra's scope from the start, as the state recompute binds it: the refresh writes the gedra's data.
                txCxt.bindTransactionOwner(current.userId, current.client, current.org)
                // The computed values first (issue #1501). Stored, they are a data write like any other, so the
                // post-write hooks follow it -- the built-in one deriving the state from the data as now stored.
                val prior = current.entries
                result = if (refreshComputedData(txCxt, sqlCxt, current)) {
                    service.fireWriteHooks(txCxt, sqlCxt, current, prior)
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
        val service = GedraDataService.get(cxt)
        val kind = row.gedraId.dataType ?: return true
        val gedraCxt = cxt.mkSubContext("computedData", row.client).also { it.userId = row.userId }
        val states by lazy { service.readState(gedraCxt, row.gedraId, ReadScope.unrestricted) }
        val recomputed = recomputedEntries(gedraCxt, row) { states } ?: return true
        return try {
            GedraEntryRules.checkStoredEntries(gedraCxt, kind, recomputed, before = row.entries)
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
     * An entry held on the gedra's [states] ([GedraEntryRules.heldTraits]) is as stored too, so that it keeps no other
     * trait's values from being refreshed, as it would if it were left to the write guards. Once nothing holds it, it comes
     * out changed again, and the next recompute refreshes it. A computed value its field would not take, or that cannot be
     * worked out, is left as stored on its own ([runWriteFunctions]).
     */
    private fun recomputedEntries(
        cxt: KdrCxt,
        row: GedraDataRow,
        states: () -> List<Map<String, Any?>>,
    ): List<Map<String, Any?>>? {
        val kind = row.gedraId.dataType ?: return null
        val onWrite = GedraEntryRules.writeFunctionsOf(cxt, kind)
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
        val held = GedraEntryRules.heldTraits(cxt, row, changed, states)
        if (held.containsAll(changed)) return null
        return out.mapIndexed { i, entry -> if (entry[GE.traitId].toOptStr() in held) row.entries[i] else entry }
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
     * ([GedraEntryRules.checkStoredEntries]), and keeps none of them from being stored.
     */
    private fun refreshComputedData(cxt: KdrCxt, sqlCxt: SqlCxt, row: GedraDataRow): Boolean {
        val service = GedraDataService.get(cxt)
        val statesNow by lazy {
            service.readStateRowUnderLock(cxt, sqlCxt, service.gedraStatesTable(cxt), row.gedraId)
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
        val table = service.gedraDataTable(cxt)
        val bind = mutableMapOf<String, Any?>()
        val stmt = service.mkScopedGedraUpdate(
            sqlCxt, table, ReadScope.unrestricted, "uGedraDataRecompute", "c:${GD.data} = :${GD.data}", bind,
        )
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
            GedraEntryRules.checkStoredEntries(cxt, kind, entries, before = row.entries)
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
     * Why not `readState` then [GedraDataService.writeState]: the read would come from the resident cache, outside any lock, so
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
        val service = GedraDataService.get(cxt)
        val txCxt = cxt.mkTransactionSubContext(tranStateChange)
        val sqlCxt = SqlTopicService.mkSqlCxt(txCxt, gedraDataTopic)
        val table = service.gedraStatesTable(txCxt)
        fun entriesUnderLock(): List<Map<String, Any?>> =
            service.readStateRowUnderLock(txCxt, sqlCxt, table, row.gedraId)?.get(GD.data)
                .toJsonMapOrEmpty()[GD.entries].toJsonListOfMaps()
        var result: List<Map<String, Any?>> = emptyList()
        SqlTopicTranProvider.executeTopicTran(sqlCxt, tranStateChange, null, mapOf(GD.gedraId to row.gedraId.fullId)) {
            val current = service.readDataRowUnderLock(txCxt, sqlCxt, service.gedraDataTable(txCxt), row.gedraId)
                ?: throw KdrException("The gedra '${row.gedraId}' is no longer there.", code = EXC.notFound)
            txCxt.bindTransactionOwner(current.userId, current.client, current.org)
            recomputeDerivedStateUnderLock(txCxt, sqlCxt, current)
            val changed = change(current, entriesUnderLock())
            service.writeState(txCxt, row.gedraId, changed.states)
            val prior = current.entries
            if (removeTraitsUnderLock(txCxt, sqlCxt, current, changed.removesTraits)) {
                // A data write like any other, so the hooks follow it, the built-in one deriving the state from what is left.
                service.fireWriteHooks(txCxt, sqlCxt, current, prior, removedTraits = changed.removesTraits)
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
        val service = GedraDataService.get(cxt)
        val kept = row.entries.filterNot { it[GE.traitId].toOptStr() in traitIds }
        if (kept.size == row.entries.size) return false
        val table = service.gedraDataTable(cxt)
        val bind = mutableMapOf<String, Any?>()
        val stmt = service.mkScopedGedraUpdate(
            sqlCxt, table, ReadScope.unrestricted, "uGedraDataRemove", "c:${GD.data} = :${GD.data}", bind,
        )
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
 * What an act on a gedra asks to be stored (issue #2067), from [GedraRecompute.changeStateAndData]: its complete [states],
 * and the traits whose entries go from its data ([removesTraits]).
 */
class GedraStateChange(val states: List<Map<String, Any?>>, val removesTraits: Set<String> = emptySet())

/** The outcome of a derived-state recompute, and for an [StateRecomputeOutcome.invalid] one, why. */
class StateRecompute(val outcome: StateRecomputeOutcome, val message: String? = null)
