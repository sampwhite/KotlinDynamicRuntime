package com.dynamicruntime.common.cfact

import com.dynamicruntime.common.naming.OwnedNameKind
import com.dynamicruntime.common.naming.clientNameProblem
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException

/**
 * What decides whether one cfact is present for a request (issue #455).
 *
 * Declared **beside** the [CFactDef] it answers for, which is the point of the pairing: the description
 * promises to say what makes the cfact true, and the code that makes it true is on the next line, where a
 * change to either is visible to whoever changes the other.
 *
 * A source answers about the **request** only. Facts about one *thing being rendered* are passed to
 * [CFactRegistry.assemble] instead, because they cannot be computed from the request -- which is also why
 * there is no per-request cache of the assembled set to be tempted by.
 */
fun interface CFactSource {
    /** Whether the cfact this was registered for is present for [cxt]. */
    fun isPresent(cxt: KdrCxt): Boolean
}

/**
 * The cfacts one scope knows about, and what makes each of them true (issue #455).
 *
 * There is one of these per client (plus the global one every client's is built from), because a client's own
 * config may add names. What it is *for* is [names]: a cfact expression parses against exactly this set, so a
 * name nobody declared is a refused parse rather than a condition that is quietly always false -- or, under a
 * negation, quietly always true.
 */
class CFactRegistry(
    /** Every cfact this scope knows, keyed by name, in declaration order. */
    val defs: Map<String, CFactDef>,
    /**
     * What decides each request-scoped cfact, keyed by name. A subset of [defs]: a name may be declared with
     * nothing yet computing it, which is how a client declares up front what its data will later refer to.
     */
    private val sources: Map<String, CFactSource>,
) {
    /** The names an expression in this scope may write -- what [CFactParser] validates against. */
    val names: Set<String> = defs.keys

    /**
     * The names something computes from the **request** alone (issue #1594) -- the ones with a [CFactSource]. Facts
     * about the caller, never about a form, so a check that may only name the person (a CTA filter) holds an
     * expression to these and the viewer's.
     */
    val requestNames: Set<String> get() = sources.keys

    /** Parses [expression] against [names], reading absence as "always matches"; see [parseCFactOrAlways]. */
    fun parse(expression: String?): CFactPredicate = parseCFactOrAlways(expression, names)

    /**
     * [parse] as a report (issue #909): problems instead of a throw, and -- given [evaluateWith], the cfacts
     * present -- whether it matches. See [analyzeCFactOrAlways].
     */
    fun analyze(expression: String?, evaluateWith: Set<String>? = null): CFactAnalysis =
        analyzeCFactOrAlways(expression, names, evaluateWith)

    /**
     * The cfacts present for [cxt], optionally about one thing being rendered ([targetFacts]).
     *
     * **The set is per (request, target), never per request.** `loggedIn` is a fact about the request, but
     * "the caller may approve *this* task" is a fact about the request *relative to one row* -- so a set
     * computed once and reused for everything on a page would answer the second question with the first
     * row's answer. Taking the target's facts as an argument is what keeps that mistake unavailable; nothing
     * produces them yet, and the shape is here, so the first thing that does is not a redesign.
     *
     * An unregistered [targetFacts] entry is **refused**. Those come from a component's own code rather than
     * from anything a caller supplies, so an unknown one is a programming mistake, and dropping it silently
     * would show or hide something with no word said.
     */
    fun assemble(cxt: KdrCxt, targetFacts: Set<String> = emptySet()): Set<String> {
        val unknown = targetFacts.filterNot { it in names }
        if (unknown.isNotEmpty()) {
            throw KdrException(
                "Cfact(s) ${unknown.sorted()} were supplied about a target but are not declared here " +
                    "(declared: ${names.sorted()}). A cfact has to be declared by a component or a client " +
                    "before anything can produce it.",
            )
        }
        val present = LinkedHashSet<String>()
        for ((name, source) in sources) {
            if (source.isPresent(cxt)) {
                present.add(name)
            }
        }
        present.addAll(targetFacts)
        return present
    }

    /**
     * The **frontend-delivered** cfacts mapped to presence (issues #564, #569): the whole `toFrontend`
     * vocabulary, each name to whether it is in [present] (the set [assemble] returns). Not only the present
     * ones -- the frontend parses a `g-visibleWhen` gate against these names, so one it may still name while
     * lacking (a `~hasEnvAuth` gate) has to be here as `false`, or the parse would choke on an unknown name.
     *
     * Takes the already-assembled [present] rather than assembling again, so a caller that has it (the workflow
     * view, which assembles for its per-task filter) does not run every cfact source a second time.
     */
    fun deliveredCfacts(present: Set<String>): Map<String, Boolean> =
        defs.values.filter { it.toFrontend }.associate { it.name to (it.name in present) }

    override fun toString(): String = names.sorted().toString()
}

