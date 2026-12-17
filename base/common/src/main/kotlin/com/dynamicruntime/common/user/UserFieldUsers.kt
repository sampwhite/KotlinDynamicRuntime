package com.dynamicruntime.common.user

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GedraDataRow
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraWriteContext
import com.dynamicruntime.common.gedra.GedraWriteGrant
import com.dynamicruntime.common.gedra.GedraWriteHook
import com.dynamicruntime.common.gedra.LogGedra
import com.dynamicruntime.common.gedra.VisitorPrivacy
import com.dynamicruntime.common.gedra.traitDataTypeIn
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.util.toOptStr

/**
 * The users a form's user fields name ([com.dynamicruntime.common.schema.SFMT.user], issue #1937): who may be named in
 * one, the check a save makes, the names a reader is shown, and the candidates a picker offers.
 *
 * **Who may be named** is an active user of the form's client holding every label the field requires
 * ([SchType.userLabels]). **Who may name them** is an editor or an administrator ([AdminRules.seesOthersRows]), who sees
 * the client's users anyway: a member may never set or clear such a field, since choosing among the client's people
 * needs a view of them a member is not given.
 *
 * **What a reader is shown** of a named user is their name. An address is shown to an editor or an administrator, and
 * to a member only where the client says its members may see them ([com.dynamicruntime.common.gedra.ClientDef.membersSeeEmails]):
 * otherwise a member sees the user's name, or their chosen username, and nothing for a user who has neither. A visitor of
 * a shared demo is shown no other person's address, whatever their role there (issue #2039, [VisitorPrivacy]).
 *
 * Theme: #VPRIV.
 */
object UserFieldUsers {
    /** Whether [user] may be named in a field of a form of [client] requiring [labels]: active, of that client, holding them. */
    fun mayBeNamed(user: AuthUserRow, client: String, labels: List<String>): Boolean =
        user.enabled && user.client == client && user.labels.containsAll(labels)

    /** Whether the caller on [cxt] may set or clear a user field: an editor or an administrator, or the system itself. */
    fun maySet(cxt: KdrCxt): Boolean = cxt.userProfile.authId == null || AdminRules.seesOthersRows(cxt)

    /**
     * Whether the caller on [cxt] may be shown other people's addresses in [client] (issue #1937): an editor or an
     * administrator, who manage its users, always; a member where the client says so. Of one user, ask [seesAddressOf].
     */
    fun seesAddresses(cxt: KdrCxt, client: String): Boolean =
        AdminRules.seesOthersRows(cxt) || ClientService.get(cxt).known(client)?.membersSeeEmails == true

    /** Whether the caller on [cxt], who [seesAddresses] in the client or not, may be shown [user]'s: not a visitor, another's. */
    private fun seesAddressOf(cxt: KdrCxt, user: AuthUserRow, seesAddresses: Boolean): Boolean =
        seesAddresses && !VisitorPrivacy.hidesAddressOf(cxt, user)

    /**
     * The name shown for [user] to the caller on [cxt], who [seesAddresses] or not: their name, else their username, which
     * falls back to their address -- shown only to a reader who may see it. Null when the reader may be shown no name.
     */
    fun shownName(cxt: KdrCxt, user: AuthUserRow, seesAddresses: Boolean): String? =
        nameFor(user) { seesAddressOf(cxt, user, seesAddresses) }

    /**
     * What [user] is called ([AuthUserRow.shownName]) to a reader who [seesAddress] of theirs or not: the first of their name
     * and their public name that is no address the reader may not see, so a name that is an address gives way to a username
     * they chose. Null when neither may be shown.
     */
    fun nameFor(user: AuthUserRow, seesAddress: () -> Boolean): String? =
        listOfNotNull(user.name, user.publicName()).firstOrNull { !looksLikeAddress(it) || seesAddress() }

    /**
     * The names the caller on [cxt] is shown for [ids], users of [client] (issue #1937), from one read of them: what a
     * listing's column of a user field sorts by. A user the caller may be shown no name for, or who is gone, is absent.
     */
    fun shownNamesOf(cxt: KdrCxt, client: String, ids: Collection<Long>): Map<Long, String> {
        if (ids.isEmpty()) return emptyMap()
        val sees = seesAddresses(cxt, client)
        return UserService.get(cxt).queryUsersByIds(cxt, ids, ReadScope.ofClient(client)).values
            .mapNotNull { user -> shownName(cxt, user, sees)?.let { user.userId to it } }.toMap()
    }

    /** Whether [text] is an address rather than a name: what a reader who may not see addresses is never shown. */
    fun looksLikeAddress(text: String): Boolean = "@" in text

