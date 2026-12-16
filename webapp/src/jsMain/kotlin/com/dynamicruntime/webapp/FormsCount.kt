package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.home.HCARD
import com.dynamicruntime.common.home.HMENU

/**
 * The client a card's read is confined to, for a caller who sees across clients: Home asks about where they are, never
 * every form of the deployment. [name] is how people know it.
 */
data class ConfinedClient(val id: String, val name: String)

/** The client [config]'s caller is in when they see across clients ([ConfinedClient]); null for anyone else. Pure. */
fun confinedClientOf(config: HomeConfig?): ConfinedClient? {
    val id = config?.takeIf { it.canSeeAllClients }?.user?.client ?: return null
    return ConfinedClient(id, config.users.firstOrNull { it.isCurrent }?.clientName ?: id)
}

/**
 * The forms listing's query for its count (issue #2131), one row of it, since the answer says how many there are in all --
 * confined to [client] when given: for a caller who sees across clients, the listing would read every client's forms. Pure.
 */
fun formsCountQuery(client: ConfinedClient?): Map<String, Any?> =
    mapOf(EP.limit to 1) + listOfNotNull(client?.let { EI.client to it.id })

/** How many forms the listing's answer [resp] says there are; null when it does not say. Pure. */
fun parseFormsCount(resp: Map<String, Any?>): Int? = (resp[EP.numAvailable] as? Number)?.toInt()

/**
 * How many forms there are ([total]), for the Forms card's links ([formsCountLinks]): in [client] alone when the read was
 * confined to it, with the client's [words] for a form.
 */
class FormsCount(val total: Int, val client: ConfinedClient?, val words: FormWords)

/**
 * The Forms card's [links] with [count] in them (issue #2131): in the words of the link that opens the forms listing,
 * "Forms (24)", as the listing's own toggle says what waits. That link opens every client's forms for a caller who sees
 * across clients, so a count confined to one client is a link of its own beside it, "3 forms in Acme", to that client's.
 * Unchanged with no count to say -- none read, or no forms -- and where the card has no link to the listing. Pure, and
 * covered under `jsNodeTest`.
 */
fun formsCountLinks(links: List<HomeCardLinkView>, count: FormsCount?): List<HomeCardLinkView> {
    if (count == null || count.total <= 0 || links.none { it.page == HMENU.pageForms }) return links
    val client = count.client
        ?: return links.map { if (it.page == HMENU.pageForms) HomeCardLinkView("${it.label} (${count.total})", it.page, it.params) else it }
    val label = "${count.words.count(count.total)} in ${client.name}"
    return links + HomeCardLinkView(label, HMENU.pageForms, listOf(EI.client to client.id))
}

/**
 * Whether [cards] have somewhere to say how many forms there are: a card that asks for it, with a link to the listing for
 * [formsCountLinks] to put it in, which an overlay may have left out. Pure, and covered under `jsNodeTest`.
 */
fun wantsFormsCount(cards: List<HomeCard>): Boolean =
    cards.any { card -> card.kind == HCARD.kindClientForms && card.links.any { it.page == HMENU.pageForms } }

/**
 * How many forms the caller may see, for Home's Forms card, or null while it is read, when it cannot be, or when [cards]
 * have nowhere to say it ([wantsFormsCount]) -- then nothing is read ([useCardRead], which says what [decidedAt] is).
 * [client] confines it for a caller who sees across clients. Read for [userId], the caller: a switch to another user, who
 * may be in another client or see fewer forms, shows no count until theirs is read.
 */
fun useFormsCount(cards: List<HomeCard>, decidedAt: Int, userId: Long?, client: ConfinedClient?): FormsCount? {
    val words = useShellFacts().formWords
    val total = useCardRead(wantsFormsCount(cards), decidedAt, userId?.toString(), "how many forms there are") {
        parseFormsCount(Http.getApi(GEP.formDocs + queryString(formsCountQuery(client))))
    }
    return total?.let { FormsCount(it, client, words) }
}
