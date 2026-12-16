package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.UNQ
import com.dynamicruntime.common.gedra.normalizeUnique
import com.dynamicruntime.common.gedra.uniqueFieldsOf
import com.dynamicruntime.common.gedra.uniqueKeyOf
import com.dynamicruntime.common.gedra.uniqueKeyParts
import com.dynamicruntime.common.gedra.uniqueKeyText
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.failure
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toJsonStr
import com.dynamicruntime.common.util.toOptStr
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import react.useEffect
import react.useRef
import react.useState

private val uniqueScope = MainScope()

/**
 * A unique field's value to ask about (issue #1851): the trait, the field, its type, and what it holds. For a field of a
 * key over several fields (issue #2128), [value] is the key's values as a person reads them ([uniqueKeyText]), and
 * [values] the key's fields' values, asked about together. A field unique itself and in a key too asks both: [alsoKey] is
 * the key's ask beside its own.
 */
data class UniqueAsk(
    val traitId: String,
    val field: String,
    val fieldType: SchType,
    val value: String,
    val values: Map<String, Any?>? = null,
    val alsoKey: UniqueAsk? = null,
) {
    /** This ask and its key's, when it has one: what is asked of the field. */
    val asks: List<UniqueAsk> get() = listOfNotNull(this, alsoKey)

    /** The ask of the field whose value is [value], if one is. */
    fun holding(value: String): UniqueAsk? = asks.firstOrNull { it.value == value }
}

/**
 * What to ask of [field] of a trait [traitId] of data type [type] holding [data] (issue #1851), or null when nothing: the
 * field need not be unique, or holds nothing a value is compared by. A field of the type's key over several fields (issue
 * #2128) asks about the key's values together, once any of them is given; a field unique itself asks about its own. Pure,
 * and covered under `jsNodeTest`.
 */
fun uniqueAskOf(traitId: String, type: SchType, field: String, data: Map<String, Any?>): UniqueAsk? {
    val fieldType = type.properties[field]?.valueType ?: return null
    val own = if (field in uniqueFieldsOf(type)) {
        data[field].toOptStr()?.takeIf { normalizeUnique(it).isNotEmpty() }?.let { UniqueAsk(traitId, field, fieldType, it) }
    } else {
        null
    }
    val key = uniqueKeyOf(type)?.takeIf { field in it.fields && uniqueKeyParts(it, data) != null }?.let { key ->
        uniqueKeyText(key, data)?.let { UniqueAsk(traitId, field, fieldType, it, key.fields.associateWith { f -> data[f] }) }
    }
    return own?.copy(alsoKey = key) ?: key
}

private val entryFieldPath = Regex("""([A-Za-z]+)\[(\d+)\]\.${GE.data}\.([^.\[]+)""")

/**
 * What to ask of the field at [path] of a form whose [values] hold a list of entries, each a `{traitId, data}` (issue #1851):
 * a create's `entries` and a patch's `edits` alike. [dataTypeOf] is a trait's data type, or null for one the page does not
 * know. Null when there is nothing to ask. Pure, and covered under `jsNodeTest`.
 */
fun uniqueAskInEntries(values: Map<String, Any?>, path: String, dataTypeOf: (String) -> SchType?): UniqueAsk? {
    val (list, at, field) = entryFieldPath.matchEntire(path)?.destructured ?: return null
    val entry = values[list].toJsonListOfMaps().getOrNull(at.toInt()) ?: return null
    val traitId = entry[GE.traitId].toOptStr() ?: return null
    val type = dataTypeOf(traitId) ?: return null
    return uniqueAskOf(traitId, type, field, entry[GE.data].toJsonMapOrEmpty())
}

/** The data type of a trait in the [list] of entries of a form of [inputType]; null for one its variants do not list. */
fun entryDataType(inputType: SchType?, list: String, traitId: String): SchType? =
    inputType?.properties?.get(list)?.valueType?.itemType?.variants?.select(traitId)?.properties?.get(GE.data)?.valueType

