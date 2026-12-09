package com.dynamicruntime.webapp

import com.dynamicruntime.common.assistant.ACNV
import com.dynamicruntime.common.assistant.ASST
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.util.currencyText
import com.dynamicruntime.common.util.getOptStr
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptDoubleOrNull
import com.dynamicruntime.common.util.toOptLongOrNull
import kotlin.js.Date
import kotlin.random.Random

/** What the assistant page shows before anything is sent (`ACNV.statusPath`). */
class AssistantStatus(
    /** The client the assistant works for: the person's, or the one whose sandbox they are in. */
    val client: String,
    val on: Boolean,
    /**
     * Whether the client's administrator may switch the assistant on (issue #1568): a self-serve client. From the
     * client itself, never its sandbox ([inSandbox]).
     */
    val offered: Boolean,
    val hasSandbox: Boolean,
    /** Whether the client is defined in code, where what its New form asks for is changed (issue #1569). */
    val definedInCode: Boolean,
    val inSandbox: Boolean,
    val allowance: AllowanceView,
    val dataNotice: String,
    /**
     * For a guest (issue #2047): that a guest's allowance is small, that registering gets a larger one, and the
     * deployment's promise about the address. Markdown; null for anyone else.
     */
    val guestNote: String? = null,
    /** The client's display name, which a person knows a self-serve client by; its id when it has none. */
    val clientName: String = client,
)

/** Which face the assistant page shows (issue #1568). */
@Suppress("EnumEntryName")
enum class AssistantView {
    loading,
    failed,

    /** Off, and the person may switch it on here. */
    switchOn,

    /** Off and offered, but the person is in the client's sandbox: it is switched on from the client itself. */
    switchOnFromClient,

    /** Off, and only an operator switches it on. */
    off,

    /** On, and the client has a sandbox, but the person is outside it (issue #1824): the assistant is used in the sandbox. */
    openSandbox,
    on,
}

/** Whether the view is of an assistant switched on: [AssistantView.on], or on and used in the sandbox (issue #1824). */
val AssistantView.isOn: Boolean get() = this == AssistantView.on || this == AssistantView.openSandbox

/** The face of the page for [status], or none read yet ([failed] when the read failed). Pure, and covered under `jsNodeTest`. */
fun assistantViewOf(status: AssistantStatus?, failed: Boolean): AssistantView = when {
    status == null -> if (failed) AssistantView.failed else AssistantView.loading
    status.on && status.hasSandbox && !status.inSandbox -> AssistantView.openSandbox
    status.on -> AssistantView.on
    status.offered && status.inSandbox -> AssistantView.switchOnFromClient
    status.offered -> AssistantView.switchOn
    else -> AssistantView.off
}

/**
 * One conversation in the client, for the list: the person's own, or another administrator's, which they may read but
 * not go on with (issue #1941), held by the administrator [authorName] and [authorEmail] name.
 */
class ConversationSummary(
    val conversationId: String,
    val title: String,
    val running: Boolean,
    val readOnly: Boolean,
    val updatedAt: String?,
    val own: Boolean = true,
    /** The author's name, when they have one that is not their address, as the forms list's User column has it. */
    val authorName: String? = null,
    /** The author's address; null when their user can no longer be read, or it is withheld from the caller (issue #2046). */
    val authorEmail: String? = null,
    /** The author's user id (issue #2046), which tells two authors of one name apart; null from an older node. */
    val authorId: Long? = null,
) {
    /** Who held it, in one line: their name, else their address. */
    val authorLabel: String get() = authorName ?: authorEmail ?: "A former administrator"
}

/** A conversation read: the conversation, its messages after the point asked for, and all its turns. */
class ConversationRead(val summary: ConversationSummary, val messages: List<StoredMessage>, val turns: List<TurnView>)

/** [results], the status endpoint's answer, as the page reads it. Pure. */
fun parseAssistantStatus(results: Map<String, Any?>): AssistantStatus = AssistantStatus(
    client = results.getOptStr(ASST.client).orEmpty(),
    on = results[ACNV.on] == true,
    offered = results[ACNV.offered] == true,
    hasSandbox = results[ACNV.hasSandbox] == true,
    definedInCode = results[ACNV.definedInCode] == true,
    inSandbox = results[ACNV.inSandbox] == true,
    allowance = AllowanceView(
        results[ACNV.usedShare].toOptDoubleOrNull() ?: 0.0, results[ACNV.spent] == true, results.getOptStr(ACNV.resetsAt).orEmpty(),
        siteSpent = results[ACNV.siteSpent] == true,
    ),
    dataNotice = results.getOptStr(ASST.dataNotice).orEmpty(),
    guestNote = results.getOptStr(ACNV.guestNote)?.ifBlank { null },
    clientName = results.getOptStr(ACNV.clientName) ?: results.getOptStr(ASST.client).orEmpty(),
)

