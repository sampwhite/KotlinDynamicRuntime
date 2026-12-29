package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.counter.CounterService
import com.dynamicruntime.common.counter.counterFieldsOf
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.workflow.ApprovalEdits
import com.dynamicruntime.common.gedra.workflow.TraitLocks
import com.dynamicruntime.common.gedra.workflow.TraitReadRules
import com.dynamicruntime.common.gedra.workflow.TraitWriteRules
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.SchOpts
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.SchWriteFault
import com.dynamicruntime.common.schema.awaitsWriteWithin
import com.dynamicruntime.common.schema.causedBy
import com.dynamicruntime.common.schema.childPath
import com.dynamicruntime.common.schema.coerceAndValidate
import com.dynamicruntime.common.schema.holdsGatedValue
import com.dynamicruntime.common.schema.isPathAtOrBelow
import com.dynamicruntime.common.schema.keepGatedFields
import com.dynamicruntime.common.schema.runWriteFunctions
import com.dynamicruntime.common.schema.validate
import com.dynamicruntime.common.schema.withDefaults
import com.dynamicruntime.common.schema.withoutCleared
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.util.fmt
import com.dynamicruntime.common.util.joinAsPhrase
import com.dynamicruntime.common.util.jsonEquals
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import kotlin.time.Instant

/**
 * What a write does to a gedra's **entries**, the same on every path that writes them -- a create, a patch, an import, and a
 * recompute (issue #2197): which traits a client takes, how an entry is keyed and addressed, how its data is coerced, given
 * its defaults, held to the caller's gates, and computed, how an edit is applied, and which problems a write is refused for.
 *
 * [GedraDataService] calls these, and stays what a caller uses to read or write a gedra. **Nothing here opens a transaction,
 * takes a lock, or reads or writes a gedra's row**: each is given the row, the entries, or a way to read the state, so the
 * order in which a write locks and reads is all in the service. An object, since none of it holds anything of its own.
 */
internal object GedraEntryRules {
    /** The entry union as [cxt]'s client sees it, or null on a node with no compiled schema for it. */
    fun clientUnion(cxt: KdrCxt, kind: GedraDataType) =
        cxt.getClientSchema()
            .types["${GCFG.globalNamespace}.${GU.unionName(kind)}"]

    /** The data type of [traitId] in [cxt]'s client, for gedras of [kind], or null for a trait it does not have. */
    fun dataTypeOf(cxt: KdrCxt, kind: GedraDataType, traitId: String): SchType? = traitDataTypeIn(clientUnion(cxt, kind), traitId)