/** What was asked: of the field at [path], whether the forms of [owner] -- of whoever the form is, as asked -- hold [value]. */
data class UniqueAsked(val owner: String, val path: String, val value: String)

/**
 * The failures to show of [answers] -- what each ask was told, null for a value that is free -- on a form of [owner]: those
 * of a field that still holds the value asked about, which [askAt] says. Each is a failure of its field, so the schema's and
 * the layout's messages for [SchFailCode.valueTaken] reword it. Pure, and covered under `jsNodeTest`.
 */
fun takenFailures(answers: Map<UniqueAsked, String?>, owner: String, askAt: (String) -> UniqueAsk?): List<SchFailure> =
    answers.mapNotNull { (asked, message) ->
        val ask = askAt(asked.path)?.takeIf { asked.owner == owner }?.holding(asked.value)
        if (ask == null || message == null) return@mapNotNull null
        // Made under the field's own name, which a message may give, and then shown where the page has it.
        ask.fieldType.failure(ask.field, SchFailCode.valueTaken, message, value = ask.value).copy(path = asked.path)
    }

/**
 * What [useUniqueChecks] answers: [left] is called as a field is left, and [failures] are those to show now. A page calls
 * [saving] as a save starts, and [refused] with its failure (issue #1918): it answers whether that was a refusal of values
 * that are taken, each now shown under its field. [refusedShown] says whether one still is, for the page to point there.
 */
class UniqueChecks(
    val left: (String) -> Unit,
    val failures: List<SchFailure>,
    val saving: () -> Unit,
    val refused: (Throwable) -> Boolean,
    val refusedShown: Boolean,
)

/**
 * The answers a save refused with [refused] gives a form of [owner] (issue #1918), as though each field had asked: when it is
 * a refusal of taken values and nothing else, and each is in a field the form draws ([pathOf]) that still holds it. Null
 * otherwise, for the page to show the refusal itself. Pure, and covered under `jsNodeTest`.
 */
fun refusedAnswers(
    refused: List<RefusedFailure>,
    owner: String,
    pathOf: (traitId: String, field: String) -> String?,
    askAt: (String) -> UniqueAsk?,
): Map<UniqueAsked, String>? {
    if (refused.isEmpty() || refused.any { it.code != SchFailCode.valueTaken.name }) return null
    val placed = refused.mapNotNull { f ->
        val path = pathOf(f.traitId, f.path) ?: return@mapNotNull null
        val ask = askAt(path)?.asks?.firstOrNull { normalizeUnique(it.value) == normalizeUnique(f.value.orEmpty()) } ?: return@mapNotNull null
        UniqueAsked(owner, path, ask.value) to f.message
    }
    return placed.toMap().takeIf { it.size == refused.size }
}

/**
 * Asks, as each unique field of a form is left, whether another of the owner's forms holds its value (issue #1851), and
 * shows the answer under the field for as long as the field holds that value. [askAt] is what to ask of the field at a
 * path, null for one not unique. The owner is the form's named by [gedraId], or the caller's own, or [userRef]'s for a form
 * made for someone; [client] names another client's copy of the endpoint. A change of any of them asks again about the
 * fields already left, and an answer about the one before is not shown. An ask that fails says nothing: the save's own
 * check is the one that holds the value, and its refusal is shown under the field too, which [pathOf] finds: null for one
 * the form does not draw.
 */
