package com.dynamicruntime.common.site

import com.dynamicruntime.common.app.EMBED
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientJoin
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.isSandboxClient
import com.dynamicruntime.common.gedra.joinedName
import com.dynamicruntime.common.http.request.ContentServer
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.AuthIdentityRow
import com.dynamicruntime.common.user.AuthUserRow
import com.dynamicruntime.common.user.EnvGate
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.user.RegistrationClient
import com.dynamicruntime.common.user.UserService

/** Constants for member sites (issue #2006). */
@Suppress("ConstPropertyName")
object SITE {
    /** Instance-config key holding every [DeclaredSite] the loaded components declare, as the boot collected them. */
    const val registryKey = "memberSites.declared"

    /** Instance-config key holding the live sites, as [MemberSites.checkBoot] resolved them from [liveEnvVar]. */
    const val liveKey = "memberSites.live"

    /** The live sites, by name: a deployment's choice among the sites its components declare. */
    val liveEnvVar = EnvVarDef(
        "KDR_SITES", group = ENVGRP.application, defaultDoc = "unset: no site is live",
        description = "The member sites this deployment runs (issue #2006), by name, comma-separated: sites the loaded " +
            "components declare, each naming the client its visitors join. A page of a live site names it when its " +
            "visitor registers or signs in, and the visitor joins the site's client, unless the site is only for " +
            "those who already have a user there. On a node behind the env gate " +
            "(`KDR_ENV_GATE`), a live site's calls pass without env access. The node serves the live sites' pages under " +
            "its content root (`/cp`): those of the first site named here that has any at `/cp/` itself, and each other " +
            "site's at `/cp/<name>/`. With none, `/cp` opens the web application. A flavor may set it, but two flavors " +
            "that each do are not added up: a deployment with both names its sites here.",
    )

    /** What a name of a site, as declared, may look like: one word, starting with a letter. */
    val namePattern = Regex("[a-z][A-Za-z0-9]*")

    /**
     * The calls a site's pages make to sign a person in and out, and to say who is signed in, as `embed.js` makes them: what
     * a live site that signs anyone in ([SiteDef.signIn]) opens on a node behind the env gate, besides [copyCall] and its own
     * [SiteDef.publicCalls].
     */
    val signInCalls: List<String> = listOf(
        "GET ${AEP.createToken}",
        "POST ${AEP.userSendVerify}",
        "POST ${AEP.loginByCode}",
        "GET ${AEP.selfInfo}",
        "GET ${AEP.logout}",
    )

    /** The calls a site's pages make that may register a visitor, which a site open to [SiteSignIn.anyone] opens as well. */
    val registerCalls: List<String> = listOf(
        "POST ${AEP.newContactSendVerify}",
        "PUT ${AEP.createInitial}",
        "PUT ${AEP.setLoginData}",
        "POST ${AEP.loginOrRegister}",
    )

    /** The call reading the site's copy in its client's words (issue #2007), which every live site opens there. */
    const val copyCall = "GET ${EMBED.siteCopyPath}"
}

/**
 * The user a member site's visitor gets in its client (issue #2006): a [persona] and [personaSuffix], the user
 * [userLabels] they carry, and one [role] beside the persona's own, such as a deployment's `member` or `lead`. Never
 * more than an ordinary user: the persona must be one whose roles go no higher than `user`, and the role may not be a
 * level above it, `editor`, or `allClients` ([MemberSites.checkBoot]).
 */
class SiteMember(
    val persona: String = PERSONA.member,
    val personaSuffix: String = "",
    val userLabels: List<String> = emptyList(),
    val role: String? = null,
)

/** Who signs in through a member site (issue #2145): [SiteDef.signIn]. */
@Suppress("EnumEntryName")
enum class SiteSignIn {
    /** Anyone: a visitor registers through the site, or signs in, and joins its client either way, as [SiteDef.member] says. */
    anyone,

