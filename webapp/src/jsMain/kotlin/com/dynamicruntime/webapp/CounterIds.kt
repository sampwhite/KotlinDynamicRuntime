package com.dynamicruntime.webapp

import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.counter.counterFieldsOf
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.childPath
import com.dynamicruntime.common.schema.indexPath
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import kotlinx.coroutines.CancellationException
import react.StateSetter
import react.useEffect
import react.useState

/** An id a counter issued (issue #1849): the [value] its field shows, and the [token] the save sends back to store it. */
class IssuedId(val value: String, val token: String)

/** Asks a client's counters for ids (issue #1849). */
object CounterApi {
    /**
     * The next id of [counterId]: from [client]'s copy of the endpoint when one is named -- a form being made in another
     * client -- else the caller's own client's. Each call uses up an id.
     */
    suspend fun issue(counterId: String, client: String? = null): IssuedId {
        val path = if (client == null) GEP.counterIssue else clientPath(GEP.counterIssue, client)
        val results = Http.sendApi("POST", path, mapOf(CTR.counter to counterId))[EP.results].toJsonMapOrEmpty()
        return IssuedId(results[CTR.value].toOptStr().orEmpty(), results[CTR.token].toOptStr().orEmpty())
    }
}

/** A field a counter fills, on a trait of a form being created: the trait, the field, and the counter (issue #1849). */
data class CounterSlot(val traitId: String, val field: String, val counterId: String)

/**
 * An id the page has for [slot]'s field (issue #2112), kept while the page is open: an answer that rules the field out
 * takes the id off the form, and one that asks for it again puts the same id back rather than using up another. [token]
 * is null for an id the form already stores, which is sent with none. [client] is whose counter issued it, as the page
 * named it.
 */
class KeptId(val slot: CounterSlot, val value: String, val token: String?, val client: String? = null)

/**
 * The id out of [kept] for each of [slots], in order, or null where one has to be asked for: the first kept for the same
 * trait and field, from the same [client], that is not [inUse] and that no earlier slot took. Pure, and covered under
 * `jsNodeTest`.
 */
fun keptIdsFor(slots: List<CounterSlot>, kept: List<KeptId>, inUse: Set<String> = emptySet(), client: String? = null): List<KeptId?> {
    val taken = inUse.toMutableSet()
    return slots.map { slot ->
        kept.firstOrNull { it.slot == slot && it.client == client && it.value !in taken }?.also { taken.add(it.value) }
    }
}

/**
 * An id for each of [slots]: the one [kept] for it ([keptIdsFor]), else the next [client]'s counter issues. [onIssued] is
 * given each as it is issued, to keep: should a later counter fail, or the ask be given up, the ones already used are there
 * for the next ask. [issue] asks a counter, and is a test's to replace.
 */
suspend fun idsFor(
    slots: List<CounterSlot>,
    kept: List<KeptId>,
    inUse: Set<String> = emptySet(),
    client: String? = null,
    issue: suspend (counterId: String, client: String?) -> IssuedId = { counterId, of -> CounterApi.issue(counterId, of) },
    onIssued: (KeptId) -> Unit,
): List<KeptId> =
    slots.zip(keptIdsFor(slots, kept, inUse, client)).map { (slot, had) ->
        had ?: issue(slot.counterId, client).let { KeptId(slot, it.value, it.token, client) }.also(onIssued)
    }

/**
 * The ids a form stores in [slots], out of its [stored] values by trait, as ones to put back: a stored id never changes, so
 * an edit that takes it off the form and then asks for the field again is given that one. Pure.
 */
fun storedIds(slots: List<CounterSlot>, stored: Map<String, Map<String, Any?>>, client: String? = null): List<KeptId> =
    slots.mapNotNull { slot ->
        stored[slot.traitId]?.get(slot.field).toOptStr()?.ifBlank { null }?.let { KeptId(slot, it, token = null, client) }
    }

/** [kept] with [more], each id once. */
fun keptWith(kept: List<KeptId>, more: List<KeptId>): List<KeptId> = (kept + more).distinctBy { it.slot to it.value }

/**
 * The counters a catalog or a workflow view says give their ids when a form is saved ([CTR.issueOnSave], issue #1852),
 * from its [CTR.counters] map: a page asks for none of theirs and leaves their fields to the server on a create. Empty
 * when the map is absent -- a client with no counters, or an older node -- and every counter then issues as a form
 * opens. Pure, and covered under `jsNodeTest`.
 */
fun countersOnSaveOf(raw: Any?): Set<String> =
    raw.toJsonMapOrEmpty().filterValues { it.toJsonMapOrEmpty()[CTR.issue] == CTR.issueOnSave }.keys

/**
 * The counter fields of [traits] -- each trait id with its data type -- that the form is to show an id in and that
 * [valuesOf] gives none yet ([wantsId]), each trait once: what a create page asks ids for as it opens, so the person sees
 * them before the form is saved. [opts] is how the form is drawn. Pure, and covered under `jsNodeTest`.
 */