    /**
     * The users [row]'s user fields name, by id: each one's shown name for the caller on [cxt] ([shownName]) and whether
     * they are still active. Empty when the form names none. A user who has since been disabled is named still, marked
     * inactive; one who is gone is left out, and a page says so of its id.
     */
    fun namesOf(cxt: KdrCxt, row: GedraDataRow): Map<String, Map<String, Any?>> = namesOfRows(cxt, listOf(row)).first()

    /**
     * [namesOf] for each of [rows], in their order: a listing's page, read with **one** read of the users per client on
     * it rather than one per row.
     */
    fun namesOfRows(cxt: KdrCxt, rows: List<GedraDataRow>): List<Map<String, Map<String, Any?>>> {
        val out = MutableList<Map<String, Map<String, Any?>>>(rows.size) { emptyMap() }
        val groups = rows.withIndex().filter { it.value.kind.carriesEntries }.groupBy { it.value.client to it.value.kind }
        for ((key, indexed) in groups) {
            val named = namedIn(cxt, key.first, key.second, indexed.map { it.value.entries })
            indexed.forEachIndexed { i, (at, _) -> out[at] = named[i] }
        }
        return out
    }

    /** [namesOf] for [entries] of a form of [kind] in [client]: what a workflow page's view is told (issue #1937). */
    fun namesIn(
        cxt: KdrCxt,
        client: String,
        kind: GedraDataType,
        entries: List<Map<String, Any?>>,
    ): Map<String, Map<String, Any?>> =
        namedIn(cxt, client, kind, listOf(entries)).first()

    /** The names each of [forms], the entries of forms of [kind] in [client], is told, from one read of their users. */
    private fun namedIn(
        cxt: KdrCxt,
        client: String,
        kind: GedraDataType,
        forms: List<List<Map<String, Any?>>>,
    ): List<Map<String, Map<String, Any?>>> {
        val none = forms.map { emptyMap<String, Map<String, Any?>>() }
        val union = GedraDataService.get(cxt).entryUnion(cxt, client, kind) ?: return none
        if (!UserFields.holdsUsers(union)) return none
        val idsOf = forms.map { entries -> usesOf(union, entries).values.flatten().mapNotNullTo(HashSet()) { it.userId } }
        val all = idsOf.flatten().toSet()
        if (all.isEmpty()) return none
        val views = viewsOf(cxt, client, all)
        return idsOf.map { ids -> ids.mapNotNull { id -> views[id]?.let { id.toString() to it } }.toMap() }
    }

    /**
     * [named], the names each of [rows] is told ([namesOfRows]), with the assignee of each step its [reasons] name (a
     * listing's `waitingReasons`, `WFS.ctaAssignee`) added where the row's fields do not name them already -- the
     * Workflows cell names that person (issue #1937). Usually the field's user; but a list field's other user, or a field
     * changed since the step was assigned, is not. Those are read once per client for the page.
     */
    fun withAssignees(
        cxt: KdrCxt,
        rows: List<GedraDataRow>,
        named: List<Map<String, Map<String, Any?>>>,
        reasons: List<List<Map<String, Any?>>>,
    ): List<Map<String, Map<String, Any?>>> {
        val missing = rows.indices.associateWith { i ->
            reasons[i].mapNotNull { it[WFS.ctaAssignee].toOptStr() }.filter { it !in named[i] }.toSet()
        }.filterValues { it.isNotEmpty() }
        if (missing.isEmpty()) return named
        val views = missing.entries.groupBy({ rows[it.key].client }, { it.value }).mapValues { (client, ids) ->
            viewsOf(cxt, client, ids.flatten().mapNotNull { it.toLongOrNull() }.toSet())
        }
        return named.mapIndexed { i, names ->
            val ids = missing[i] ?: return@mapIndexed names
            val clientViews = views[rows[i].client].orEmpty()
            names + ids.mapNotNull { id -> id.toLongOrNull()?.let { clientViews[it] }?.let { id to it } }
        }
    }

    /** What a page is told of each of [ids], users of [client]: their shown name for the caller, and whether active. */
    private fun viewsOf(cxt: KdrCxt, client: String, ids: Set<Long>): Map<Long, Map<String, Any?>> {
        val seesAddresses = seesAddresses(cxt, client)
        return UserService.get(cxt).queryUsersByIds(cxt, ids, ReadScope.ofClient(client)).values.associate { user ->
            user.userId to mapOf(GDF.shownName to shownName(cxt, user, seesAddresses), GDF.active to user.enabled)
        }
    }

