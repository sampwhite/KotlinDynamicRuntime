package com.dynamicruntime.common.context

import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.logging.RequestLogCapture
import com.dynamicruntime.common.user.ActsAsCall
import com.dynamicruntime.common.user.ApiKeyAccess
import com.dynamicruntime.common.user.UserAuthCookie
import com.dynamicruntime.common.util.splitComma
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The universal context object for the runtime. It is passed down a call stack
 * as an explicit alternative to scoped / thread-local variables: from it, you can
 * reach the application configuration, the acting user, the bound owner
 * ([client] / [org] / [userId]), the schema store, and free-form association maps for
 * handing extra information to implementers further down the stack.
 *
 * Every context is named and carries a parent context path (the chain of parent
 * logging ids), which is used in logging and debugging. A context is never handed
 * directly to another thread; instead a sub context is created with
 * [mkSubContext], which clones the propagated data ([locals]) so the two threads
 * cannot pollute each other.
 *
 * Inspired by `DnCxt` from the prior-art dynamicruntime project, modernized to
 * Kotlin. Notably, the old `shard` concept is intentionally not carried over, and
 * instance config / user profile / schema store are placeholder stubs for now.
 */
@Suppress("CollectionConcatenationToBuildCollection")
class KdrCxt(
    /** Short name for this context, used as the prefix of its logging id. */
    cxtName: String,
    instanceConfig: KdrInstanceConfig? = null,
    parentCxt: KdrCxt? = null,
    /** The current acting user for this context. May be reassigned. */
    var userProfile: UserProfile = UserProfile.systemUser(),
    /**
     * The client that *owns* the data this context is operating on. Defaults to the acting user's
     * client. This is distinct from [userProfile], which is who is *acting*: [client]/[userId] answer "who
     * owns the row?" (consulted by the client/user table features), while [userProfile] answers "who is
     * acting on the row?" (consulted to stamp `createdBy`/`updatedBy`). It can be pointed at a different
     * client -- for admins editing across clients, or background jobs with cross-client scope --
     * by creating a sub context with [mkSubContext] and supplying the alternate client, via
     * [bindToUserProfile], or by direct assignment when a request decides it is operating on another owner's
     * data.
     */
    var client: String = userProfile.client,
    /**
     * The numeric id of the user that *owns* the data this context is operating on (companion to [client];
     * see that field for the owner-vs-actor distinction). Defaults to the acting user's
     * [UserProfile.userId] and can likewise be reassigned when operating on another user's data.
     */
    var userId: Long = userProfile.userId,
) : KdrCxtBase {
    /**
     * The organization *within* [client] that owns the data this context is operating on, or null when the
     * data belongs to the client as a whole (issue #225). Completes the owner axis alongside
     * [client]/[userId], and defaults to the acting user's primary organization -- which is what lets a write
     * stamp the column without a lookup (see `SqlTopicUtil.prepForStdExecute`).
     *
     * Null is the ordinary case, not a missing value: organizations are a per-client choice and most clients
     * make none. It is a `var` for the same reason [client] is, and it is **reset rather than inherited when
     * a sub context binds to a different client** ([mkSubContext]) -- an organization name means nothing
     * outside the client it belongs to, so carrying one across would silently narrow the wrong client's rows.
     */
    var org: String? = userProfile.org
    /** Configuration of the running instance/application. */
    val instanceConfig: KdrInstanceConfig = instanceConfig ?: KdrInstanceConfig.codeTest()

    /** Logging ids inherited from parent contexts, oldest first. */
    val parentLoggingIds: List<String> =
        if (parentCxt == null) emptyList() else parentCxt.parentLoggingIds + parentCxt.loggingId

    /** Unique-ish id identifying this context in logging and debug output. */
    val loggingId: String = cxtName + this.instanceConfig.nextLoggingId()

    /**
     * Objects attached to this context only and NOT propagated to sub contexts.
     * Plays the role usually played by thread-local storage, but travels with the
     * context. (e.g., SQL transaction sessions belong here.)
     */
    val session: MutableMap<String, Any?> = mutableMapOf()

    /**
     * Objects attached to this context and carried down to sub contexts. Assumed
     * to be accessed by a single thread; [mkSubContext] clones this map so a
     * worker thread gets its own copy. The interior values are assumed to be
     * immutable or thread-safe (the clone is shallow). A typical use is caching the
     * results of data gathering and computation.
     */
    val locals: MutableMap<String, Any?> = mutableMapOf()

    /**
     * A per-context delta on top of the instance clock (issue #160): `now() = instanceNow() + this`. Retained
     * from the original time-travel hook but idle in practice today (instance-scoped travel is what tests use);
     * it is the seam a future client-scoped clock would layer on.
     */
    var nowTimeOffsetInSeconds: Int = 0

    /** When this context was created. */
    val creationDate: Instant = Clock.System.now()

    /** Nano time at creation; used to time requests. */
    val nanoTime: Long = System.nanoTime()

    /**
     * Originating IP address, set only when relevant to processing the request.
     * Useful for per-address aggregation/limiting and for logging.
     */
    var forwardedFor: String? = null

    /**
     * The address the connection came from, as the server reports it: what a per-address limit counts when no proxy
     * named the caller ([forwardedFor] absent), so callers reaching the node directly are not all one address (issue
     * #1993). Set beside [forwardedFor] for a request.
     */
    var peerAddress: String? = null

    /**
     * Optional debug tag(s) for this request: a validated, comma-separated list of variable names supplied
     * via the off-contract `_debug` request key -- a query/body param, or the `X-Kdr-Debug` header the app-bar
     * box rides on every request (issue #517), which the param overrides when both are present. When set it is
     * prefixed onto every log message and can gate diagnostic behavior (e.g., the sample endpoint's
     * `explainInput`). Carried down to sub contexts.
     *
     * Test membership with [hasDebug], never `debug.contains(...)`: the latter is a substring match, so a check
     * for `foo` would fire on `_debug=foobar`.
     */
    var debug: String? = null

    /**
     * Where this request's log lines are kept, as well as logged, when it is capturing them (issue #1173): set by the
     * dispatcher for `_debug=captureLogs`, once the caller is known to be permitted it, or for the in-process test
     * client. Shared with sub contexts, so work done on the request's behalf is kept too; a background job is not
     * part of the request and has none.
     */
    override var logCapture: RequestLogCapture? = null

    /**
     * The request's timer (issue #1990), when it is being timed: set by the dispatcher for `_debug=timing`, once the
     * caller is known to be permitted it, or by a test or a harness ([startTimer]). Shared with sub contexts, as
     * [logCapture] is, so the work done on the request's behalf is timed with it.
     *
     * Handed only to the thread that started it: a timer's spans are a stack, so another thread's would close the
     * request's. Work handed to another thread goes untimed.
     *
     * A context with no timer of its own answers the one timing the test that runs on this thread, when the build asked
     * for tests to be timed ([TestTiming], issue #2002), so a test's direct calls are timed as its requests are.
     */
    override val timer: KdrTimer? get() = timerOf?.takeIf { timerThread === Thread.currentThread() } ?: TestTiming.current()
    private var timerOf: KdrTimer? = null
    private var timerThread: Thread? = null

    /**
     * Starts timing this context's work on this thread, with a new timer, and returns it. The time since the context was
     * made is counted in its total, and recorded as its first span, [beforeTimingSpan].
     */
    fun startTimer(): KdrTimer {
        val prior = System.nanoTime() - nanoTime
        return KdrTimer(prior).also {
            it.record(beforeTimingSpan, prior)
            shareTimer(it, Thread.currentThread())
        }
    }

    private fun shareTimer(timer: KdrTimer?, thread: Thread?) {
        timerOf = timer
        timerThread = thread
    }

    /**
     * The view of a page the request asks for (issue #972) -- `DSV.design` for Design View -- from the off-contract
     * `_view` request key or its `X-Kdr-View` header; null for the ordinary view. **A request, not a grant**: it is
     * honored only for a caller entitled to it, which `DesignView.isOn` decides. Carried down to sub contexts.
     */
    var view: String? = null

    /**
     * The client-supplied application id for this request (issue #105): the app plus its locale suffix, used
     * to select content. Null off a request or when the client sent none. Carried down to sub contexts.
     */
    var appId: String? = null

    /**
     * The client-supplied trace id for this request (issue #105): the frontend mints one per call, and it is
     * stamped onto every log line for the request (see [cxtPath]/[logInfo]) so a call can be followed from the
     * browser to the server. Null when the client sent none -- then [loggingId] alone identifies the request.
     * Carried down to sub contexts.
     */
    var traceId: String? = null

    /**
     * The address of the person who got through an authenticating **edge** server, when this request arrived
     * through one and this node trusts it to say so (issue #348). Null otherwise -- including on every node
     * that is not behind an edge.
     *
     * A property of the **channel**, not of the user: it says how the request arrived, not who is acting.
     * Those are independent, and all four combinations happen -- the common one being an env-authed channel
     * carrying an ordinarily logged-in user, since env auth never dictates a login. That is precisely why this
     * lives here beside [forwardedFor] and [traceId] rather than becoming a role on [userProfile].
     *
     * **This stays the truth even when the session has suppressed its env auth** (issue #360). Suppression is
     * a display choice, not a cloak -- the person is still that person, and the log line must still say so, or
     * "act as if not env-authed" becomes a way to act unattributed. Ask [isEnvAuthEffective] when deciding
     * what a caller may see or do; read this when recording who they are.
     *
     * Set from `EnvAuthRules.resolve`; never read the header directly. Carried down to sub contexts.
     */
    var envAuthEmail: String? = null

    /**
     * Whether this session has asked to be treated as **not** env-authed (issue #360), through the app-level
     * suppress endpoint. Independent of [envAuthEmail], which keeps the truth for the log.
     */
    var envAuthSuppressed: Boolean = false

    /**
     * Whether this session has turned on **debug behaviors** (issue #517) through the app-level env control --
     * the debug pages, on-screen error detail, and the diagnostic `_debug` tags, on any deployment. Gated by
     * [isEnvDebug] on env auth being effective, so this flag alone confers nothing. Set from
     * `EnvAuthRules.resolve`.
     */
    var envAuthDebug: Boolean = false

    /**
     * Whether the request is *acting* env-authed: an edge vouched for it and the session has not suppressed
     * it. **The question anything gating behavior or display should ask** -- reading [envAuthEmail] directly
     * for that purpose would silently ignore a suppression.
     *
     * Theme: #ENVAT.
     */
    val isEnvAuthEffective: Boolean get() = envAuthEmail != null && !envAuthSuppressed

    /**
     * Whether **debug behaviors** are in effect for this request (issue #517): env auth is effective *and* the
     * session opted into debug. The single predicate the debug pages, error-detail, and diagnostic-tag fences
     * ask, so a debug cookie without env auth -- the "not allowed unless env-authed" rule -- grants nothing.
     */
    val isEnvDebug: Boolean get() = isEnvAuthEffective && envAuthDebug

    /**
     * Whether the request reached this node **directly** (issue #1255): through no proxy, from where
     * `KDR_DIRECT_ACCESS` allows -- this machine, by default. Set by the dispatcher from `DirectAccess.isDirect`.
     * A fact about the channel, independent of env auth, which is about a person; and never a role: what it admits
     * is declared per section (`SectionRules.directReads`).
     */
    var isDirect: Boolean = false

    /**
     * Whether the caller acts as no more than an ordinary user for this request, whatever roles its user holds: set by the
     * env gate for a member site's own calls made without env access (`EnvGate.check`), and kept to wherever the roles
     * are read again (`refreshActingRoles`). Travels to sub contexts, as the channel's other facts do.
     */
    var asOrdinaryUser: Boolean = false

    /**
     * The session cookie this request's caller was restored from (issue #1372), or null when none was honored. Set
     * by the session extractor, and read when the response is written (`RequestService.checkAddAuthCookies`): to
     * renew the session past half its lifetime, and to keep its original sign-in when a handler moves it to another
     * of the person's users ([KdrRequest.sessionChange]).
     */
    var restoredSession: UserAuthCookie? = null

    /**
     * The API key this request authenticated with (issue #1402), or null for a session or nobody. Set by the session
     * extractor when the request carries `Authorization: Bearer kdr_…`; the dispatcher then refuses a read-only key
     * anything but a GET and any key a session-only endpoint, and writes no cookie. Under a service principal (issue
     * #2033) it is the principal's read-only key with no row, and the one the caller sent is on [actsAsCall].
     *
     * Theme: #APIKR.
     */
    var apiKey: ApiKeyAccess? = null

    /**
     * Who really called, when the request's endpoint acts as a service principal (issue #2033) and [userProfile] and
     * [apiKey] are the principal's: for the request log and for limiting a caller's rate. Null for every other request.
     * Set by `ServicePrincipals.bind`.
     *
     * Theme: #SVCPR.
     */
    var actsAsCall: ActsAsCall? = null

    /**
     * Whether this request may use the **test surface** (issue #1149): the node is a test instance *and* env auth is
     * effective. `isTestInstance` is a fact about the node and env auth one about the request, and a caller reaching a
     * test instance without env auth -- anonymous or signed in -- may not take advantage of the node being one: to
     * them the `forTestingOnly` endpoints do not exist, and the test instance's debug affordances are off, as on a
     * real deployment. Effective rather than merely present, so a session that suppressed its env auth is refused
     * too, which is what makes the restricted view previewable locally (the catalog's choice, #489).
     *
     * The one question the dispatcher, the endpoint catalog, the app config and the diagnostic tags ask, so what is
     * advertised and what is served cannot come apart.
     *
     * Theme: #ENVAT.
     */
    val hasTestAccess: Boolean get() = instanceConfig.isTestInstance && isEnvAuthEffective

    /**
     * The request being processed, or null when this context is not handling one (startup, background
     * jobs, tests). Set when an endpoint invocation begins and inherited by sub contexts. The mutable
     * response accumulator will be a separate field added when endpoint execution is built.
     */
    var request: KdrRequest? = null

    /**
     * The client named by the **path** of the endpoint being served, or null on the shared surface (issue
     * #387).
     *
     * Distinct from [client], which says who owns the row being worked on and is rebound freely as a request
     * proceeds. This says the request arrived somewhere that had already decided which client it was for, and
     * so is a **confinement**: a gedra outside it is refused, whatever the caller's reach, and a listing reads only
     * its rows -- the read scope an `allClients` caller is given there is this client's (issue #1575).
     *
     * That is what makes a client endpoint's promise legible rather than incidental. Without it, an
     * `allClients` holder calling `/gedra/acme/...` with a `globex` id would be stopped only by scope --
     * which is true today and stops being true the moment their scope is wide enough. Their scope was that wide for
     * a listing, which until #1575 listed every client's forms through `acme`'s endpoint.
     *
     * Theme: #CLCPY.
     */
    var clientFromPath: String? = null

    /**
     * Cached read-only global schema store; lazily populated via [getGlobalSchema]. Setting it -- to null, to drop it
     * after a reload, or to a new store -- drops the cached client store too, since that was resolved alongside it.
     */
    var schemaStore: KdrSchemaStore? = null
        set(value) {
            field = value
            clientSchema = null
        }

    /** The client store [getClientSchema] last resolved, and the client it was resolved for. */
    private var clientSchema: Pair<String, KdrSchemaStore>? = null

    /**
     * Whether this context's life is bounded to a single transaction (issue #687), set only by
     * [mkTransactionSubContext]. It is what makes [bindTransactionOwner] safe: a transaction-scoped context is
     * discarded when its transaction ends, so rebinding its owner cannot bleed the changed identity into a
     * wider request. "Transaction" is any query→update cycle, not only a database one.
     */
    var transactionScoped: Boolean = false
        private set

    /** Creates a sub context that inherits this context's bound [client]. */
    fun mkSubContext(subCxtName: String): KdrCxt = mkSubContext(subCxtName, client)

    /**
     * Creates a sub context bound to the supplied [client] instead of inheriting
     * this context's client. Use this when the acting user's client must differ
     * from the client being operated on (admin cross-client edits, cross-client
     * background jobs). The sub context clones the propagated [locals] and copies
     * the schema store and originating address, but does NOT carry over [session].
     */
    fun mkSubContext(subCxtName: String, client: String): KdrCxt {
        val sub = KdrCxt(subCxtName, instanceConfig, this, userProfile, client, userId)
        // The bound organization travels only while the bound client does. An org name is only meaningful
        // inside its own client, so inheriting one across a client change would confine the new client's rows
        // by a name belonging to the old -- a filter that silently matches almost nothing (issue #225).
        sub.org = if (client == this.client) org else null
        sub.locals.putAll(locals)
        sub.schemaStore = schemaStore
        // Kept only while it is for the sub context's client; [getClientSchema] would re-resolve it otherwise anyway.
        sub.clientSchema = clientSchema?.takeIf { it.first == client }
        sub.clientFromPath = clientFromPath
        sub.forwardedFor = forwardedFor
        sub.peerAddress = peerAddress
        // The channel's env auth is a fact about the request, so it travels with a sub context of it -- the
        // acting person (for the log) and whether they are effective / in debug (for gating) alike.
        sub.envAuthEmail = envAuthEmail
        sub.envAuthSuppressed = envAuthSuppressed
        sub.envAuthDebug = envAuthDebug
        sub.isDirect = isDirect
        sub.asOrdinaryUser = asOrdinaryUser
        sub.apiKey = apiKey // how the caller authenticated is a fact about the request too
        sub.actsAsCall = actsAsCall // and who really called, under a service principal (issue #2033)
        sub.debug = debug // debug tags travel with the request
        sub.logCapture = logCapture // so does a capture of its log lines, which is shared, not copied
        sub.shareTimer(timerOf, timerThread) // and its timer, likewise
        sub.view = view // so does the requested view
        sub.appId = appId // request identity travels with the request...
        sub.traceId = traceId // ...so a sub context's log lines carry the same trace id
        sub.request = request // a sub context is part of the same request
        return sub
    }

    /**
     * A sub context bounded to a single transaction (issue #687): [transactionScoped] is set, which is what lets
     * its owner be rebound mid-transaction ([bindTransactionOwner]) safely -- the context is discarded when the
     * transaction ends, so the change cannot bleed out. Create it **before** opening the transaction and run the
     * transaction on it, so it owns the transaction's session; a nested write on it then reuses that session
     * rather than deadlocking on a second connection.
     *
     * [keepSession] carries the parent's SQL session into the sub context (the default), so a transaction-scoped
     * sub made *while a session is already active* shares it instead of polling a second connection. Pass false
     * for multi-threaded fan-out, where each spawned context must take its own connection. Unlike [mkSubContext],
     * which never carries the session, this one does by default -- that is the whole point.
     */
    fun mkTransactionSubContext(subCxtName: String, client: String = this.client, keepSession: Boolean = true): KdrCxt {
        val sub = mkSubContext(subCxtName, client)
        sub.transactionScoped = true
        if (keepSession) sub.session.putAll(session)
        return sub
    }

    /**
     * Rebinds who *owns* the rows this context writes -- [userId]/[client]/[org] -- leaving who is *acting*
     * ([userProfile]) alone, so audit stamps still name the actor (issue #687). The owner of a row is often known
     * only after it is read inside the transaction (a gedra's owner, say), and a subsequent write must be owned
     * by it, not by whoever triggered the write.
     *
     * Allowed **only on a [transactionScoped] context**, whose bounded life keeps the change from leaking into
     * the wider request; on any other context it throws, since rebinding a request's own context would bleed the
     * owner past the write. The ordinary construction-time binding (`mkSubContext(...).also { it.userId = ... }`)
     * is unaffected -- this guards the *mid-life* rebind, not the setters.
     */
    fun bindTransactionOwner(userId: Long, client: String, org: String?) {
        if (!transactionScoped) {
            throw KdrException(
                "bindTransactionOwner is only for a transaction-scoped context (mkTransactionSubContext); " +
                    "rebinding a request's own context would bleed the owner past the transaction.",
                code = EXC.internalError,
            )
        }
        this.userId = userId
        this.client = client
        this.org = org
    }

    /**
     * Binds this context to an authenticated [userProfile]: makes it the acting user and resets the owning
     * [client] and [userId] to that user's own. Called when a request has been authenticated as acting on
     * behalf of a particular user. Afterward a request may point [client]/[userId] at a different owner
     * (e.g., when operating on data owned by another user) without changing who is acting ([userProfile]).
     */
    fun bindToUserProfile(userProfile: UserProfile) {
        this.userProfile = userProfile
        this.client = userProfile.client
        this.userId = userProfile.userId
        this.org = userProfile.org
    }

    /**
     * The **global** schema store -- the one every client shares before any client's configuration varies it --
     * lazily read and cached on first access. Endpoint resolution uses this one deliberately (see
     * `SchemaService.storeFor`): it caches each endpoint's types keyed by path, so a path must mean one type for every
     * caller. For the schema the context's client runs under, use [getClientSchema].
     */
    fun getGlobalSchema(): KdrSchemaStore {
        val existing = schemaStore
        if (existing != null) {
            return existing
        }
        val created = KdrSchemaStore.get(this)
        schemaStore = created
        return created
    }

    /**
     * The schema store of the client **currently bound to this context** ([client]) -- its variant, or the global
     * store when it varies nothing (issue #946). That is the bound client, not the acting user's own: a context is
     * re-bound to operate on another client's data (`mkSubContext(name, client)`, a per-client endpoint copy), and
     * this follows it. Cached per context and keyed on the client, so a re-bound context resolves afresh; dropped
     * with [schemaStore]. On a node with no schema service it is the global store.
     */
    fun getClientSchema(): KdrSchemaStore {
        val bound = client
        clientSchema?.let { (forClient, store) -> if (forClient == bound) return store }
        // A client that varies nothing reads this context's own global store, not the service's current one.
        val store = (instanceConfig.get(KdrSchemaStore.clientSourceKey) as? ClientSchemaSource)?.variantFor(bound) ?: getGlobalSchema()
        clientSchema = bound to store
        return store
    }

    /**
     * The **full** context path: the client [traceId] (when present), then the whole chain of parent logging
     * ids, then this context's own. This is the rich form -- it grows with nesting, and deep executor-pool
     * work can make it long -- so it is meant for a structured sink (a future OpenSearch-style destination
     * that also carries the device id and more), **not** the console. The console log uses [logInfo], which is
     * deliberately minimal (this context only). Currently, no sink consumes the full path; keep it that way for
     * the console when one is added.
     */
    fun cxtPath(): String = (listOfNotNull(traceId) + parentLoggingIds + loggingId).joinToString(":")

    /**
     * The **minimal** logging label for the console: this context's logging id with the acting user (or
     * %sys), prefixed with the client [traceId] when there is one -- so every line carries the id the frontend
     * also holds (one grep spans both tiers) without dragging the whole parent chain onto every line (see
     * [cxtPath]).
     */
    fun logInfo(): String {
        val trace = traceId?.let { "$it:" } ?: ""
        val authId = userProfile.authId
        return if (authId != null) "$trace$loggingId($authId)" else "$trace$loggingId%sys"
    }

    /**
     * Whether the request's [debug] tag lists [tag] as one of its comma-separated words -- an **exact** word,
     * not a substring, so `_debug=explainInputFully` does not answer a check for `explainInput`. The way to
     * gate diagnostic behavior on a `_debug` tag; use this rather than `debug?.contains(...)`. The word is a
     * [DebugTagDef] its component declares (issue #1334), and one no loaded component declared is refused.
     */
    fun hasDebug(tag: DebugTagDef): Boolean {
        // A word no loaded component declared is refused even when nobody sent it (issue #1334): this line runs on
        // every pass through the code that checks the word, so its tests find the omission.
        DebugTags.get(instanceConfig)?.requireDeclared(tag)
        return debug?.splitComma()?.contains(tag.name) == true
    }

    /**
     * Whether the diagnostic `_debug` tag [tag] is both **requested** ([hasDebug]) and **permitted** on this
     * request: a caller with [hasTestAccess] (issue #1149), or a session in ENV DEBUG (issue #517). The single
     * fence every diagnostic tag that surfaces internal detail (`explainAccess`, `explainError`, `explainScope`,
     * `explainInput`, `timing`) asks, so they cannot drift -- `_debug` is an off-contract key any caller can send, so a
     * leak-shaped tag must not answer on an ordinary production request, nor for a caller without env auth on a
     * test instance. A plain diagnostic that only echoes the caller's own request may still use [hasDebug]
     * directly.
     *
     * Theme: #ENVAT.
     */
    fun hasDebugDiagnostic(tag: DebugTagDef): Boolean =
        hasDebug(tag) && (hasTestAccess || isEnvDebug)

    /** Duration since this context was created, in milliseconds. */
    fun durationMs(): Double = (System.nanoTime() - nanoTime) / 1_000_000.0

    /** The instance clock (issue #160): shared by every context, traveled as a whole for tests. Use it for
     *  persisted/queuing dates (`createdAt`/`updatedAt`/`touchedAt`); see [instanceNow] on [KdrCxtBase]. */
    override fun instanceNow(): Instant = instanceConfig.clock.instanceNow()

    /** This context's time: the instance clock plus the per-context delta. Use it for transitory dates; see
     *  [now] on [KdrCxtBase]. */
    override fun now(): Instant = instanceNow() + nowTimeOffsetInSeconds.seconds

    @Suppress("ConstPropertyName")
    companion object {
        /** The first span of a timer [startTimer] starts: the time from the context's making to the timer's. */
        const val beforeTimingSpan = "beforeTiming"

        /** Creates a simple top-level context with placeholder config and user. */
        fun mkSimpleCxt(cxtName: String): KdrCxt = KdrCxt(cxtName)

        /** Creates a simple top-level context bound to the given [instanceConfig] (e.g., a pre-boot config). */
        fun mkSimpleCxt(cxtName: String, instanceConfig: KdrInstanceConfig): KdrCxt =
            KdrCxt(cxtName, instanceConfig)
    }

    fun getEnvVar(def: EnvVarDef): String? = instanceConfig.getEnvVar(def)

    /** [getEnvVar] parsed loosely as a boolean; null when unset or unrecognized. See [KdrInstanceConfig.getEnvBool]. */
    fun getEnvBool(def: EnvVarDef): Boolean? = instanceConfig.getEnvBool(def)
}
