package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.home.HCARD
import com.dynamicruntime.common.home.HMENU
import react.ChildrenBuilder
import react.dom.html.ReactHTML.a
import react.dom.html.ReactHTML.p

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
 * What the Forms card says of [count] (issue #2131), in the client's [words] for a form: "24 forms", or "3 forms in Acme"
 * where the count is of [client] alone. Null for none, which is nothing to say. Pure, and covered under `jsNodeTest`.
 */
fun formsCountText(count: Int, client: ConfinedClient?, words: FormWords): String? =
    if (count <= 0) null else words.count(count) + client?.let { " in ${it.name}" }.orEmpty()

/** The forms listing narrowed to [client]: the forms a count confined to it is of. Pure. */
fun clientFormsRoute(client: ConfinedClient): List<Pair<String, String>> =
    listOf(HP.page to HMENU.pageForms, EI.client to client.id)

/**
 * How many forms the caller may see, as Home's Forms card says it ([formsCountText]), or null while it is read, when it
 * cannot be, when there are none, or when no card in [cards] asks for it -- then nothing is read ([useCardRead], which
 * says what [decidedAt] is). [client] confines it for a caller who sees across clients.
 */
fun useFormsCount(cards: List<HomeCard>, decidedAt: Int, client: ConfinedClient?): String? {
    val words = useShellFacts().formWords
    val count = useCardRead(cards.any { it.kind == HCARD.kindClientForms }, decidedAt, client?.id, "how many forms there are") {
        parseFormsCount(Http.getApi(GEP.formDocs + queryString(formsCountQuery(client))))
    }
    return count?.let { formsCountText(it, client, words) }
}

/**
 * The Forms card's count (issue #2131). Words alone for the caller's one client, whose forms the card's own link opens;
 * for a count confined to [client], a link to that client's, since the card's opens every client's.
 */
fun ChildrenBuilder.formsCountBody(text: String, client: ConfinedClient?) {
    p {
        if (client == null) {
            +text
        } else {
            a { href = routeHref(clientFormsRoute(client)); +text }
        }
    }
}
