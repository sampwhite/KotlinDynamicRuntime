package com.dynamicruntime.common.startup

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrSchemaStore
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.GCFG
import com.dynamicruntime.common.gedra.GU
import com.dynamicruntime.common.gedra.formDocsQueryDefName
import com.dynamicruntime.common.gedra.resolveColumns
import com.dynamicruntime.common.gedra.withSearchProperties
import com.dynamicruntime.common.gedra.workflow.searchKeywordsOf
import com.dynamicruntime.common.gedra.entryEditUnionDefs
import com.dynamicruntime.common.gedra.entryUnionDefs
import com.dynamicruntime.common.gedra.GedraConfigIssue
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.issue
import com.dynamicruntime.common.gedra.misplacedUnique
import com.dynamicruntime.common.gedra.nestedUniqueProblems
import com.dynamicruntime.common.gedra.reportConfigProblem
import com.dynamicruntime.common.gedra.supportedTraits
import com.dynamicruntime.common.naming.OWNR
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.naming.isClientNamespace
import com.dynamicruntime.common.overlay.OverlayMergeError
import com.dynamicruntime.common.schema.LogSchema
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SchGKeywords
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.authoritativeLayoutProblems
import com.dynamicruntime.common.schema.collectLayouts
import com.dynamicruntime.common.schema.analyzeSchemaTypes
import com.dynamicruntime.common.schema.isLayoutProblem
import com.dynamicruntime.common.schema.narrowingProblems
import com.dynamicruntime.common.schema.overlayDefs
import com.dynamicruntime.common.schema.withoutUnknownLayoutKeys
import com.dynamicruntime.common.schema.overlayTypeOutcome
import com.dynamicruntime.common.schema.pageFunctionsByType
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.schema.resolveExtensions
import com.dynamicruntime.common.util.toJsonMap
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.schema.writeFunctionProblems
import com.dynamicruntime.common.schema.skippedWriteFunction

/**
 * Builds the per-client schema variants at startup (issue #356).
 *
 * A variant is the global document with one client's overlays applied and **re-parsed**, never the global
 * `SchType` graph edited or cloned. See `overlayDefs` for why: a `$ref` is bound to an object pointer during
 * parsing, so re-parsing is what makes a reference to an altered type resolve to the altered form -- for
 * nested constructs, union branches, and array items alike -- with no traversal to get wrong.
 *
 * Endpoints and tables are **shared by reference** with the global store. `docs/design/client-definition.md` settles
 * that a variant carrying tables identical to global's is harmless and that sharing them is free; endpoints are the
 * same case, and the per-client generated endpoints (`buildClientEndpoints`, issue #387) are added to every store's
 * endpoint map afterward rather than changing what this does.
 *
 * The per-client entry unions are built here too, from `supportedTraits(client)`, but only where they differ
 * from global's (`changedUnions`). Applying a variant to a request happens elsewhere: `SchemaService.storeFor`
 * hands it out, and a client endpoint's request resolves its types against it.
 */
