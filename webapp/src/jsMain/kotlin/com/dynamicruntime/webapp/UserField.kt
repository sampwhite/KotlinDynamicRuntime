package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.user.UserFieldLabels
import com.dynamicruntime.common.user.joinedWithAnd
import com.dynamicruntime.common.util.humanizeFieldName
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import kotlinx.coroutines.delay
import react.FC
import react.Props
import react.createContext
import react.dom.html.ReactHTML.span
import react.use
import react.useEffect
import react.useRef
import react.useState
import web.cssom.ClassName

/** What a page knows of a user a user field names (issue #1937): the name it may show, and whether they are active. */
data class UserNameView(val shownName: String?, val active: Boolean)

/**
 * The users fields have shown or picked, by id, so a field shows a name without asking again: filled from a form's
 * `users` when a page reads one, and from a pick. A member of a client that hides addresses is sent no name for a user
 * who has only an address, and the field says so rather than showing the id alone.
 *
 * **What it holds is one caller's**: an editor is shown addresses a member is not, and a session changes without the
 * page reloading. So a change of session empties it -- one made here ([clear], from `afterSessionChange`), and one the
 * app bar notices, made in another tab or ended ([heldFor]).
 */
object UserNameCache {
    private val views = mutableMapOf<String, UserNameView>()
    private var holder: SessionSeen? = null

    fun get(userId: String): UserNameView? = views[userId]

    fun clear() {
        views.clear()
    }

    /** Empties the cache when [seen] is not the session it was filled for. */
    fun heldFor(seen: SessionSeen) {
        if (holder != null && holder != seen) clear()
        holder = seen
    }

    fun remember(userId: String, view: UserNameView) {
        views[userId] = view
    }

    /** Each user of a form's `users` (issue #1937). */
    fun rememberAll(users: Any?) {
        for ((id, raw) in users.toJsonMapOrEmpty()) {
            val m = raw.toJsonMapOrEmpty()
            remember(id, UserNameView(m[GDF.shownName].toOptStr(), m[GDF.active] != false))
        }
    }
}

/**
 * How a field shows the user [userId] names (issue #1937), from what [view] says of them: their name, "(name not shown)"
 * where the reader may be shown none, and "No longer active" beside one who has since been disabled. A user the page was
 * told nothing of -- since removed, or never of this client -- is shown by id, so a reader can say which. Pure, and
 * covered under `jsNodeTest`.
 */
fun userNameText(userId: String, view: UserNameView?): String {
    if (view == null) return "Unknown user · $userId"
    val name = view.shownName ?: "(name not shown)"
    return if (view.active) name else "$name (no longer active)"
}

/** The users a user field may name, as the candidates endpoint answers: each one's id and shown name. */
data class UserCandidate(val userId: String, val shownName: String)

/** The candidates endpoint's answer, read: its items, each with an id and a name, in order. Pure, and covered. */
fun userCandidatesFrom(answer: Map<String, Any?>): List<UserCandidate> =
    answer[EP.items].toJsonListOfMaps().mapNotNull { m ->
        val id = m[GDF.userId].toOptStr() ?: return@mapNotNull null
        UserCandidate(id, m[GDF.shownName].toOptStr() ?: id)
    }

/**
 * The query the candidates endpoint is asked: the field's required labels, what has been typed, and the form's [client]
 * when it is not the caller's own. Pure, and covered.
 */
fun userCandidatesArgs(labels: List<String>, typed: String, client: String? = null): Map<String, Any?> = buildMap {
    if (labels.isNotEmpty()) put(GDF.labels, labels.joinToString(","))
    typed.trim().ifEmpty { null }?.let { put(EI.q, it) }
    client?.ifBlank { null }?.let { put(EI.client, it) }
    put(EP.limit, maxUserCandidates)
}

/** How many candidates a picker lists at once: a search narrows a longer list. */
const val maxUserCandidates = 20

/**
 * Whether the caller [facts] describes may set or clear a user field (issue #1937): an editor or an administrator, as the
 * save check holds them to. Until the shell has said who the caller is, yes -- a user field is only drawn on a form the
 * caller may edit, and a member's change is refused by the save. Pure, and covered under `jsNodeTest`.
 */
fun maySetUsers(facts: ShellFacts): Boolean = facts.userId == null || facts.reach.managesUsers || facts.reach.editsClient

/** How long a picker waits after a keystroke before asking: one ask for a word typed, not one per letter. */
private const val userSearchPauseMs = 200L

external interface UserFieldProps : Props {
    /** The field's type: a `gedra-user` string, whose `g-userLabels` say who may be named. */
    var type: SchType

    /** The user id it holds, or null when it names nobody. */
    var value: String?

    var describedBy: String?

    /** Emits the picked user's id, or null when cleared. */
    var onEmit: (String?) -> Unit

    var onCommit: () -> Unit
}

/**
 * The client of the form a user field is on, when a page shows another client's form than the caller's own (an
 * administrator of every client): whose users its picker lists. Null, as most pages leave it, is the caller's own.
 */
val UserFieldClientContext = createContext<String?>(null)

/**
 * The data of the trait entry a user field is in (issue #1937): what its templated labels (`region-${region}`) read, so
 * its picker lists the users the data being edited allows, before it is saved. Provided by [SchemaForm]; null outside
 * one, where a template cannot be worked out and the picker lists nobody.
 */
