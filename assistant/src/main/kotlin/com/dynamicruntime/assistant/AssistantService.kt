package com.dynamicruntime.assistant

import com.dynamicruntime.common.annotation.KdrPrivate
import com.dynamicruntime.common.assistant.ACNV
import com.dynamicruntime.common.assistant.ASST
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.isSandboxClient
import com.dynamicruntime.common.gedra.isSelfServeClient
import com.dynamicruntime.common.gedra.sandboxParentOf
import com.dynamicruntime.common.logging.LogStartup
import com.dynamicruntime.common.sql.PF
import com.dynamicruntime.common.sql.SecretsUtil
import com.dynamicruntime.common.sql.SqlSession
import com.dynamicruntime.common.sql.SqlStmtUtil
import com.dynamicruntime.common.sql.SqlTopicService
import com.dynamicruntime.common.sql.SqlTopicUtil
import com.dynamicruntime.common.sql.cache.SqlCacheParams
import com.dynamicruntime.common.sql.cache.SqlTableCache
import com.dynamicruntime.common.sql.cache.SqlTableCacheService
import com.dynamicruntime.common.startup.ServiceInitializer
import com.dynamicruntime.common.user.GuestRules
import com.dynamicruntime.common.util.toOptLong
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.time.Instant

/**
 * The assistant's node-wide state (issue #1525): the deployment's [settings], the [model] this node talks to -- null
 * when it has none, with the [reason] -- and the operator's switches and budgets per client, with each client's use.
 *
 * **Which model**, decided once at boot:
 * - one a test handed in under [modelConfigKey] (a [ScriptedModel]);
 * - with `KDR_ASSISTANT_PROVIDER=fake`, the built-in demo -- on a test instance only, and refused at boot elsewhere,
 *   as simulated mail is: its scripted answers would pass for a broken assistant on a real deployment;
 * - otherwise Claude ([AnthropicModel]), when the secret [AssistantSettings.keySecret] names holds a key. With none,
 *   the assistant is unavailable, nothing else changes, and the operator's view names the secret it looked for.
 *
 * **Who may use it** is the operator's switch per client (`AssistantClients`), read through a table cache, since the
 * `assistant:on` cfact asks it on every cfact assembly. A sandbox goes by its parent, for the switch and the budget.
 */
class AssistantService : ServiceInitializer {
    override val serviceName: String = AssistantService.serviceName

    lateinit var settings: AssistantSettings
        @KdrPrivate set

    /** What answers on this node, or null when nothing can ([reason] says why). */
    @Volatile
    var model: AssistantModel? = null
        @KdrPrivate set

    /** Why [model] is null; null when it is not. */
    @Volatile
    var reason: String? = null
        @KdrPrivate set

    /** The secret the assistant looked for and did not find, when that is why it is unavailable. */
    @Volatile
    var missingSecret: String? = null
        @KdrPrivate set

    /** The enabled `AssistantClients` rows, or null when this node runs no table cache (then each read is SQL). */
    @Volatile
    @KdrPrivate
    var clientCache: SqlTableCache<Map<String, Any?>>? = null

    /**
     * The clients this node has found a row for (issue #1568): never forgotten, since a client's row is set, never
     * removed. With [unsetCheckedAt], what keeps [offeredTo] -- which a cfact asks on every assembly -- from asking SQL
     * each time: the table cache holds enabled rows only, so it cannot say a client was switched off.
     */
    @KdrPrivate
    val setClients: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** When this node last found no row for a client, in epoch milliseconds: asked again after [unsetRecheckMs]. */
    @KdrPrivate
    val unsetCheckedAt = ConcurrentHashMap<String, Long>()

    @Volatile
    @KdrPrivate
    var created = false

    @Volatile
    @KdrPrivate
    var initialized = false

    val available: Boolean get() = model != null

