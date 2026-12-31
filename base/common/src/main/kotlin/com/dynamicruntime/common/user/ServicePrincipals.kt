package com.dynamicruntime.common.user

import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.KdrEndpoint
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.GedraConfigOrigin
import com.dynamicruntime.common.gedra.isSandboxClient
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.http.request.SECT
import com.dynamicruntime.common.http.request.SectionAccess
import com.dynamicruntime.common.http.request.sectionOf
import com.dynamicruntime.common.logging.LogStartup
import com.dynamicruntime.common.startup.ServiceInitializer
import com.dynamicruntime.common.startup.hasClientCopy
import java.util.concurrent.ConcurrentHashMap

/** Constants for service principals (issue #2033). */
@Suppress("ConstPropertyName")
object SVCP {
    /** Instance-config key holding every [DeclaredPrincipal] the loaded components declare, as the boot collected them. */
    const val registryKey = "servicePrincipals.declared"

    /**
     * The domain every principal's address is on. `.invalid` is reserved by RFC 2606 and never resolves, so no mail is
     * ever delivered to one, as for a guest's (`guest.invalid`) and a deleted user's: nobody can register at a
     * principal's address, or be sent a code to sign in with it.
     */
    const val domain = "principal.invalid"

    /** What a principal's name, as declared, may look like: lower-case letters, digits, and hyphens, starting with a letter. */
    val namePattern = Regex("[a-z][a-z0-9-]{0,39}")

    /** The key id a principal's requests go by in refusals and on their context: `principal:<name>`. */
    const val keyIdPrefix = "principal:"

    /**
     * The roles a principal acts with, whatever its row says: a user who is an editor, so it reads every form and user
     * of its client as an editor does and administers nothing. Its row is given these at boot, and put back to them at
     * the next boot if an administrator changed them.
     */
    val roles: Set<String> = setOf(ROLE.user, ROLE.editor)
}

/**
 * A **service principal** (issue #2033): a user an anonymous endpoint acts as, declared by name in the code that defines
 * its [client] (`ComponentDefinition.servicePrincipals`). An endpoint that names it with `actsAs` answers as this user,
 * whoever calls, so everything below the endpoint -- the read scope turned into SQL, the gates on fields, a workflow hook
 * -- has someone to ask about.
 *
 * - **It cannot sign in.** Its address is made from its [name] on [SVCP.domain], which receives no mail, so it can never
 *   register, be sent a code, or be signed in to with a password nobody can set.
 * - **It reads as an editor does** ([SVCP.roles]): every form and user of its client, since what it reads is not its
 *   own. The endpoint's filter, fixed in its code, is what narrows that.
 * - **It reads forms and writes none.** It is bound as a read-only API key is, so it makes GET requests and nothing else,
 *   and a handler running under it may not create, change, or delete a form ([ServicePrincipals.refuseWrite]). Other
 *   writes -- configuration, users, files -- are not guarded, so a handler acting as a principal should only read.
 */
class ServicePrincipalDef(
    /** The principal's name ([SVCP.namePattern]), unique among the declared principals, which `actsAs` names it by. */
    val name: String,
    /** The client it is a user of: one defined in code, not `public`, `hub`, or a sandbox. */
    val client: String,
    /** What it is for, for the boot's log and whoever reads the declaration. */
    val description: String,
)

/** A [ServicePrincipalDef] with the [component] that declared it. */
class DeclaredPrincipal(val def: ServicePrincipalDef, val component: String)

/**
 * Who really called an endpoint that acts as a service principal (issue #2033), kept beside the principal the request
 * acts as: for the request log, and for anything that limits a caller's rate. [callerAuthId] is the caller's user, or
 * null for an anonymous one, and [callerKey] the API key they sent, if any.
 */
class ActsAsCall(val principal: String, val callerAuthId: String?, val callerKey: ApiKeyAccess?) {
    /** How the request log names the two: `as principal 'svc-videos' for user 12`, or `for anonymous`. */
    fun logText(): String {
        val caller = when {
            callerKey != null -> "key ${callerKey.keyId} (user $callerAuthId)"
            callerAuthId != null -> "user $callerAuthId"
            else -> "anonymous"
        }
        return "as principal '$principal' for $caller"
    }
}