/** One conversation summary. Pure. */
fun parseConversationSummary(map: Map<String, Any?>): ConversationSummary = ConversationSummary(
    map.getOptStr(ACNV.conversationId).orEmpty(), map.getOptStr(ACNV.title).orEmpty(), map[ACNV.running] == true,
    map[ACNV.readOnly] == true, map.getOptStr(ACNV.updatedAt), map[ACNV.own] == true,
    map.getOptStr(ACNV.authorName)?.ifBlank { null }, map.getOptStr(ACNV.authorEmail)?.ifBlank { null },
    map[ACNV.authorId].toOptLongOrNull(),
)

/** [results], a conversation read's answer. Pure. */
fun parseConversationRead(results: Map<String, Any?>): ConversationRead = ConversationRead(
    parseConversationSummary(results[ACNV.conversation].toJsonMapOrEmpty()),
    results[ACNV.messages].toJsonListOfMaps().map {
        StoredMessage(it[ACNV.seq].toOptLongOrNull() ?: 0, it.getOptStr(ACNV.role).orEmpty(), blocksOf(it[ACNV.content]))
    },
    results[ACNV.turns].toJsonListOfMaps().map {
        TurnView(
            it.getOptStr(ACNV.turnId).orEmpty(), it.getOptStr(ACNV.text).orEmpty(), it.getOptStr(ACNV.status).orEmpty(),
            it.getOptStr(ACNV.note),
        )
    },
)

/** A new id for a message, unique enough that two the page sends never share one. */
fun newMessageId(): String = "m${Date.now().toLong().toString(36)}${Random.nextInt(0, 1 shl 30).toString(36)}"

/** One client's line on the operator's page (`ASST.clientType`). */
class AssistantClientLine(
    val client: String,
    val name: String?,
    val enabled: Boolean,
    val budgetDollars: Double,
    val budgetIsDefault: Boolean,
    val usedDollars: Double,
    val calls: Long,
    val lastUsedAt: String?,
    val cacheHitRatio: Double?,
)

/** What the operator's page says about this node, beside the clients (`ASST.statusType`). */
class AssistantNodeStatus(
    val available: Boolean,
    val provider: String,
    val model: String,
    val reason: String?,
    val defaultBudgetDollars: Double,
    val dataNotice: String,
    /** What self-serve clients have used this month against their ceilings (issue #2047); null where none are offered. */
    val selfServe: SelfServeSpendView? = null,
)

/** The self-serve pools this month (issue #2047), in dollars: the clients guests switched on apart from the rest. */
class SelfServeSpendView(val usedDollars: Double, val ceilingDollars: Double, val guestUsedDollars: Double, val guestCeilingDollars: Double)

/**
 * The operator's line on the self-serve pools (issue #2047): what each has used of its ceiling this month, and that at a
 * ceiling those clients' assistants stop until the month turns, whatever their own budgets. Pure.
 */
fun selfServeSpendText(spend: SelfServeSpendView): String =
    "Self-serve clients have used ${dollarsText(spend.usedDollars)} of ${dollarsText(spend.ceilingDollars)} this month, and " +
        "the clients guests switched on ${dollarsText(spend.guestUsedDollars)} of ${dollarsText(spend.guestCeilingDollars)}. " +
        "At its ceiling, a pool's assistants stop until the month turns, whatever their own budgets."

/** The operator's listing: the node's status and every client's line. */
class AssistantClientsRead(val status: AssistantNodeStatus, val clients: List<AssistantClientLine>)

/** One client's line. Pure. */
fun parseAssistantClientLine(map: Map<String, Any?>): AssistantClientLine = AssistantClientLine(
    client = map.getOptStr(ASST.client).orEmpty(),
    name = map.getOptStr(ASST.name),
    enabled = map[ASST.enabled] == true,
    budgetDollars = map[ASST.monthlyBudgetDollars].toOptDoubleOrNull() ?: 0.0,
    budgetIsDefault = map[ASST.budgetIsDefault] == true,
    usedDollars = map[ASST.usedDollars].toOptDoubleOrNull() ?: 0.0,
    calls = map[ASST.calls].toOptLongOrNull() ?: 0,
    lastUsedAt = map.getOptStr(ASST.lastUsedAt),
    cacheHitRatio = map[ASST.cacheHitRatio].toOptDoubleOrNull(),
)

