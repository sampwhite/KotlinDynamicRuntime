package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.cfact.CFactParser
import com.dynamicruntime.common.cfact.CFactRegistry
import com.dynamicruntime.common.cfact.analyzeCFactOrAlways
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.schema.LogSchema
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.AuthUserRow
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toOptLongOrNull
import com.dynamicruntime.common.util.toOptStr

/**
 * The **execution** interface of the `ctaFilter` event (issue #1594): a resolved [WfFunction] that concludes, from the
 * form's data, **who** may act on a task while it is its workflow's call to action -- a CTA filter and its label --
 * and **what kind** of action it is -- a search keyword ([CTAK]). Run as the workflow's state is computed, so what it
 * concludes is stored with the CTA and recomputed on every write.
 *
 * The split it exists for: the form's data is folded in here, **on write**, into a filter that names only facts about
 * the person; a listing evaluates that filter **on read** against the viewer's facts, without the form. So a filter
 * may name only what [personFactNames] gives -- the request's facts and the task's viewer facts -- which the
 * resolution pass checks of [possibleFilters] and [ctaAssignment] checks again of what a function actually set.
 *
 * A concrete function lives in its own file (see [CtaFilterByValueFn]). The base->event cast is the companion [of] plus
 * the [ctaFilterFns] extension, so the one cast site is event-named.
 */
interface CtaFilterFn : WfFunction {
    /** Fixed for the event; the resolution pass already refused a `ctaFilter` function on the workflow-global list. */
    override val event: WfEventType get() = WfEventType.ctaFilter

    /**
     * Reads the form's entries from [params] and sets what it concludes through it, returning nothing -- output
     * travels in the parameters object, per the workflow-function implementation rule. Called once per computation
     * of the workflow's state, while the task is the CTA.
     */
    fun computeCtaFilter(cxt: KdrCxt, params: CtaFilterParams)

    /**
     * Every filter this function may set with nobody assigned, for the resolution pass to hold to the person's facts
     * before it runs; empty when what it sets cannot be known ahead, and then only [ctaAssignment]'s check applies.
     */
    val possibleFilters: List<String>

    /**
     * Every filter this function may set **with a user assigned** (issue #1937), the only ones that may name its
     * [assigneeFacts]: held for nobody else, such a fact never holds in a filter set with nobody assigned.
     */
    val assignedFilters: List<String> get() = emptyList()

    /**
     * The traits this function reads from the form, for the resolution pass to hold to the client's traits: any trait of
     * the form, not only the task's own, since what routes a CTA (a region, say) is usually collected earlier.
     */
    val readTraits: Set<String>

    /**
     * Whether a filter this function sets may come with a label saying whom it waits on (issue #1600): what a report's
     * "Waiting on" column shows. True unless the function knows ahead that it never sets one.
     */
    val mayLabel: Boolean get() = true

    /**
     * The facts this function may hold for the user it assigns the step to (issue #1937), which its [assignedFilters]
     * may name: a fact about the person, though the client names it, since it holds for one person on one form. Empty
     * for a function that assigns nobody.
     */
    val assigneeFacts: Set<String> get() = emptySet()

    /**
     * The facts this function may hold for anyone who could be assigned the step (issue #1937): a **pool**, such as
     * every adjuster of the claim's region, held for whoever holds the labels the user field requires. Any filter it
     * sets may name them, assigned or not -- the pool is who the step falls back to. Empty for a function with no pool.
     */
    val poolFacts: Set<String> get() = emptySet()

    /**
     * The client's facts this function may hold for particular users a field of the form names (issue #1937), whatever
     * the filter: `isAssessor`, for everyone who assessed a claim. Any filter of the task may name them, and so may its
     * `approveWhen` and `saveWhen`. Empty for a function that holds none.
     */
    val namedFacts: Set<String> get() = emptySet()

    companion object {
        /**
         * Narrows a resolved [WfFunction] to a [CtaFilterFn]. The resolution pass already checked the kind, so a
         * failure here is a wiring bug (a creation returning the wrong execution type) -- hence a raw throw.
         */
        fun of(fn: WfFunction): CtaFilterFn = fn as? CtaFilterFn
            ?: throw KdrException(
                "Workflow function '${fn.fn}' sits on a ctaFilter list but did not resolve to a ${CtaFilterFn::class.simpleName}.",
            )
    }
}