/**
 * The global registry and each client's, built together (issue #455) -- the cfact counterpart of
 * `SchemaService.storeFor`, and absent-means-global for the same reason.
 */
class CFactRegistries(
    /** What a caller with no client, or a client that adds nothing, sees. */
    val global: CFactRegistry,
    /** The registry of each client that adds something; a client absent here uses [global]. */
    val byClient: Map<String, CFactRegistry>,
) {
    /** The registry [client] sees: their own when they add anything, otherwise [global]. */
    fun forClient(client: String?): CFactRegistry =
        if (client == null) global else byClient[client] ?: global

    companion object {
        /** The empty pair, for a node whose registries have not been built yet. */
        val empty: CFactRegistries = CFactRegistries(CFactRegistry(emptyMap(), emptyMap()), emptyMap())
    }
}

/**
 * What a client's cfacts given by a user label need (issue #2076, `CFactDef.userLabel`): the labels each client
 * suggests -- null for a client with no definition to ask, whose labels are then not checked -- and what decides, for
 * one label, whether the caller holds it.
 */
class LabelFacts(
    val suggested: (client: String) -> Set<String>?,
    val holds: (label: String) -> CFactSource,
)

/**
 * Builds the global registry and each client's from what was collected, refusing the boot when a client's
 * declarations collide (issue #455).
 *
 * **Here rather than at each registration**, because this is the first moment holding every contributor at
 * once: a client's configs arrive one bundle at a time, and no single bundle can see whether a component
 * elsewhere already took the name. The same reason `checkOptionsSources` waits for the compiled document.
 *
 * Every problem is collected before any is thrown. Somebody fixing a client's declarations should see all of
 * them in one boot rather than one per attempt.
 *
 * What arrives here is what a collector accumulated, so it is **copied** rather than held: a registry a
 * request parses against has to be the set this function checked, and a live view of a mutable collector is
 * not that. It would also be a way *round* the checks below -- a name added after the build would never be
 * held to "a client may only add" -- so the copy is taken here, where the invariant is stated, rather than
 * left to each caller to remember.
 */