fun buildClientVariants(
    cxt: KdrCxt,
    collected: SchemaCollector,
    global: KdrSchemaStore,
    queryBase: Any?,
    /**
     * The clients present on this node, by id, with the definitions the client checks kept (issue #819) --
     * `ClientService.presentClients` at boot, the one client after its recheck on a reload, a trial's candidate.
     * Only these get a variant.
     */
    present: Map<String, ClientDef>,
    /**
     * Restrict the build to this one client (issue #616): a running-node reload rebuilds a single client's
     * variant off the current collector, over the very same per-client body the boot runs for every client --
     * so a reloaded variant and a booted one are the same computation. Null builds every present client.
     */
    onlyClient: String? = null,
    /**
     * What a client's own definitions are repaired against (issue #841): the registered options providers and the
     * `g-visibleWhen` check. A fault is dropped at the smallest grain -- a keyword, a message, a layout, one type
     * change -- and reported under the holding config's check mode, rather than refusing the boot or the reload.
     */
    repair: DefRepairContext,
    /**
     * Receives, per client, the types it declared that its variant dropped as not compiling (issue #841) -- what
     * `supportedTraits` must then leave out, since a trait whose type is gone cannot be supported.
     */
    droppedTypes: MutableMap<String, Set<String>>? = null,
): Map<String, KdrSchemaStore> {
    // Only a **present** client gets a variant (issue #819): one the client checks dropped, or one not enabled in
    // this environment, is not there -- nothing can reach it -- so building a variant from its rejected definition
    // would be work for nobody, and a store holding what the checks refused. Every present client is built, since
    // its definition alone may narrow the traits it supports; one varying nothing shares the global store.
    val clients = present.keys.let { all -> if (onlyClient == null) all else all.filter { it == onlyClient }.toSet() }
    if (clients.isEmpty()) {
        return emptyMap()
    }
    val queryName = formDocsQueryDefName()
    val issues = mutableListOf<GedraConfigIssue>()
    val out = LinkedHashMap<String, KdrSchemaStore>()
    for (client in clients) {
        val declared = collected.clientOverlays[client] ?: emptyMap()
        val narrowed = keepWhatNarrows(cxt, collected, client, global.defs, declared, issues)
        // Issue #841: a fault in the client's own definitions costs only itself. Keyword-level faults are repaired
        // on the raw definitions first, where a keyword can still be removed.
        var authored = repairKeywords(cxt, collected, client, global.defs, narrowed, repair, issues)
        // The client's extensions (issue #990): any that cannot be resolved against its composed document is dropped
        // and reported here, once, so the composition below resolves only what can be.
        authored = keepResolvableExtensions(cxt, collected, client, global.defs, authored, issues)
        // The client's forms-listing search fields (issue #538): its usage rules' parameters merged onto the
        // pristine query base -- never onto the global-augmented type, or an overriding client would inherit
        // global's parameters too. Folded in only when they differ from the global type, like the unions
        // below: a generated overlay returning only the difference, so an inheriting client shares the store.
        // Its columns are resolved against the global types here (issue #1508), which are its own when it alters
        // none -- the case where it shares the global store; one that alters a type has them resolved again,
        // against its own, once they are parsed below.
        val usages = collected.gedraConfigs.usagesFor(client)
        // And a parameter for each search keyword its workflows use (issue #1597), on its own endpoints only: the
        // shared listing's query type has none, being no one client's.
        val keywords = searchKeywordsFor(cxt, collected, client)
        val clientQuery = withSearchProperties(queryBase, resolveColumns(usages, global.types), keywords)
        val queryOverlay = if (clientQuery != global.defs[queryName]) mapOf(queryName to clientQuery) else emptyMap()
        // The unions and the query overlay are applied **after** the authored overlay, and so replace rather
        // than merge. `overlayDefs` is built for an authored alteration, where an unmentioned key means "leave
        // it as it was" -- exactly wrong for a type regenerated whole, whose absent `oneOf` is the statement
        // being made. Merged, the global `oneOf` would survive underneath and the client would go on
        // recognizing every trait. Each `+` is guarded so an empty generated set keeps `overlayDefs`'
        // identity result (a client varying nothing shares the global store rather than paying for a parse).
        // A function of the authored set, because the unions follow what the client overlaid and a repair below
        // can drop an alteration.
        val declaredNames = authored.keys.toSet()
        // The composed document, and why an extension in it could not be resolved -- which only a build leaving out
        // its base can cause, since the unresolvable ones were dropped above. The fault is the extension's, so the
        // build below leaves it out and reports it, as it does a type that will not compile.
        fun composeJudged(from: Map<String, Any?>): Pair<Map<String, Any?>, String?> {
            // A type the client declared and this build left out (it would not compile) takes its trait out of
            // the unions with it, or the unions would reference a type that is not there.
            val gone = (declaredNames - from.keys).filterTo(HashSet()) { it !in global.defs }
            val unions = changedUnions(cxt, collected, global, client, present.getValue(client), from.keys, gone)
            // Extensions resolve after the alterations (issue #990), so a client's extension of a global type extends
            // that type as this client has it. Identity when nothing extends, so an unvarying client still shares.
            val resolved = resolveExtensions(overlayDefs(global.defs, from))
            var composed: Map<String, Any?> = resolved.defs
            if (unions.isNotEmpty()) composed = composed + unions
            if (queryOverlay.isNotEmpty()) composed = composed + queryOverlay
            return composed to resolved.refused.values.firstOrNull()?.message
        }
        fun compose(from: Map<String, Any?>): Map<String, Any?> = composeJudged(from).first
        var defs = compose(authored)
        if (defs === global.defs) {
            // Identity, not equality: a client whose overlays all fell away -- or who declared none that
            // change anything -- shares the global store rather than paying for a parse that would produce
            // the same answer.
            continue
        }
        // A type change that will not compile is dropped, not the variant (issue #841); then a layout the client
        // wrote that names what its type lacks, or will not parse, is dropped and the variant re-parsed.
        val parsed = parseDroppingFaults(cxt, collected, client, authored, ::composeJudged, issues)
        authored = parsed.first
        var types = parsed.second
        defs = compose(authored)
        val gone = (declaredNames - authored.keys).filterTo(HashSet()) { it !in global.defs }
        if (gone.isNotEmpty()) droppedTypes?.set(client, gone)
        val layoutFree = dropFaultyLayouts(cxt, collected, client, global.defs, authored, defs, types, issues)
        if (layoutFree !== authored) {
            authored = layoutFree
            defs = compose(authored)
            types = parseSchemaTypes(defs)
        }
        // A `g-onWrite` function that cannot run on the client's type as it stands (issue #1501) -- one of its own, or
        // the type's own on a type the client altered -- is reported, and skipped where the type is written.
        val creations = collected.schemaFunctions.associateBy { it.fn }
        for ((name, message) in writeFunctionProblems(cxt, creations, types, authored.keys)) {
            reportConfigProblem(cxt, alterationIssue(collected, client, name, message, skippedWriteFunction), issues)
        }
        for ((name, message) in nestedUniqueProblems(types, authored.keys)) {
            reportConfigProblem(cxt, alterationIssue(collected, client, name, message, misplacedUnique), issues)
        }
        if (defs === global.defs) {
            continue
        }
        // The search fields from the columns as the client's own types resolve them (issue #1508): a field the client
        // narrowed offers only the choices it kept. Only the query type is parsed again, against the rest.
        val ownQuery = withSearchProperties(queryBase, resolveColumns(usages, types), keywords)
        if (queryBase != null && ownQuery != defs[queryName]) {
            defs = defs + (queryName to ownQuery)
            types = types + parseSchemaTypes(mapOf(queryName to ownQuery), types)
        }
        out[client] = KdrSchemaStore(
            types = types,
            endpoints = global.endpoints,
            tables = global.tables,
            // The variant's own layouts (issue #584) derive from these defs: a client may alter a type's
            // `g-layout` (it is a presentation key the narrowing check permits), merged with global's by field
            // (issue #985), and an unmentioned one is inherited from global by reference -- then pruned to
            // whatever properties the client kept.
            defs = defs,
            inPage = pageFunctionsByType(cxt, creations, types),
        )
        LogSchema.debug(cxt) {
            "Built a schema variant for '$client': ${authored.size} altered definition(s)."
        }
    }
    return out
}