    override fun onCreate(cxt: KdrCxt) {
        if (created) return
        val s = AssistantSettings.read(cxt)
        settings = s
        val injected = cxt.instanceConfig.get(modelConfigKey) as? AssistantModel
        when {
            injected != null -> model = injected
            s.provider == AENV.fakeProvider -> {
                if (!cxt.instanceConfig.isTestInstance) {
                    throw KdrException(
                        "Refusing to start: ${AENV.provider.name} is '${AENV.fakeProvider}' but this is not a test " +
                            "instance. The demo assistant answers every message with the same script, which on a real " +
                            "deployment would pass for a broken one -- unset ${AENV.provider.name}, or make this a test " +
                            "instance (${KdrInstanceConfig.testInstanceEnvVar.name}, in-memory only, or the unit environment).",
                    )
                }
                model = ScriptedModel.demo()
            }
            else -> {
                val key = apiKeyOf(s)
                if (key == null) {
                    missingSecret = s.keySecret
                    reason = "No Anthropic API key: the secret '${s.keySecret}' is not in ${SecretsUtil.secretsPath}."
                    LogStartup.info(cxt, "The configuration assistant is unavailable on this node. ${reason.orEmpty()}")
                } else {
                    model = AnthropicModel(key)
                }
            }
        }
        created = true
    }

    override fun checkInit(cxt: KdrCxt) {
        if (initialized) return
        clientCache = SqlTableCacheService.registerCache(
            cxt, SqlCacheParams(topic = ATBL.topic, tableName = ATBL.clients, extract = { _, data -> data }),
        )
        initialized = true
    }

    /** The client that pays for, and is switched on for, [client]'s use: its parent when it is a sandbox. */
    fun payerOf(client: String): String = sandboxParentOf(client) ?: client

    /**
     * Whether the assistant is on for [client]: this node has a model, and an operator has switched the client (a
     * sandbox's parent) on. Not whether it has budget left: the page says when a month's is spent.
     *
     * Read from the cache, which holds exactly the enabled rows, so a client that is not there is off -- the one case
     * a cache miss is the answer rather than a reason to ask SQL. With no cache, SQL.
     */
    fun isOn(cxt: KdrCxt, client: String): Boolean {
        if (model == null) return false
        val payer = payerOf(client)
        val cache = clientCache ?: return clientRow(cxt, payer)?.get(PF.enabled) == true
        cache.checkRefresh(cxt)
        return cache.snapshot.get(cache.idOf(payer)) != null
    }

    /**
     * Whether this deployment offers the assistant to self-serve clients at all (issue #1636): this node has a model,
     * and [AENV.selfServe] is on. What a public administrator's home card asks, before they have made a client.
     */
    fun offersSelfServe(): Boolean = model != null && settings.selfServe

    /**
     * Whether [client]'s administrator may switch the assistant on themselves (issue #1568): this node has a model, the
     * deployment offers it to self-serve clients ([AENV.selfServe]), [client] is one, and nobody has set it yet -- so an
     * operator's choice, off as much as on, stands. Never inside a sandbox: a client is switched on from itself. Read
     * from the switch's cache first, so only a self-serve client that is off asks SQL whether it was ever set.
     */
    fun offeredTo(cxt: KdrCxt, client: String): Boolean {
        if (!offersSelfServe() || isSandboxClient(client) || !isSelfServeClient(client)) return false
        if (ClientService.getOrNull(cxt)?.isPresent(client) != true || isOn(cxt, client)) return false
        return !isSet(cxt, client)
    }

    /**
     * Whether anybody has set [client]'s switch, on or off. A row once found is remembered ([setClients]); none found is
     * asked again only after [unsetRecheckMs], so a client whose administrator keeps the page open costs SQL a few times
     * a minute at most, whoever on it asks. An answer that has gone stale can only offer what [switchOn] then refuses,
     * since that asks again under the row's lock.
     */
    @KdrPrivate
    fun isSet(cxt: KdrCxt, client: String): Boolean {
        if (client in setClients) return true
        val now = cxt.now().toEpochMilliseconds()
        unsetCheckedAt[client]?.let { if (now - it < unsetRecheckMs) return false }
        val set = clientRow(cxt, client) != null
        if (set) {
            setClients.add(client)
            unsetCheckedAt.remove(client)
        } else {
            unsetCheckedAt[client] = now
        }
        return set
    }