/**
 * What a [CtaFilterFn] is handed (issue #1594): the form's [entries] and its [client], whose schema says what a field
 * holds, and slots for what it concludes. The first function to set a slot decides it, in priority order, so a later
 * function fills only what an earlier left open.
 */
class CtaFilterParams(val entries: List<Map<String, Any?>>, val client: String) {
    var filter: String? = null
        private set
    var label: String? = null
        private set
    var keyword: String? = null
        private set

    /** The user the step waits on, when the function that set the filter assigned it to one (issue #1937). */
    var assignee: CtaAssignee? = null
        private set

    /** Who could be assigned the step, when the function that set the filter has a pool of them (issue #1937). */
    var pool: CtaPool? = null
        private set

    /** The client's facts held for particular users (issue #1937), each to whom it holds for; see [holdFor]. */
    val named = LinkedHashMap<String, List<Long>>()

    /** Holds the client's [fact] for [users] as well as any it already holds for -- every function's, not only the first. */
    fun holdFor(fact: String, users: List<Long>) {
        named[fact] = (named[fact].orEmpty() + users).distinct()
    }

    /**
     * Sets the filter and its [label], the user it waits on when there is one ([assignee]), and who could be assigned it
     * when the function has a [pool] of them, unless an earlier function already set a filter.
     */
    fun setFilter(filter: String, label: String?, assignee: CtaAssignee? = null, pool: CtaPool? = null) {
        if (this.filter != null) return
        this.filter = filter
        this.label = label
        this.assignee = assignee
        this.pool = pool
    }

    /** Sets the search keyword ([CTAK]), unless an earlier function already set one. */
    fun setKeyword(keyword: String) {
        if (this.keyword == null) this.keyword = keyword
    }
}

/** This task's resolved `ctaFilter` functions, in priority order. */
fun WfTask.ctaFilterFns(): List<CtaFilterFn> =
    resolvedFunctions.filter { it.event == WfEventType.ctaFilter }.map { CtaFilterFn.of(it) }

/**
 * The facts a CTA filter on [task] may name (issues #1594, #1595): [requestNames], the ones computed from the request
 * alone (`CFactRegistry.requestNames`), the ones the task's resolved `viewerCfacts` functions may emit -- facts about
 * the person -- and the caller's relation to the form ([RCF]), which the row a listing already holds says. The only ones
 * a listing can evaluate without the form's data or state. A filter set with a user assigned may name the assignee's
 * fact too ([CtaFilterFn.assigneeFacts]), and any filter of a function with a pool its fact ([CtaFilterFn.poolFacts]).
 */
fun personFactNames(requestNames: Set<String>, task: WfTask): Set<String> =
    buildSet {
        addAll(requestNames)
        addAll(RCF.all)
        task.viewerCfactsFns().flatMapTo(this) { it.emittedCfacts }
    }

/**
 * Why [filter] cannot be a CTA filter, or null when it can (issue #1594): it parses against [declared], the cfacts its
 * scope may write, and every fact it names is among [personFacts] ([personFactNames]). Shared by the resolution pass
 * and [ctaAssignment], so a filter is held to one rule whether it is checked before it runs or after.
 */
fun ctaFilterProblem(declared: Set<String>, personFacts: Set<String>, filter: String): String? {
    analyzeCFactOrAlways(filter, declared).problems.firstOrNull()?.let { return "does not parse: ${it.message}" }
    // The names as the cfact grammar reads them, not a word scan, which would split a rooted name at its colon.
    val notAboutThePerson = CFactParser.analyze(filter, emptySet()).names - personFacts
    return if (notAboutThePerson.isEmpty()) {
        null
    } else {
        "names ${notAboutThePerson.sorted()}, which are not facts about the person (the request's, what a " +
            "viewerCfacts function on the task emits, or ${RCF.isOwner}), so a listing could not evaluate it without the form"
    }
}

/**
 * Each search keyword's words as [client] says them (issue #1596), [cxt]'s own client unless another is named: its
 * [CtaKeywordCopy] templates through the backend pass, so a client's overlay of the fragment they pull is what is said.
 * One map per keyword, in list order, with its name under [CTKF.keyword].
 */
