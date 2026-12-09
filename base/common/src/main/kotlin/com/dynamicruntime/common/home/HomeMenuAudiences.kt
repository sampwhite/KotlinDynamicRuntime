package com.dynamicruntime.common.home

import com.dynamicruntime.common.cfact.CFACT
import com.dynamicruntime.common.cfact.CFACTS

/**
 * One audience a home-menu item is drawn for (issue #1094): the [condition] the menu writes, and the [name] a person
 * reads and chooses it by. [offered] says whether a client may show **any** item to it; an audience that is not is
 * still named, since the items shipped for it are listed, and may be chosen for those items alone. [deployment] says
 * that it is the deployment's own -- people a client's own are never among -- which the Clients page's menu editor
 * reads to list, by default, only the items a client's people may be offered (issue #1397).
 *
 * [retired] is one the shipped menu no longer draws for but a client's stored menu edit may still hold (issue #1432): it
 * keeps its name, so the edit is not shown as custom, and is never offered.
 */
class MenuAudience(
    val condition: String,
    val name: String,
    val offered: Boolean,
    val deployment: Boolean = false,
    val retired: Boolean = false,
)

/**
 * The names of the audiences [homeMenuBlock] draws for (issue #1094), **declared beside the menu** so that a
 * condition and what it is called cannot be kept in two places. A client's administrator choosing who an item is
 * shown to chooses by these names; the expression is what is stored, and stays the detail.
 *
 * **Every condition the shipped menu writes is here**, which `HomeMenuAudiencesTest` holds: a new menu item with a
 * new condition fails that test until the condition is given a name and it is decided whether to offer it. A condition
 * the shipped menu stopped writing stays, [retired][MenuAudience.retired], for the clients whose edits chose it. A
 * condition that is not here -- one a source config or another component wrote by hand, such as the workflow
 * assistant's (issue #1527) -- has no name and reads as custom. It is offered to its own item alone, as "As shipped"
 * ([choicesFor]), so the item can be put back.
 *
 * **Which are offered.** The ones that divide a client's own people in a way an administrator of it would mean. The
 * rest are named and withheld, each for a reason that is the same reason: within one client they pick out nobody an
 * administrator could want to address, or the same people as an offered one.
 * - The deployment's own -- its operators, a test instance, a debug session, the administrators who see every
 *   client -- can only hide an item from the client's people.
 * - "The administrator level, and editors" (the Users page's, issue #1432) and "administers this client and no other"
 *   are, inside a real client, "Administrators and editors" and the administrators again: several names for one
 *   audience is the confusion this table exists to remove. `administersClient` is the
 *   one offered, being the statement about scope the rest of the menu asks. So are a customer's root administrators
 *   (issue #1114), inside the root client.
 * - `#always` differs from "everyone" only on an edge node, which is not a distinction of people at all.
 */
@Suppress("ConstPropertyName")
object HomeMenuAudiences {
    val all: List<MenuAudience> = listOf(
        MenuAudience(CFACTS.app, "Everyone", offered = true),
        MenuAudience("${CFACTS.loggedIn},${CFACTS.app}", "Everyone signed in", offered = true),
        // Signed-out visitors (issue #1652) are those who may sign in: Log in and Register write it, and only a public
        // test deployment that refuses everyone without env auth tells it from every signed-out visitor -- one who can do
        // nothing there but read.
        MenuAudience(
            "${CFACTS.anonymous},${CFACTS.signInOpenToSome},${CFACTS.app}", "Signed-out visitors", offered = true,
        ),
        MenuAudience("${CFACTS.administersClient},${CFACTS.app}", "Administrators", offered = true),
        // Editors (issue #1432) see every form of the client, as its administrators do: the forms list's two entries
        // divide the client's people into those two and everyone else.
        MenuAudience("${CFACTS.seesClientForms},${CFACTS.app}", "Administrators and editors", offered = true),
        MenuAudience(
            "${CFACTS.loggedIn},~${CFACTS.seesClientForms},${CFACTS.app}", "Signed-in people who are neither administrators nor editors",
            offered = true,
        ),
        MenuAudience("${CFACTS.isClientOperator},${CFACTS.app}", "Operators and administrators", offered = true),

        MenuAudience(CFACT.alwaysName, "Everyone, edge nodes included", offered = false),
        MenuAudience(
            "(${CFACTS.hasAdminLevel}|${CFACTS.isEditor}),${CFACTS.app}", "Anyone at the administrator level, and editors",
            offered = false,
        ),
        MenuAudience("${CFACTS.isDeploymentAdmin},${CFACTS.app}", "Administrators of every client", offered = false, deployment = true),
        MenuAudience(
            "${CFACTS.administersClient},~${CFACTS.isDeploymentAdmin},${CFACTS.app}", "Administrators of this client alone",
            offered = false,
        ),
        // The Account menu's Continue as a guest (issue #2041): signed-out visitors, where the deployment offers guests -- a
        // deployment's switch, not a division of a client's people, so not offered. Theme: #GUEST.
        MenuAudience(
            "${CFACTS.anonymous},${CFACTS.guestSignInOffered},${CFACTS.app}", "Signed-out visitors, where guests are offered",
            offered = false,
        ),
        // The API keys page's (issue #1995): its administrators, less a guest administering a client it made, which has no
        // keys. Within a client of the guest's own, the administrators again, so withheld. Theme: #GUEST.
        MenuAudience(
            "${CFACTS.administersClient},~${CFACTS.guest},${CFACTS.app}", "Administrators who are not guests", offered = false,
        ),
        MenuAudience(
            "${CFACTS.administersCustomer},~${CFACTS.isDeploymentAdmin},${CFACTS.app}",
            "Administrators of a customer's root client", offered = false,
        ),
        // The Files page's two entries (issue #1863): the forms list's two audiences, in a client whose forms hold files.
        MenuAudience(
            "${CFACTS.seesClientForms},${CFACTS.clientHoldsFiles},${CFACTS.app}",
            "Administrators and editors, where forms hold files", offered = false,
        ),
        MenuAudience(
            "${CFACTS.loggedIn},~${CFACTS.seesClientForms},${CFACTS.clientHoldsFiles},${CFACTS.app}",
            "Signed-in people who are neither administrators nor editors, where forms hold files", offered = false,
        ),
        MenuAudience(CFACTS.isDeploymentOperator, "Deployment operators", offered = false, deployment = true),
        MenuAudience("${CFACTS.isDeploymentOperator},${CFACTS.app}", "Deployment operators, on an app node", offered = false, deployment = true),
        MenuAudience("${CFACTS.hasTestAccess},${CFACTS.app}", "Env-authed sessions, on a test instance", offered = false, deployment = true),
        MenuAudience("${CFACTS.isEnvDebug},${CFACTS.app}", "Sessions in debug", offered = false, deployment = true),
        MenuAudience("${CFACTS.canEnableDebug},${CFACTS.app}", "Sessions that may turn debug on", offered = false, deployment = true),

        // Retired by the editor (issue #1432), named still for the stored edits that chose them. The first means what it
        // says, so it now includes editors -- who are not administrators -- where it once meant everyone who reads only
        // their own forms, which is "Signed-in people who are neither administrators nor editors" now.
        MenuAudience(
            "${CFACTS.loggedIn},~${CFACTS.administersClient},${CFACTS.app}", "Signed-in people who are not administrators",
            offered = false, retired = true,
        ),
        MenuAudience("${CFACTS.hasAdminLevel},${CFACTS.app}", "Anyone at the administrator level", offered = false, retired = true),
        // Retired when Log in and Register came to be offered only where a sign-in is (issue #1652): what "Signed-out
        // visitors" wrote until then, named still for the stored edits that chose it.
        MenuAudience(
            "${CFACTS.anonymous},${CFACTS.app}", "Signed-out visitors, even where none may sign in", offered = false, retired = true,
        ),
    )