    /**
     * Switches the assistant on for [client] as its own administrator on [cxt], where it is offered ([offeredTo]): the
     * administrator has acknowledged what is sent to the model ([acknowledgedNotice]), which is recorded as an
     * operator's is, and the client starts with the self-serve budget -- the smaller guest budget when the administrator is
     * a guest (issue #2047), who costs nothing to make. Refused when it is not offered -- and asked again
     * under the row's lock, so an operator's setting made meanwhile, off as much as on, is never written over, and a
     * second switch-on racing the first is refused rather than repeated.
     *
     * Theme: #GUEST.
     */
    fun switchOn(cxt: KdrCxt, client: String, acknowledgedNotice: Boolean): Map<String, Any?> {
        if (!offeredTo(cxt, client)) throw notOffered(client)
        val guest = GuestRules.isGuest(cxt)
        val budget = if (guest) settings.guestBudget else settings.selfServeBudget
        return setClient(
            cxt, client, enabled = true, budget, useDefaultBudget = false, acknowledgedNotice, onlyIfUnset = true, guest = guest,
        )
    }

    /** The refusal of a switch-on where the assistant is not offered. */
    @KdrPrivate
    fun notOffered(client: String): KdrException = AssistantTurns.refused(
        "The configuration assistant is not offered to '$client' to switch on; an operator switches it on.",
        EXC.notAuthorized, ACNV.notOfferedCode,
    )