    /**
     * The people who already have a user in the site's client, which an administrator made: each signs in as that user,
     * whatever its persona, roles, and labels, none of which the site changes. Nobody registers through the site, and it
     * makes no user, so a person with none there is refused.
     */
    existingUsers,

    /** Nobody (issue #2094): its pages only show things. */
    nobody,
}

/**
 * A member site (issue #2006): a face of the application for one client's members, simpler than the web application, in
 * the business's own words, and usually part of the business's own website. A component declares it
 * (`ComponentDefinition.sites`), and a deployment makes it live by naming it in `KDR_SITES`.
 *
 * **A site is declared apart from where its pages are served.** Its pages may be on the business's own web server,
 * behind an edge, or, with [pages], served by the node under its content root (`/cp`, [MemberSites.pagesSites]): that is
 * for local development and small deployments. Wherever they are, a page names its site when its visitor registers or signs in, and the
 * visitor joins [client] as [member] describes, unless the site is only for those who already have a user there
 * ([signIn]). A page cannot name a client, only a live site, so a client takes visitors who register themselves only
 * by a site that names it.
 */
class SiteDef(
    /** The site's name, which a page names it by: one word ([SITE.namePattern]), unique among the declared sites. */
    val name: String,
    /** The client the site's visitors join, or already have a user in ([signIn]). Not `public`, `hub`, or a sandbox. */
    val client: String,
    /** What the site is for, for the boot's log and the operator. */
    val description: String,
    /**
     * The user a visitor gets in [client], or null for a plain member. Only for a site open to [SiteSignIn.anyone], since no
     * other makes a user.
     */
    val member: SiteMember? = null,
    /**
     * The calls the site's pages make, beyond registering and signing in ([SITE.registerCalls], [SITE.signInCalls]), that a
     * node behind the env gate passes to them, as `<METHOD> <path>` under the API root: `GET /gedra/<client>/workflow/view`,
     * say.
     */
    val publicCalls: List<String> = emptyList(),
    /**
     * What the node serves at the site's address under its content root (`/cp`) while this site is live, or null for a
     * site whose pages are served elsewhere. It is offered every request under that address, with the address stripped from
     * its path (`RequestHandler.appPath`), so it need not know which the deployment gave it ([MemberSites.pagesSites]).
     */
    val pages: ContentServer? = null,
    /**
     * The page of the site's own shown to a visitor signed in to another client in place of each of its pages (issue
     * #2023), by its path under the site's address: `/elsewhere.html`. It is served at the address the visitor asked for,
     * so a site that names one is best kept to one folder, where its relative links work from every page. Null for the
     * default placeholder ([SitePlaceholder]), in the words of the site's client. Only for [pages] that are [SitePages].
     */
    val placeholderPage: String? = null,
    /**
     * Whether every visitor is shown the site's pages, whatever client they are signed in to (issue #2094), rather than
     * a placeholder ([SitePlaceholder]). For a site of plain public pages that read nothing per visitor, such as a
     * business's own pages and what they read through a service principal: a placeholder would only hide pages that
     * work for anyone. Registering or signing in from one of its pages still moves the visitor to [client], unless nobody
     * does either there ([signIn]), so such a page checks who is signed in itself. Only for a site with [pages], and not
     * with [placeholderPage], which it would never show.
     */
    val shownToEveryone: Boolean = false,
    /**
     * Who signs in through the site (issues #2094, #2145). What the site does not do is refused on any node, and the calls
     * for it are not opened on one behind the env gate. So a site for [SiteSignIn.existingUsers] does not let strangers make
     * users there, nor one for [SiteSignIn.nobody] have the node mail codes to an address they type. The site's copy
     * ([SITE.copyCall]) and its [publicCalls] are open all the same.
     */
    val signIn: SiteSignIn = SiteSignIn.anyone,
) {
    /** The user a visitor gets in [client]: [member], or a plain one. */
    val joinsAs: SiteMember get() = member ?: SiteMember()
}