/** [envelope], the operator's listing. Pure. */
fun parseAssistantClients(envelope: Map<String, Any?>): AssistantClientsRead {
    val summary = envelope[EP.summary].toJsonMapOrEmpty()
    return AssistantClientsRead(
        AssistantNodeStatus(
            available = summary[ASST.available] == true,
            provider = summary.getOptStr(ASST.provider).orEmpty(),
            model = summary.getOptStr(ASST.model).orEmpty(),
            reason = summary.getOptStr(ASST.reason),
            defaultBudgetDollars = summary[ASST.defaultMonthlyBudgetDollars].toOptDoubleOrNull() ?: 0.0,
            dataNotice = summary.getOptStr(ASST.dataNotice).orEmpty(),
            selfServe = SelfServeSpendView(
                summary[ASST.selfServeUsedDollars].toOptDoubleOrNull() ?: 0.0,
                summary[ASST.selfServeCeilingDollars].toOptDoubleOrNull() ?: 0.0,
                summary[ASST.guestUsedDollars].toOptDoubleOrNull() ?: 0.0,
                summary[ASST.guestCeilingDollars].toOptDoubleOrNull() ?: 0.0,
            ).takeIf { summary[ASST.selfServeOffered] == true },
        ),
        envelope[EP.items].toJsonListOfMaps().map(::parseAssistantClientLine),
    )
}

/** Dollars as the operator's page shows them, by the kernel's own currency rule: "$1,234.50". Pure. */
fun dollarsText(dollars: Double): String = currencyText(dollars, "USD")

/**
 * A budget the operator typed, in dollars, or null when it is not an amount: "25", "$25", "1,000.50" are; "NaN", "0x10",
 * "-5", and "" are not. The backend holds it to its bounds.
 */
fun budgetDollarsOf(text: String): Double? {
    val plain = text.trim().removePrefix("$").replace(",", "")
    return if (budgetPattern.matches(plain)) plain.toDouble() else null
}

private val budgetPattern = Regex("""\d+(\.\d+)?""")

/** The calls behind the configuration assistant's page and the operator's (issue #1527). */
object AssistantApi {
    suspend fun status(): AssistantStatus = parseAssistantStatus(Http.getApi(ACNV.statusPath)[EP.results].toJsonMapOrEmpty())

    suspend fun conversations(): List<ConversationSummary> =
        Http.getApi(ACNV.conversationsPath)[EP.items].toJsonListOfMaps().map(::parseConversationSummary)

    /** [conversationId]'s messages after [afterSeq] (all of them at 0), and its turns. */
    suspend fun conversation(conversationId: String, afterSeq: Long): ConversationRead = parseConversationRead(
        Http.getApi(ACNV.conversationPath + queryString(mapOf(ACNV.conversationId to conversationId, ACNV.afterSeq to afterSeq)))[
            EP.results,
        ].toJsonMapOrEmpty(),
    )

    /** Sends [text] as message [clientMessageId], into [conversationId] or a new conversation: the conversation and the turn. */
    suspend fun send(conversationId: String?, clientMessageId: String, text: String): Pair<String, String> {
        val body = buildMap {
            conversationId?.let { put(ACNV.conversationId, it) }
            put(ACNV.clientMessageId, clientMessageId)
            put(ACNV.text, text)
        }
        val started = Http.sendApi("POST", ACNV.messagePath, body)[EP.results].toJsonMapOrEmpty()
        return started.getOptStr(ACNV.conversationId).orEmpty() to started.getOptStr(ACNV.turnId).orEmpty()
    }

    /** Switches the assistant on for the person's own client, acknowledging the data notice; answers the status after. */
    suspend fun switchOn(): AssistantStatus = parseAssistantStatus(
        Http.sendApi("POST", ACNV.switchOnPath, mapOf(ASST.acknowledgeDataNotice to true))[EP.results].toJsonMapOrEmpty(),
    )

    suspend fun cancel(conversationId: String) {
        Http.sendApi("POST", ACNV.cancelPath, mapOf(ACNV.conversationId to conversationId))
    }

    /** Deletes one of the person's conversations (issue #1755). */
    suspend fun deleteConversation(conversationId: String) {
        Http.sendApi("POST", ACNV.deletePath, mapOf(ACNV.conversationId to conversationId))
    }

    suspend fun clients(): AssistantClientsRead = parseAssistantClients(Http.getApi(ASST.clientsPath))

    /**
     * Sets [client]'s switch ([enabled], null to leave it) and budget ([budgetDollars], or [useDefault]); switching it
     * on [acknowledges] the data notice.
     */
    suspend fun setClient(
        client: String,
        enabled: Boolean? = null,
        budgetDollars: Double? = null,
        useDefault: Boolean = false,
        acknowledges: Boolean = false,
    ) {
        val body = buildMap {
            put(ASST.client, client)
            enabled?.let { put(ASST.enabled, it) }
            budgetDollars?.let { put(ASST.monthlyBudgetDollars, it) }
            if (useDefault) put(ASST.budgetIsDefault, true)
            if (acknowledges) put(ASST.acknowledgeDataNotice, true)
        }
        Http.sendApi("POST", ASST.clientSetPath, body)
    }
}