    /**
     * The users the caller may name in a field requiring [labels] of a form of [client], by id and shown name, in order
     * of name, those matching [query] (ignoring case) alone: the total, and the first [limit]. Refused for a caller who
     * may not set such a field, and for another client than the caller's own unless they oversee it
     * ([AdminRules.oversees]): an administrator of every client, editing a form of one.
     */
    fun candidates(
        cxt: KdrCxt,
        client: String,
        labels: List<String>,
        query: String?,
        limit: Int,
    ): Pair<List<Map<String, Any?>>, Int> {
        if (cxt.userProfile.authId == null || !AdminRules.seesOthersRows(cxt)) {
            throw KdrException("Only an editor or an administrator may choose who a user field names.", code = EXC.notAuthorized)
        }
        if (client != cxt.client && !AdminRules.oversees(cxt, client)) {
            throw KdrException("You may choose only among the users of your own client, '${cxt.client}'.", code = EXC.notAuthorized)
        }
        val seesAddresses = seesAddresses(cxt, client)
        val term = query?.trim()?.lowercase()?.ifEmpty { null }
        val matching = UserService.get(cxt).activeUsersOfClient(cxt, client)
            .filter { mayBeNamed(it, client, labels) }
            .mapNotNull { user ->
                // A user the reader may be shown no name of is no candidate: there would be nothing to pick them by.
                val name = shownName(cxt, user, seesAddresses) ?: return@mapNotNull null
                // Found by what the reader is shown, and by their address only where the reader may see it.
                val searched = listOfNotNull(name, user.primaryId.takeIf { seesAddressOf(cxt, user, seesAddresses) })
                if (term != null && searched.none { term in it.lowercase() }) return@mapNotNull null
                user.userId to name
            }
            .sortedBy { it.second.lowercase() }
        return matching.take(limit).map { (id, name) -> mapOf(GDF.userId to id.toString(), GDF.shownName to name) } to matching.size
    }

    /**
     * Where a field is: the form's entry and the field in it, its list positions dropped (`watchers[]`), so a list's
     * users are one field's, compared by who they are rather than where they sit.
     */
    private data class Place(val traitId: String, val entryKey: String, val fieldPath: String)

    private val listPosition = Regex("""\[\d+]""")

    /** Each field's users in [entries], by [Place], in the order met. */
    private fun usesOf(union: SchType, entries: List<Map<String, Any?>>): Map<Place, List<UserFieldUse>> {
        val out = LinkedHashMap<Place, MutableList<UserFieldUse>>()
        for (entry in entries) {
            val traitId = entry[GE.traitId].toOptStr() ?: continue
            val type = traitDataTypeIn(union, traitId) ?: continue
            if (!UserFields.holdsUsers(type)) continue
            val entryKey = entry[GE.entryId].toOptStr() ?: traitId
            for (use in UserFields.collect(type, entry[GE.data])) {
                out.getOrPut(Place(traitId, entryKey, use.path.replace(listPosition, "[]"))) { mutableListOf() } += use
            }
        }
        return out
    }