fun buildCFactRegistries(
    global: Map<String, CFactDef>,
    sources: Map<String, CFactSource>,
    perClient: Map<String, List<CFactDef>>,
    /**
     * What gives a client's cfact its user label (issue #2076). Null gives none a source, so a cfact declared with a
     * label is never present -- for a test of the registry alone.
     */
    labelFacts: LabelFacts? = null,
    /**
     * Handed each problem instead of collecting it (issue #841): the offending declaration is then **left out** of
     * the client's registry -- the smallest drop -- and the caller decides, under the declaring config's check
     * mode, whether that refuses or is forgiven. Null collects them all and refuses, as before.
     */
    onProblem: ((client: String, def: CFactDef, message: String) -> Unit)? = null,
): CFactRegistries {
    val globalDefs = global.toMap()
    val globalSources = sources.toMap()
    val globalRegistry = CFactRegistry(globalDefs, globalSources)
    val problems = mutableListOf<String>()
    // A label is a client's (issue #2076): a component, or a global config, cannot know which labels any client has.
    for (def in globalDefs.values) {
        // What the request computes is about the caller, and only that is (issue #2088): any other fact is given about a
        // task, an engagement, or a form by the code that works it out, which a source cannot do.
        if ((def.name in globalSources) != (def.scope == CScope.caller)) {
            problems.add(
                "The cfact '${def.name}' is declared about ${def.scope.words} (scope '${def.scope.name}') and is " +
                    (if (def.name in globalSources) "" else "not ") + "computed from the request. A fact the request computes " +
                    "is about ${CScope.caller.words}, and only such a fact is.",
            )
        }
        if (def.userLabel != null) {
            problems.add(
                "The cfact '${def.name}' is declared globally with the user label '${def.userLabel}'. Only a client's own " +
                    "cfact may be given by a label, since labels are the client's.",
            )
        }
    }
    val byClient = LinkedHashMap<String, CFactRegistry>()
    for ((client, declared) in perClient) {
        val own = LinkedHashMap<String, CFactDef>()
        val ownSources = LinkedHashMap<String, CFactSource>()
        val suggested by lazy { labelFacts?.suggested?.invoke(client) }
        for (def in declared) {
            // A client's own name is bare (issues #921, #952): a rooted one is another owner's, which is how a
            // redeclaration of a global cfact is written now that every global one is rooted. Dropped here, the
            // smallest drop, rather than with the config that holds it.
            val unfit = clientNameProblem(OwnedNameKind.cfact, def.name)
            if (unfit != null) {
                val message = "Client '$client' declares the cfact '${def.name}', which it may not: $unfit"
                if (onProblem != null) onProblem(client, def, message) else problems.add(message)
                continue
            }
            // A backstop since #952, with every global name rooted and every client's bare.
            val existing = globalDefs[def.name]
            if (existing != null) {
                // Additive-only, and this is the failure it prevents: an expression in component-owned data
                // naming this cfact would mean one thing everywhere and another here -- or stop parsing at
                // this client alone, discovered by that client.
                val message = "Client '$client' redeclares the cfact '${def.name}', which is already declared " +
                    "globally (group '${existing.group}'). A client may add cfacts, never redefine one."
                if (onProblem != null) onProblem(client, def, message) else problems.add(message)
                continue
            }
            val twice = own[def.name]
            if (twice != null) {
                val message = "Client '$client' declares the cfact '${def.name}' twice, in groups '${twice.group}' " +
                    "and '${def.group}'. A name identifies one fact."
                // The first declaration stands; the second is the one dropped.
                if (onProblem != null) onProblem(client, def, message) else problems.add(message)
                continue
            }
            val label = def.userLabel
            if (label != null && suggested?.let { label !in it } == true) {
                val message = "Client '$client' declares the cfact '${def.name}' given by the user label '$label', which it " +
                    "does not suggest (userLabels). Suggest the label, or name one it does."
                if (onProblem != null) onProblem(client, def, message) else problems.add(message)
                continue
            }
            own[def.name] = def
            if (label != null && labelFacts != null) ownSources[def.name] = labelFacts.holds(label)
        }
        if (own.isNotEmpty()) {
            // The client's own names on top of the global ones: what makes every shared expression still
            // parse here, which is the whole content of "a client may only add". Its label facts are computed from
            // the request too, so they join the sources (issue #2076).
            byClient[client] = CFactRegistry(globalDefs + own, globalSources + ownSources)
        }
    }
    if (problems.isNotEmpty()) {
        throw KdrException(
            "Refusing to start: ${problems.size} problem(s) with cfact declarations.\n" + problems.joinToString("\n"),
        )
    }
    return CFactRegistries(globalRegistry, byClient)
}