fun ctaKeywordWords(cxt: KdrCxt, client: String = cxt.client): List<Map<String, Any?>> {
    val fragments = MarkdownFragmentService.get(cxt)
    // The copy a pull resolves is the one the context's client selects, so it is bound to [client] when that differs.
    val copyCxt = if (client == cxt.client) cxt else cxt.mkSubContext("ctaKeywordWords", client)
    return CTAK.keywords.map { keyword ->
        linkedMapOf<String, Any?>(CTKF.keyword to keyword.name) +
            keyword.copy.byField().mapValues { (_, template) -> fragments.backendPass(copyCxt, template) }
    }
}

/**
 * The search keywords [def]'s calls to action may carry (issue #1597): each task's own ([WfTask.ctaKeyword], so an
 * approval task's `review`), and what its `ctaFilter` functions may set ([WfFunctionCreation.searchKeywords], by the
 * function kinds in [creations]) -- a usage its kind cannot build from its settings sets nothing, since the resolution
 * pass drops it. Read off the definition before its functions are resolved, since the listing's query type it feeds is
 * built first; a usage the resolution pass refuses for another reason (a filter naming what is not about the person) is
 * a reported fault of the configuration, which refuses the write and, outside production, the boot.
 *
 * A keyword is in use by the **configuration**, whatever the clock says: a workflow's lifetime and its on/off switch are
 * its parameters, which change without the query type being built again, and a lifetime ends with no event at all. So a
 * search for a keyword whose only workflow is outside its lifetime is accepted, and matches nothing, as the
 * classification gives such a workflow no weight. Only a normal workflow has a call to action, so any other has none.
 */
fun searchKeywordsOf(cxt: KdrCxt, def: WfDef, creations: Map<String, WfFunctionCreation>): Set<String> {
    if (def.entry != WfEntry.normal) {
        return emptySet()
    }
    return buildSet {
        def.tasks.mapNotNullTo(this) { it.ctaKeyword }
        for (usage in def.tasks.flatMap { it.functionUsages }) {
            val creation = creations[usage.fn]?.takeIf { it.event == WfEventType.ctaFilter } ?: continue
            val keywords = creation.searchKeywords(usage)
            if (keywords.isNotEmpty() && buildsFrom(cxt, creation, usage)) addAll(keywords)
        }
    }
}

/**
 * [searchKeywordsOf] with the function kinds this node declares (issue #1600), for a surface reading a live workflow: the
 * workflow pages' keyword counts, and the report paths a client is offered.
 */
fun searchKeywordsOf(cxt: KdrCxt, def: WfDef): Set<String> =
    searchKeywordsOf(cxt, def, SchemaService.get(cxt).workflowFunctionKinds().associateBy { it.fn })

/**
 * [searchKeywordsOf] for a loaded workflow, worked out once and kept with it (issue #1600): what the workflow pages ask
 * of every listed workflow on every read. A reload makes a new [WfDeclared], so a changed definition is read afresh.
 */
fun WfDeclared.searchKeywords(cxt: KdrCxt): Set<String> =
    keywordsCache ?: searchKeywordsOf(cxt, def).also { keywordsCache = it }

/**
 * Whether some task of the live workflow [def] may say whom its call to action waits on: it runs a `ctaFilter` function
 * that may set a label ([CtaFilterFn.mayLabel]), or is an approval whose `waiting` says ([ctaAssignment]).
 */
fun labelsCtaFilter(def: WfDef): Boolean =
    def.entry == WfEntry.normal && def.tasks.any { task ->
        task.ctaFilterFns().any { it.mayLabel } || task.approvalSteps.any { !it.waiting.isNullOrBlank() }
    }

/** Whether [creation] builds a function from [usage]'s settings, as the resolution pass will ask it to. */
private fun buildsFrom(cxt: KdrCxt, creation: WfFunctionCreation, usage: WfFunctionUsage): Boolean =
    try {
        creation.create(cxt, usage)
        true
    } catch (_: KdrException) {
        false
    }

