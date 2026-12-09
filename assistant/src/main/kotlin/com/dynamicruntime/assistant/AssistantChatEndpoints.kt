package com.dynamicruntime.assistant

import com.dynamicruntime.common.assistant.ACNV
import com.dynamicruntime.common.assistant.ASST
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.ListPage
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.GedraConfigOrigin
import com.dynamicruntime.common.gedra.VisitorPrivacy
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.sql.PF
import com.dynamicruntime.common.user.AFRAG
import com.dynamicruntime.common.user.AUTHP
import com.dynamicruntime.common.user.AuthUserRow
import com.dynamicruntime.common.user.GuestRules
import com.dynamicruntime.common.user.SandboxAccess
import com.dynamicruntime.common.user.UserFieldUsers
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.isGuestAddress
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr

/**
 * A client administrator's conversations with the assistant (issue #1526): send a message, poll for what came of it,
 * list the conversations, stop a running turn, and delete a conversation (issue #1755). In the `clientAdmin` section, confined to the caller's own client,
 * and each **session-only**: an API key -- and the assistant's own calls, which go by a key's rules -- can neither
 * start a turn nor spend the client's budget.
 */
fun assistantChatSchema(cxt: KdrCxt): SchModule = schemaModule(cxt, "${ASST.root}.chat") {
    type(ACNV.startedType) {
        type = SCT.kObject
        description = "The turn a message started, and its conversation."
        property(ACNV.conversationId, "The conversation.", required = true)
        property(ACNV.turnId, "The turn.", required = true)
    }
    type(ACNV.messageType) {
        type = SCT.kObject
        description = "One message of a conversation, as the model's API reads it."
        property(ACNV.seq, "Its place in the conversation, from 1.", required = true) { type = SCT.integer }
        property(ACNV.turnId, "The turn that wrote it.", required = true)
        property(ACNV.role, "'user' (the administrator, or the tools' results) or 'assistant' (the model).", required = true)
        property(ACNV.content, "Its content blocks: text, thinking, tool calls, and tool results.", required = true) {
            type = SCT.array
            items {
                type = SCT.kObject
                additionalProperties = true
            }
        }
    }
    type(ACNV.turnType) {
        type = SCT.kObject
        description = "One turn: a message the administrator sent, and what answering it did."
        property(ACNV.turnId, "The turn.", required = true)
        property(ACNV.text, "What the administrator wrote.", required = true)
        property(ACNV.status, "running, done, stopped, canceled, interrupted, or failed.", required = true)
        property(ACNV.stopReason, "Why the model last stopped.")
        property(ACNV.note, "What the administrator is told about how it ended, when that is not the model's own words.")
        property(ACNV.steps, "Model calls made.", required = true) { type = SCT.integer }
        property(ACNV.weighted, "Weighted tokens charged to the client's budget.", required = true) { type = SCT.integer }
        property(ASST.model, "The model that last answered.")
        property(ACNV.startedAt, "When it started.", required = true) { dateTime() }
        property(ACNV.endedAt, "When it ended; absent while it runs.") { dateTime() }
    }
    type(ACNV.summaryType) {
        type = SCT.kObject
        description = "One conversation, for a listing."
        property(ACNV.conversationId, "The conversation.", required = true)
        property(ACNV.title, "The start of its first message.", required = true)
        property(ACNV.running, "Whether a turn is running in it.", required = true) { type = SCT.boolean }
        property(
            ACNV.own,
            "Whether it is the caller's own. Another administrator's may be read, but only its author goes on with it, stops " +
                "its turn, or deletes it.",
            required = true,
        ) { type = SCT.boolean }
        property(ACNV.authorName, "The name of the administrator who held it, when they have one that is not their address.")
        property(ACNV.authorId, "The user id of the administrator who held it, which tells two of one name apart (issue #2046).") {
            type = SCT.integer
        }
        property(
            ACNV.authorEmail,
            "The address of the administrator who held it; absent when their user can no longer be read, or when the caller " +
                "may not see it (a visitor of a shared demo, or a guest's, issue #2046).",
        )
        property(ACNV.readOnly, "Whether it cannot go on: the model declined to, or it began with an earlier assistant.", required = true) {
            type = SCT.boolean
        }
        property(PF.createdAt, "When it began.", required = true) { dateTime() }
        property(PF.updatedAt, "When it last changed.", required = true) { dateTime() }
    }
    type(ACNV.conversationType) {
        type = SCT.kObject
        description = "A conversation's messages after a point, and all its turns."
        property(ACNV.conversation, "The conversation.", required = true) { ref(ACNV.summaryType) }
        property(ACNV.messages, "Its messages after the one asked for, in order.", required = true) {
            type = SCT.array
            items { ref(ACNV.messageType) }
        }
        property(ACNV.turns, "Its turns, oldest first.", required = true) {
            type = SCT.array
            items { ref(ACNV.turnType) }
        }
    }

    type(ACNV.statusType) {
        type = SCT.kObject
        description = "What the assistant page shows before anything is sent: whether it can be used, and how much is left."
        property(ASST.client, "The client the assistant works for: the caller's, or the one whose sandbox they are in.", required = true)
        property(ACNV.on, "Whether the assistant is on for the client.", required = true) { type = SCT.boolean }
        property(
            ACNV.offered,
            "Whether the client's administrator may switch the assistant on themselves (a self-serve client, on a deployment " +
                "that offers it): false once it is on, or an operator has set it. Said in its sandbox too, where it is " +
                "switched on from the client itself.",
            required = true,
        ) { type = SCT.boolean }
        property(ACNV.clientName, "The client's display name; its id when it has none.", required = true)
        property(ACNV.hasSandbox, "Whether the client has a sandbox, which the assistant drafts in.", required = true) {
            type = SCT.boolean
        }
        property(
            ACNV.definedInCode,
            "Whether the client is defined in code, where what its New form asks for is changed (issue #1569).",
            required = true,
        ) { type = SCT.boolean }
        property(ACNV.inSandbox, "Whether the caller is signed in to the sandbox rather than the client.", required = true) {
            type = SCT.boolean
        }
        property(
            ACNV.usedShare, "This month's use as a share of the client's monthly budget: 1 or more when it is spent.", required = true,
        ) { type = SCT.number }
        property(ACNV.spent, "Whether this month's budget is used up, so no message can be sent until it resets.", required = true) {
            type = SCT.boolean
        }
        property(
            ACNV.siteSpent,
            "Beside spent: that the site's monthly allowance for every self-serve client together is what is used up (issue " +
                "#2047), which raising this client's budget does not change. Absent otherwise.",
        ) { type = SCT.boolean }
        property(
            ACNV.guestNote,
            "For a guest (issue #2047): that a guest's allowance is small, that registering with an email address gets a " +
                "larger one, and the deployment's promise about that address. Markdown. Absent for anyone else.",
        )
        property(ACNV.resetsAt, "When the month's use starts again from nothing: the start of next month, in UTC.", required = true) {
            dateTime()
        }
        property(ASST.dataNotice, "What is sent to Anthropic when the assistant is used.", required = true)
    }

    generalEndpoint(
        ACNV.statusPath,
        "Whether the configuration assistant can be used for the caller's client -- it is on, and the client has a sandbox -- " +
            "how much of the month's allowance is used, and what using it sends to Anthropic.",
        HttpMethod.GET,
        outputRef = ACNV.statusType,
        sessionOnly = true,
    ) { c, _ -> clientStatus(c, AssistantService.get(c), AssistantTurns.personOf(c)) }

    generalEndpoint(
        ACNV.switchOnPath,
        "Switches the configuration assistant on for the caller's own client, where it is offered: a self-serve client, on a " +
            "deployment that offers it to them, which no operator has set. The administrator acknowledges what using it " +
            "sends to Anthropic (the status's dataNotice), as an operator does; the client starts with the self-serve " +
            "budget. Refused from inside the client's sandbox (errorCode " + ACNV.inSandboxCode + "), and where it is not " +
            "offered (errorCode " + ACNV.notOfferedCode + "). Answers the status after.",
        HttpMethod.POST,
        outputRef = ACNV.statusType,
        inputFields = {
            field(ASST.acknowledgeDataNotice, "That the administrator has read the data notice.", required = true) {
                type = SCT.boolean
            }
        },
        sessionOnly = true,
    ) { c, request ->
        val service = AssistantService.get(c)
        val person = AssistantTurns.personOf(c)
        if (person.sandboxUser != null) {
            throw AssistantTurns.refused(
                "Switch the configuration assistant on from '${person.client}' itself, not from its sandbox.",
                EXC.badInput, ACNV.inSandboxCode,
            )
        }
        service.switchOn(c, person.client, request[ASST.acknowledgeDataNotice] == true)
        clientStatus(c, service, person)
    }

    generalEndpoint(
        ACNV.messagePath,
        "Sends the configuration assistant a message, starting a turn, and answers at once: poll the conversation for what " +
            "comes of it. A new conversation when no conversationId is given. Refused, with an errorCode, when the " +
            "assistant is not on for the client, it has no sandbox, its allowance is spent, the caller has sent as many " +
            "messages this hour as the assistant takes, or a turn is still running in the conversation.",
        HttpMethod.POST,
        outputRef = ACNV.startedType,
        inputFields = {
            field(ACNV.conversationId, "The caller's own conversation to go on with; absent to begin one.")
            field(ACNV.clientMessageId, "The page's own id for this message, so sending it again starts no second turn.", required = true)
            field(ACNV.text, "What the administrator writes.", required = true) { longText = true }
        },
        sessionOnly = true,
    ) { c, request ->
        AssistantTurns.start(
            c, AssistantService.get(c), request[ACNV.conversationId].toOptStr()?.ifBlank { null },
            request[ACNV.clientMessageId].toOptStr()?.trim()?.ifEmpty { null }
                ?: throw KdrException.mkInput("A ${ACNV.clientMessageId} is required."),
            request[ACNV.text].toOptStr().orEmpty(),
        )
    }

    generalEndpoint(
        ACNV.conversationPath,
        "One conversation in the caller's client, theirs or another administrator's (which they may read but not go on " +
            "with): its messages after afterSeq (all of them when absent), and its turns -- what the assistant page polls " +
            "while a turn runs.",
        HttpMethod.GET,
        outputRef = ACNV.conversationType,
        inputFields = {
            field(ACNV.conversationId, "The conversation.", required = true)
            field(ACNV.afterSeq, "Only the messages after this one.") { type = SCT.integer }
        },
        polled = true,
        sessionOnly = true,
    ) { c, request ->
        val conversationId = request[ACNV.conversationId].toOptStr().orEmpty()
        val person = AssistantTurns.personOf(c)
        AssistantTurns.recoverLapsed(c, AssistantTurns.clientConversation(c, person, conversationId))
        val conversation = AssistantTurns.clientConversation(c, person, conversationId)
        mapOf(
            ACNV.conversation to summaryOf(c, conversation, person, authorsOf(c, listOf(conversation))),
            ACNV.messages to AssistantStore.messages(c, conversationId, request[ACNV.afterSeq].toOptLong() ?: 0).map { row ->
                val message = AssistantStore.messageOf(row)
                mapOf(
                    ACNV.seq to row[ACNV.seq], ACNV.turnId to row[ACNV.turnId], ACNV.role to message[MSG.role],
                    ACNV.content to AssistantHistory.blocksOf(message),
                )
            },
            ACNV.turns to AssistantStore.turnsOf(c, conversationId).map(::turnInfo),
        )
    }

    listEndpoint(
        ACNV.conversationsPath,
        "The conversations with the configuration assistant in the client the caller is signed in to -- or, signed in to its " +
            "sandbox, in the client itself -- most recent first: the caller's own, and its other administrators', which " +
            "the caller may read (each says which, and who held it).",
        outputRef = ACNV.summaryType,
        noLimit = true,
        sessionOnly = true,
    ) { c, _ ->
        val person = AssistantTurns.personOf(c)
        // Every conversation listed is in the one client: its version is worked out once.
        val version = AssistantPrompt.versionOf(c, person.client)
        val rows = AssistantStore.conversationsIn(c, person.client)
        val authors = authorsOf(c, rows)
        val items = rows.map { summaryOf(c, it, person, authors, version) }
        ListPage(items, items.size, false)
    }

    generalEndpoint(
        ACNV.cancelPath,
        "Asks the turn running in one of the caller's conversations to stop: it stops at its next step, answering any " +
            "tool call it had not run. Says whether there was a turn to stop.",
        HttpMethod.POST,
        outputRef = ACNV.cancelType,
        inputFields = { field(ACNV.conversationId, "The conversation.", required = true) },
        sessionOnly = true,
    ) { c, request -> AssistantTurns.cancel(c, request[ACNV.conversationId].toOptStr().orEmpty()) }
    type(ACNV.cancelType) {
        type = SCT.kObject
        description = "Whether a running turn was asked to stop."
        property(ACNV.conversationId, "The conversation.", required = true)
        property(ACNV.canceled, "Whether a turn was running, and was asked to stop.", required = true) { type = SCT.boolean }
    }

    generalEndpoint(
        ACNV.deletePath,
        "Deletes one of the caller's conversations: its messages and its title, and what they wrote in each of its turns, " +
            "which cannot be brought back. The turns themselves stay, with what they used, since the month's allowance is " +
            "reckoned from them. Refused while a turn runs in the conversation (errorCode " + ACNV.busyCode + "): stop it first.",
        HttpMethod.POST,
        outputRef = ACNV.deletedType,
        inputFields = { field(ACNV.conversationId, "The conversation.", required = true) },
        sessionOnly = true,
    ) { c, request -> AssistantTurns.delete(c, request[ACNV.conversationId].toOptStr().orEmpty()) }
    type(ACNV.deletedType) {
        type = SCT.kObject
        description = "A conversation deleted."
        property(ACNV.conversationId, "The conversation.", required = true)
        property(ACNV.deleted, "True: it is deleted.", required = true) { type = SCT.boolean }
    }
}