/**
 * A site's [SiteDef.pages] that can serve one of its pages, named by its path, whatever the request asked for: what a
 * site's own placeholder page needs ([SiteDef.placeholderPage]). [StaticSitePages] is one.
 */
interface SitePages : ContentServer {
    /** Serves the page [appPath] in answer to [handler]'s request; false when the site has no such page. */
    fun servePage(cxt: KdrCxt, handler: RequestHandler, appPath: String): Boolean

    /**
     * Whether the site has a folder [name] at its top, which another site's address would hide (issue #2144,
     * [MemberSites.checkBoot]). False from pages that cannot say.
     */
    fun hasFolder(name: String): Boolean = false
}

/** A [SiteDef] with the [component] that declared it. */
class DeclaredSite(val def: SiteDef, val component: String)

/**
 * A live site whose pages the node serves, and where (issue #2144): its [root] under the content root, empty for the site
 * at the content root itself, and `/staff` for one at `/cp/staff/`.
 */
class PlacedSite(val def: SiteDef, val root: String)

/**
 * The member sites of a deployment (issue #2006): those its components declare, the live ones `KDR_SITES` names, and a
 * visitor joining a live site's client as they register or sign in.
 */
object MemberSites {
    /** Every site the loaded components declare. */
    @Suppress("UNCHECKED_CAST")
    fun declared(config: KdrInstanceConfig): List<DeclaredSite> = config.get(SITE.registryKey) as? List<DeclaredSite> ?: emptyList()

    /** The live sites, as the boot resolved them. */
    @Suppress("UNCHECKED_CAST")
    fun live(config: KdrInstanceConfig): List<DeclaredSite> = config.get(SITE.liveKey) as? List<DeclaredSite> ?: emptyList()

    /**
     * The names `KDR_SITES` gives, as written and before they are checked: for what runs before the live sites are resolved,
     * such as a component deciding whether it loads. What a component contributes is asked for after, so it may ask for the
     * [live] sites themselves, and for where a site's pages are ([pagesRootOf]).
     */
    fun liveNames(config: KdrInstanceConfig): List<String> =
        config.getEnvVar(SITE.liveEnvVar).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /**
     * The live sites whose pages the node serves, each with its address under the content root (issue #2144): the first one
     * `KDR_SITES` names that has pages is at the content root itself, and each other one is under it, by name. Empty when
     * none has any.
     */
    fun pagesSites(config: KdrInstanceConfig): List<PlacedSite> =
        live(config).filter { it.def.pages != null }.mapIndexed { i, site -> PlacedSite(site.def, if (i == 0) "" else "/${site.def.name}") }

    /**
     * The site that answers for [path], as it is under the content root (`/staff/rota.html`): the one whose address it is
     * at or under, and otherwise the one at the content root. Null when no site's pages are served.
     */
    fun pagesSiteAt(config: KdrInstanceConfig, path: String): PlacedSite? {
        val placed = pagesSites(config)
        return placed.drop(1).firstOrNull { path == it.root || path.startsWith("${it.root}/") } ?: placed.firstOrNull()
    }

    /**
     * Where under the content root the node serves the pages of the site [name] ([PlacedSite.root]), or null when it serves
     * none of it: for whatever links to the site. The live sites are resolved before a component contributes its copy and
     * UiBlocks, so those may ask.
     */
    fun pagesRootOf(config: KdrInstanceConfig, name: String): String? = pagesSites(config).firstOrNull { it.def.name == name }?.root