    /**
     * Checks what a write did to [row]'s user fields (issue #1937), against [priorEntries], the entries as they stood.
     * **Only what the write changed is judged**, as a form's files are: a value carried along is forgiven, so a user
     * since disabled, or who has since lost a label, never refuses an unrelated edit. A field is compared as the set of
     * users it names, so one added to the front of a list leaves the others carried, not named anew, and a list merely
     * reordered changes nothing. A change -- a user named, replaced, or cleared -- needs a caller who [maySet]; a user
     * newly named must be one who [mayBeNamed]. So must one carried along whose field's templated labels now resolve
     * differently (a claim moved to another region), though that needs no caller who may set the field. A refusal fails a
     * caller's write; the system's own write is not failed for it, and says so in the log.
     *
     * A write the server sanctions for one field ([grant], issue #1937) -- a step taken by a person in its pool, or given
     * back by its assignee -- changes that field without a caller who [maySet]: the act judged who may. Whom it names is
     * still checked. So is a field `assignUser` filled or cleared on this write ([AUSR.pickedLocal], issue #2050): the
     * server chose the user, so a caller who may not set the field is not refused for it, while whom it names is judged.
     * A list the server fills with who wrote the entry (`g-writers`) is not checked at all: no caller sets it, and
     * whoever it names wrote the entry, a platform operator from outside the client included. Nor is a field that went with
     * a trait the server removed ([removedTraits], issue #2067).
     */
    fun check(
        cxt: KdrCxt,
        row: GedraDataRow,
        priorEntries: List<Map<String, Any?>>,
        grant: GedraWriteGrant? = null,
        removedTraits: Set<String> = emptySet(),
    ) {
        if (!row.kind.carriesEntries) return
        val union = GedraDataService.get(cxt).entryUnion(cxt, row.client, row.kind) ?: return
        if (!UserFields.holdsUsers(union)) return
        val now = usesOf(union, row.entries)
        val before = usesOf(union, priorEntries)
        fun valuesAt(uses: Map<Place, List<UserFieldUse>>, place: Place) = uses[place].orEmpty().mapTo(HashSet()) { it.value }
        val named = now.flatMap { (place, uses) ->
            val had = valuesAt(before, place)
            uses.filter { it.value !in had }.map { place to it }
        }
        val cleared = before.filter { (place, uses) -> valuesAt(now, place).let { has -> uses.any { it.value !in has } } }.keys
        // A user carried along whose field now requires other labels -- a templated label's field changed under them, the
        // claim moved to another region -- is judged again, as if named anew: the field would otherwise keep naming
        // someone it may not, while the step it assigns waits on others.
        val relabeled = now.flatMap { (place, uses) ->
            val prior = before[place]?.firstOrNull() ?: return@flatMap emptyList()
            uses.filter { it.value in valuesAt(before, place) && it.labels != prior.labels }.map { place to it }
        }
        if (named.isEmpty() && cleared.isEmpty() && relabeled.isEmpty()) return
        val system = cxt.userProfile.authId == null
        // Only a change of who is named needs a caller who may set the field; a relabeled user is only judged. So does no
        // change at the one field a sanctioned write is for (issue #1937).
        fun granted(place: Place) = grant != null && place.traitId == grant.traitId && place.fieldPath == grant.field
        fun serverFilled(place: Place) =
            traitDataTypeIn(union, place.traitId)?.properties?.get(place.fieldPath.removeSuffix("[]"))?.valueType?.writers == true
        // What `assignUser` changed on the writes of this request (issue #2050), each record consumed by the change it
        // matches -- the field, holding what it left there -- so a record answers for one change only.
        @Suppress("UNCHECKED_CAST")
        val picked = cxt.locals[AUSR.pickedLocal] as? MutableList<AssignUserPick>
        fun serverPicked(place: Place): Boolean {
            val holds = valuesAt(now, place)
            val record = picked?.firstOrNull { it.field == place.fieldPath && holds == setOfNotNull(it.value) } ?: return false
            picked.remove(record)
            return true
        }
        val changedPlaces = (named.map { it.first } + cleared).distinct()
            .filterNot { it.traitId in removedTraits || granted(it) || serverFilled(it) || serverPicked(it) }
        if (changedPlaces.isNotEmpty() && !maySet(cxt)) {
            val field = changedPlaces.first().let { "'${it.fieldPath}' of '${it.traitId}'" }
            throw KdrException("Only an editor or an administrator may change who $field names.", code = EXC.notAuthorized)
        }
        // Read from the cache alone, inside the write's transaction: it holds every active user, and one it does not
        // hold is no one a field may newly name.
        val users = UserService.get(cxt)
        // Whom a server-filled list names is whoever wrote the entry, not a choice to judge (issue #1937).
        for ((place, use) in (named + relabeled).filterNot { serverFilled(it.first) }) {
            val problem = problemOf(place, use, use.userId?.let { users.activeUserById(cxt, it) }, row.client) ?: continue
            if (!system) throw KdrException.mkInput(problem)
            LogGedra.warn(cxt) { "A user field of '${row.gedraId}' names one it may not: $problem" }
        }
    }

    private fun problemOf(place: Place, use: UserFieldUse, user: AuthUserRow?, client: String): String? {
        val where = "'${use.path}' of '${place.traitId}'"
        val labels = use.labels
        return when {
            use.userId == null -> "$where holds '${use.value}', which is not a user's id."
            user == null || !user.enabled || user.client != client ->
                "$where names user ${use.userId}, who is not an active user of this client."
            labels == null -> {
                val fields = UserFieldLabels.paths(use.field.userLabels).joinToString(", ") { "'$it'" }
                "$where names user ${use.userId}, but the labels it requires depend on $fields, which the form does not fill in."
            }
            !user.labels.containsAll(labels) -> {
                val missing = labels.filterNot { it in user.labels }
                "$where names user ${use.userId}, who does not hold ${missing.joinToString(", ") { "'$it'" }}."
            }
            else -> null
        }
    }
}

/**
 * Checks each write's user fields (issue #1937): who may change one, and who it may name. Registered **before**
 * `DerivedStateWriteHook`, which rebinds the write's context to the form's owner: who may change a field is judged as
 * the caller.
 */
object UserFieldHook : GedraWriteHook {
    override fun afterWrite(cxt: KdrCxt, write: GedraWriteContext) {
        UserFieldUsers.check(cxt, write.row, write.priorEntries, write.grant, write.removedTraits)
    }
}