/** The address of the principal named [name] (issue #2033): `<name>@principal.invalid`. */
fun principalAddressOf(name: String): String = "$name@${SVCP.domain}"

/** Whether [address] is a service principal's (issue #2033): on [SVCP.domain]. */
fun isPrincipalAddress(address: String): Boolean = address.lowercase().endsWith("@${SVCP.domain}")

/**
 * Service principals (issue #2033): the ones the loaded components declare, checked at boot against the clients and the
 * endpoints naming them, their user rows made, and a principal bound to a request whose endpoint acts as it.
 *
 * Themes: #APIKR, #ENVAT, #SVCPR.
 */
object ServicePrincipals {
    /** Every principal the loaded components declare. */
    @Suppress("UNCHECKED_CAST")
    fun declared(config: KdrInstanceConfig): List<DeclaredPrincipal> =
        config.get(SVCP.registryKey) as? List<DeclaredPrincipal> ?: emptyList()

    /**
     * Refuses principals the components declared badly, with nothing but the declarations to go on: a name that is not
     * one ([SVCP.namePattern]), or declared twice; a client that is not a client's id, or is `public`, `hub`, or a
     * sandbox. Called once the components' declarations are collected.
     */
    fun checkDeclared(declared: List<DeclaredPrincipal>) {
        fun refuse(why: String): Nothing = throw KdrException("Service principals: $why")
        val byName = HashMap<String, DeclaredPrincipal>()
        for (principal in declared) {
            val def = principal.def
            val who = "principal '${def.name}' (${principal.component})"
            if (!SVCP.namePattern.matches(def.name)) {
                refuse("$who: a principal's name is up to 40 lower-case letters, digits, and hyphens, starting with a letter.")
            }
            byName[def.name]?.let { refuse("'${def.name}' is declared by both ${it.component} and ${principal.component}.") }
            byName[def.name] = principal
            val client = def.client
            if (client.isBlank() || client != client.trim()) refuse("$who: its client is '$client', which is not a client's id.")
            if (client == CL.public || client == CL.hub || isSandboxClient(client)) {
                refuse("$who: its client is '$client'. A principal is a user of a client of the deployment's own, never " +
                    "'${CL.public}', '${CL.hub}', or a sandbox.")
            }
        }
    }

    /**
     * Refuses what the [principals] make wrong once the clients and the [endpoints] are known: a principal in a client not
     * defined in code, whose definition could then come and go with stored configuration; and an endpoint whose `actsAs`
     * names no declared principal, is not a GET (a principal only reads), gets a copy per client (a principal is of one
     * client; every endpoint of the gedra section does), or is in a section whose rules the principal does not meet, where
     * it could never answer. And an endpoint in the [SECT.svcp] section that acts as no principal (issue #2080), since what
     * a public website reads must answer everyone the same.
     */
    fun checkBoot(cxt: KdrCxt, principals: List<DeclaredPrincipal>, endpoints: Collection<KdrEndpoint>) {
        fun refuse(why: String): Nothing = throw KdrException("Service principals: $why")
        val declared = principals.associateBy { it.def.name }
        val clients = ClientService.getOrNull(cxt)
        for (principal in declared.values) {
            val def = principal.def
            if (clients != null && clients.originOf(def.client) != GedraConfigOrigin.source) {
                refuse("principal '${def.name}' (${principal.component}): its client '${def.client}' is not one defined in " +
                    "code. A principal's client must be, so that what it reads cannot be redefined by stored configuration.")
            }
        }
        for (endpoint in endpoints) {
            val where = "${endpoint.method} ${endpoint.path}"
            if (endpoint.actsAs == null && sectionOf(endpoint.path) == SECT.svcp) {
                refuse("'$where' is in the '${SECT.svcp}' section, what a public website reads, and acts as no principal. " +
                    "Every endpoint there names one with actsAs, so it answers anyone the same.")
            }
            val name = endpoint.actsAs ?: continue
            if (name !in declared) {
                refuse("'$where' acts as '$name', which no loaded component declares. The declared principals are " +
                    "${declared.keys.sorted().joinToString(", ").ifEmpty { "none" }}.")
            }
            if (endpoint.method != HttpMethod.GET) refuse("'$where' acts as '$name' and is not a GET. A principal only reads.")
            // Refused on the shared endpoint, by the rule that copies it, so the message names what the author wrote: every
            // endpoint of the gedra section, and a client-shaped one, gets a copy per client, and the copies keep actsAs.
            if (endpoint.client != null || hasClientCopy(endpoint)) {
                refuse("'$where' acts as '$name' and gets a copy per client, as every endpoint of the gedra section does. A " +
                    "principal is of one client: put the endpoint in a section of its own.")
            }
            val rules = SectionAccess.rules[sectionOf(endpoint.path)]
            if (rules != null && !rules.admits(SVCP.roles)) {
                refuse("'$where' acts as '$name', in the '${rules.section}' section, whose rules a principal does not meet: " +
                    "it would refuse every caller.")
            }
        }
    }