    /**
     * The calls a node behind the env gate passes for its live sites, as `<METHOD> <path>` under the API root, each
     * with the site that opens it: [SITE.copyCall] for every live site, [SITE.signInCalls] and [SITE.registerCalls] for each
     * that does either ([SiteDef.signIn]), and each one's [SiteDef.publicCalls]. Empty when no site is live.
     */
    fun publicCalls(config: KdrInstanceConfig): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        for (site in live(config)) {
            for (call in buildList {
                if (site.def.signIn != SiteSignIn.nobody) addAll(SITE.signInCalls)
                if (site.def.signIn == SiteSignIn.anyone) addAll(SITE.registerCalls)
                add(SITE.copyCall)
                addAll(site.def.publicCalls)
            }) {
                out.getOrPut(EnvGate.normalizeEntry(call)) { mutableListOf() }.add(site.def.name)
            }
        }
        return out
    }

    /**
     * Refuses sites the components declared badly, and resolves the live ones from `KDR_SITES` (issue #2006): a name
     * not one word or declared twice; a client that is `public`, `hub`, or a sandbox; a member whose persona is unknown
     * or above an ordinary user, or whose role is privileged, or of a site that makes none; a public call that is not
     * `<METHOD> <path>`; a live name no component declared; a placeholder page that is not a page's path, or of pages that
     * cannot serve one; a site shown to everyone that serves no pages, or also names a placeholder page; and a live site
     * whose address would hide a folder of the one at the content root (issue #2144). Called once the components'
     * declarations are collected. Whether a site's client is on the node is asked when a visitor uses it, since a demo's
     * client may be provisioned after the boot.
     */
    fun checkBoot(config: KdrInstanceConfig, declared: List<DeclaredSite>) {
        fun refuse(why: String): Nothing = throw KdrException("Member sites: $why")
        val byName = LinkedHashMap<String, DeclaredSite>()
        for (site in declared) {
            val def = site.def
            val who = "site '${def.name}' (${site.component})"
            if (!SITE.namePattern.matches(def.name)) refuse("$who: a site's name is one word, starting with a lower-case letter.")
            byName[def.name]?.let { refuse("'${def.name}' is declared by both ${it.component} and ${site.component}.") }
            byName[def.name] = site
            val client = def.client.trim()
            if (client.isEmpty() || client != def.client) refuse("$who: its client is '${def.client}', which is not a client's id.")
            if (client == CL.public || client == CL.hub || isSandboxClient(client)) {
                refuse(
                    "$who: its client is '$client'. A site's visitors join a client of the deployment's own, never " +
                        "'${CL.public}', '${CL.hub}', or a sandbox.",
                )
            }
            if (def.member != null && def.signIn != SiteSignIn.anyone) {
                refuse("$who: it says what user its visitors get, but makes none, since it signs in '${def.signIn}'.")
            }
            val member = def.joinsAs
            val persona = PERSONA.def(member.persona) ?: refuse("$who: its member's persona '${member.persona}' is not a persona.")
            if (persona.defaultRoles.any { RegistrationClient.isPrivileged(it) }) {
                refuse("$who: its member's persona '${persona.name}' is more than an ordinary user, which no visitor may make themselves.")
            }
            member.role?.let { role ->
                if (!RegistrationClient.isRoleName(role)) refuse("$who: its member's role '$role' is not a role's name.")
                if (RegistrationClient.isPrivileged(role)) refuse("$who: its member's role '$role' is one no visitor may give themselves.")
            }
            if (def.shownToEveryone && def.pages == null) {
                refuse(
                    "$who: it is shown to everyone, but serves no pages. A site whose pages are served elsewhere decides " +
                        "who sees them itself.",
                )
            }
            def.placeholderPage?.let { page ->
                if (def.shownToEveryone) {
                    refuse("$who: it is shown to everyone, so it never shows its placeholder page, '$page'. Name one or the other.")
                }
                if (def.pages !is SitePages) refuse("$who: it names a placeholder page, '$page', but serves no pages it can name one of.")
                if (!page.startsWith("/") || !page.endsWith(".html")) {
                    refuse(
                        "$who: its placeholder page is '$page', which is not a page's path under the site's address, such as " +
                            "'/elsewhere.html'.",
                    )
                }
            }
            for (call in def.publicCalls) {
                try {
                    EnvGate.normalizeEntry(call)
                } catch (e: KdrException) {
                    refuse("$who: ${e.message}")
                }
            }
        }
        val live = liveNames(config).map { name ->
            byName[name] ?: refuse(
                "'$name' (${SITE.liveEnvVar}) is not a site any loaded component declares. " +
                    "The declared sites are ${byName.keys.joinToString(", ").ifEmpty { "none" }}.",
            )
        }
        config.put(SITE.liveKey, live)
        val placed = pagesSites(config)
        val atRoot = placed.firstOrNull()
        for (site in placed.drop(1)) {
            if ((atRoot?.def?.pages as? SitePages)?.hasFolder(site.def.name) == true) {
                refuse(
                    "'${site.def.name}' would be served at '${site.root}/' under the content root, which hides the folder of " +
                        "that name in the pages of '${atRoot.def.name}', the site served at the content root. Rename one of " +
                        "them, or name '${site.def.name}' first in ${SITE.liveEnvVar}.",
                )
            }
        }
    }

    /**
     * The live site [name] names, for a person signing in through it: as [forVisitor], and refused too when nobody does
     * ([SiteDef.signIn], issue #2094).
     */
    fun toSignIn(cxt: KdrCxt, name: String): SiteDef {
        if (liveNamed(cxt, name).signIn == SiteSignIn.nobody) {
            throw KdrException.mkInput("Nobody registers or signs in through the site '$name'.")
        }
        return forVisitor(cxt, name)
    }

    /**
     * The live site [name] names, for a visitor registering through it, or by the one call that registers or signs in (issue
     * #2120): as [toSignIn], and refused too when only its client's existing users sign in through it (issue #2145).
     */
    fun toRegister(cxt: KdrCxt, name: String): SiteDef {
        val site = toSignIn(cxt, name)
        if (site.signIn != SiteSignIn.anyone) {
            throw KdrException.mkInput("Nobody registers through the site '$name': it is for people who already have an account there.")
        }
        return site
    }

    private fun liveNamed(cxt: KdrCxt, name: String): SiteDef =
        live(cxt.instanceConfig).firstOrNull { it.def.name == name }?.def
            ?: throw KdrException.mkInput("'$name' is not a site of this deployment.")

    /**
     * The live site [name] names, for a visitor to one of its pages, with its client on this node: refused when no live
     * site has that name, or its client is not here.
     */
    fun forVisitor(cxt: KdrCxt, name: String): SiteDef {
        val site = liveNamed(cxt, name)
        if (ClientService.get(cxt).present(site.client) == null) {
            throw KdrException("The site '$name' is for '${site.client}', which is not on this node.", code = EXC.notFound)
        }
        return site
    }

    /** The roles a member of [site] holds: its persona's, and its role beside them. */
    fun rolesOf(site: SiteDef): List<String> {
        val member = site.joinsAs
        val persona = PERSONA.def(member.persona) ?: throw KdrException("Site '${site.name}' names no persona.")
        return (persona.defaultRoles + listOfNotNull(member.role)).distinct()
    }

    /**
     * The person [identity]'s user in [site]'s client, found or made (issue #2006): what registering or signing in
     * through the site signs them in as. [joinedFrom] is the user they signed in as, whose name a new user takes.
     *
     * - **A user one of the client's administrators disabled stays so**, and the sign-in is refused: joining again
     *   must not undo an administrator's decision.
     * - **A shared demo's disclosure.** A client declaring join roles is a shared demo, where other visitors see what
     *   you do, so the first time the person joins it they must have [acknowledged] that, as the web app's Join page
     *   asks. Their user there is then stamped with the join role it matches, as a joined visitor's is.
     *
     * Through a site for its client's existing users ([SiteSignIn.existingUsers]), it is the user they already have there,
     * untouched ([existingUserFor]).
     */
    fun memberFor(cxt: KdrCxt, site: SiteDef, identity: AuthIdentityRow, acknowledged: Boolean, joinedFrom: AuthUserRow?): AuthUserRow {
        if (site.signIn == SiteSignIn.existingUsers) return existingUserFor(cxt, site, identity, named = joinedFrom)
        val users = UserService.get(cxt)
        val member = site.joinsAs
        val mine = users.usersOfIdentity(cxt, identity.identityId)
        val key: (AuthUserRow) -> Boolean = {
            it.client == site.client && it.persona == member.persona && it.personaSuffix == member.personaSuffix && !it.isDeleted
        }
        val clientName = clientName(cxt, site)
        if (mine.any { key(it) && !it.enabled }) throw disabledIn(clientName)
        val joinRoles = ClientService.get(cxt).present(site.client)?.joinRoles.orEmpty()
        if (joinRoles.isNotEmpty() && !acknowledged && mine.none { it.client == site.client && !it.isDeleted }) {
            throw KdrException.mkInput(
                "Joining $clientName needs the acknowledgment that it is a shared demo space, where other visitors see what you do.",
            )
        }
        val row = try {
            users.claimUser(cxt, identity, site.client, member.persona, member.personaSuffix, rolesOf(site))
        } catch (e: Exception) {
            // Two sign-ins at once both find no user and both make one: the second loses on the user's key, and finds the first's.
            users.usersOfIdentity(cxt, identity.identityId).firstOrNull { key(it) && it.enabled } ?: throw e
        }
        val missing = member.userLabels.filterNot { it in row.labels }
        // A shared demo's visitor is stamped with the join role the site's member is (issue #1668), as one who joined is.
        val joinRole = joinRoles.firstOrNull { it.persona == member.persona && it.personaSuffix == member.personaSuffix }
        val joinedAs = joinRole?.name
        val stamp = joinedAs != null && row.joinedAs != joinedAs
        // The person's name, from the user they signed in as, for a user that has none: a joined user is the same person,
        // shown as this join role shows them (issue #2125) and not as the last one they acted as did.
        val name = if (row.name.isNullOrBlank() && joinedFrom != null && joinedFrom.userId != row.userId) {
            joinedName(ClientJoin.ownNameOfPerson(cxt, joinedFrom), joinRole?.nameSuffix.orEmpty())
        } else {
            null
        }
        if (missing.isNotEmpty() || stamp || name != null) {
            row.labels += missing
            if (stamp) row.joinedAs = joinedAs
            if (name != null) row.name = name
            users.updateUser(cxt.mkSubContext("memberSite", site.client), row)
        }
        return row
    }

    /**
     * The user the person [identity] already has in [site]'s client (issue #2145), for a site that signs in nobody else: the
     * one their login id [named] when it is there, else the one a sign-in lands on among those they have there
     * ([UserService.signsInAsIn]). One nobody has claimed is theirs by this, as by any sign-in with a code. Refused when they
     * have none, or only disabled ones; they have proven the address by now, so it tells nobody else who is a member.
     */
    private fun existingUserFor(cxt: KdrCxt, site: SiteDef, identity: AuthIdentityRow, named: AuthUserRow?): AuthUserRow {
        if (named != null && named.client == site.client && named.enabled) return named
        val users = UserService.get(cxt)
        users.signsInAsIn(cxt, identity, site.client)?.let { return it }
        val clientName = clientName(cxt, site)
        // What is there, and not enabled, was disabled; a permanently deleted one is not theirs any more.
        val disabled = users.usersOfIdentity(cxt, identity.identityId).any { it.client == site.client && !it.isDeleted }
        if (disabled) throw disabledIn(clientName)
        throw KdrException.mkInput(
            "You have no account in $clientName, so you are not signed in. One of its administrators can make you one.",
        )
    }

    /** The name of [site]'s client, for a refusal. */
    private fun clientName(cxt: KdrCxt, site: SiteDef): String =
        ClientService.get(cxt).present(site.client)?.name?.ifEmpty { null } ?: site.client

    private fun disabledIn(clientName: String): KdrException =
        KdrException.mkInput("Your user in $clientName was disabled by one of its administrators, so it is not signed in.")
}