/**
 * What a workflow's CTA carries (issue #1594): its search [keyword], and who may act on it -- [filterRule], with its
 * [filterLabel]. The filter is a **rule**, a cfact expression the deriver stores and each caller's check evaluates
 * against that caller's facts ([passesCtaFilterRule]); nothing here says whether anyone passes it.
 */
class CtaAssignment(
    val keyword: String?,
    val filterRule: String?,
    val filterLabel: String?,
    /** The user it waits on, when a function assigned it to one (issue #1937). */
    val assignee: CtaAssignee? = null,
    /** Who could be assigned it, when the function that set the filter has a pool of them (issue #1937). */
    val pool: CtaPool? = null,
    /**
     * The client's facts it holds for particular users (issue #1937), each fact to the ids of whom it holds for: the
     * people who assessed a claim, `isAssessor`, on its approval. See [namedFactsFor].
     */
    val named: Map<String, List<Long>> = emptyMap(),
) {
    /** The facts of [named] held for the user [userId]: what every surface judging this CTA adds to that caller's facts. */
    fun namedFactsFor(userId: Long): Set<String> = named.filterValues { userId in it }.keys
    /**
     * Who it waits on in words, as one who reads [qualifies] sees it: the [filterLabel], unless the [assignee] no longer
     * qualifies ([assigneeQualifies]), when the fallback's label says it.
     */
    fun effectiveLabel(qualifies: (userId: Long, labels: List<String>) -> Boolean): String? =
        if (assignee != null && !qualifies(assignee.userId, assignee.labels)) assignee.fallbackLabel else filterLabel

    companion object {
        /** A workflow's CTA as its stored state [data] has it ([WFS.ctaFilterRule] and the rest). */
        fun ofState(data: Map<String, Any?>): CtaAssignment = CtaAssignment(
            keyword = data[WFS.ctaKeyword].toOptStr(),
            filterRule = data[WFS.ctaFilterRule].toOptStr(),
            filterLabel = data[WFS.ctaFilterLabel].toOptStr(),
            assignee = data[WFS.ctaAssignee].toOptLongOrNull()?.let { userId ->
                CtaAssignee(
                    userId, data[WFS.ctaAssigneeFact].toOptStr() ?: "", ctaAssigneeLabels(data),
                    data[WFS.ctaFallbackRule].toOptStr(), data[WFS.ctaFallbackLabel].toOptStr(),
                )
            },
            pool = data[WFS.ctaPoolFact].toOptStr()?.let { CtaPool(it, ctaPoolLabels(data), takes = data[WFS.ctaPoolTakes] == true) },
            named = namedFactsOfState(data),
        )

        /** [WFS.ctaNamedFacts] as stored in state [data]: each fact to the users it holds for. */
        fun namedFactsOfState(data: Map<String, Any?>): Map<String, List<Long>> =
            data[WFS.ctaNamedFacts].toJsonListOfMaps().mapNotNull { m ->
                val fact = m[WFS.namedFact].toOptStr() ?: return@mapNotNull null
                fact to m[WFS.namedUsers].toJsonListOrEmpty().mapNotNull { it.toOptLongOrNull() }
            }.toMap()
    }
}

/**
 * The user a step waits on (issue #1937): [userId], who qualified when the CTA was worked out; the client's [fact],
 * which holds for that user alone and which the CTA's rule may name; the [labels] the field naming them requires; and
 * who it waits on once that user no longer qualifies ([assigneeQualifies]) -- the [fallbackRule] and its
 * [fallbackLabel], what the function sets with nobody assigned -- so a step is never left waiting on nobody by a user
 * disabled, or who lost a label, since the form was last written.
 */
class CtaAssignee(
    val userId: Long,
    val fact: String,
    val labels: List<String>,
    val fallbackRule: String?,
    val fallbackLabel: String?,
)

/**
 * Who could be assigned a step (issue #1937): anyone holding [labels], the labels the user field requires as resolved for
 * this form (`adjuster`, `region-northwest`), for whom the client's [fact] holds. What a step waits on while nobody is
 * assigned, when its rule names the fact: every Northwest adjuster, rather than one rule case per region. With [takes],
 * anyone in it may take the step while nobody is assigned it ([StepTakes]).
 */
class CtaPool(val fact: String, val labels: List<String>, val takes: Boolean = false)