val UserFieldDataContext = createContext<Map<String, Any?>?>(null)

/**
 * What a picker says while the labels its field requires cannot be worked out (issue #1937): the fields of the entry
 * they read, by name, to fill in first. Pure, and covered.
 */
fun userLabelsWaitText(labels: List<String>): String {
    val fields = UserFieldLabels.paths(labels).map { humanizeFieldName(it.substringAfterLast('.')) }
    val pronoun = if (fields.size > 1) "them" else "it"
    return "Fill in ${joinedWithAnd(fields)} first: who may be chosen depends on $pronoun."
}

/**
 * Whether a user field's pick has gone stale (issue #1937): the field still names [value], the user it named when its
 * labels last resolved to [pickedUnder], and they now resolve to [labelsKey] -- a field its templated labels read
 * changed under the pick, the claim moved to another region -- so the person it names may no longer be one it may
 * name, and a save would refuse them. A value that changed with the labels (picked, loaded, or reset) is not stale.
 * Pure, and covered.
 */
fun userPickStale(pickedValue: String?, pickedUnder: String?, value: String?, labelsKey: String?): Boolean =
    value != null && value == pickedValue && labelsKey != pickedUnder

/**
 * A field naming a user of the client (issue #1937). For an editor or an administrator, who may set one, a searchable
 * list of the users it may name -- by name only, read from the candidates endpoint once the list is opened, and again as
 * typed; for anyone else, the name of whoever it names, which a member may not change. The value it emits is the user's
 * id; the name is never stored. Who may set one is [maySetUsers].
 */
val UserField = FC<UserFieldProps> { props ->
    val maySet = maySetUsers(useShellFacts())
    val client = use(UserFieldClientContext)
    // The labels a candidate must hold, a template's worked out from the data being edited; null until they can be.
    val labels = UserFieldLabels.resolve(props.type.userLabels, use(UserFieldDataContext))
    val labelsKey = labels?.joinToString(",")
    var opened by useState(false)
    var typed by useState("")
    var candidates by useState<List<UserCandidate>>(emptyList())
    val value = props.value?.ifEmpty { null }
    // The value as last picked, loaded, or reset, and the labels it was picked under: a pick the labels change under is
    // cleared, rather than left naming someone the field may no longer name -- by a caller who may set it, since anyone
    // else's clearing it is a change the save refuses (the save then judges the pick again, and says why).
    val picked = useRef(value to labelsKey)
    useEffect(value, labelsKey, maySet) {
        val (pickedValue, pickedUnder) = picked.current ?: (null to null)
        if (maySet && userPickStale(pickedValue, pickedUnder, value, labelsKey)) {
            props.onEmit(null)
            props.onCommit()
        } else if (value != pickedValue) {
            picked.current = value to labelsKey
        }
    }

    // Asked only once the list is opened, and again as typed. The effect is a coroutine React cancels when it runs again
    // or the field goes away, so the pause is the debounce, and an ask still pending is dropped with it.
    useEffect(typed, opened, maySet, client, labelsKey) {
        if (!maySet || !opened) return@useEffect
        if (labels == null) {
            candidates = emptyList()
            return@useEffect
        }
        delay(userSearchPauseMs)
        val args = userCandidatesArgs(labels, typed, client)
        candidates = apiResult { userCandidatesFrom(Http.getApi(GEP.formDocUserCandidates + queryString(args))) }
            .valueOr(emptyList())
    }

    if (!maySet) {
        span {
            className = ClassName("user-field-value")
            +(value?.let { userNameText(it, UserNameCache.get(it)) } ?: "Nobody")
        }
        return@FC
    }
    val options = buildList {
        addAll(candidates)
        // The user it names stays a choice while the list does not hold them -- one no longer active, or past the list.
        if (value != null && candidates.none { it.userId == value }) {
            add(UserCandidate(value, userNameText(value, UserNameCache.get(value))))
        }
    }
    Select {
        this.value = value
        allowClear = true
        virtual = false
        placeholder = "Choose a person"
        style = js("({ minWidth: 260 })")
        onOpenChange = { open: Boolean -> if (open) opened = true }
        // The search is the endpoint's: the list shows what it answered, unfiltered, and typing asks again.
        val search: dynamic = js("({ filterOption: false })")
        search.onSearch = { text: String -> typed = text }
        showSearch = search
        notFoundContent = when {
            labels == null -> userLabelsWaitText(props.type.userLabels)
            typed.isBlank() -> "Type to search"
            else -> "No one matches"
        }
        this.options = options.map { c ->
            val o: dynamic = js("({})")
            o.value = c.userId
            o.label = c.shownName
            o
        }.toTypedArray()
        if (props.describedBy != null) asDynamic()["aria-describedby"] = props.describedBy
        onChange = { v ->
            val id = (v as? String)?.ifEmpty { null }
            id?.let { picked ->
                options.firstOrNull { it.userId == picked }?.let { UserNameCache.remember(picked, UserNameView(it.shownName, true)) }
            }
            props.onEmit(id)
            props.onCommit()
        }
    }
}

/** A user a user field names, as a form being read shows it (issue #1937). */
external interface UserValueProps : Props {
    var userId: String
}

val UserValue = FC<UserValueProps> { props ->
    span {
        className = ClassName("user-field-value")
        +userNameText(props.userId, UserNameCache.get(props.userId))
    }
}