    /** [client]'s row, switched on or off; null when an operator has never set it. Always from SQL. */
    fun clientRow(cxt: KdrCxt, client: String): Map<String, Any?>? {
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, ATBL.topic)
        val stmt = SqlTopicUtil.mkTableSelectStmt(sqlCxt, ATBL.table(cxt, ATBL.clients))
        var row: Map<String, Any?>? = null
        sqlCxt.sqlDb.withSession(cxt) { row = sqlCxt.sqlDb.queryOneStatement(cxt, stmt, mapOf(ASST.client to client)) }
        return row
    }

    /** Every client's row, switched on or off. */
    fun clientRows(cxt: KdrCxt): List<Map<String, Any?>> {
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, ATBL.topic)
        val stmt = SqlStmtUtil.prepareSql(
            sqlCxt, "qAssistantClientsAll", ATBL.table(cxt, ATBL.clients).columns, "select * from t:${ATBL.clients}",
        )
        var rows: List<Map<String, Any?>> = emptyList()
        sqlCxt.sqlDb.withSession(cxt) { rows = sqlCxt.sqlDb.queryStatement(cxt, stmt, emptyMap()) }
        return rows
    }

    /** [row]'s monthly budget: its own, else the deployment's default. */
    fun budgetOf(row: Map<String, Any?>?): Long = row?.get(ASST.monthlyBudget).toOptLong() ?: settings.defaultMonthlyBudget

    /**
     * Switches [client] on or off ([enabled]; null leaves it as it is) and sets its [monthlyBudget] -- or, with
     * [useDefaultBudget], drops its own for the deployment's default -- as the caller on [cxt]. Switching it on from off
     * needs [acknowledgedNotice]: the operator has read what is sent to the model ([DATA.notice]), and when and by whom
     * is recorded. Returns the row as written.
     *
     * The row is read and written under its lock, in one transaction, so two operators setting one client at once
     * apply one after the other: neither's change is lost, and the row's `updatedAt` only moves forward, which is what
     * every node's cache of it goes by. Two *first* sets of a client race to insert it; the one that loses tries again,
     * and finds the row to update.
     */
    fun setClient(
        cxt: KdrCxt,
        client: String,
        enabled: Boolean?,
        monthlyBudget: Long?,
        useDefaultBudget: Boolean,
        acknowledgedNotice: Boolean,
        /** Refuse, under the row's lock, when the client has a row already: a self-serve switch-on ([switchOn]). */
        onlyIfUnset: Boolean = false,
        /** A guest's switch-on (issue #2047): the row is marked so its use counts against the guests' ceiling. */
        guest: Boolean = false,
    ): Map<String, Any?> {
        if (isSandboxClient(client)) {
            throw KdrException.mkInput("'$client' is a sandbox; it goes by its parent, '${payerOf(client)}'.")
        }
        if (ClientService.getOrNull(cxt)?.known(client) == null) {
            throw KdrException("No client '$client' is known here.", code = EXC.notFound)
        }
        if (monthlyBudget != null && useDefaultBudget) {
            throw KdrException.mkInput("Give a ${ASST.monthlyBudget} or ask for the default budget, not both.")
        }
        if (monthlyBudget != null && monthlyBudget < 1) {
            throw KdrException.mkInput("A ${ASST.monthlyBudget} must be at least 1, not $monthlyBudget.")
        }
        val existed = clientRow(cxt, client) != null
        val written = try {
            writeClient(cxt, client, enabled, monthlyBudget, useDefaultBudget, acknowledgedNotice, onlyIfUnset, guest)
        } catch (e: KdrException) {
            if (existed || e.code == EXC.badInput || e.code == EXC.notAuthorized || clientRow(cxt, client) == null) throw e
            writeClient(cxt, client, enabled, monthlyBudget, useDefaultBudget, acknowledgedNotice, onlyIfUnset, guest)
        }
        setClients.add(client)
        unsetCheckedAt.remove(client)
        return written
    }

    /** One locked read-modify-write of [client]'s row, for [setClient]. */
    @KdrPrivate
    fun writeClient(
        cxt: KdrCxt,
        client: String,
        enabled: Boolean?,
        monthlyBudget: Long?,
        useDefaultBudget: Boolean,
        acknowledgedNotice: Boolean,
        onlyIfUnset: Boolean = false,
        guest: Boolean = false,
    ): Map<String, Any?> {
        val table = ATBL.table(cxt, ATBL.clients)
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, ATBL.topic)
        val db = sqlCxt.sqlDb
        // A write that changes nothing, to take the row's lock before reading it.
        val lock = SqlStmtUtil.prepareSql(
            sqlCxt, "uAssistantClientsLock", table.columns,
            "update t:${ATBL.clients} set c:${ASST.client} = :${ASST.client} where c:${ASST.client} = :${ASST.client}",
        )
        val key = mapOf(ASST.client to client)
        var written: Map<String, Any?> = emptyMap()
        db.withTran(cxt) {
            db.executeStatement(cxt, lock, key)
            val prior = db.queryOneStatement(cxt, SqlTopicUtil.mkTableSelectStmt(sqlCxt, table), key)
            if (onlyIfUnset && prior != null) throw notOffered(client)
            val wasOn = prior?.get(PF.enabled) == true
            val on = enabled ?: wasOn
            if (on && !wasOn && !acknowledgedNotice) {
                throw KdrException.mkInput(
                    "Switching the assistant on for '$client' sends its administrators' messages, and what the assistant " +
                        "reads for them, to Anthropic. Acknowledge that with ${ASST.acknowledgeDataNotice}.",
                )
            }
            // The prior row, `updatedAt` included, goes through, so the new stamp is later than the one it replaces.
            val row = LinkedHashMap(prior ?: key)
            if (monthlyBudget != null) row[ASST.monthlyBudget] = monthlyBudget
            if (useDefaultBudget) row[ASST.monthlyBudget] = null
            // Marked once, as a guest switches it on, and kept through every later set (issue #2047).
            if (guest && prior == null) row[ASST.guestClient] = true
            if (on && !wasOn) {
                row[ASST.noticeAcknowledgedAt] = cxt.now()
                row[ASST.noticeAcknowledgedBy] = cxt.userProfile.userId
            }
            SqlTopicUtil.prepForStdExecute(cxt, table, row)
            row[PF.enabled] = on
            val stmt = if (prior == null) SqlTopicUtil.mkTableInsertStmt(sqlCxt, table) else SqlTopicUtil.mkTableUpdateStmt(sqlCxt, table)
            db.executeStatement(cxt, stmt, row)
            written = row
        }
        return written
    }

    /**
     * Adds what one response was billed for ([usage]; [model] is the model that answered) to [client]'s use this month --
     * its parent's, for a sandbox -- in one statement, so two calls finishing together both count. Returns the weighted
     * tokens added. Refused inside a transaction: the month's first call may try an insert that loses a race, which on
     * Postgres would abort the caller's transaction.
     */
    fun recordUsage(cxt: KdrCxt, client: String, model: String, usage: ModelUsage): Long {
        if (SqlSession.get(cxt)?.inTran == true) {
            // On Postgres a lost insert race would abort the caller's whole transaction, not only this statement.
            throw KdrException("The assistant's use is recorded outside any transaction; this call is inside one.")
        }
        val weighted = usage.weighted(listOf(model, settings.model))
        val table = ATBL.table(cxt, ATBL.usage)
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, ATBL.topic)
        val now = cxt.now()
        val bind = linkedMapOf<String, Any?>(
            ASST.client to payerOf(client), ATBL.yearMonth to monthOf(now), ASST.used to weighted,
            ASST.inputTokens to usage.inputTokens, ASST.cacheWriteTokens to usage.cacheWriteTokens,
            ASST.cacheReadTokens to usage.cacheReadTokens, ASST.outputTokens to usage.outputTokens,
            ASST.calls to 1L, ASST.lastUsedAt to now,
        )
        val adds = listOf(ASST.used, ASST.inputTokens, ASST.cacheWriteTokens, ASST.cacheReadTokens, ASST.outputTokens, ASST.calls)
            .joinToString(", ") { "c:$it = c:$it + :$it" }
        val add = SqlTopicUtil.mkPartialUpdateStmt(
            sqlCxt, table, "uAssistantUsageAdd", "$adds, c:${ASST.lastUsedAt} = :${ASST.lastUsedAt}",
            "c:${ASST.client} = :${ASST.client} and c:${ATBL.yearMonth} = :${ATBL.yearMonth}",
        )
        SqlTopicUtil.prepForStdUpdate(cxt, table, bind, prior = null)
        sqlCxt.sqlDb.withSession(cxt) {
            if (sqlCxt.sqlDb.executeStatement(cxt, add, bind) == 0) {
                // The month's first call. Another may make the row first; then this one adds to it instead.
                val first = LinkedHashMap(bind).also { SqlTopicUtil.prepForStdExecute(cxt, table, it) }
                val insertFailure = runCatching {
                    sqlCxt.sqlDb.executeStatement(cxt, SqlTopicUtil.mkTableInsertStmt(sqlCxt, table), first)
                }.exceptionOrNull()
                if (insertFailure != null && sqlCxt.sqlDb.executeStatement(cxt, add, bind) == 0) {
                    throw KdrException("Could not record the assistant's use for '${payerOf(client)}'.", insertFailure)
                }
            }
        }
        return weighted
    }

    /** The weighted tokens [client] -- its parent, for a sandbox -- has used this month. */
    fun usedThisMonth(cxt: KdrCxt, client: String): Long {
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, ATBL.topic)
        val stmt = SqlTopicUtil.mkTableSelectStmt(sqlCxt, ATBL.table(cxt, ATBL.usage))
        var row: Map<String, Any?>? = null
        sqlCxt.sqlDb.withSession(cxt) {
            row = sqlCxt.sqlDb.queryOneStatement(cxt, stmt, mapOf(ASST.client to payerOf(client), ATBL.yearMonth to monthOf(cxt.now())))
        }
        return row?.get(ASST.used).toOptLong() ?: 0
    }

    /**
     * What the self-serve clients have used this month (issue #2047), in two pools: the clients guests switched on
     * ([ASST.guestClient]), and the rest. Two reads -- the month's use and the switches -- whatever the number of clients.
     */
    class SelfServeSpend(val guestClients: Set<String>, val guestUsed: Long, val otherUsed: Long)

    /** The self-serve clients' [SelfServeSpend] this month. */
    fun selfServeSpend(cxt: KdrCxt): SelfServeSpend {
        val guests = clientRows(cxt).filter { it[ASST.guestClient] == true }.map { it[ASST.client].toString() }.toSet()
        var guestUsed = 0L
        var otherUsed = 0L
        for ((client, row) in usageIn(cxt, monthOf(cxt.now()))) {
            if (!isSelfServeClient(client)) continue
            val used = row[ASST.used].toOptLong() ?: 0
            if (client in guests) guestUsed += used else otherUsed += used
        }
        return SelfServeSpend(guests, guestUsed, otherUsed)
    }

    /**
     * Whether [client] -- its parent, for a sandbox -- is a self-serve client whose pool has used this month's ceiling
     * (issue #2047): the guests' ([AENV.guestCeiling]) for a client a guest switched on, else the self-serve one
     * ([AENV.selfServeCeiling]). Then its assistant answers nobody until the month turns, whatever its own budget --
     * one an operator raised included. A client an operator made is never held to either. Checked before each step, so
     * a turn running when it is reached may take one more.
     */
    fun selfServeCeilingReached(cxt: KdrCxt, client: String): Boolean {
        val payer = payerOf(client)
        if (!isSelfServeClient(payer)) return false
        val spend = selfServeSpend(cxt)
        return if (payer in spend.guestClients) spend.guestUsed >= settings.guestCeiling else spend.otherUsed >= settings.selfServeCeiling
    }

    /** The operator's view of the two pools (issue #2047), in dollars: what each has used this month, and its ceiling. */
    fun selfServeSummary(cxt: KdrCxt): Map<String, Any?> {
        val spend = selfServeSpend(cxt)
        return mapOf(
            ASST.selfServeOffered to settings.selfServe,
            ASST.selfServeUsedDollars to PRICE.dollarsOf(spend.otherUsed),
            ASST.selfServeCeilingDollars to PRICE.dollarsOf(settings.selfServeCeiling),
            ASST.guestUsedDollars to PRICE.dollarsOf(spend.guestUsed),
            ASST.guestCeilingDollars to PRICE.dollarsOf(settings.guestCeiling),
        )
    }

    /** The turns this node is running, by id, until each ends. */
    @KdrPrivate
    val workers: MutableMap<String, Future<*>> = ConcurrentHashMap()

    @KdrPrivate
    val background: ExecutorService = Executors.newVirtualThreadPerTaskExecutor()

    /**
     * Runs turn [turnId] on a thread of its own, with a context of its own: the request that started it answers at
     * once, and the turn goes on after it. Its log lines carry the starting request's trace id.
     */
    fun launch(cxt: KdrCxt, turnId: String) {
        // A request cut off as the node stops may still start a turn: it ends at once, as its worker would have.
        if (stopping) {
            AssistantTurns.interruptOnShutdown(cxt, turnId)
            return
        }
        val turnCxt = KdrCxt.mkSimpleCxt("assistantTurn", cxt.instanceConfig).also { it.traceId = cxt.traceId }
        // Recorded before it runs, so a turn that ends at once is not left in the map after its own removal.
        val task = FutureTask {
            try {
                TurnRunner(this, turnCxt, turnId).run()
            } catch (e: Throwable) {
                // What the runner's own handling did not catch: logged, and the turn ended, rather than left to its lease.
                LogAssistant.error(turnCxt, "Turn $turnId could not run.", e)
                runCatching { endWithoutRunner(turnCxt, turnId) }
                if (e is Error) throw e
            } finally {
                workers.remove(turnId)
            }
        }
        workers[turnId] = task
        background.execute(task)
    }

    /** Ends turn [turnId] as failed and frees its conversation, for a worker that could not run it. */
    @KdrPrivate
    fun endWithoutRunner(cxt: KdrCxt, turnId: String) {
        val turn = AssistantStore.turn(cxt, turnId) ?: return
        AssistantStore.endTurn(cxt, turnId, ACNV.statusFailed, "The assistant could not start. Try your message again.", cxt.now())
        AssistantStore.releaseConversation(cxt, turn[ACNV.conversationId].toString(), turnId)
    }

    /** True once the node is shutting down: a turn ending in failure then ends as interrupted (issue #1921). */
    @Volatile
    var stopping = false
        @KdrPrivate set

    /**
     * Ends each turn this node is running as interrupted, saying the server restarted and to send the message again
     * (issue #1921), rather than leaving it running until its lease lapses -- a turn can outlast any drain, so it is
     * not waited for. Each worker is interrupted and ends its own turn, given [TURN.shutdownGraceMs]; one that has not
     * by then is ended here. Then the model's client is closed.
     */
    override fun onShutdown(cxt: KdrCxt) {
        stopping = true
        val running = workers.toMap()
        running.values.forEach { it.cancel(true) }
        val deadline = System.nanoTime() + TURN.shutdownGraceMs * 1_000_000
        while (running.keys.any { it in workers } && System.nanoTime() < deadline) Thread.sleep(20)
        for (turnId in running.keys) {
            runCatching { AssistantTurns.interruptOnShutdown(cxt, turnId) }
                .onFailure { LogAssistant.error(cxt, "Turn $turnId could not be ended as interrupted.", it) }
        }
        if (running.isNotEmpty()) LogAssistant.info(cxt, "Ended ${running.size} turn(s) as interrupted: the server is stopping.")
        (model as? AutoCloseable)?.close()
        background.shutdownNow()
    }

    /** Waits up to [timeoutMs] for this node's worker on [turnId] to finish: for a test, which runs turns to the end. */
    fun awaitTurn(turnId: String, timeoutMs: Long = 30_000) {
        workers[turnId]?.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    /** Every client's use in [month], keyed by client. */
    fun usageIn(cxt: KdrCxt, month: String): Map<String, Map<String, Any?>> {
        val sqlCxt = SqlTopicService.mkSqlCxt(cxt, ATBL.topic)
        val stmt = SqlStmtUtil.prepareSql(
            sqlCxt, "qAssistantUsageOfMonth", ATBL.table(cxt, ATBL.usage).columns,
            "select * from t:${ATBL.usage} where c:${ATBL.yearMonth} = :${ATBL.yearMonth}",
        )
        var rows: List<Map<String, Any?>> = emptyList()
        sqlCxt.sqlDb.withSession(cxt) { rows = sqlCxt.sqlDb.queryStatement(cxt, stmt, mapOf(ATBL.yearMonth to month)) }
        return rows.associateBy { it[ASST.client].toString() }
    }

    /** What the operator's listing says about this node, beside the clients. */
    fun status(): Map<String, Any?> = buildMap {
        put(ASST.available, available)
        put(ASST.provider, model?.label ?: settings.provider)
        put(ASST.model, settings.model)
        reason?.let { put(ASST.reason, it) }
        missingSecret?.let { put(ASST.missingSecret, it) }
        put(ASST.defaultMonthlyBudget, settings.defaultMonthlyBudget)
        put(ASST.defaultMonthlyBudgetDollars, PRICE.dollarsOf(settings.defaultMonthlyBudget))
        put(ASST.dataNotice, DATA.notice)
    }

    @Suppress("ConstPropertyName")
    companion object {
        const val serviceName = "AssistantService"

        /** The instance-config key a test hands in its own [AssistantModel] under. */
        const val modelConfigKey = "assistantModel"

        /** The Anthropic API key [settings] names, or null when the deployment holds none. */
        @KdrPrivate
        fun apiKeyOf(settings: AssistantSettings): String? = SecretsUtil.getSecret(settings.keySecret)?.trim()?.ifEmpty { null }

        /**
         * Whether this node will offer the assistant to self-serve clients once it is up (issue #2151): what
         * [offersSelfServe] answers, for a boot step that comes before the service is made -- copy that says the site has
         * it. It finds a model by the rules [onCreate] does, without making one.
         */
        fun willOfferSelfServe(cxt: KdrCxt): Boolean {
            val settings = AssistantSettings.read(cxt)
            if (!settings.selfServe) return false
            return cxt.instanceConfig.get(modelConfigKey) is AssistantModel || settings.provider == AENV.fakeProvider ||
                apiKeyOf(settings) != null
        }

        /** How long a node trusts having found no row for a client ([isSet]) before asking again. */
        const val unsetRecheckMs = 30_000L

        fun get(cxt: KdrCxt): AssistantService =
            getOrNull(cxt) ?: throw KdrException("The $serviceName is not available on this node.")

        fun getOrNull(cxt: KdrCxt): AssistantService? = cxt.instanceConfig.get(serviceName) as? AssistantService

        /** The calendar month [at] falls in, as `YYYY-MM` in UTC: what a client's use is kept by. */
        fun monthOf(at: Instant): String = at.toLocalDateTime(TimeZone.UTC).date.toString().take(7)

        /** When the month after the one [at] falls in begins, in UTC: when a client's use starts again from nothing. */
        fun nextMonthStart(at: Instant): Instant {
            val date = at.toLocalDateTime(TimeZone.UTC).date
            return LocalDate(date.year, date.month, 1).plus(1, DateTimeUnit.MONTH).atStartOfDayIn(TimeZone.UTC)
        }
    }
}

/** What the operator acknowledges when switching the assistant on for a client. */
@Suppress("ConstPropertyName")
object DATA {
    const val notice = "When this client's administrators use the configuration assistant, what they write, the conversation " +
        "so far, and what the assistant reads for them through this deployment's endpoints -- the client's configuration, " +
        "workflows, traits, and the documentation -- are sent to Anthropic to produce each answer. The assistant reads " +
        "no form data, users, or keys, and it only drafts in the client's sandbox: a person publishes."
}