    /**
     * Binds the principal [name] to [cxt] for the rest of the request (issue #2033), in place of whoever called, who is
     * kept beside it ([KdrCxt.actsAsCall]). Called by the dispatcher for an endpoint whose `actsAs` names it.
     *
     * The principal's row is read afresh and refused (403) when gone, disabled, moved to another client, at an address
     * that is not a principal's, or holding other roles than a principal's; and when its node is not carrying its client.
     * Its profile is its row's, and it is recorded on [cxt] as a read-only key with no row, so every refusal a read-only
     * key gets applies to it. It is never env-authed, so it answers the same to every caller: the env gate has already
     * passed the request, and nothing after it widens what the principal may do because of who called. Nor is a session
     * renewed for the caller, since the request's key is the principal's.
     */
    fun bind(cxt: KdrCxt, name: String) {
        val service = ServicePrincipalService.getOrNull(cxt)
        val def = service?.def(name)?.def ?: throw unavailable(name)
        val users = UserService.getOrNull(cxt) ?: throw unavailable(name)
        val row = service.userIdOf(cxt, name)?.let { users.queryByUserId(cxt, it) }
        // Its roles too, which its boot gives it: one an administrator changed since would be read back by the section
        // gate's refresh, and the principal would act with them.
        if (row == null || row.isDeleted || !row.enabled || row.client != def.client || !isPrincipalAddress(row.primaryId) ||
            row.roles.toSet() != SVCP.roles
        ) {
            throw unavailable(name)
        }
        if (ClientService.getOrNull(cxt)?.isPresent(def.client) == false) throw unavailable(name)
        val caller = cxt.userProfile
        cxt.actsAsCall = ActsAsCall(name, caller.authId.takeIf { caller.isLoggedIn }, cxt.apiKey)
        cxt.envAuthEmail = null
        cxt.envAuthSuppressed = false
        cxt.envAuthDebug = false
        cxt.restoredSession = null
        // The limit was on whoever called; the principal's roles are fixed in the code.
        cxt.asOrdinaryUser = false
        cxt.bindToUserProfile(row.toUserProfile().copy(roles = SVCP.roles))
        cxt.apiKey = ApiKeyAccess(SVCP.keyIdPrefix + name, AKEY.read, servicePrincipal = name)
    }

    private fun unavailable(name: String) =
        KdrException("The service principal '$name' this endpoint acts as is not available here.", code = EXC.notAuthorized)

    /**
     * Refuses (403) [action] -- "create a form", say -- when [cxt] acts as a service principal (issue #2033), which writes
     * no form. Asked where a form is created, changed, imported, deleted, or has its state changed, so a handler or a
     * workflow hook running under a principal has a reader's rights over forms. Other writes are not asked about.
     */
    fun refuseWrite(cxt: KdrCxt, action: String) {
        val principal = cxt.apiKey?.servicePrincipal ?: return
        throw KdrException("The service principal '$principal' reads forms only; it may not $action.", code = EXC.notAuthorized)
    }
}

/**
 * Checks the declared service principals against the clients and the endpoints at boot, and makes each one's user row as
 * the node starts serving (issue #2033).
 *
 * A row is found by the principal's address and client. One that is missing is made, with the principal's roles; one an
 * administrator disabled is left so, and its endpoints refuse until it is enabled again, since each request reads the row
 * afresh; one whose roles were changed is given the principal's back. A principal whose client is not on this node at
 * boot is skipped, and found or made by the first request for it once the client is here ([userIdOf]).
 *
 * Theme: #SVCPR.
 */