/**
 * The search keywords [client]'s own workflows use (issue #1597), as [searchKeywordsOf] reads each definition: what its
 * listing's query type takes a parameter for.
 */
private fun searchKeywordsFor(cxt: KdrCxt, collected: SchemaCollector, client: String): Set<String> {
    val creations = collected.workflowFunctions.associateBy { it.fn }
    return collected.gedraConfigs.configs.filter { it.gedraId.client == client }
        .flatMap { it.workflows.values }
        .flatMapTo(HashSet()) { searchKeywordsOf(cxt, it, creations) }
}

/**
 * The entry unions for [client], but **only where they differ** from the global ones (issue #356).
 *
 * The unions are what makes a client's *supported* set real: `entryUnionDefs` is already a function of
 * (client, kind) and is called once with the global scope, so a variant is the same call with this client's
 * `supportedTraits`. A client supporting fewer traits gets a union with fewer branches, and an entry carrying
 * a trait it does not support lands on the default branch as plain JSON -- carried rather than refused, which
 * is what makes an allowlist tolerable to change at all (#301).
 *
 * Returning only what differs is load-bearing rather than an optimization: a client that supports exactly
 * what global does produces exactly the global union, and handing that back as an "overlay" would make
 * `overlayDefs` build a variant that is equal to the global document in every respect while not being the
 * same object -- so `hub` and `public`, which include `#allGlobal` and vary nothing, would each pay for a
 * parse and a store to hold the same answer.
 *
 * These are **generated**, so they are not put through the narrowing check. Fewer branches is narrower, but
 * the rule is about what a client may *author*, and nobody authored this.
 */