/**
 * Whether user [userId] may still be a step's assignee (issue #1937): an active user holding every one of [labels], the
 * labels the user field naming them requires, as a save asks of a user newly named in one. A user disabled, or who has
 * lost one of them -- the label that let them save or approve the step, as a client usually sets it up -- no longer
 * qualifies, and the step waits on its fallback, with no write to the form needed.
 */
fun assigneeQualifies(cxt: KdrCxt, userId: Long, labels: List<String>): Boolean {
    val user = UserService.getOrNull(cxt)?.activeUserById(cxt, userId) ?: return false
    return user.enabled && user.labels.containsAll(labels)
}

/**
 * [assigneeQualifies] for one request or one run, asked once per user and labels however many forms name them, and
 * whether the caller is in a step's pool ([inPool]), from their labels read once.
 */
class AssigneeChecks(private val cxt: KdrCxt) {
    private val answers = HashMap<Pair<Long, List<String>>, Boolean>()
    // The caller's own user row, read once: its client and its labels. Null for a caller no user row stands behind.
    private val caller: AuthUserRow? by lazy {
        val profile = cxt.userProfile
        if (!profile.isRowBacked) return@lazy null
        UserService.getOrNull(cxt)?.queryByUserId(cxt, profile.userId)
    }

    fun qualifies(userId: Long, labels: List<String>): Boolean =
        answers.getOrPut(userId to labels) { assigneeQualifies(cxt, userId, labels) }

    /**
     * Whether the caller is in [pool], the pool of a form of [client] (issue #1937): a user of that client, as only a
     * caller whose own user row is of it is -- not an administrator of every client, nor a user of another client
     * whose labels happen to be spelled the same -- holding every one of its labels, as one the field could name.
     */
    fun inPool(pool: CtaPool, client: String): Boolean =
        caller?.takeIf { it.client == client }?.labels?.containsAll(pool.labels) ?: false
}

/**
 * Whether [cxt]'s caller passes [cta], the CTA of a form of [client] (issue #1937), given [facts] as
 * [passesCtaFilterRule] takes them: its filter rule, with the [CtaAssignee.fact] held for the caller when they are its
 * assignee -- or, once the assignee no longer qualifies ([AssigneeChecks.qualifies]), the fallback rule -- and the
 * [CtaPool.fact] held for them when they are in its pool. What every surface judging a CTA asks, from stored state or
 * worked out now; no CTA passes everyone.
 */
fun passesCta(
    cxt: KdrCxt,
    registry: CFactRegistry,
    client: String,
    cta: CtaAssignment?,
    facts: Set<String>,
    checks: AssigneeChecks = AssigneeChecks(cxt),
): Boolean {
    // The facts held for particular users (issue #1937): the caller's, when they are one of them -- an assessor, say.
    val withNamed = cta?.namedFactsFor(cxt.userProfile.userId)?.let { facts + it } ?: facts
    val held = cta?.pool?.takeIf { checks.inPool(it, client) }?.let { withNamed + it.fact } ?: withNamed
    val assignee = cta?.assignee ?: return passesCtaFilterRule(registry, cta?.filterRule, held)
    return when {
        !checks.qualifies(assignee.userId, assignee.labels) -> passesCtaFilterRule(registry, assignee.fallbackRule, held)
        assignee.userId == cxt.userProfile.userId -> passesCtaFilterRule(registry, cta.filterRule, held + assignee.fact)
        else -> passesCtaFilterRule(registry, cta.filterRule, held)
    }
}

/**
 * Whether a caller passes a CTA's [filterRule] (issue #1595), given [facts]: the request's, the caller's relation to
 * the form (`kdr:isOwner`), and the task's viewer facts for them. The **one** place a filter rule is evaluated, so a
 * stored rule (the state's, for a surface that reads state alone) and one worked out from the form's data now (the
 * judge's, for permission) are judged alike. No rule passes everyone; what passes is reported as
 * [WFC.passesCtaFilter].
 */
fun passesCtaFilterRule(registry: CFactRegistry, filterRule: String?, facts: Set<String>): Boolean =
    filterRule == null || registry.parse(filterRule).matches(facts)

