package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchTypeBuilder
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * Joining a demo client (issue #1248): the wire names, the endpoints, and the deployment's switch.
 *
 * A demo client -- `acme`, `designdemo`, `confdemo` -- declares the roles a visitor may join it as
 * ([ClientDef.joinRoles]); a visitor signed in to `public` joins as one, getting a user of their own identity in that
 * one shared client. Offered only where the deployment says so ([offeredKey], which the `reference` flavor sets), so a
 * node that merely carries a demo client never offers it.
 */
@Suppress("ConstPropertyName")
object JOIN {
    /** The endpoints' schema namespace. */
    const val namespace = "kdr.clientJoin"

    /** The clients the caller may join, each with its roles and the caller's user in each it holds. */
    const val joinablePath = "/user/self/joinable"

    /** Joins a client as one of its roles, and moves the session to that user. */
    const val joinPath = "/user/self/join"

    /**
     * The instance-config key that offers joining on this deployment (issue #1248), set by the `reference` flavor.
     * Without it the join endpoints answer as absent.
     */
    const val offeredKey = "publicJoinOffered"

    /**
     * The instance-config key that lets a visitor -- a user who joined a demo client ([offeredKey]) -- change that
     * client's configuration (issue #1668): its bundles, its copy and menu, its workflows' parameters, through any
     * editor or endpoint. Off by default, so a visitor administers a demo client's users and data but not what it runs
     * for everyone; the `reference` flavor turns it on. No environment variable: a deployment flavor sets it. A client
     * a visitor makes for themselves is theirs, and not touched by it.
     */
    const val visitorsEditConfigKey = "joinVisitorsEditConfig"

    // Wire names.
    const val client = "client"
    const val clientName = "clientName"
    const val description = "description"
    const val role = "role"
    const val roles = "roles"
    const val acknowledged = "acknowledged"

    /**
     * On a join (issue #2039): the name the other visitors see the joined user by. Needed when the person has none,
     * since a visitor is never shown by an address; given, it is the joined user's name, as it is sent. Without it, the
     * user takes the person's own name as the role shows it ([joinedName]).
     */
    const val shownName = "shownName"
    const val userId = "userId"

    /**
     * On a role the caller joined: true when one of the client's administrators has since disabled their user, which
     * is not joined again.
     */
    const val removed = "removed"

    /**
     * On a client: true when the caller has joined it -- they hold a user in one of its roles, or held one since
     * disabled -- so they acknowledged its disclosure then and a join needs no acknowledgment again (issue #1410).
     */
    const val joined = "joined"

    // A role's fields.
    const val name = "name"
    const val label = "label"
    const val persona = "persona"
    const val personaSuffix = "personaSuffix"
    const val userLabels = "userLabels"
    const val nameSuffix = "nameSuffix"
    const val summary = "summary"

    const val joinableTypeName = "JoinableClient"
    const val joinableRoleTypeName = "JoinableRole"
    const val resultTypeName = "ClientJoinResult"
}

/**
 * The name a person called [name] is shown by in a demo they join as a role with [nameSuffix] (issue #2125):
 * `Pat (Reviewer)`, or their own name for a role with no suffix. Null when they have no name, since a suffix alone names
 * nobody. The Join page says it beside each role, and the join uses it when it is sent no name.
 *
 * Theme: #VPRIV.
 */
fun joinedName(name: String?, nameSuffix: String): String? {
    val own = name?.trim()?.ifEmpty { null } ?: return null
    return if (nameSuffix.isEmpty()) own else "$own ($nameSuffix)"
}

/**
 * The person's own name, from a joined user's [name] that [joinedName] may have put [nameSuffix] on; a name the suffix is
 * not on is returned as it is. What another of the person's users takes, so one role's suffix never follows them to another.
 */
fun ownNameOf(name: String?, nameSuffix: String): String? {
    val own = if (nameSuffix.isEmpty()) name else name?.removeSuffix(" ($nameSuffix)")
    return own?.trim()?.ifEmpty { null }
}

/**
 * One role a visitor may join a demo client as (issue #1248): what joining gives them -- a user of their own identity
 * in the client, of [persona] (and so the persona's default roles, never more), with [personaSuffix] telling it apart
 * from the person's other users there, and carrying [userLabels] -- and how the Join page presents it: [label], and
 * [summary], a sentence on what the role does. [name] identifies the role on the wire.
 *
 * Two roles of one client differ by persona or suffix, so a person may hold both: in `confdemo`, the organizer is an
 * administrator and the committee member an editor labeled `committee`, and two roles of one persona would take a
 * suffix to tell them apart.
 *
 * [nameSuffix] is what the role adds to the person's name ([joinedName], issue #2125), since an approval or a user picker
 * shows the name alone and one person may play several roles. It is short, and not the [label], which may be long or hold
 * a comma. A role that fills in forms leaves it out: its user's name ends up in the forms' data.
 */
data class ClientJoinRole(
    val name: String,
    val label: String,
    val persona: String,
    val summary: String,
    val personaSuffix: String = "",
    val userLabels: List<String> = emptyList(),
    val nameSuffix: String = "",
) {
    fun toJsonMap(): Map<String, Any?> = buildMap {
        put(JOIN.name, name)
        put(JOIN.label, label)
        put(JOIN.persona, persona)
        if (personaSuffix.isNotEmpty()) put(JOIN.personaSuffix, personaSuffix)
        if (userLabels.isNotEmpty()) put(JOIN.userLabels, userLabels)
        if (nameSuffix.isNotEmpty()) put(JOIN.nameSuffix, nameSuffix)
        put(JOIN.summary, summary)
    }

    companion object {
        /** The roles [raw] holds -- a stored definition's list -- read leniently, as [ClientDef.fromInfo] reads the rest. */
        fun listFrom(raw: Any?): List<ClientJoinRole> = (raw as? List<*>).orEmpty().mapNotNull { item ->
            val m = item.toJsonMapOrEmpty()
            val name = m[JOIN.name].toOptStr() ?: return@mapNotNull null
            ClientJoinRole(
                name = name,
                label = m[JOIN.label].toOptStr() ?: name,
                persona = m[JOIN.persona].toOptStr().orEmpty(),
                summary = m[JOIN.summary].toOptStr().orEmpty(),
                personaSuffix = m[JOIN.personaSuffix].toOptStr().orEmpty(),
                userLabels = m[JOIN.userLabels].toJsonListOfStrings(),
                nameSuffix = m[JOIN.nameSuffix].toOptStr()?.trim().orEmpty(),
            )
        }

        /** The properties of one role, as a definition's schema declares them. */
        fun declareProperties(builder: SchTypeBuilder) {
            builder.type = SCT.kObject
            builder.property(JOIN.name, "The role's id, unique within the client.", required = true)
            builder.property(JOIN.label, "The role as the Join page names it.", required = true)
            builder.property(JOIN.persona, "The persona a user joining as the role takes (member, editor or admin).", required = true)
            builder.property(JOIN.personaSuffix, "Tells the user apart from the person's other users of the persona there.")
            builder.property(JOIN.userLabels, "The user labels a user joining as the role carries.") {
                type = SCT.array
                items { type = SCT.string }
            }
            builder.property(
                JOIN.nameSuffix,
                "What the role adds, in parentheses, to the name a user joining as it is shown by; without it, the name is the " +
                    "person's own.",
            )
            builder.property(JOIN.summary, "A sentence on what the role does.", required = true)
        }
    }
}