class ServicePrincipalService : ServiceInitializer {
    override val serviceName: String = ServicePrincipalService.serviceName

    private var byName: Map<String, DeclaredPrincipal> = emptyMap()

    /** Each principal's user id, by name, once its row is found or made. */
    private val userIds = ConcurrentHashMap<String, Long>()

    @Volatile
    private var initialized = false

    @Volatile
    private var ready = false

    /** The principal declared as [name], or null when none is. */
    fun def(name: String): DeclaredPrincipal? = byName[name]

    /**
     * The user id of the principal [name]'s row, found or made on first need: at boot, or by the first request for it when
     * its client was not on this node then. Null when [name] is declared by nobody, there are no users here, or its client
     * is still not here.
     */
    fun userIdOf(cxt: KdrCxt, name: String): Long? {
        userIds[name]?.let { return it }
        val def = byName[name]?.def ?: return null
        val users = UserService.getOrNull(cxt) ?: return null
        if (ClientService.getOrNull(cxt)?.isPresent(def.client) == false) return null
        // Made as the system, not as whoever's request found it missing.
        val made = ensureRow(KdrCxt("servicePrincipal", cxt.instanceConfig, cxt), users, def)
        userIds[name] = made
        return made
    }

    override fun checkInit(cxt: KdrCxt) {
        if (initialized) return
        initialized = true
        byName = ServicePrincipals.declared(cxt.instanceConfig).associateBy { it.def.name }
        ServicePrincipals.checkBoot(cxt, byName.values.toList(), cxt.getGlobalSchema().endpoints.values)
    }

    override fun checkReady(cxt: KdrCxt) {
        if (ready) return
        ready = true
        val users = UserService.getOrNull(cxt) ?: return
        val clients = ClientService.getOrNull(cxt)
        for (principal in byName.values) {
            val def = principal.def
            if (clients?.isPresent(def.client) == false) {
                LogStartup.info(cxt) { "Service principal '${def.name}': its client '${def.client}' is not on this node." }
                continue
            }
            userIds[def.name] = ensureRow(cxt, users, def)
        }
    }

    /** The principal [def]'s user id, its row found or made, disabled or not. */
    private fun ensureRow(cxt: KdrCxt, users: UserService, def: ServicePrincipalDef): Long {
        val address = principalAddressOf(def.name)
        fun existing(): AuthUserRow? = users.queryIdentityByAddress(cxt, address)?.let { identity ->
            users.usersOfIdentity(cxt, identity.identityId)
                .firstOrNull { it.client == def.client && it.persona == PERSONA.editor && it.personaSuffix.isEmpty() }
        }
        val found = existing() ?: try {
            users.provisionUser(
                cxt, address, def.client, SVCP.roles.toList(), createdAt = cxt.now(), persona = PERSONA.editor, registered = true,
            )
            LogAuth.info(cxt) { "Service principal '${def.name}': made its user in '${def.client}'." }
            existing()
        } catch (e: KdrException) {
            // Another node made it first.
            existing() ?: throw e
        } ?: throw KdrException("Service principal '${def.name}': its user in '${def.client}' could not be made.")
        if (!found.enabled) {
            LogAuth.warn(cxt) { "Service principal '${def.name}' is disabled; the endpoints acting as it refuse until it is enabled." }
            return found.userId
        }
        if (found.roles.toSet() != SVCP.roles) {
            found.roles = SVCP.roles.toList()
            try {
                users.updateUser(cxt, found, isEdit = false)
                LogAuth.info(cxt) { "Service principal '${def.name}': its roles were changed, and are put back to ${SVCP.roles}." }
            } catch (e: KdrException) {
                // Another node starting at once may have put them back first; if not, its endpoints refuse until a restart.
                LogAuth.warn(cxt) { "Service principal '${def.name}': could not put its roles back: ${e.message}" }
            }
        }
        return found.userId
    }

    @Suppress("ConstPropertyName")
    companion object {
        const val serviceName = "ServicePrincipalService"

        fun getOrNull(cxt: KdrCxt): ServicePrincipalService? = cxt.instanceConfig.get(serviceName) as? ServicePrincipalService
    }
}