fun useUniqueChecks(
    client: String? = null,
    gedraId: String? = null,
    userRef: String? = null,
    pathOf: (traitId: String, field: String) -> String? = { _, _ -> null },
    askAt: (String) -> UniqueAsk?,
): UniqueChecks {
    val owner = listOf(client, gedraId, userRef).joinToString("/") { it.orEmpty() }
    val pendingState = useState<Set<String>>(emptySet())
    val pending by pendingState
    val updatePending = pendingState.component2()
    val leftState = useState<Set<String>>(emptySet())
    val leftPaths by leftState
    val updateLeft = leftState.component2()
    val answersState = useState<Map<UniqueAsked, String?>>(emptyMap())
    val answers by answersState
    val updateAnswers = answersState.component2()
    var refusedAsked by useState<Set<UniqueAsked>>(emptySet())
    useEffect(owner) { if (leftPaths.isNotEmpty()) updatePending { it + leftPaths } }
    // After the render that holds the value just left, as the form's other checks wait for it (`onFieldCommit`).
    useEffect(pending) {
        if (pending.isEmpty()) return@useEffect
        val asks = pending.flatMap { path -> askAt(path)?.asks.orEmpty().map { path to it } }
        updatePending { emptySet() }
        uniqueScope.launch {
            for ((path, ask) in asks) {
                val query = queryString(
                    buildMap {
                        put(UNQ.traitId, ask.traitId)
                        put(UNQ.field, ask.field)
                        put(UNQ.value, ask.value)
                        ask.values?.let { put(UNQ.values, it.toJsonStr(compact = true)) }
                        gedraId?.let { put(GDF.gedraId, it) }
                        userRef?.let { put(EI.user, it) }
                    },
                )
                val endpoint = if (client == null) GEP.uniqueCheck else clientPath(GEP.uniqueCheck, client)
                val results = Http.getApiResult("$endpoint$query").valueOrNull()?.get(EP.results).toJsonMapOrEmpty()
                val message = if (results[UNQ.taken] == true) results[UNQ.message].toOptStr() else null
                updateAnswers { it + (UniqueAsked(owner, path, ask.value) to message) }
            }
        }
    }
    fun left(path: String) {
        updateLeft { it + path }
        if (askAt(path) != null) updatePending { it + path }
    }
    // A save's refusal comes back to a form that may have changed since it was sent, so it is judged by the latest render's.
    val latest = useRef<Triple<String, (String, String) -> String?, (String) -> UniqueAsk?>>(null)
    latest.current = Triple(owner, pathOf, askAt)
    fun refused(e: Throwable): Boolean {
        val (nowOwner, nowPathOf, nowAskAt) = latest.current ?: return false
        if (nowOwner != owner) return false
        val found = refusedAnswers(refusedFailures(e), owner, nowPathOf, nowAskAt) ?: return false
        updateLeft { it + found.keys.map { asked -> asked.path } }
        // A key's refusal is shown under its first field; the same values asked about under another of its fields are
        // that one refusal, so they are not shown twice (issue #2128).
        updateAnswers { prior -> withoutRepeats(prior, found.keys) + found }
        refusedAsked = found.keys
        return true
    }
    // What the last save was refused for is asked of this one again, so it does not outlive a save that stores it.
    fun saving() {
        val gone = refusedAsked
        refusedAsked = emptySet()
        if (gone.isNotEmpty()) updateAnswers { it - gone }
    }
    val refusedShown = refusedAsked.any { it.owner == owner && askAt(it.path)?.holding(it.value) != null }
    return UniqueChecks(::left, takenFailures(answers, owner, askAt), ::saving, ::refused, refusedShown)
}

/**
 * [answers] without those a save's refusal [placed] elsewhere says again: an answer about the same values, for the same
 * owner, under another field -- a key's, asked about as each of its fields was left (issue #2128). Pure, and covered
 * under `jsNodeTest`.
 */
fun withoutRepeats(answers: Map<UniqueAsked, String?>, placed: Set<UniqueAsked>): Map<UniqueAsked, String?> =
    answers.filterKeys { asked -> placed.none { it.owner == asked.owner && it.value == asked.value && it.path != asked.path } }

/**
 * [failures], a form's own checks', with what the server said beside them: the values [taken], and what it [refused] a save
 * for (issue #2111), which may be one of those. Null -- nothing checked yet -- stays so when the server said nothing.
 */
fun withServerFailures(failures: List<SchFailure>?, taken: List<SchFailure>, refused: List<SchFailure>): List<SchFailure>? {
    val said = (taken + refused).distinctBy { it.path to it.code }
    return if (said.isEmpty()) failures else failures.orEmpty() + said
}