private fun changedUnions(
    cxt: KdrCxt,
    collected: SchemaCollector,
    global: KdrSchemaStore,
    client: String,
    def: ClientDef,
    overlaidTypes: Set<String>,
    withoutTypes: Set<String> = emptySet(),
): Map<String, Any?> {
    val traits = supportedTraits(collected.gedraConfigs, client, def, overlaidTypes, withoutTypes)
    val built = LinkedHashMap<String, Any?>()
    for (kind in GU.entryKinds) {
        built.putAll(entryUnionDefs(cxt, GCFG.globalNamespace, kind, traits))
        built.putAll(entryEditUnionDefs(cxt, GCFG.globalNamespace, kind, traits))
    }
    return built.filter { (name, body) -> body != global.defs[name] }
}

/**
 * [declared] with any alteration that would widen a global type dropped.
 *
 * A name the global document does not have is a new type for this client and is taken as it stands -- there
 * is nothing for it to widen. A name it does have is an alteration, and is held to the three ways a client
 * may narrow (see `narrowingProblems`).
 *
 * The **offending alteration** is dropped, not the client's whole variant and not the client. That is the
 * proportionate answer: the type reverts to the global one, which is the shared truth and wider rather than
 * narrower, so nothing this client stores under it can be invalid to anybody else. Dropping the variant
 * entirely would do the same for every type the client altered, including the ones that were fine.
 *
 * Theme: #NARRW.
 */
private fun keepWhatNarrows(
    cxt: KdrCxt,
    collected: SchemaCollector,
    client: String,
    globalDefs: Map<String, Any?>,
    declared: Map<String, Any?>,
    issues: MutableList<GedraConfigIssue>,
): Map<String, Any?> {
    val kept = LinkedHashMap<String, Any?>(declared.size)
    for ((name, body) in declared) {
        // A new type is the client's own, so it lives in the client's namespace (issue #949). A dotted declaration
        // is taken as written -- right for a reference, wrong for a declaration -- so this is where one that would
        // land in another owner's namespace is caught. An alteration keeps the global name it alters.
        // Judged for the config that contributed the type: a template's copy (issue #945) carries the template's.
        val contributor = collected.gedraConfigs.contributorOf(client, name)
        val owner = contributor?.inheritedFrom ?: client
        // A stored type standing over the code's of its name (issues #1634, #1657) keeps that name, a template's
        // included: it is the code's type, changed for the client, not a new one.
        val overCode = contributor != null && name in contributor.overridesCode.types
        if (name !in globalDefs && !overCode && !isClientNamespace(name.substringBeforeLast(OWNR.namespaceSep, ""), owner)) {
            reportConfigProblem(
                cxt,
                alterationIssue(
                    collected, client, name,
                    "Client '$client' declares the new type '$name' outside its own namespace " +
                        "'${clientNamespace(owner)}'. A client's new types are its own, and live there.",
                    "Dropping '$name'.",
                ),
                issues,
            )
            continue
        }
        val base = globalDefs[name]
        // An alteration keeps the name it alters, so it cannot be an extension (issue #990): that is a new type.
        if (base is Map<*, *> && body is Map<*, *> && body.containsKey(SCH.extends)) {
            reportConfigProblem(
                cxt,
                alterationIssue(
                    collected, client, name, SchGKeywords.misplacedExtends("Type '$name' (client '$client')", onAlteration = true).message,
                    "Dropping the alteration; '$name' stays as the global document declares it.",
                ),
                issues,
            )
            continue
        }
        if (base !is Map<*, *> || body !is Map<*, *>) {
            kept[name] = body
            continue
        }
        val problems = narrowingProblems(name, base.toJsonMap(), body.toJsonMap())
        if (problems.isEmpty()) {
            kept[name] = body
            continue
        }
        reportConfigProblem(
            cxt,
            alterationIssue(
                collected, client, name,
                // A merge the type does not take -- a directive it does not offer (issue #985), a key changed (issue
                // #1521), functions removed -- is refused here too, but is no widening.
                (if (problems.all { it.code is OverlayMergeError }) {
                    "Client '$client' alters '$name' with a merge it cannot apply. "
                } else {
                    "Client '$client' alters '$name' in a way that does not narrow it. "
                }) + problems.joinToString(" ") { it.message },
                "Dropping the alteration; '$name' stays as the global document declares it.",
            ),
            issues,
        )
    }
    return kept
}