/**
 * What [task], as its workflow's CTA, carries for a form with [entries] (issue #1594): its `ctaFilter` functions run in
 * priority order, then the task's own keyword ([WfTask.ctaKeyword]) where none set one. A filter naming anything but
 * facts about the person is dropped with a warning -- reported, never stored -- since a listing could not evaluate it;
 * the resolution pass refuses such a filter before it runs wherever it can be known ahead.
 *
 * For an approval with steps (issue #1702), [step] is the current one: its rule for who may give it joins the filter
 * (both must pass), and its `waiting` is the label when no function set one. Its rule was held to the same check at load.
 * An approval given at once adds no rule, and its own `waiting` (issue #2017) is the label in the same way. A blank label
 * or `waiting` says nobody, and is taken as none.
 */
fun ctaAssignment(
    cxt: KdrCxt,
    registry: CFactRegistry,
    /** The form's client, whose schema says what its fields hold. */
    client: String,
    workflowId: String,
    task: WfTask,
    entries: List<Map<String, Any?>>,
    step: WfApprovalStep? = null,
): CtaAssignment {
    val params = CtaFilterParams(entries, client)
    val fns = task.ctaFilterFns()
    fns.forEach { it.computeCtaFilter(cxt, params) }
    // Any filter may name a pool's fact (issue #1937), whether or not this form has a pool: with none (its region not yet
    // set, say) the fact holds for nobody, and the filter is not dropped for naming it, which would open the step to all.
    // So may any name a fact a function holds for particular users (issue #1937), held for them whatever the filter.
    @Suppress("CollectionConcatenationToBuildCollection")
    val personFacts = personFactNames(registry.requestNames, task) + fns.flatMap { it.poolFacts } + fns.flatMap { it.namedFacts }
    // A filter set with a user assigned may name the assignee's fact as well (issue #1937); one set with nobody may not.
    fun checked(filter: String?, assigneeFact: String? = null): String? = filter?.takeIf {
        val named = personFacts + listOfNotNull(assigneeFact)
        val problem = ctaFilterProblem(registry.names, named, filter) ?: return@takeIf true
        LogSchema.warn(cxt) {
            "Workflow '$workflowId' task '${task.id}' concluded the CTA filter '$filter', which $problem. Not storing it."
        }
        false
    }
    val filter = checked(params.filter, params.assignee?.fact)
    // The user it waits on (issue #1937), only beside a filter, whose fallback is held to the same check.
    val assignee = params.assignee?.takeIf { filter != null }
    // A keyword is held to the closed list as a task's own is; a function's that is not one is dropped, with a warning
    // as a bad filter is, and the task's own stands.
    val keyword = params.keyword?.takeIf { keyword ->
        (keyword in CTAK.all).also { known ->
            if (!known) {
                LogSchema.warn(cxt) {
                    "Workflow '$workflowId' task '${task.id}' concluded the keyword '$keyword', which is not a search keyword " +
                        "(${CTAK.all.joinToString(", ")}). Not storing it."
                }
            }
        }
    } ?: task.ctaKeyword
    val label = filter?.let { params.label }?.ifBlank { null }
    val fallback = assignee?.let { checked(it.fallbackRule) }
    // Who could be assigned the step, beside the filter that may name them.
    val pool = params.pool?.takeIf { filter != null }
    val named = params.named.filterValues { it.isNotEmpty() }
    val waiting = (if (step == null) task.approval?.waiting else step.waiting)?.ifBlank { null }
    val fallbackLabel = fallback?.let { assignee.fallbackLabel }?.ifBlank { null } ?: waiting
    if (step == null) {
        return CtaAssignment(
            keyword, filterRule = filter, filterLabel = label ?: waiting,
            assignee = assignee?.let { CtaAssignee(it.userId, it.fact, it.labels, fallback, fallbackLabel) },
            pool = pool,
            named = named,
        )
    }
    fun joined(f: String?) = f?.let { "($it),(${step.effectiveApproveWhen})" } ?: step.effectiveApproveWhen
    return CtaAssignment(
        keyword, filterRule = joined(filter), filterLabel = label ?: waiting,
        assignee = assignee?.let { CtaAssignee(it.userId, it.fact, it.labels, joined(fallback), fallbackLabel) },
        pool = pool,
        named = named,
    )
}