fun counterSlotsToFill(
    traits: List<Pair<String, SchType>>,
    opts: FormOpts,
    valuesOf: (String) -> Map<String, Any?>?,
): List<CounterSlot> =
    traits.distinctBy { it.first }.flatMap { (traitId, type) ->
        val values = valuesOf(traitId) ?: return@flatMap emptyList()
        counterFieldsOf(type).filterKeys { wantsId(type, values, it, opts) }
            .map { (field, counterId) -> CounterSlot(traitId, field, counterId) }
    }

/**
 * Whether a form section of [type] holding [values] is to be given an id for the counter's [field] now: it has none, and
 * the form draws the field (issue #2112). One the current answers rule out, the viewer is not offered, or the layout
 * leaves out would be refused, or never seen; and a counter that gives its ids at save (issue #1852) has its field left
 * off until then.
 */
fun wantsId(type: SchType, values: Map<String, Any?>, field: String, opts: FormOpts): Boolean =
    values[field].toOptStr().isNullOrEmpty() && drawsField(type, values, field, opts)

/**
 * The fields of a form section of [type] holding [values] that a counter gives an id when the form is saved (issue
 * #1852): those the form ([opts]) leaves off for that reason alone. One its layout does not list, the viewer is not
 * offered, or the current answers rule out is given none. Pure, and covered under `jsNodeTest`.
 */
fun fieldsGivenAtSave(type: SchType, values: Map<String, Any?>, opts: FormOpts): Set<String> =
    editedFieldPlan(type, values, opts).filter { it.hidden == FieldHidden.givenAtSave }.map { it.name }.toSet()

/** Whether an edited form section of [type] holding [values] draws [field], as [opts] has it (issue #1918). Pure. */
fun drawsField(type: SchType, values: Map<String, Any?>, field: String, opts: FormOpts): Boolean =
    editedFieldPlan(type, values, opts).any { it.name == field && it.hidden == null }

/** What an edited form does with each field of an object of [type] at [path] in it, its root by default, as [SchemaForm] plans it. */
internal fun editedFieldPlan(type: SchType, values: Map<String, Any?>, opts: FormOpts, path: String = ""): List<PlannedField> =
    formFieldPlan(
        type, values, path, editable = true, forbiddenOnForm(type, values, editable = true, opts.workedOut[path]?.values?.holds), opts,
    )

/**
 * Whether an edited form section of [type] holding [values] has nothing to show until the form is saved (issue #1852): a
 * counter is to give it an id then, and the form ([opts]) draws none of its other fields, so a page draws no section at
 * all. Pure, and covered under `jsNodeTest`.
 */
fun hiddenUntilSaved(type: SchType, values: Map<String, Any?>, opts: FormOpts): Boolean {
    val plan = editedFieldPlan(type, values, opts)
    return plan.any { it.hidden == FieldHidden.givenAtSave } && plan.none { it.hidden == null }
}

/**
 * The ids [onSave] counters gave a form when it was saved (issue #1852), out of its stored [entries]: what a page names
 * once the form is made, since the person never saw them before. [dataTypeOf] is a trait's data type, or null for one
 * the page does not know. Pure, and covered under `jsNodeTest`.
 */
fun idsGivenAtSave(entries: List<Map<String, Any?>>, onSave: Set<String>, dataTypeOf: (String) -> SchType?): List<String> {
    if (onSave.isEmpty()) return emptyList()
    return entries.flatMap { entry ->
        val type = entry[GE.traitId].toOptStr()?.let(dataTypeOf) ?: return@flatMap emptyList()
        val data = entry[GE.data].toJsonMapOrEmpty()
        counterFieldsOf(type).filterValues { it in onSave }.keys.mapNotNull { data[it].toOptStr()?.ifBlank { null } }
    }
}

/**
 * The counter fields of [entries] -- a create's `{traitId, data}` entries -- that have no id yet, one slot an entry and
 * field, so two entries of a keyed trait are each given their own. [dataTypeOf] is a trait's data type, or null for one
 * the page does not know, and [opts] how the form of these entries is drawn, which says whether a field is to have one
 * ([wantsId]). Pure, and covered under `jsNodeTest`.
 */
fun counterSlotsInEntries(
    entries: List<Map<String, Any?>>,
    opts: FormOpts,
    dataTypeOf: (String) -> SchType?,
): List<CounterSlot> =
    entries.flatMapIndexed { i, entry ->
        val traitId = entry[GE.traitId].toOptStr() ?: return@flatMapIndexed emptyList()
        val traits = listOfNotNull(dataTypeOf(traitId)?.let { traitId to it })
        counterSlotsToFill(traits, opts.rootedAt(entryDataPath(i))) { entry[GE.data].toJsonMapOrEmpty() }
    }

/** Where a create's form has the data of its entry [i]. */
private fun entryDataPath(i: Int): String = childPath(indexPath(GDF.entries, i), GE.data)