/**
 * An issue about [client]'s definition of [name], held by the config that contributed it (issue #839) -- so a
 * stored overlay is judged as stored config, and a source one as source.
 */
private fun alterationIssue(
    collected: SchemaCollector,
    client: String,
    name: String,
    message: String,
    degradedTo: String,
): GedraConfigIssue =
    collected.gedraConfigs.contributorOf(client, name)?.issue(message, degradedTo, GCEL.type, name)
        ?: GedraConfigIssue(message, degradedTo, client = client, elementKind = GCEL.type, elementId = name)

/**
 * [authored] with each alteration's keyword-level faults removed ([repairTypeDef], issue #841), every removal
 * reported against the config that holds it. Returns [authored] itself when nothing needed repair.
 */
private fun repairKeywords(
    cxt: KdrCxt,
    collected: SchemaCollector,
    client: String,
    globalDefs: Map<String, Any?>,
    authored: Map<String, Any?>,
    repair: DefRepairContext,
    issues: MutableList<GedraConfigIssue>,
): Map<String, Any?> {
    var out: LinkedHashMap<String, Any?>? = null
    for ((name, body) in authored) {
        if (body !is Map<*, *>) continue
        val (repaired, repairs) = repairTypeDef(
            "Type '$name' (client '$client')", body.toJsonMap(), repair, altersGlobal = name in globalDefs,
            extendsBase = name !in globalDefs && body.containsKey(SCH.extends),
            // The config holding the type is the one whose definition stands (each replaces the type whole).
            heldByStoredConfig = { collected.gedraConfigs.contributorOf(client, name)?.isStored == true },
            // What the type alters, or else what it extends -- the global type whole, else the client's own new one
            // (an alteration of a global type here is only its difference, which would name too little).
            base = ((globalDefs[name] ?: body[SCH.extends].toOptStr()?.let { globalDefs[it] ?: authored[it] }) as? Map<*, *>)
                ?.toJsonMap(),
        )
        if (repairs.isEmpty()) continue
        for (r in repairs) {
            reportConfigProblem(cxt, alterationIssue(collected, client, name, r.message, r.degradedTo), issues)
        }
        (out ?: LinkedHashMap(authored).also { out = it })[name] = repaired
    }
    return out ?: authored
}

/**
 * [authored] without each of [client]'s **extensions** that cannot be resolved (issue #990), every one reported against
 * the config that declares it -- strict outside production for source config and in unit tests for stored, dropped
 * otherwise, as every other fault in a client's definitions is. Judged on the client's composed document, so the base
 * is the client's own version of it ([resolveExtensions]). Also refused: an extension of a type **its own
 * configuration** alters, which reads two ways at once -- the base before that alteration or after it. A type altered
 * in another of the client's configurations is extended as altered. Returns [authored] itself when nothing is dropped.
 */
private fun keepResolvableExtensions(
    cxt: KdrCxt,
    collected: SchemaCollector,
    client: String,
    globalDefs: Map<String, Any?>,
    authored: Map<String, Any?>,
    issues: MutableList<GedraConfigIssue>,
): Map<String, Any?> {
    if (authored.values.none { it is Map<*, *> && it.containsKey(SCH.extends) }) return authored
    val refused = LinkedHashMap<String, String>()
    for ((name, body) in authored) {
        val baseName = (body as? Map<*, *>)?.get(SCH.extends) as? String ?: continue
        if (baseName !in globalDefs || baseName !in authored) continue
        val config = collected.gedraConfigs.contributorOf(client, name)
        if (config != null && config === collected.gedraConfigs.contributorOf(client, baseName)) {
            refused[name] = "Type '$name' extends '$baseName', which its own configuration '${config.name}' also alters, so it " +
                "reads two ways at once. Extend '$baseName' from another configuration, or declare '$name' in full."
        }
    }
    resolveExtensions(overlayDefs(globalDefs, authored)).refused.forEach { (name, problem) ->
        if (name in authored && name !in refused) refused[name] = problem.message
    }
    if (refused.isEmpty()) return authored
    for ((name, message) in refused) {
        reportConfigProblem(cxt, alterationIssue(collected, client, name, message, "Dropping '$name'."), issues)
    }
    return authored.filterKeys { it !in refused }
}