/**
 * [row], a stored conversation, as a listing shows it to [person]: read-only when the model declined it, or when it was
 * begun under another version than [version], the current one for its client; their own or not, and by whom, named from
 * [authors] (issue #1941).
 */
fun summaryOf(
    cxt: KdrCxt,
    row: Map<String, Any?>,
    person: AssistantPerson,
    authors: Map<Long, ConversationAuthor>,
    version: String = AssistantPrompt.versionOf(cxt, row[ASST.client].toString()),
): Map<String, Any?> {
    val userId = row[PF.userId].toOptLong()
    val author = userId?.let { authors[it] }
    return buildMap {
        put(ACNV.conversationId, row[ACNV.conversationId])
        put(ACNV.title, row[ACNV.title])
        put(ACNV.running, row[ATBL.runningTurnId] != null)
        put(ACNV.own, userId == person.userId)
        userId?.let { put(ACNV.authorId, it) }
        author?.name?.let { put(ACNV.authorName, it) }
        author?.email?.let { put(ACNV.authorEmail, it) }
        put(ACNV.readOnly, row[ACNV.readOnly] == true || row[ATBL.toolsetVersion] != version)
        put(PF.createdAt, row[PF.createdAt])
        put(PF.updatedAt, row[PF.updatedAt])
    }
}