/**
 * [entries] -- a create's `{traitId, data}` entries -- with [value] put in [slot]'s field of the first entry of its trait
 * that has none and [takes] one, given its place in the list and its data, or as they were when there is no such entry. How an id the page asked for
 * lands where it was asked for, even if the person added or moved sections, or changed an answer, while it was on its way.
 */
fun withCounterId(
    entries: List<Map<String, Any?>>,
    slot: CounterSlot,
    value: String,
    takes: (index: Int, data: Map<String, Any?>) -> Boolean = { _, _ -> true },
): List<Map<String, Any?>> {
    val at = entries.indices.firstOrNull { i ->
        val data = entries[i][GE.data].toJsonMapOrEmpty()
        entries[i][GE.traitId] == slot.traitId && data[slot.field].toOptStr().isNullOrEmpty() && takes(i, data)
    } ?: -1
    if (at < 0) return entries
    val entry = entries[at]
    return entries.toMutableList().also { it[at] = entry + (GE.data to (entry[GE.data].toJsonMapOrEmpty() + (slot.field to value))) }
}

/** What [useCounterIds] answers: the tokens a create sends with the ids it was given, and a failure to get one. */
class CounterIds(val tokens: List<String>, val error: DisplayError?)

/**
 * The ids of a create page's counter fields (issue #1849), for a page whose form is a create's `entries` against
 * [inputType] -- the trait picker and the create for another user: each section of a trait a counter numbers is given
 * its id as it is added, so the person sees it before the form is saved, and [values] are updated through
 * [updateValues]. Asked of [client]'s copy of the endpoint when one is named. The ask runs again only when the sections
 * still lacking an id change, not on each keystroke; a section removed, or an answer changed, while its id is on its way
 * leaves a gap. Once it has arrived it is kept ([KeptId]) for a section of that trait that wants one later. [optsFor] is how
 * the form is drawn when it holds the values given, which says whether a field is to have one ([wantsId]).
 */
fun useCounterIds(
    inputType: SchType?,
    values: Map<String, Any?>,
    updateValues: StateSetter<Map<String, Any?>>,
    optsFor: (Map<String, Any?>) -> FormOpts,
    client: String? = null,
): CounterIds {
    val keptState = useState<List<KeptId>>(emptyList())
    val kept by keptState
    val updateKept = keptState.component2()
    var error by useState<DisplayError?>(null)
    val variants = inputType?.properties?.get(GDF.entries)?.valueType?.itemType?.variants
    fun dataTypeOf(traitId: String): SchType? = variants?.select(traitId)?.properties?.get(GE.data)?.valueType
    val entries = values[GDF.entries].toJsonListOfMaps()
    val slots = counterSlotsInEntries(entries, optsFor(values), ::dataTypeOf)
    useEffect(slots.joinToString { "${it.traitId}.${it.field}" }, client) {
        error = null
        if (slots.isEmpty()) return@useEffect
        try {
            // Every id asked for before any lands: one landing changes the slots, which would start the ask over and use up
            // the ids still on their way.
            val inUse = slots.flatMap { slot ->
                entries.filter { it[GE.traitId] == slot.traitId }.mapNotNull { it[GE.data].toJsonMapOrEmpty()[slot.field].toOptStr() }
            }.toSet()
            val ids = idsFor(slots, kept, inUse, client) { id -> updateKept { keptWith(it, listOf(id)) } }
            updateValues { current ->
                current + (GDF.entries to ids.fold(current[GDF.entries].toJsonListOfMaps()) { acc, id ->
                    val type = dataTypeOf(id.slot.traitId)
                    val opts = optsFor(current + (GDF.entries to acc))
                    withCounterId(acc, id.slot, id.value) { i, data ->
                        type != null && wantsId(type, data, id.slot.field, opts.rootedAt(entryDataPath(i)))
                    }
                })
            }
        } catch (e: CancellationException) {
            throw e // the answers changed while it was asking, or the page was left
        } catch (e: Throwable) {
            error = userFacingError(e)
        }
    }
    return CounterIds(kept.mapNotNull { it.token }, error)
}

/**
 * The ids counters that give theirs at save gave a form created through [ep] of [catalog] (issue #1852), out of the
 * stored form [item] the create answered with: what the listing names once the person is taken back to it. Each
 * trait's data type is read off the create's input, as [useCounterIds] reads it.
 */
fun givenIdsOf(catalog: Catalog, ep: EndpointInfo, item: Map<String, Any?>): List<String> {
    if (catalog.countersOnSave.isEmpty()) return emptyList()
    val variants = catalog.inputType(ep).properties[GDF.entries]?.valueType?.itemType?.variants ?: return emptyList()
    return idsGivenAtSave(item[GDF.entries].toJsonListOfMaps(), catalog.countersOnSave) {
        variants.select(it)?.properties?.get(GE.data)?.valueType
    }
}

/** [payload] with [tokens] beside it, as a create sends the tokens of the ids it stores (issue #1849). */
fun withCounterTokens(payload: Map<String, Any?>, tokens: List<String>): Map<String, Any?> =
    if (tokens.isEmpty()) payload else payload + (CTR.counterTokens to tokens)