    /**
     * Per trait id, the ordered fields of its primary key (issue #487), for [cxt]'s client and [kind] -- empty
     * when the trait is single-instance or is not one this client carries for this kind. Read off the client's
     * compiled entry union, from each trait's data type's `g-primaryKey` (issue #1521), so an entry keys the way
     * the schema that validated it declares, and a reload's types take effect with it.
     */
    fun pkFieldsOf(cxt: KdrCxt, kind: GedraDataType): (String) -> List<String> {
        val union = SchemaService.get(cxt).storeFor(cxt.client).types["${GCFG.globalNamespace}.${GU.unionName(kind)}"]
        return { traitId -> traitKeyIn(union, traitId) }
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
    fun checkTraitsSupported(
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
     * Folds stored [entries] into a map addressed by [entryKey] -- trait id, plus primary-key values for a keyed trait. One
     * no edit can address is held too ([entryKeysOf]), since the map is what a patch stores.
     */
    fun keyEntries(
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

    /** The map key [entry] is addressed by ([entryKey]), a key field it leaves out read as empty. */
    fun addressOf(entry: Map<String, Any?>, pkFieldsOf: (String) -> List<String>): String {
        val traitId = entry[GE.traitId].toOptStr().orEmpty()
        val data = entry[GE.data].toJsonMapOrEmpty()
        return entryKey(traitId, pkFieldsOf(traitId).map { data[it] })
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
    fun coercionOf(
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
     * [entries] of [kind], each sent whole, as their traits' types take them ([coercionOf]). One with no data is as it was
     * sent, for whoever reads it to refuse. Never for a patch's edits, whose data may be a fragment.
     */
    fun coerceEntries(cxt: KdrCxt, kind: GedraDataType, entries: List<Map<String, Any?>>): List<Map<String, Any?>> {
        val coerced = coercionOf(cxt, kind)
        return entries.map { entry ->
            val traitId = entry[GE.traitId].toOptStr()
            val data = entry[GE.data] as? Map<*, *>
            if (traitId == null || data == null) entry else entry + (GE.data to coerced(traitId, data.toJsonMapOrEmpty(), false))
        }
    }

    /**
     * Trait data of [kind] with the defaults of the properties it must have and leaves out (issue #2087), given the trait
     * and the data, by the trait's data type in [cxt]'s client, as [clientUnion] reads it ([withDefaults]), and without what a
     * merge cleared ([withoutCleared]). For data that is already coerced ([coercionOf]) and has changed since: gated, or merged
     * from an edit. The data unchanged for a trait this client does not have.
     */
    fun defaultsOf(cxt: KdrCxt, kind: GedraDataType): (String, Map<String, Any?>) -> Map<String, Any?> {
        val union = clientUnion(cxt, kind)
        return { traitId, data -> traitDataTypeIn(union, traitId)?.let { withDefaults(it, withoutCleared(it, data)) } ?: data }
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
    fun gatedWrite(cxt: KdrCxt, kind: GedraDataType): GatedWrite {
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

    /**
     * Whether [cxt]'s caller is offered [field] of [traitId]'s data: it has no `g-visibleWhen` gate, or the caller passes
     * it. For a read that answers about one field by name.
     */
    fun offersField(cxt: KdrCxt, kind: GedraDataType, traitId: String, field: String): Boolean {
        val gate = traitDataTypeIn(clientUnion(cxt, kind), traitId)?.properties?.get(field)?.visibleWhen ?: return true
        return gatedWrite(cxt, kind).offers(gate)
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
    fun writeFunctionsOf(cxt: KdrCxt, kind: GedraDataType): (String, Map<String, Any?>, Map<String, Any?>?) -> WrittenData {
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
    class WrittenData(val data: Map<String, Any?>, val faults: List<SchWriteFault>)

    /**
     * What to refuse an entry for that has these failures and the [faults] of its computed values (issue #2176), each with the
     * value to say of it, if any. A fault that only follows from an answer refused here is left out, since the answer is what
     * there is to correct. So is any failure of a field missing or not allowed: without its computed values, an entry lacks
     * fields nobody fills in, and a condition that reads one is judged by its absence.
     */
    fun List<SchFailure>.withFaults(faults: List<SchWriteFault>): List<Pair<SchFailure, Any?>> {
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
    fun writersOf(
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
     * [target] with the data of each of its edits as its trait's type takes it ([coercionOf], issue #2113), a delete's too,
     * since it names its entry by key. The field its [GedraPatchTarget.grant] names is kept even where only the server sets it:
     * the server is who is writing it. [cxt] is the patch's one-client sub-context, so its client is the gedra's.
     */
    fun coerceTarget(cxt: KdrCxt, kind: GedraDataType, target: GedraPatchTarget): GedraPatchTarget {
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
    fun prepTargetForSave(cxt: KdrCxt, kind: GedraDataType, target: GedraPatchTarget): GedraPatchTarget =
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

    /** Refuses two edits of [target] that name one entry, by their data as it is coerced ([coerceTarget]). */
    fun checkEditAddresses(cxt: KdrCxt, kind: GedraDataType, target: GedraPatchTarget) {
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
    fun requireAddressable(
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
    fun applyEdit(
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
     * Puts back as stored each entry of [byKey] that may not be written now ([heldTraits]) and the edits change only in what
     * the server fills, its [outcomes] then saying nothing was applied. A page sends back what it was given, and a
     * computed value gone stale since would otherwise read as a change to the trait, and refuse the whole patch. A change a
     * person made is left for the guard of the rule or the lock to judge.
     */
    fun keepHeldAsStored(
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
     * Those of [traitIds] that may not be written on [row] now, by its [states]: by the trait's write rule (issue #2065),
     * or because a workflow has locked it for [cxt]'s caller (issue #2175).
     */
    fun heldTraits(
        cxt: KdrCxt,
        row: GedraDataRow,
        traitIds: Set<String>,
        states: () -> List<Map<String, Any?>>,
    ): Set<String> {
        val ruledOut = TraitWriteRules.unmet(cxt, row.client, traitIds, states).map { it.traitId }.toSet()
        return ruledOut + TraitLocks.heldTraits(cxt, row, traitIds, states)
    }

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
    fun checkStoredEntries(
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

    /** A counter's field an entry of a create leaves out (issue #1852): which entry, which field, and which counter. */
    class CounterSlot(val entryIndex: Int, val field: String, val counterId: String)

    /**
     * The counter fields [entries] of a create leave out -- no value, or a blank one -- in the order they appear, for the
     * server to fill. Not one the form is not to hold: a field the type's condition forbids for these answers, or one
     * whose `g-visibleWhen` the caller fails ([gate]). And not one whose counter issues no ids, because it is disabled or
     * the client does not have it: the field stays empty, and the check refuses a form that requires it.
     */
    fun leftOutCounterSlots(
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
    fun keyedByEmptyCounter(cxt: KdrCxt, kind: GedraDataType, entries: List<Map<String, Any?>>): Set<Map<String, Any?>> {
        val union = clientUnion(cxt, kind) ?: return emptySet()
        return entries.filter { entry ->
            val type = entry[GE.traitId].toOptStr()?.let { traitDataTypeIn(union, it) } ?: return@filter false
            val data = entry[GE.data].toJsonMapOrEmpty()
            counterFieldsOf(type).keys.any { it in type.primaryKey && data[it].toOptStr().isNullOrBlank() }
        }.toSet()
    }
}

/** One write's `g-visibleWhen` rule over trait data (issue #830); see `GedraEntryRules.gatedWrite`. */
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
