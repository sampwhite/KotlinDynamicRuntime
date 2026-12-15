package com.dynamicruntime.common.uiblock

import com.dynamicruntime.common.cfact.CFactPredicate
import com.dynamicruntime.common.cfact.CallerCfacts
import com.dynamicruntime.common.cfact.analyzeCFactOrAlways
import com.dynamicruntime.common.cfact.parseCFactOrAlways
import com.dynamicruntime.common.content.FragmentSource
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.content.pageDocumentIds
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.GID
import com.dynamicruntime.common.gedra.GedraConfigIssue
import com.dynamicruntime.common.gedra.issue
import com.dynamicruntime.common.gedra.reportConfigProblem
import com.dynamicruntime.common.home.HACT
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.startup.ServiceInitializer
import com.dynamicruntime.common.util.isVariableName
import com.dynamicruntime.common.util.toOptStr
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves a UiBlock for a caller (issue #457): the layers merged for their client, then the items whose
 * conditions they do not satisfy taken out.
 *
 * ### Two stages, at two binding times
 *
 * **Merging** depends only on the layers, which are fixed at boot, so it is done once per (block, client) and
 * cached. **cfact resolution** depends on who is calling and cannot be cached at all. Splitting them is what
 * keeps the per-request work to one walk of a small map.
 *
 * ### Why the backend resolves the conditions
 *
 * The frontend receives what it may see; an item whose condition did not match is simply **absent**, exactly
 * as the menu behaves today. Sending expressions instead would mean sending the caller's cfact set with them,
 * which puts `isAdmin` -- and whatever private vocabulary a client registered -- on the wire. Fragment
 * references go the other way and are left for the frontend, because they resolve against copy it has already
 * cached; see `docs/design/ui-block.md`.
 */
class UiBlockService : ServiceInitializer {
    override val serviceName: String = UiBlockService.serviceName

    /** Merged content per `blockId|client`, computed once. */
    private val mergedCache = ConcurrentHashMap<String, MergedUiBlock>()

    /** Parsed predicates per `client|expression`, so an expression is parsed once however often it is read. */
    private val predicateCache = ConcurrentHashMap<String, CFactPredicate>()

    /**
     * Checks every UiBlock at boot (issue #457) -- here rather than at first use, because a block is read while a
     * page is being built, and a page is the worst place to discover a typo. A fault costs only its layer (issue
     * #841): an overlay at fault is dropped, under the check mode of the config holding it, and a component's own
     * block refuses the boot outside production.
     *
     * These are checked, each a mistake that otherwise fails silently:
     *
     * - **An overlay naming a block nobody registered.** Nothing would fail: the overlay would merge onto
     *   nothing and its content would never be served, so the customer-specific item simply never appears.
     * - **Every cfact expression, against every client's registry.** A bad name is refused at parse, and this
     *   is where every expression is parsed for the first time. Per client, because the vocabulary varies by
     *   client (issue #455) and an expression valid globally may name nothing at one customer.
     * - **A page an `openPage` call names** (issue #1796), which must be one of the page documents of the client
     *   whose layer names it; otherwise its menu item opens a page that is not there.
     * - **A page an action's string names** (issue #1909), which must be one an action may name (`UiPages`);
     *   otherwise choosing it opens Home. An address given for a name is told the name.
     */
    override fun checkInit(cxt: KdrCxt) {
        val sources = registeredUiBlocks(cxt)
        if (sources.isEmpty()) {
            return
        }
        val kept = dropFaultyOverlays(cxt, sources, sources)
        if (kept.size != sources.size) cxt.instanceConfig.put(UIB.registryKey, kept)
    }

    /**
     * Reports each fault in [sources] under the check mode of the config holding it (issue #841), and returns
     * [sources] without the **overlays** at fault -- the smallest drop: the block then serves as it did before the
     * overlay, where the overlay's own content was the problem. Only faults of [judged] layers are acted on (a
     * reload judges the client's new overlays, not the rest again). A fault in a component's **base** block is a
     * source problem: it refuses the boot outside production, and in production is reported and the block kept,
     * since there is nothing narrower to drop.
     */
    private fun dropFaultyOverlays(
        cxt: KdrCxt,
        sources: List<UiBlockSource>,
        judged: List<UiBlockSource>,
        allowedFor: (String?) -> Set<String> = { client -> SchemaService.get(cxt).cfactsFor(client).names },
        pagesFor: (String?) -> Set<String>? = { client ->
            pageDocumentIds(MarkdownFragmentService.registeredFragmentSources(cxt), client)
        },
    ): List<UiBlockSource> {
        val pages = HashMap<String?, Set<String>?>()
        val faults = uiBlockFaults(sources, allowedFor) { client -> pages.getOrPut(client) { pagesFor(client) } }
        val configs = SchemaCollector.get(cxt)?.gedraConfigs?.configs.orEmpty()
        val dropped = mutableListOf<UiBlockSource>()
        val issues = mutableListOf<GedraConfigIssue>()
        for (fault in faults) {
            val layer = fault.layer
            if (judged.none { it === layer } || dropped.any { it === layer }) continue
            val overlay = layer.isOverlay
            val degradedTo = if (overlay) {
                "Dropping ${layer.origin}'s overlay of UiBlock '${layer.blockId}'; the block serves without it."
            } else {
                "Keeping UiBlock '${layer.blockId}' as it is."
            }
            val holder = configs.firstOrNull { cfg -> cfg.uiBlocks.any { it === layer } }
            val issue = holder?.issue(fault.message, degradedTo, GCEL.uiBlock, layer.blockId)
                ?: GedraConfigIssue(
                    fault.message, degradedTo, client = layer.client ?: GID.globalClient,
                    elementKind = GCEL.uiBlock, elementId = layer.blockId,
                )
            reportConfigProblem(cxt, issue, issues)
            if (overlay) dropped.add(layer)
        }
        return sources.filter { s -> dropped.none { it === s } }
    }

    /**
     * [blockId] as this caller should see it: merged for their client, with everything their cfacts do not
     * satisfy removed. Null when nothing registers the block.
     */
    fun resolve(cxt: KdrCxt, blockId: String, targetFacts: Set<String> = emptySet()): Map<String, Any?>? =
        resolveAll(cxt, listOf(blockId), CallerCfacts.assemble(cxt, targetFacts))[blockId]

    /**
     * Each of [blockIds] as this caller should see it, as [resolve] gives one (issue #1636), judged on [facts] -- the
     * caller's cfacts assembled once for every block, rather than once per block. What a response carrying several
     * blocks reads them through: the shell config, which is polled, carries the menu and the home cards, and sends the
     * frontend the same [facts] (issue #1793). [facts] must be [cxt]'s own; a set assembled for another request is
     * refused.
     */
    fun resolveAll(
        cxt: KdrCxt,
        blockIds: List<String>,
        facts: CallerCfacts = CallerCfacts.assemble(cxt),
    ): Map<String, Map<String, Any?>?> {
        if (!facts.isFor(cxt)) {
            throw KdrException("The cfacts UiBlocks are resolved on were assembled for another request than the one resolving them.")
        }
        return blockIds.associateWith { blockId ->
            val merged = merged(cxt, blockId, cxt.client)
            if (!merged.found) return@associateWith null
            val client = merged.client
            filterByCFacts(merged.content, facts.present) { expression ->
                predicateCache.getOrPut("${client ?: ""}|$expression") {
                    parseCFactOrAlways(expression, SchemaService.get(cxt).cfactsFor(client).names)
                }
            }
        }
    }

    /**
     * [blockId] merged **for [client]** -- or for everybody with a null client -- before any caller's cfacts are
     * applied, from the same cache [resolve] reads (issue #916). A client that overlays nothing merges to the shared
     * content, so it gets no variant of its own, and the result's `client` says which was served. Never null: a
     * block nothing registers comes back with `found` false.
     */
    fun merged(cxt: KdrCxt, blockId: String, client: String?): MergedUiBlock {
        val sources = registeredUiBlocks(cxt).filter { it.blockId == blockId }
        val forClient = client.takeIf { c -> sources.any { it.client == c } }
        return mergedCache.getOrPut("$blockId|${forClient ?: ""}") { mergeUiBlock(blockId, sources, forClient) }
    }

    /**
     * Swaps [removed] for [added] among [client]'s UiBlock overlays and forgets that client's merges and parsed
     * predicates (issue #616). Only the layers named are withdrawn, matched by identity, so a client's
     * source-code overlays stay while its stored ones are replaced. The predicates go too, and must: they were
     * parsed against the client's cfact **names**, and a reload can change that vocabulary, so a predicate kept
     * across it could name a cfact the client no longer declares. Shared entries and other clients' are
     * untouched. Called under the reload lock.
     *
     * Theme: #RELSY.
     */
    fun reloadClient(cxt: KdrCxt, client: String, removed: List<UiBlockSource>, added: List<UiBlockSource>) {
        val kept = registeredUiBlocks(cxt).filter { held -> removed.none { it === held } }
        // The client's new overlays are judged as the boot judges them (issue #841) -- before, a reload took them
        // unchecked -- and one at fault is dropped rather than served.
        cxt.instanceConfig.put(UIB.registryKey, dropFaultyOverlays(cxt, kept + added, added))
        mergedCache.keys.removeIf { it.endsWith("|$client") }
        predicateCache.keys.removeIf { it.startsWith("$client|") }
    }

    /**
     * A trial of [client]'s candidate UiBlock overlays (issue #843): [added] in place of [removed], judged as a
     * reload judges them -- the client's expressions against its candidate [cfactNames] -- with every finding going
     * to the trial's capture and nothing registered.
     */
    fun trialClient(
        cxt: KdrCxt,
        client: String,
        removed: List<UiBlockSource>,
        added: List<UiBlockSource>,
        cfactNames: Set<String>,
        /** The candidate fragment layers, the trial's of [MarkdownFragmentService]: a page a menu item opens is in them. */
        fragments: List<FragmentSource>,
    ) {
        if (added.isEmpty()) return
        val sources = registeredUiBlocks(cxt).filter { held -> removed.none { it === held } } + added
        dropFaultyOverlays(
            cxt, sources, added,
            allowedFor = { c -> if (c == client) cfactNames else SchemaService.get(cxt).cfactsFor(c).names },
            pagesFor = { c -> pageDocumentIds(fragments, c) },
        )
    }

    @Suppress("ConstPropertyName")
    companion object {
        const val serviceName = "UiBlockService"

        fun get(cxt: KdrCxt): UiBlockService =
            cxt.instanceConfig.get(serviceName) as? UiBlockService
                ?: throw KdrException("The $serviceName is not available on this node.")

        /** Every UiBlock layer this node carries, collected at boot by `InstanceRegistry`. */
        fun registeredUiBlocks(cxt: KdrCxt): List<UiBlockSource> =
            (cxt.instanceConfig.get(UIB.registryKey) as? List<*>)?.filterIsInstance<UiBlockSource>() ?: emptyList()
    }
}

/**
 * Everything wrong with [sources], as messages (issue #457) -- the pure half of [UiBlockService.checkInit].
 *
 * Takes [allowedFor] and [pagesFor] rather than reading a service, for the reason `SchemaService.checkOptionsSources` does:
 * a test can then ask what a real set of blocks would say when checked against a vocabulary that is missing
 * something, which is the only way to see that the walk reaches the expressions at all rather than quietly
 * finding nothing.
 *
 * Every problem is collected before any is reported, so somebody fixing a block sees all of them in one boot.
 */
fun uiBlockProblems(
    sources: List<UiBlockSource>,
    allowedFor: (String?) -> Set<String>,
    pagesFor: (String?) -> Set<String>? = { null },
): List<String> = uiBlockFaults(sources, allowedFor, pagesFor).map { it.message }

/**
 * One problem [uiBlockFaults] found, and the **layer** it is attributed to (issue #841) -- the overlay that
 * introduced it, or the base block when it is there without any overlay -- so the caller can drop that layer alone.
 */
class UiBlockFault(val layer: UiBlockSource, val message: String)

/**
 * [uiBlockProblems] with each problem attributed to the layer that holds it (issue #841). A problem found in a
 * client's merged block that the shared merge does not have came from the client's overlay; one the shared merge
 * has too is the base block's, and is reported once rather than again for every client.
 */
fun uiBlockFaults(
    sources: List<UiBlockSource>,
    allowedFor: (String?) -> Set<String>,
    /**
     * The page documents a client is served ([pageDocumentIds]), which an `openPage` call must name (issue #1796); null
     * where none can be known, which checks only that the page is named by a name.
     */
    pagesFor: (String?) -> Set<String>? = { null },
): List<UiBlockFault> {
    val problems = mutableListOf<UiBlockFault>()
    val declared = sources.filter { !it.isOverlay }.map { it.blockId }.toSet()
    for (overlay in sources.filter { it.isOverlay }) {
        if (overlay.blockId !in declared) {
            problems.add(
                UiBlockFault(
                    overlay,
                    "The overlay of UiBlock '${overlay.blockId}' from ${overlay.origin} names a block nothing " +
                        "registers. It would merge onto nothing and never be served.",
                ),
            )
        }
    }
    // Actions are checked once per layer rather than per client: the vocabulary is hardwired in shared code
    // (`UiActions`, and `UiPages` for a route, issue #1909), so unlike a cfact name it cannot differ between customers. A
    // page an `openPage` names can, so it is looked for in the pages of the layer's own client (issue #1796).
    for (source in sources) {
        val at = "UiBlock '${source.blockId}' (${source.origin})"
        collectRoutes(source.content).forEach { page -> routeProblem(page)?.let { problems.add(UiBlockFault(source, "$at $it")) } }
        collectCalls(source.content).forEach { call ->
            val name = call.first() as String
            val arity = call.size - 1
            val declared = UiActions.forName(name)
            when {
                declared == null -> problems.add(
                    UiBlockFault(
                        source,
                        "$at calls '$name', which no frontend function declares. A name nothing implements is a click " +
                            "that does nothing.",
                    ),
                )
                declared.arity != arity -> problems.add(
                    UiBlockFault(source, "$at calls '$name' with $arity parameter(s); it takes ${declared.arity}."),
                )
                declared == HACT.openPage -> openPageProblem(call[1], pagesFor(source.client))?.let {
                    problems.add(UiBlockFault(source, "$at $it"))
                }
            }
        }
    }
    // Every scope a block is ever resolved for: the shared one, and each client that overlays something. Per
    // client because the vocabulary varies by client (issue #455), so an expression valid globally may name
    // nothing at one customer -- and that customer is who would find out.
    val clients = listOf<String?>(null) + sources.mapNotNull { it.client }.distinct()
    for (blockId in declared) {
        val base = sources.first { !it.isOverlay && it.blockId == blockId }
        // What the shared merge finds, with the client naming stripped: a client scope finding the same is the
        // base block's problem, not the client's overlay's.
        var shared = emptySet<String>()
        for (client in clients) {
            val merged = mergeUiBlock(blockId, sources, client)
            val allowed = allowedFor(client)
            val found = mutableListOf<String>()
            collectExpressions(merged.content).forEach { expression ->
                analyzeCFactOrAlways(expression, allowed).problems.firstOrNull()?.let {
                    val where = blockId + (client?.let { c -> " (client '$c')" } ?: "")
                    found.add("UiBlock '$where': ${it.message}")
                }
            }
            // Parenting is a property of the merged structure, not the caller (cfacts have not been applied
            // yet, so every item is present) -- but a client overlay can add an item with a bad parent, so it
            // is checked per client like the expressions above.
            found.addAll(collectParentIssues(merged, client))
            found.addAll(collectBarIssues(merged, client))
            if (client == null) {
                shared = found.toSet()
                found.forEach { problems.add(UiBlockFault(base, it)) }
                continue
            }
            val overlay = sources.firstOrNull { it.isOverlay && it.blockId == blockId && it.client == client }
            for (message in found) {
                val layer = if (message.replace(" (client '$client')", "") in shared) base else overlay ?: base
                problems.add(UiBlockFault(layer, message))
            }
        }
    }
    return problems
}

/**
 * Every parenting problem in [merged] (issue #517) -- the boot check behind [UIB.parentId], the mirror of
 * `ClientCheck`'s one-level extension rule for menu-style drill-downs.
 *
 * Walked over each array the base keys by a primary field ([MergedUiBlock.arrayKeys]), so it is general over
 * any keyed array rather than knowing about menus. For each item that names a [UIB.parentId]:
 *  - the named parent must be **another item in that same array** (a typo or a dropped-elsewhere id is refused,
 *    not silently rendered parentless);
 *  - it must not name **itself**;
 *  - the parent must be **top-level** -- carry no parentId of its own, since nesting is one level.
 *
 * And separately: an item that **is** a parent (some sibling names it) must carry no [UIB.action], because a
 * drill-down draws a parent as a group header and would silently discard its route or call.
 */
fun collectParentIssues(merged: MergedUiBlock, client: String? = null): List<String> {
    val problems = mutableListOf<String>()
    val where = merged.blockId + (client?.let { " (client '$it')" } ?: "")
    for ((path, keyField) in merged.arrayKeys) {
        val items = (arrayAtPath(merged.content, path) ?: continue)
            .filterIsInstance<Map<*, *>>().map { asObject(it) }
        val byId = items.associateBy { it[keyField].toOptStr() }
        // An item is a parent iff some sibling names it; such an item must not also carry an action of its own.
        val referencedParents = items.mapNotNull { it[UIB.parentId].toOptStr() }.toSet()
        for (item in items) {
            val id = item[keyField].toOptStr()
            if (id != null && id in referencedParents && item[UIB.action] != null) {
                problems.add(
                    "UiBlock '$where': item '$id' in array '$path' has children and its own action. A parent " +
                        "is drawn as a group header, so its action would be silently discarded -- give the " +
                        "action to a child, or drop the children.",
                )
            }
            val parentId = item[UIB.parentId].toOptStr() ?: continue
            val parent = byId[parentId]
            when {
                parent == null -> problems.add(
                    "UiBlock '$where': item '$id' in array '$path' names parent '$parentId', which no item in " +
                        "that array declares. A child whose parent is absent would render parentless.",
                )
                parentId == id -> problems.add(
                    "UiBlock '$where': item '$id' in array '$path' names itself as its parent.",
                )
                parent[UIB.parentId].toOptStr() != null -> problems.add(
                    "UiBlock '$where': item '$id' in array '$path' nests under '$parentId', which itself has a " +
                        "parent. Nesting is one level: a child is drawn under a top-level item, not under " +
                        "another child.",
                )
            }
        }
    }
    return problems
}

/**
 * Every item in [merged] marked for the app bar ([HFLD.inBar], issue #2117) that the bar could not draw: one that opens no
 * page, being a group header or a call, or one whose mark is not a boolean. The bar would leave it out without a word. Over
 * the keyed arrays, as [collectParentIssues] is, and on the merged block, since an overlay may mark an item it says
 * nothing else of.
 */
fun collectBarIssues(merged: MergedUiBlock, client: String? = null): List<String> {
    val where = merged.blockId + (client?.let { " (client '$it')" } ?: "")
    return merged.arrayKeys.flatMap { (path, keyField) ->
        arrayAtPath(merged.content, path).orEmpty().filterIsInstance<Map<*, *>>().map { asObject(it) }.mapNotNull { item ->
            val at = "UiBlock '$where': item '${item[keyField].toOptStr()}' in array '$path'"
            when (val mark = item[HFLD.inBar]) {
                null, false -> null
                true -> if (item[UIB.action] is String) null else {
                    "$at is marked '${HFLD.inBar}', but its action opens no page. The app bar shows a link to a page, never " +
                        "a group header or a call, so it would not be drawn."
                }
                else -> "$at gives '${HFLD.inBar}' as '$mark'; it is true or false."
            }
        }
    }
}

/** The array at a dotted [path] from [content]'s root (`"nav.items"`), or null if the path names no array. */
private fun arrayAtPath(content: Map<String, Any?>, path: String): List<*>? {
    var node: Any? = content
    for (segment in path.split(".")) {
        node = (node as? Map<*, *>)?.get(segment) ?: return null
    }
    return node as? List<*>
}

/**
 * Removes every object whose [UIB.cfactExpression] expression is not satisfied by [present], and puts each
 * **selector** ([UIB.select], issue #788) in place of the first of its branches that is.
 *
 * **Recursive, and keyed on the presence of the field rather than on where the object sits.** One rule, so a
 * UiBlock can grow a shape the resolver has never seen -- a section, an action inside an item -- and its
 * conditions work without this learning about it. An object dropped from an array is removed; an object
 * dropped from a field leaves that field absent. A selector is the ordered sibling of the same rule: a selector
 * none of whose branches matches is dropped exactly like an object whose condition failed.
 *
 * A selector is resolved wherever it sits -- including at [node] itself, which then stands for its chosen branch
 * (or for nothing, an empty object, when no branch applies). The root's own condition is not consulted, as it
 * never has been: whether to resolve a node at all is the caller's question.
 */
fun filterByCFacts(
    node: Map<String, Any?>,
    present: Set<String>,
    predicate: (String) -> CFactPredicate,
): Map<String, Any?> {
    if (node.containsKey(UIB.select)) {
        return chooseBranch(node, present, predicate)?.let { filterByCFacts(it, present, predicate) } ?: emptyMap()
    }
    val out = LinkedHashMap<String, Any?>()
    for ((key, value) in node) {
        // Neither the condition nor the order travels. Both have already done their work by now -- the
        // condition decided whether this object is here at all, and the order decided where it sits in an
        // array that is now sorted -- and shipping them would put the caller's vocabulary on the wire and
        // invite a frontend to re-sort a list the backend already ordered.
        if (key == UIB.cfactExpression || key == UIB.displayOrder) continue
        when (value) {
            is Map<*, *> -> resolveObject(asObject(value), present, predicate)?.let { out[key] = it }
            is List<*> -> out[key] = value.mapNotNull { element ->
                if (element is Map<*, *>) resolveObject(asObject(element), present, predicate) else element
            }
            else -> out[key] = value
        }
    }
    return out
}

/**
 * [node] as the caller sees it, or null when it is absent for them: its own condition first, then -- when it is a
 * selector -- the first branch whose condition holds, taken in its place (a branch may itself be a selector, so
 * the choice repeats, to a bounded depth), and finally its contents filtered by the same rules.
 */
private fun resolveObject(
    node: Map<String, Any?>,
    present: Set<String>,
    predicate: (String) -> CFactPredicate,
): Map<String, Any?>? {
    if (!matches(node, present, predicate)) {
        return null
    }
    val chosen = chooseBranch(node, present, predicate) ?: return null
    return filterByCFacts(chosen, present, predicate)
}

/**
 * [node] with every selector it *is* resolved away: when it carries [UIB.select], the first branch whose condition
 * holds, repeated while that branch is itself a selector (to a bounded depth); otherwise [node] unchanged. Null when
 * a selector has no branch that applies. The one place a selector is chosen, so a root and a child agree.
 */
private fun chooseBranch(
    node: Map<String, Any?>,
    present: Set<String>,
    predicate: (String) -> CFactPredicate,
): Map<String, Any?>? {
    var chosen = node
    var depth = 0
    while (chosen.containsKey(UIB.select)) {
        if (++depth > maxSelectorDepth) {
            throw KdrException("A UiBlock selector nests more than $maxSelectorDepth deep; refusing to resolve it.")
        }
        chosen = (chosen[UIB.select] as? List<*>).orEmpty()
            .filterIsInstance<Map<*, *>>()
            .map { asObject(it) }
            .firstOrNull { matches(it, present, predicate) }
            ?: return null
    }
    return chosen
}

/** How deep selectors may nest directly inside one another -- far beyond any real use, and a guard on bad data. */
private const val maxSelectorDepth = 10

/** Whether [node]'s condition (if it states one) is satisfied; an object stating none always matches. */
private fun matches(node: Map<String, Any?>, present: Set<String>, predicate: (String) -> CFactPredicate): Boolean {
    val expression = node[UIB.cfactExpression].toOptStr() ?: return true
    return predicate(expression).matches(present)
}

/** Every call anywhere in [node], its function's name and then its parameters, for the boot check; routes are not calls. */
fun collectCalls(node: Map<String, Any?>): List<List<Any?>> {
    val out = mutableListOf<List<Any?>>()
    for ((key, value) in node) {
        when {
            key == UIB.action && value is List<*> -> if (value.firstOrNull() is String) out.add(value)
            value is Map<*, *> -> out.addAll(collectCalls(asObject(value)))
            value is List<*> -> value.forEach { if (it is Map<*, *>) out.addAll(collectCalls(asObject(it))) }
        }
    }
    return out
}

/**
 * Every route anywhere in [node], for the boot check: an action given as a string, a menu item's, a card's, or one of a
 * card's links' (issue #1909). An empty one is no action, as `parseUiAction` reads it.
 */
fun collectRoutes(node: Map<String, Any?>): List<String> {
    val out = mutableListOf<String>()
    for ((key, value) in node) {
        when {
            key == UIB.action && value is String -> if (value.isNotEmpty()) out.add(value)
            value is Map<*, *> -> out.addAll(collectRoutes(asObject(value)))
            value is List<*> -> value.forEach { if (it is Map<*, *>) out.addAll(collectRoutes(asObject(it))) }
        }
    }
    return out
}

/**
 * What is wrong with an action's string [page] (issue #1909), or null when it names a page an action may name
 * ([UiPages]). Choosing one that names none opens Home, and nothing says why. An address given where the name belongs is
 * told the name.
 */
private fun routeProblem(page: String): String? {
    if (UiPages.forName(page) != null) return null
    val addressed = UiPages.forAddress(page)
    return when {
        addressed != null ->
            "opens '$page', which is a page's address and not its name. Give its name, '${addressed.page}': as it is, " +
                "choosing it opens Home."
        page == HMENU.pagePage ->
            "opens '$page', which needs the key of the page to open. A page of the client's own is opened with a call: " +
                "[\"${HACT.openPage.name}\", \"<key>\"]."
        else ->
            "opens '$page', which names no page. An action's string is a page's name, such as '${HMENU.pageForms}' (the " +
                "menu and home cards guide lists those a client's people may be sent to); as it is, choosing it opens Home."
    }
}

/**
 * What is wrong with an `openPage` call naming [page] (issue #1796), or null: the page must be named by a name, since
 * the frontend opens nothing else, and be one of [pages], the page documents its client is served, when they are known.
 * A menu item opening a page that is not there shows that there is no such page.
 */
private fun openPageProblem(page: Any?, pages: Set<String>?): String? {
    val id = page as? String
    return when {
        id == null || !id.isVariableName() ->
            "opens the page '$page', which is not a name: letters, digits, and underscores, as a key of " +
                "the `${HFRAG.home}` file's page documents is. The frontend opens nothing for it."
        pages != null && id !in pages ->
            "opens the page '$id', which the `${HFRAG.home}` file's page documents (`${HFRAG.pageNs}`) do not have for " +
                "this client, so the item would open a page that is not there."
        else -> null
    }
}

/** Every cfact expression anywhere in [node], for the boot check. */
fun collectExpressions(node: Map<String, Any?>): List<String> {
    val out = mutableListOf<String>()
    for ((key, value) in node) {
        when {
            key == UIB.cfactExpression -> value.toOptStr()?.let { out.add(it) }
            value is Map<*, *> -> out.addAll(collectExpressions(asObject(value)))
            value is List<*> -> value.forEach { if (it is Map<*, *>) out.addAll(collectExpressions(asObject(it))) }
        }
    }
    return out
}

@Suppress("UNCHECKED_CAST")
private fun asObject(map: Map<*, *>): Map<String, Any?> = map as Map<String, Any?>
