package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.counter.counterFieldsOf
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.filekind.DataFileFields
import com.dynamicruntime.common.gedra.GedraEntryRules.withFaults
import com.dynamicruntime.common.gedra.workflow.TraitReadRules
import com.dynamicruntime.common.gedra.workflow.TraitWriteRules
import com.dynamicruntime.common.schema.validate
import com.dynamicruntime.common.user.ServicePrincipals
import com.dynamicruntime.common.util.mkUniqueId
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty

/**
 * Importing form documents (issue #545): each is validated as a create is, by [GedraEntryRules], and stored as a new form
 * through [GedraDataService.insertStoredGedra], in a transaction of its own.
 */
object GedraImport {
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
        val service = GedraDataService.get(cxt)
        service.requireEntryKind(kind)
        val union = GedraEntryRules.clientUnion(cxt, kind)
        val variants = union?.variants
        val gate = GedraEntryRules.gatedWrite(cxt, kind)
        val coerced = GedraEntryRules.coercionOf(cxt, kind)
        val defaults = GedraEntryRules.defaultsOf(cxt, kind)
        val onWrite = GedraEntryRules.writeFunctionsOf(cxt, kind)
        val writers = GedraEntryRules.writersOf(cxt, kind)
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
            checkEntryKeys(survivors, GedraEntryRules.pkFieldsOf(cxt, kind))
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
            service.runCreateChecks(cxt, kind, survivors, null, imported = true, earlierInImport = plans.map { it.first })
            plans.add(survivors to excluded.toList())
        }

        // Phase two -- everything validated, so insert. (Not atomic across documents yet: each is its own topic
        // transaction. What phase one buys is that a *validation* fault never leaves a partial import; a mid-
        // insert infrastructure failure is a separate, larger concern, noted with the patch's own.)
        val imported = plans.map { (survivors, excluded) ->
            GedraImportedDoc(service.insertStoredGedra(cxt, kind, survivors, null, imported = true).gedraId.fullId, excluded)
        }
        return GedraImportResult(
            imported,
            discards.map { (key, count) -> GedraImportDiscard(key.first, key.second, count) },
        )
    }
}

/**
 * Options for [GedraImport.importGedras] (issue #545). Each forgiveness flag turns a class of per-entry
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