/**
 * Parses [client]'s variant, dropping any **type change that will not compile** rather than the variant (issue
 * #841): an unresolvable `$ref`, a malformed keyword the parser refuses. Returns the alterations kept and the parsed
 * types. The common case -- everything compiles -- costs the one parse it always did.
 *
 * On a failure the variant is **grown**: starting from none of the client's changes, each is added if the set so
 * far still compiles with it, and the ones that did not are retried until a pass adds nothing -- so a type that
 * references another of the client's types is taken once that one is in, whatever the declaration order. What
 * never fits is dropped. A trait's type leaving takes the trait out of the unions with it (see [compose]'s caller),
 * which is why a sound trait beside a broken one survives. Changes that only compile together (two types each
 * referencing the other) are tried together before being given up on. An extension whose base a set leaves out does
 * not compile in that set either (issue #990): [compose] says why beside the document, so it is dropped and named
 * with its base rather than vanishing from the composition unreported.
 */
private fun parseDroppingFaults(
    cxt: KdrCxt,
    collected: SchemaCollector,
    client: String,
    authored: Map<String, Any?>,
    compose: (Map<String, Any?>) -> Pair<Map<String, Any?>, String?>,
    issues: MutableList<GedraConfigIssue>,
): Pair<Map<String, Any?>, Map<String, SchType>> {
    fun failure(from: Map<String, Any?>): String? {
        val (defs, refusal) = compose(from)
        return refusal ?: analyzeSchemaTypes(defs).problems.firstOrNull()?.message
    }

    // The common case: everything compiles, at the cost of the one parse it always took. Otherwise grow, below.
    compose(authored).let { (defs, refusal) -> if (refusal == null) analyzeSchemaTypes(defs).types?.let { return authored to it } }
    val kept = LinkedHashMap<String, Any?>()
    var pending = authored.keys.toList()
    while (pending.isNotEmpty()) {
        val next = pending.filter { name -> failure(kept + (name to authored[name])) != null }
        pending.filterNot { it in next }.forEach { kept[it] = authored[it] }
        if (next.size == pending.size) {
            // Nothing more fits one at a time; the rest may only compile together.
            if (failure(kept + next.associateWith { authored[it] }) == null) next.forEach { kept[it] = authored[it] }
            break
        }
        pending = next
    }
    for (name in authored.keys - kept.keys) {
        val why = failure(kept + (name to authored[name])).orEmpty()
        reportConfigProblem(
            cxt,
            alterationIssue(
                collected, client, name,
                "Client '$client''s definition of '$name' does not compile: $why",
                "Dropping it; '$name' stays as the global document declares it (or is absent, when it was new).",
            ),
            issues,
        )
    }
    return kept to parseSchemaTypes(compose(kept).first)
}

/**
 * [authored] with each `g-layout` the client **wrote** removed when it is at fault (issue #841) -- one that will not
 * parse, names a field its type lacks, or carries a malformed template, judged on the layout as merged with
 * global's (issue #985); or one whose merge refused an entry (a field global's layout does not list, where its order
 * matters) -- so the type falls back to global's layout (or none) rather than the variant refusing. Returns
 * [authored] itself when nothing was dropped.
 *
 * A layout inherited from global by reference is global's to answer for on every count but one, and is otherwise
 * skipped, as the boot check skips it. The one (issue #811): a client that alters a type may add to what it
 * requires, and an **authoritative** global layout that omits a field the client's type now requires would give
 * this client a form nobody can submit. So an inherited authoritative layout is checked against the client's type,
 * as pruned to it; when it falls short, the client's alteration is given `g-layout: null`, so the type renders
 * without a layout for this client -- every field shown -- rather than inheriting one it cannot use.
 */