/**
 * Who held a conversation (issue #1941), as the forms list's User column shows a form's owner: their [name], only when
 * they have one that is not their address, and their [email] -- null where the caller may not see it (issue #2046).
 */
class ConversationAuthor(val name: String?, val email: String?)

/**
 * The author of each of [rows] that can still be read, by user id, each read once, as the caller on [cxt] may see them
 * (issue #2046): never an address [VisitorPrivacy] withholds from a visitor of a shared demo (issue #2039), nor a guest's
 * placeholder address (issue #1993), which nothing shows. The name is the one others see the author by -- their own, a
 * visitor's `Visitor <userId>`, a guest's `Guest <id>` -- never one that looks like an address while the address is
 * withheld; and, when there is neither a name nor an address to show, a visitor's `Visitor <userId>` or else the plain
 * "An administrator". Each summary also carries the author's id ([ACNV.authorId]), which the picker groups by.
 *
 * Themes: #VPRIV, #GUEST.
 */
fun authorsOf(cxt: KdrCxt, rows: List<Map<String, Any?>>): Map<Long, ConversationAuthor> {
    val users = UserService.get(cxt)
    return rows.mapNotNull { it[PF.userId].toOptLong() }.distinct().mapNotNull { userId ->
        users.queryByUserId(cxt, userId)?.let { user ->
            val email = VisitorPrivacy.shownAddress(cxt, user)?.takeUnless { isGuestAddress(it) }
            // A name that is, or looks like, an address is withheld with the address, as a user field withholds one.
            val shown = user.shownName().trim().takeIf {
                it.isNotEmpty() && it != user.primaryId && (email != null || !UserFieldUsers.looksLikeAddress(it))
            }
            val unnamed = if (user.joinedAs != null) "${AuthUserRow.visitorNamePrefix}$userId" else AUTHW.unnamed
            val name = shown ?: if (email == null) unnamed else null
            userId to ConversationAuthor(name, email)
        }
    }.toMap()
}