    private val byCondition: Map<String, MenuAudience> = all.associateBy { it.condition }

    /** The audiences any item may be shown to, in the table's order. */
    val offered: List<MenuAudience> = all.filter { it.offered }

    /**
     * The audience [condition] draws for, or null when it has no name: a withdrawn item's `#never`, which is no
     * audience, and an expression this table does not hold. An item with no condition is drawn for everyone, on
     * every node -- `#always`.
     */
    fun of(condition: String?): MenuAudience? = byCondition[CFACT.orAlways(condition)]

    /**
     * Whether [condition] draws for an audience that is the deployment's own ([MenuAudience.deployment], issue #1397) --
     * its operators, a test instance, a debug session -- which a client's people are never among. The menu editor marks
     * such an item, and the menu guide leaves it out (issue #1767).
     *
     * A condition the table names is judged by its audience. One it does not -- a card's, or an item written with its
     * facts in another order or with one more -- is the deployment's own when it requires one of [deploymentFacts]: a
     * top-level part, not negated, of a condition that is not an "either". So the rule does not rest on every item's
     * condition being written exactly as the table writes it.
     */
    fun deploymentOnly(condition: String?): Boolean =
        of(condition)?.deployment ?: requiredFacts(condition).any { it in deploymentFacts }

    /**
     * The facts only the deployment's own audiences require: each a deployment audience's condition requires and no
     * other audience's does -- `kdr:isDeploymentOperator`, `kdr:hasTestAccess`, and the like, but not `kdr:app`.
     */
    val deploymentFacts: Set<String> by lazy {
        val (deployment, others) = all.partition { it.deployment }
        deployment.flatMap { requiredFacts(it.condition) }.toSet() - others.flatMap { requiredFacts(it.condition) }.toSet()
    }

    /**
     * The facts [condition] requires: its top-level parts joined by `,`, each a plain fact name, not negated. None for a
     * condition whose top level is an "either" (`|`), which requires no one part; a grouped part (`(a|b)`) requires none
     * of its own facts either.
     */
    private fun requiredFacts(condition: String?): List<String> {
        if (condition == null) return emptyList()
        val parts = mutableListOf<String>()
        var depth = 0
        var start = 0
        for ((i, c) in condition.withIndex()) {
            when (c) {
                '(' -> depth++
                ')' -> depth--
                '|' -> if (depth == 0) return emptyList()
                ',' -> if (depth == 0) {
                    parts += condition.substring(start, i)
                    start = i + 1
                }
            }
        }
        parts += condition.substring(start)
        return parts.map { it.trim() }.filter { it.isNotEmpty() && it[0] != '~' && it[0] != '(' && it[0] != '#' }
    }

    /**
     * The audiences an item **shipped under [shippedCondition]** may be shown to: every [offered]
     * one, and the item's own when it is not among them -- so an item can always be put back where it
     * shipped, and an audience that is the deployment's own is not handed to every other item. The one answer to
     * "what may be chosen", for the listing that offers and the write that accepts. A shipped condition with no name
     * is its item's own as [asShipped] (issue #1527); a withdrawn item's `#never` is no audience to put it back to.
     */
    fun choicesFor(shippedCondition: String?): List<MenuAudience> {
        val own = of(shippedCondition)
            ?: shippedCondition?.takeIf { it != CFACT.neverName }?.let { MenuAudience(it, asShipped, offered = false) }
        return if (own == null || own.offered) offered else offered + own
    }

    /** What an item's own condition is called when the table has no name for it: the one it shipped under. */
    const val asShipped: String = "As shipped"
}