private fun dropFaultyLayouts(
    cxt: KdrCxt,
    collected: SchemaCollector,
    client: String,
    globalDefs: Map<String, Any?>,
    authored: Map<String, Any?>,
    defs: Map<String, Any?>,
    types: Map<String, SchType>,
    issues: MutableList<GedraConfigIssue>,
): Map<String, Any?> {
    fun rawLayout(from: Map<String, Any?>, name: String): Any? = (from[name] as? Map<*, *>)?.get(SCH.layout)
    var out: LinkedHashMap<String, Any?>? = null
    for ((name, body) in authored) {
        if (body !is Map<*, *>) continue
        if (body[SCH.layout] == null) {
            // Inherited (issue #811): held to the client's own required set, in the form it is delivered.
            if (body.containsKey(SCH.layout) || rawLayout(globalDefs, name) == null) continue
            val type = types[name] ?: continue
            val where = "Type '$name' (client '$client')"
            val inherited = collectLayouts(mapOf(name to defs[name])).getValue(name).prunedTo(type.properties.keys)
            val problems = authoritativeLayoutProblems(where, inherited, type)
            if (problems.isEmpty()) continue
            reportConfigProblem(
                cxt,
                alterationIssue(
                    collected, client, name,
                    problems.joinToString(" ") { it.message } + " The layout is global's, and this client's " +
                        "alteration of the type requires what it leaves out.",
                    "Rendering '$name' without a layout for this client, so every field it requires can be filled in.",
                ),
                issues,
            )
            (out ?: LinkedHashMap(authored).also { out = it })[name] = body.toJsonMap() + (SCH.layout to null)
            continue
        }
        if (rawLayout(defs, name) === rawLayout(globalDefs, name)) continue
        val where = "Type '$name' (client '$client')"
        // A key the layout vocabulary does not know costs that key, not the layout (issue #1550): what a later
        // vocabulary retired, as `multiline` was, leaves the rest of the client's copy standing.
        var checked = defs[name] as? Map<*, *>
        val (cleaned, unknownKeys) = withoutUnknownLayoutKeys(body[SCH.layout].toJsonMapOrEmpty())
        if (unknownKeys.isNotEmpty()) {
            reportConfigProblem(
                cxt,
                alterationIssue(
                    collected, client, name,
                    "$where: its '${SCH.layout}' has key(s) the layout does not know: ${unknownKeys.joinToString(", ")}.",
                    "Dropping those keys; the rest of the client's '${SCH.layout}' on '$name' stands.",
                ),
                issues,
            )
            (out ?: LinkedHashMap(authored).also { out = it })[name] = body.toJsonMap() + (SCH.layout to cleaned)
            checked = checked?.toJsonMap()?.let { it + (SCH.layout to withoutUnknownLayoutKeys(it[SCH.layout].toJsonMapOrEmpty()).first) }
        }
        // The client's layout merges with global's by field (issue #985), so what it wrote can be refused before
        // the result is ever checked: an entry for a field global's layout does not list, where the layout's order
        // matters. The merge leaves such an entry out; reporting it here keeps that from passing silently.
        // Said with where it is, since the merger's own words are about the list, not the type.
        val refused = (globalDefs[name] as? Map<*, *>)
            ?.let { overlayTypeOutcome(name, it.toJsonMap(), body.toJsonMap() + (SCH.layout to cleaned)).problems }.orEmpty()
            // Only the layout's own: any other merge problem is the narrowing check's to report, and it has already
            // dropped the alteration.
            .filter { isLayoutProblem(name, it) }
            .map { "$where, at ${it.location?.path ?: name}: ${it.message}" }
        val problems = refused + checked?.let { layoutProblems(name, where, it, types[name]) }.orEmpty().map { it.message }
        if (problems.isEmpty()) continue
        reportConfigProblem(
            cxt,
            alterationIssue(
                collected, client, name, problems.joinToString(" "),
                "Dropping the client's '${SCH.layout}' on '$name'; the type renders with global's layout, or none.",
            ),
            issues,
        )
        (out ?: LinkedHashMap(authored).also { out = it })[name] = body.toJsonMap() - SCH.layout
    }
    return out ?: authored
}