/** What a conversation's author is called when there is neither a name nor an address to show (issue #2046). */
@Suppress("ConstPropertyName")
object AUTHW {
    const val unnamed = "An administrator"
}

/** [row], a stored turn, as the page reads it. */
fun turnInfo(row: Map<String, Any?>): Map<String, Any?> = buildMap {
    put(ACNV.turnId, row[ACNV.turnId])
    put(ACNV.text, row[ACNV.text])
    put(ACNV.status, row[ACNV.status])
    row[ACNV.stopReason]?.let { put(ACNV.stopReason, it) }
    row[ACNV.note]?.let { put(ACNV.note, it) }
    put(ACNV.steps, row[ACNV.steps].toOptLong() ?: 0)
    put(ACNV.weighted, row[ACNV.weighted].toOptLong() ?: 0)
    row[ASST.model]?.let { put(ASST.model, it) }
    put(ACNV.startedAt, row[PF.createdAt])
    row[ACNV.endedAt]?.let { put(ACNV.endedAt, it) }
}

/**
 * What the page shows [person] before anything is sent (issue #1527). The allowance as a share, never its amount: what
 * the budget is in money is the operator's, and a share says what the page needs -- how close the client is to its end.
 */
fun clientStatus(cxt: KdrCxt, service: AssistantService, person: AssistantPerson): Map<String, Any?> {
    val client = person.client
    val budget = service.budgetOf(service.clientRow(cxt, client))
    val used = service.usedThisMonth(cxt, client)
    // The deployment's ceiling on every self-serve client together (issue #2047) spends this client's allowance too.
    val ceilingReached = service.selfServeCeilingReached(cxt, client)
    return mapOf(
        ASST.client to client,
        ACNV.on to service.isOn(cxt, client),
        ACNV.offered to service.offeredTo(cxt, client),
        ACNV.clientName to (ClientService.get(cxt).known(client)?.name ?: client),
        ACNV.hasSandbox to SandboxAccess.hasSandbox(cxt, client),
        ACNV.definedInCode to (ClientService.get(cxt).originOf(client) == GedraConfigOrigin.source),
        ACNV.inSandbox to (person.sandboxUser != null),
        ACNV.usedShare to if (budget > 0 && !ceilingReached) used.toDouble() / budget else 1.0,
        ACNV.spent to (used >= budget || ceilingReached),
        ACNV.siteSpent to ceilingReached.takeIf { it },
        ACNV.guestNote to guestNoteFor(cxt),
        ACNV.resetsAt to AssistantService.nextMonthStart(cxt.now()),
        ASST.dataNotice to DATA.notice,
    )
}

/**
 * What the assistant page tells a guest (issue #2047), or null for anyone else: that a guest's allowance is small, and
 * that registering with an email address -- and making a client of their own then -- gets a larger one, followed by the
 * deployment's own promise about that address (the `auth` file's `privacy.promise`, issue #2040), so the page says no
 * more about it than the deployment does. Markdown.
 *
 * Theme: #GUEST.
 */
fun guestNoteFor(cxt: KdrCxt): String? {
    if (!GuestRules.isGuest(cxt)) return null
    val promise = MarkdownFragmentService.get(cxt).resolveFragment(cxt, AFRAG.auth, AUTHP.privacyNs, AUTHP.promise)
        ?.trim()?.ifEmpty { null }
    return listOfNotNull(ASTW.guestAllowance, promise).joinToString("\n\n")
}

/** The assistant page's words the server sends (issue #2047). */
@Suppress("ConstPropertyName")
object ASTW {
    const val guestAllowance =
        "As a guest, your client's assistant has a small monthly allowance. For a larger one, register with your email " +
            "address and make a client of your own."
}
