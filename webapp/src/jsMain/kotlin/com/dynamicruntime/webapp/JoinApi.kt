package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.JOIN
import com.dynamicruntime.common.gedra.joinedName
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr

/**
 * A role a demo client may be joined as (issue #1248): the caller's user in it when they have joined as it, and
 * [removed] when they did and one of the client's administrators has since disabled that user. [nameSuffix] is what the
 * role adds to their name ([joinedName], issue #2125), empty for nothing.
 */
class JoinRoleView(
    val name: String, val label: String, val persona: String, val summary: String, val userId: Long?, val removed: Boolean = false,
    val nameSuffix: String = "",
) {
    val isAdmin: Boolean get() = persona == PERSONA.admin
    val isEditor: Boolean get() = persona == PERSONA.editor
}

/**
 * A demo client the caller may join (issue #1248), with its roles, and [joined] when the caller has joined it as any
 * of them, which acknowledged its disclosure once for all its roles (issue #1410).
 */
class JoinableView(
    val client: String, val name: String, val description: String?, val roles: List<JoinRoleView>, val joined: Boolean = false,
)

/** The joinable clients from `GET /user/self/joinable`'s envelope. Pure, and covered under `jsNodeTest`. */
fun parseJoinable(envelope: Map<String, Any?>): List<JoinableView> = envelope[EP.items].toJsonListOrEmpty().mapNotNull { raw ->
    val m = raw.toJsonMapOrEmpty()
    val client = m[JOIN.client].toOptStr() ?: return@mapNotNull null
    JoinableView(
        client = client,
        name = m[JOIN.clientName].toOptStr() ?: client,
        description = m[JOIN.description].toOptStr(),
        roles = m[JOIN.roles].toJsonListOrEmpty().mapNotNull { r ->
            val role = r.toJsonMapOrEmpty()
            val name = role[JOIN.name].toOptStr() ?: return@mapNotNull null
            JoinRoleView(
                name = name,
                label = role[JOIN.label].toOptStr() ?: name,
                persona = role[JOIN.persona].toOptStr().orEmpty(),
                summary = role[JOIN.summary].toOptStr().orEmpty(),
                userId = role[JOIN.userId].toOptLong(),
                removed = role[JOIN.removed] == true,
                nameSuffix = role[JOIN.nameSuffix].toOptStr().orEmpty(),
            )
        },
        joined = m[JOIN.joined] == true,
    )
}

/** The Join page for [client] (issue #1248). */
fun joinHref(client: String): String = routeHref(listOf(HP.page to HMENU.pageJoin, HP.client to client))

/**
 * What the Join page says before anyone joins [client] (issue #1248), a paragraph each: that it is one space shared
 * with every visitor who joins it, what of a person other visitors see, and that it all goes when the site's data is
 * cleared. Said plainly, and acknowledged before a join is sent, because the people seeing it are strangers. Pure, and
 * covered under `jsNodeTest`.
 */
fun joinDisclosure(client: JoinableView): List<String> = buildList {
    add(
        "${client.name} is a shared demo space. Everyone who joins it joins the same ${client.name}, and sees what the " +
            "others add there — and they see what you add.",
    )
    add("Don't put anything here that you wouldn't want other visitors to read.")
    // Every demo offers an administrator's role, whose holder sees the client's users; said whichever role is chosen.
    // An editor (issue #1432) reads them too, without changing them, and an administrator may make anyone one.
    add(
        "Anyone who joins as an administrator — another visitor — can see the users of ${client.name} by their names, " +
            "and can change or disable them. An editor there can see them too. No visitor sees your email address, and " +
            "none can make this site mail you." +
            when {
                client.roles.any { it.isAdmin } -> " As one, you can do the same to theirs."
                client.roles.any { it.isEditor } -> " As an editor, you can see theirs."
                else -> ""
            },
    )
    add("Everything in ${client.name}, the users who joined included, is deleted whenever this site's data is cleared.")
    add("Joining adds a user of your own in ${client.name}. Your other accounts stay yours, in the account menu.")
}

/**
 * What the Join page says under the name it asks for (issue #2039), and where a role of [client] still to be
 * joined adds to it (issue #2125), that the role says so.
 */
fun joinNameHint(client: JoinableView): String {
    val adds = client.roles.any { it.nameSuffix.isNotEmpty() && it.userId == null && !it.removed }
    val added = if (adds) " Where a role below adds to it, it says so." else ""
    return "The other visitors see you by this name.$added They never see your email address."
}

/** The name the others will see a visitor called [name] by as [role], where it is not simply [name]; null otherwise. */
fun joinedNameShown(role: JoinRoleView, name: String?): String? =
    if (role.nameSuffix.isEmpty()) null else joinedName(name, role.nameSuffix)

/** The acknowledgment the Join page asks for before it sends a join (issue #1248). */
const val joinAcknowledgment = "I understand that this is a shared space, and that other visitors see what I do here."

/**
 * Whether the Join page offers a join of [client]: once the visitor has [acknowledged] its disclosure here, or when
 * they have joined it before and so acknowledged it then (issue #1410).
 */
fun canJoin(client: JoinableView, acknowledged: Boolean): Boolean = acknowledged || client.joined

/** What the Join page says in place of the acknowledgment for a [client] the visitor has joined (issue #1410). */
fun joinAcknowledgedBefore(client: JoinableView): String = "You acknowledged this when you first joined ${client.name}."

/** The standing note a shared demo client's pages carry (issue #1248), behind the bar's "Shared demo" chip. */
fun sharedDemoNoteText(clientName: String): String =
    "$clientName is a shared demo space: other visitors who join it see what you add here, and its administrators and " +
        "editors can see its users by their names, never their email addresses. Everything is deleted whenever this " +
        "site's data is cleared."

object JoinApi {
    suspend fun joinable(): List<JoinableView> = parseJoinable(Http.getApi(JOIN.joinablePath))

    /**
     * Joins [client] as [role], [acknowledged] on this visit or not (a client joined before needs no acknowledgment
     * again), shown to the other visitors as [name] (issue #2039); the session is then that user. Answers the user's id.
     */
    suspend fun join(client: String, role: String, acknowledged: Boolean, name: String): Long =
        Http.sendApi(
            "POST", JOIN.joinPath,
            mapOf(JOIN.client to client, JOIN.role to role, JOIN.acknowledged to acknowledged, JOIN.shownName to name.trim()),
        )[EP.results]
            .toJsonMapOrEmpty()[JOIN.userId].toOptLong() ?: 0L
}
