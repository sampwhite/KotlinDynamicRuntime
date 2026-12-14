package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.cfact.CFactParser
import com.dynamicruntime.common.cfact.analyzeCFactOrAlways
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.counter.counterFieldsOf
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.declaredFtypes
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.FTypeDef
import com.dynamicruntime.common.gedra.FTypeService
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GID
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.context.KdrSchemaStore
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigCollector
import com.dynamicruntime.common.gedra.GedraConfigIssue
import com.dynamicruntime.common.gedra.GedraTrait
import com.dynamicruntime.common.gedra.checkMode
import com.dynamicruntime.common.gedra.ftypeOf
import com.dynamicruntime.common.gedra.issue
import com.dynamicruntime.common.gedra.optionalTraitKept
import com.dynamicruntime.common.gedra.optionalTraitWarning
import com.dynamicruntime.common.gedra.reportConfigProblem
import com.dynamicruntime.common.gedra.requiredOfEmptyEntry
import com.dynamicruntime.common.gedra.supportedTraits
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.declaresPath
import com.dynamicruntime.common.schema.refName
import com.dynamicruntime.common.startup.BootCheckMode
import com.dynamicruntime.common.uiblock.UIB
import com.dynamicruntime.common.uiblock.collectExpressions
import com.dynamicruntime.common.util.analyzeTemplate
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import java.util.concurrent.ConcurrentHashMap

/** One workflow as declared: the definition and the bundle it came from, which together make its [ref]. */
class WfDeclared private constructor(val bundle: GedraConfig, val def: WfDef, written: WfDeclared?) {
    constructor(bundle: GedraConfig, def: WfDef) : this(bundle, def, null)

    /**
     * This workflow as declared: itself, or, for one resolved for a form's type ([forFtype]) or for a new form
     * ([withoutTraits]), the one it was resolved from -- whose definition is what an editor changes.
     */
    val written: WfDeclared = written ?: this

    /** How a stored gedra refers to this workflow: the bundle id (revision included) and the workflow id. */
    val ref: WfRef = WfRef(bundle.gedraId, def.workflowId)

    /**
     * The schema store this workflow's pages were last drawn from, with the client store it was built over -- the
     * cache `workflowSchemaStore` keeps (issue #984). One slot, since a workflow is one client's.
     */
    @Volatile
    internal var storeCache: Pair<KdrSchemaStore, KdrSchemaStore>? = null

    /** The search keywords its calls to action may carry, read once per load ([searchKeywords], issue #1600). */
    @Volatile
    internal var keywordsCache: Set<String>? = null

    /**
     * What [forFtype] resolved, by the type's id, with the type it was resolved for: one entry per id, replaced when a
     * reload brings a new definition of the type, so it never holds more than the client's types, however long this lives.
     */
    private val byFtype = ConcurrentHashMap<String, Pair<FTypeDef, WfDeclared>>()

    /**
     * This workflow as it is for a form of [type] (issue #1903): the task collecting its form's type's traits collects
     * them. Itself when nothing changes -- no task does, or the form is of no type.
     */
    fun forFtype(type: FTypeDef?): WfDeclared {
        if (type == null || !def.collectsFtype) return this
        byFtype[type.ftypeId]?.let { (resolvedFor, resolved) -> if (resolvedFor === type) return resolved }
        return WfDeclared(bundle, def.forFtype(type), this).also { byFtype[type.ftypeId] = type to it }
    }

    /** This workflow as it is for a form of [client] holding [entries], by the type they say it is of; see [forFtype]. */
    fun forForm(cxt: KdrCxt, client: String, entries: List<Map<String, Any?>>): WfDeclared =
        if (def.collectsFtype) forFtype(FTypeService.getOrNull(cxt)?.forClient(client)?.get(ftypeOf(entries))) else this

    /** This workflow without the traits [left], which a new form may not hold (issue #2065); itself when no task lists one. */
    fun withoutTraits(left: Set<String>): WfDeclared {
        val without = def.withoutTraits(left)
        return if (without === def) this else WfDeclared(bundle, without, written)
    }

    override fun toString(): String = ref.text
}

/**
 * The workflows one scope sees, keyed by workflow id (issues #533, #953, #1120).
 *
 * There is one per client: the workflows its own configuration declares, and nothing else. The global one holds the
 * deployment's **templates** (`WorkflowTemplates`), which no client runs as they are -- a client takes a workflow from
 * one by naming it in a workflow of its own (`WFD.fromTemplate`).
 */
class WorkflowRegistry(
    /** The client this is for, or null for the global registry. */
    val client: String?,
    /** Every workflow visible in this scope, by id, in arrival order. */
    val workflows: Map<String, WfDeclared>,
    /**
     * The default parameters the scope's source code declares for its workflows, by workflow id (issue #1386): what a
     * workflow runs with until the client, or a sandbox of it, sets its own (`WorkflowParamsService`). A sandbox's are
     * its client's, which its configuration copies.
     */
    val paramDefaults: Map<String, WfParams> = emptyMap(),
) {
    /** The creation workflow of this scope, or null when it has none. At most one, by check. */
    val creation: WfDeclared? = workflows.values.firstOrNull { it.def.entry == WfEntry.creation }

    /** The core details workflow of this scope, or null when it has none. At most one, by check (issue #656). */
    val coreDetails: WfDeclared? = workflows.values.firstOrNull { it.def.entry == WfEntry.coreDetails }

    /**
     * Whether a step of this scope's workflows can wait on somebody (issue #1637): it has a normal or a core details
     * workflow, whose current task stays to be taken after a form is made. A creation workflow's is taken as it is
     * made. What decides whether "Waiting on you" is worth asking about at all.
     */
    val hasWaitingWorkflows: Boolean = workflows.values.any { it.def.entry == WfEntry.normal || it.def.entry == WfEntry.coreDetails }

    /** The workflow named, or null. */
    fun workflow(id: String): WfDeclared? = workflows[id]

    override fun toString(): String = "${client ?: GID.globalClient}: ${workflows.keys}"
}

/** The global registry -- the templates -- and each client's; a client absent from [byClient] has no workflows. */
class WorkflowRegistries(val global: WorkflowRegistry, val byClient: Map<String, WorkflowRegistry>) {
    /** The registry [client] sees: their own, empty when they declare none; the templates' for no client. */
    fun forClient(client: String?): WorkflowRegistry =
        if (client == null) global else byClient[client] ?: WorkflowRegistry(client, emptyMap())

    companion object {
        val empty: WorkflowRegistries = WorkflowRegistries(WorkflowRegistry(null, emptyMap()), emptyMap())
    }
}

/**
 * What a label's backend fragment pull resolved to, as the check needs it: whether the file exists at all,
 * whether it is a **backend** file (a backend pull may not name a served file), and whether the key is there.
 */
class WfFragmentHit(val found: Boolean, val backend: Boolean, val present: Boolean)

/**
 * Looks a three-part fragment reference up for one client -- the seam through which the check reaches the
 * fragment service without depending on it, so the checks are testable over plain data.
 */
fun interface WfFragmentLookup {
    fun lookup(client: String?, fileId: String, namespace: String, key: String): WfFragmentHit?
}

/**
 * Builds the global workflow registry and each present client's from the collected bundles, refusing or
 * dropping what does not hold up (issue #533).
 *
 * **A client runs only its own workflows** (issue #1120). A global workflow is a **template**: checked here, against
 * the global scope, so a broken one fails as any source configuration does, and inherited by no client. A client takes
 * a workflow from a template by declaring one of its own that names it (`WFD.fromTemplate`), which is read as the
 * template with the client's changes ([expandWorkflowTemplate]) before it reaches this build -- so here it is a
 * client's workflow like any other, held to the client's traits and cfacts. A global id is rooted (`kdr:coreDetails`,
 * issue
 * #953) and a client's bare, so the two never meet.
 *
 * **What is checked**, per scope and per workflow -- each a thing that would otherwise fail silently or late:
 *
 * - The entry kind is one that is built. `creation`, `coreDetails` and `normal` (issue #794) all are; the check
 *   stays so a kind added to the enum ahead of its implementation is refused rather than accepted and inert.
 * - Every trait a task collects is one the scope may use: the client's supported set, or for a global
 *   workflow the traits global can see. A workflow naming a trait its client cannot store would fail at the
 *   first save, for one client, after the form had been filled in.
 * - Every label's backend fragment pull (`%{@t("file.namespace.key")}`) resolves: three parts, an existing
 *   **backend** file, a present key -- unless the pull guards its own absence. The same static check the
 *   fragment service runs over files, applied to the labels a definition carries; a frontend pull (`${...}`)
 *   binds at request time and is the author's assertion, as it is everywhere.
 * - At most one workflow of each single-instance kind (creation, core details workflow) per client. The templates may offer several.
 * - Every cfact expression the definition carries -- eligibility tests, form-fact rules, trait locks, a
 *   task's display, and its who-may-save rule -- parses against the scope's cfact names, as UiBlocks' do, so a
 *   misspelled cfact refuses the workflow here rather than being a test that silently never passes.
 *
 * A problem is handed to [reportConfigProblem], judged by the origin of the workflow's own bundle (issue #839):
 * for source config a refused boot everywhere but production, for stored config only in unit tests. When
 * forgiven, the workflow is **dropped from that scope** and the node carries on -- proportionate, because a
 * workflow that is not there is a state the design already defines (the client's people see no such workflow),
 * where a half-checked one would run.
 *
 * Theme: #TPLPS.
 */
fun buildWorkflowRegistries(
    cxt: KdrCxt,
    configs: GedraConfigCollector,
    /** The clients present on this node, by id, with their definitions. */
    clients: Map<String, ClientDef>,
    /** The qualified type names a client overlaid -- what `supportedTraits` reads as "customized". */
    overlaidTypes: (client: String) -> Set<String>,
    fragments: WfFragmentLookup,
    /**
     * The cfact names a scope's expressions may use -- its cfact registry's (null for the global scope). What an
     * eligibility test (issue #783) is parsed against, so a misspelled cfact refuses the workflow at boot rather
     * than being a test that silently never passes.
     */
    cfactNames: (scope: String?) -> Set<String>,
    issues: MutableList<GedraConfigIssue>,
    /**
     * Build only this client's registry (issue #842), inheriting from [runningGlobal] rather than re-checking the
     * global scope: a reload changes one client's workflows, and re-judging the rest would report their problems
     * again (or, on strict, refuse this reload over them). Null builds every scope, as the boot does.
     */
    onlyClient: String? = null,
    /** The global registry the node runs now; with [onlyClient], what the client inherits from. */
    runningGlobal: WorkflowRegistry? = null,
    /** The types a client declared that its variant dropped (issue #841): their traits are not supported. */
    droppedTypes: (client: String) -> Set<String> = { emptySet() },
    /**
     * The schema a scope's workflows' type alterations are judged against (issue #984) -- the scope's store; null
     * skips the check, for a caller with no schema to judge by.
     */
    schemaStore: ((scope: String?) -> KdrSchemaStore)? = null,
): WorkflowRegistries {
    // The entry kinds that are implemented; a workflow declaring any other is dropped rather than run
    // half-built. `normal` landed with issue #794.
    val builtEntries = setOf(WfEntry.creation, WfEntry.coreDetails, WfEntry.normal)
    // The entry kinds a scope has at most one of: declaring one takes over that kind, and a second is refused.
    // `normal` is many-per-form, so it is deliberately not here now that it is built.
    val singletonEntries = WfEntry.singletons

    fun declaredIn(owner: String): List<WfDeclared> = configs.configs
        .filter { it.gedraId.client == owner }
        .flatMap { bundle -> bundle.workflows.values.map { WfDeclared(bundle, it) } }

    // Held by the workflow's own bundle (issue #839): a stored workflow naming something that is not there is
    // forgiven as stored config, whichever side changed last.
    fun problem(scope: String?, w: WfDeclared, what: String) = w.bundle.issue(
        "Workflow '${w.ref}' $what",
        "Dropping it from ${scope?.let { "client '$it'" } ?: "the global registry"}.",
        GCEL.workflow, w.def.workflowId,
    )
    // `off` for the bundle's origin admits the workflow unchecked.
    fun unchecked(w: WfDeclared) = w.bundle.checkMode(cxt) == BootCheckMode.off

    // The defaults [client]'s source code declares for its workflows (issue #1386), each for one of the [admitted]
    // normal workflows source code declares -- the client's own, or its template's, which arrive together in the
    // template's copy -- and not one the client stores, which a later edit could remove from under a default that
    // source code cannot change; and each declared once. What does not hold up is a mistake in the code, judged by the
    // origin of the configuration declaring it, and left out.
    fun paramDefaultsOf(client: String, admitted: Map<String, WfDeclared>): Map<String, WfParams> {
        val out = LinkedHashMap<String, WfParams>()
        val declaredBy = HashMap<String, GedraConfig>()
        for (bundle in configs.configs.filter { it.gedraId.client == client && it.workflowParams.isNotEmpty() }) {
            for ((workflowId, params) in bundle.workflowParams) {
                fun refuse(why: String) = reportConfigProblem(
                    cxt,
                    bundle.issue("Default parameters for workflow '$workflowId' in '${bundle.gedraId}' $why", "Leaving them out.", GCEL.workflow, workflowId),
                    issues,
                )
                val w = admitted[workflowId]
                when {
                    bundle.checkMode(cxt) == BootCheckMode.off -> out[workflowId] = params
                    workflowId in declaredBy -> refuse("are declared a second time, beside '${declaredBy.getValue(workflowId).gedraId}'.")
                    w == null || (w.bundle.isStored && w.bundle.inheritedFrom == null) ->
                        refuse("name no workflow of client '$client' declared in code, its own or its template's.")
                    w.def.entry != WfEntry.normal -> refuse("name a ${w.def.entry.words} workflow; only a normal workflow has parameters.")
                    else -> out[workflowId] = params
                }
                declaredBy.putIfAbsent(workflowId, bundle)
            }
        }
        return out
    }

    // The ftypes a scope's workflows may collect the traits of (issue #1903): a client's own, and the templates' none.
    fun ftypesOf(scope: String?): List<FTypeDef> = scope?.let { declaredFtypes(configs, it) }.orEmpty()

    // The checks that depend on nothing but the definition and the scope's own vocabulary. `off` admits
    // everything as declared -- the reading `GedraConfigCollector` gives the mode -- rather than checking and
    // then dropping: `reportConfigProblem` has no off branch, because its callers never reach it when off.
    fun admits(scope: String?, w: WfDeclared, usable: Set<String>): Boolean {
        if (unchecked(w)) {
            return true
        }
        if (w.def.entry !in builtEntries) {
            reportConfigProblem(
                cxt,
                problem(
                    scope, w,
                    "is entered by '${w.def.entry}', which is not built yet; only ${builtEntries.joinToString(" and ") { "'$it'" }} are.",
                ),
                issues,
            )
            return false
        }
        // The workflow's own label (issue #719) rides the same check as a task's: a pull that cannot resolve
        // would title the page with a broken template.
        if (w.def.label.isNotBlank()) {
            labelProblem(scope, w.def.label, fragments)?.let {
                reportConfigProblem(cxt, problem(scope, w, "has a label that $it"), issues)
                return false
            }
        }
        // Eligibility (issue #783): each test parses against this scope's cfacts, and each explanation rides the
        // label check. A global workflow is parsed against the global registry only -- a client may add cfact
        // names but never remove one, so what parses globally parses in every client that inherits it.
        if (w.def.eligibility.isNotEmpty()) {
            val allowed = cfactNames(scope)
            for (e in w.def.eligibility) {
                analyzeCFactOrAlways(e.test, allowed).problems.firstOrNull()?.let {
                    reportConfigProblem(
                        cxt,
                        problem(scope, w, "has an eligibility test '${e.id}' whose cfact test does not parse: ${it.message}"),
                        issues,
                    )
                    return false
                }
                rowFactProblem(e.test)?.let {
                    reportConfigProblem(cxt, problem(scope, w, "has an eligibility test '${e.id}' that $it"), issues)
                    return false
                }
                labelProblem(scope, e.explanation, fragments)?.let {
                    reportConfigProblem(cxt, problem(scope, w, "has an explanation on eligibility test '${e.id}' that $it"), issues)
                    return false
                }
            }
        }
        // Form-fact rules (issues #784, #2088): the condition parses against the scope's cfacts, like a test, and the fact
        // given is one the scope declares -- a platform one was held to the platform's list when the definition was built,
        // and a client's own has to be declared, as an approval's does, or no test could name it.
        for (r in w.def.formFacts) {
            if (r.cfact !in cfactNames(scope)) {
                reportConfigProblem(
                    cxt,
                    problem(scope, w, "has a form-fact rule giving the form '${r.cfact}', which this scope does not declare."),
                    issues,
                )
                return false
            }
            analyzeCFactOrAlways(r.whenExpr, cfactNames(scope)).problems.firstOrNull()?.let {
                reportConfigProblem(
                    cxt,
                    problem(scope, w, "has a '${r.cfact}' form-fact rule whose condition does not parse: ${it.message}"),
                    issues,
                )
                return false
            }
            rowFactProblem(r.whenExpr)?.let {
                reportConfigProblem(cxt, problem(scope, w, "has a '${r.cfact}' form-fact rule whose condition $it"), issues)
                return false
            }
        }
        // Trait locks (issue #857): each condition parses against the scope's cfacts -- a lock whose condition could not
        // parse would refuse every write, or none, and the first person to find out would be the one locked out.
        for (lock in w.def.locks) {
            for ((what, expr) in listOfNotNull("condition" to lock.whenExpr, lock.overrideWhen?.let { "override rule" to it })) {
                analyzeCFactOrAlways(expr, cfactNames(scope)).problems.firstOrNull()?.let {
                    reportConfigProblem(
                        cxt,
                        problem(scope, w, "has a lock on trait '${lock.traitId}' whose $what does not parse: ${it.message}"),
                        issues,
                    )
                    return false
                }
                rowFactProblem(expr)?.let {
                    reportConfigProblem(cxt, problem(scope, w, "has a lock on trait '${lock.traitId}' whose $what $it"), issues)
                    return false
                }
            }
        }
        // Type alterations (issue #984): only a type the workflow's pages draw, merged and laid out soundly over the
        // scope's view of it -- the checks a client's layout alteration gets, one scope down.
        schemaStore?.let { storeOf ->
            val traits = configs.traitsFor(scope ?: GID.globalClient)
            typeAlterationProblem(w, storeOf(scope), traits, ftypesOf(scope))?.let {
                reportConfigProblem(cxt, problem(scope, w, it), issues)
                return false
            }
            // An approval's own (issue #1875): the same checks, over the workflow's view of the types it shows.
            approvalAlterationProblem(w, storeOf(scope), traits)?.let {
                reportConfigProblem(cxt, problem(scope, w, it), issues)
                return false
            }
        }
        val warnings = mutableListOf<GedraConfigIssue>()
        val traitsById by lazy { configs.traitsFor(scope ?: GID.globalClient).associateBy { it.traitId } }
        val workflowStore by lazy { schemaStore?.let { workflowSchemaStore(it(scope), w) } }
        for (task in w.def.tasks) {
            task.traits.firstOrNull { it.traitId !in usable }?.let {
                reportConfigProblem(
                    cxt,
                    problem(
                        scope, w,
                        "collects the trait '${it.traitId}' in task '${task.id}', which " +
                            (scope?.let { c -> "client '$c' does not support" } ?: "no global config declares") +
                            ". A form could be filled in and then refused at its first save.",
                    ),
                    issues,
                )
                return false
            }
            // An optional trait whose data requires a field outside a gate, or whose form does (issue #1948): the task's
            // form sends an entry for it and checks it, so it is required in practice. Warned about, and kept -- said once
            // the workflow is admitted, so a workflow dropped by a later check is not also warned about. Judged under the
            // layouts the workflow's pages draw, its own alterations merged in, as its save judges them.
            workflowStore?.let { store ->
                for (ref in task.traits.filter { !it.required && !it.onlyWithValue }) {
                    val required = requiredOfEmptyEntry(traitsById[ref.traitId], store)
                    if (required.isEmpty()) continue
                    val message = optionalTraitWarning(
                        "Workflow '${w.ref}'", ref.traitId, " in task '${task.id}'", required,
                        mayOnlyShow = w.def.entry != WfEntry.creation,
                    )
                    warnings += w.bundle.issue(message, optionalTraitKept, GCEL.workflow, w.def.workflowId, warning = true)
                }
            }
            // An approval task (issue #787): the cfact an approval emits must be one this scope declares -- an
            // approval that emitted an unknown name could gate nothing -- and its copy rides the label check.
            // So must each step's (issue #1702), asserted once the step is given.
            task.approval?.let { approval ->
                // The traits it names to show (issue #1875) are drawn from the form's entries, so each must be one this
                // scope has: a trait it lacks would show nothing, and say nothing about why.
                approval.showTraits.orEmpty().firstOrNull { it !in usable }?.let {
                    reportConfigProblem(
                        cxt,
                        problem(
                            scope, w,
                            "has an approval task '${task.id}' showing the trait '$it', which " +
                                (scope?.let { c -> "client '$c' does not support" } ?: "no global config declares") + ".",
                        ),
                        issues,
                    )
                    return false
                }
                // So must those that go with it when it is taken away (issue #2067): a name that is no trait removes nothing,
                // and the data it was meant for would stay.
                approval.removesTraits.firstOrNull { it !in usable }?.let {
                    reportConfigProblem(
                        cxt,
                        problem(
                            scope, w,
                            "has an approval task '${task.id}' removing the trait '$it' (${WFD.removesTraits}), which " +
                                (scope?.let { c -> "client '$c' does not support" } ?: "no global config declares") + ".",
                        ),
                        issues,
                    )
                    return false
                }
                // A form's type, and a trait whose field a counter fills, stay with the form once saved (issue #2067): their
                // removal is refused, and with it every act that would take the approval away, so the workflow is dropped
                // rather than kept to fail at each reversal with a message about the trait.
                for (traitId in approval.removesTraits) {
                    val counted = if (traitId == GT.ftype) null else schemaStore?.let { storeOf ->
                        traitsById[traitId]?.let { storeOf(scope).types[it.typeName]?.properties?.get(GE.data)?.valueType }
                            ?.let(::counterFieldsOf)?.keys?.firstOrNull()
                    }
                    val why = when {
                        traitId == GT.ftype -> "a form's type is not removed that way"
                        counted != null -> "a counter fills its field '$counted', and an id given to a form stays with it"
                        else -> continue
                    }
                    reportConfigProblem(
                        cxt,
                        problem(
                            scope, w,
                            "has an approval task '${task.id}' removing the trait '$traitId' (${WFD.removesTraits}), but $why.",
                        ),
                        issues,
                    )
                    return false
                }
                val emitted = listOf(approval.cfact) + approval.steps.mapNotNull { it.cfact }
                emitted.firstOrNull { it !in cfactNames(scope) }?.let { cfact ->
                    reportConfigProblem(
                        cxt,
                        problem(
                            scope, w,
                            "has an approval task '${task.id}' emitting the cfact '$cfact', which this scope does not declare.",
                        ),
                        issues,
                    )
                    return false
                }
                // Who may approve (issue #1595) parses like a save rule: one that failed to would refuse every approval.
                // A rule per step, when the approval has steps (issue #1702).
                (listOfNotNull(approval.approveWhen) + approval.steps.mapNotNull { it.approveWhen }).forEach { rule ->
                    analyzeCFactOrAlways(rule, cfactNames(scope)).problems.firstOrNull()?.let {
                        reportConfigProblem(
                            cxt, problem(scope, w, "has a rule for who may approve task '${task.id}' that does not parse: ${it.message}"),
                            issues,
                        )
                        return false
                    }
                }
            }
            // A task's display (issue #788): every condition in it parses against this scope's cfacts, each branch
            // names a mode there is, and a text branch's copy rides the label check below -- a display that fails
            // any of these would mis-render for somebody, and a page is the worst place to find out.
            // Who may save the task (issue #856): its rule parses against this scope's cfacts, like a display's
            // conditions -- a rule that failed to parse would refuse every save, found by the first person refused.
            task.saveWhen?.let { rule ->
                analyzeCFactOrAlways(rule, cfactNames(scope)).problems.firstOrNull()?.let {
                    reportConfigProblem(
                        cxt, problem(scope, w, "has a rule for who may save task '${task.id}' that does not parse: ${it.message}"),
                        issues,
                    )
                    return false
                }
            }
            // When its work is finished (issue #2053): a rule that could not be judged would leave the task open for good.
            task.doneWhen?.let { rule ->
                doneWhenProblem(rule, task, traitsById, schemaStore?.let { it(scope) })?.let {
                    reportConfigProblem(
                        cxt,
                        problem(scope, w, "has a rule for when task '${task.id}' is finished ('${WFD.doneWhen}': '${rule.text}') that $it"),
                        issues,
                    )
                    return false
                }
            }
            task.display?.let { display ->
                displayProblem(display, cfactNames(scope))?.let {
                    reportConfigProblem(cxt, problem(scope, w, "has a display on task '${task.id}' that $it"), issues)
                    return false
                }
            }
            val displayTexts = task.display?.let { displayBranches(it) }.orEmpty()
                .mapNotNull { it[WDSP.text].toOptStr() }
                .map { "display text of task '${task.id}'" to it }
            // An approval's copy: its prompt, button, label, waiting, and the words around them (issue #2017), its own or each
            // step's (issue #1702).
            val declaresSteps = !task.approval?.steps.isNullOrEmpty()
            val approvalCopy = task.approvalSteps.flatMap { step ->
                val of = if (declaresSteps) "approval step '${step.id}'" else "approval"
                listOfNotNull(
                    "$of prompt of task '${task.id}'" to step.prompt,
                    "$of button of task '${task.id}'" to step.button,
                    step.label?.let { "$of label of task '${task.id}'" to it },
                    step.waiting?.let { "$of waiting text of task '${task.id}'" to it },
                ) + step.words.toJsonMap().map { (key, text) -> "$of '$key' text of task '${task.id}'" to text }
            }
            val labels = buildList {
                addAll(listOf("task '${task.id}'" to task.label))
                task.saves.mapTo(this) { "save '${it.id}'" to it.label }
                addAll(displayTexts)
                addAll(approvalCopy)
            }
            for ((where, label) in labels) {
                labelProblem(scope, label, fragments)?.let {
                    reportConfigProblem(cxt, problem(scope, w, "has a label on $where that $it"), issues)
                    return false
                }
            }
        }
        warnings.forEach { reportConfigProblem(cxt, it, issues) }
        return true
    }

    // The ftypes a normal workflow is bound to (issue #1905): each one the scope defines. One it does not is refused at a
    // write and, forgiven at a load, left out of the list rather than costing the workflow; with none left, the workflow
    // is for no form rather than for every one, which is what the list was there to prevent. A list naming none is the
    // same. A template has no ftypes to be bound to, so a template bound to any is refused here too. Judged against the
    // ftypes as declared, as a task's ftype traits are: this runs in a write's trial too, before the candidate's ftypes are
    // kept anywhere, and an ftype the load drops is reported there as a problem of its own.
    fun boundToDefined(scope: String?, w: WfDeclared): WfDeclared {
        val bound = w.def.ftypes ?: return w
        if (unchecked(w)) return w
        val defined = ftypesOf(scope).map { it.ftypeId }.toSet()
        val kept = bound.filter { it in defined }
        val where = scope?.let { "client '$it'" } ?: "the global registry"
        fun report(what: String, remedy: String) =
            reportConfigProblem(cxt, w.bundle.issue("Workflow '${w.ref}' $what", remedy, GCEL.workflow, w.def.workflowId), issues)
        val noneLeft = "With no form type left, it is for no form."
        for (id in bound.filter { it !in defined }) {
            report("is bound to the form type '$id', which $where does not define.", "Leaving the type out of its list." +
                if (kept.isEmpty()) " $noneLeft" else "")
        }
        if (bound.isEmpty()) report("is bound to no form type; leave its ftypes out to have it for every form.", noneLeft)
        return if (kept.size == bound.size) w else WfDeclared(w.bundle, w.def.withFtypes(kept))
    }

    // One scope: its own workflows, then the singleton rule over the result.
    fun assemble(scope: String?, own: List<WfDeclared>, usable: Set<String>): WorkflowRegistry {
        val out = LinkedHashMap<String, WfDeclared>()
        // Two bundles of one scope naming one workflow is a collision, refused the way two configs declaring one trait
        // are: first kept, second dropped, and said so, since a silent last-wins is the shape nobody reports.
        for (w in own.filter { admits(scope, it, usable) }.map { boundToDefined(scope, it) }) {
            out[w.def.workflowId]?.let { first ->
                reportConfigProblem(
                    cxt,
                    problem(
                        scope, w,
                        "is declared a second time in this scope, beside '${first.ref}'. A workflow id identifies " +
                            "one definition within its client; keeping the first.",
                    ),
                    issues,
                )
            } ?: run { out[w.def.workflowId] = w }
        }
        // A client has one workflow of each singleton kind. The templates may offer several -- a deployment may ship
        // more than one way to create a form -- since no client runs them.
        if (scope != null) {
            for (kind in singletonEntries) {
                val ofKind = out.values.filter { it.def.entry == kind }
                for (extra in ofKind.drop(1).filterNot { unchecked(it) }) {
                    reportConfigProblem(
                        cxt,
                        problem(
                            scope, extra,
                            "is a second ${kind.words} workflow beside '${ofKind.first().ref}'. A client can have only one ${kind.words} " +
                                "workflow; keeping the first declared.",
                        ),
                        issues,
                    )
                    out.remove(extra.def.workflowId)
                }
            }
        }
        return WorkflowRegistry(scope, out, if (scope != null) paramDefaultsOf(scope, out) else emptyMap())
    }

    val globalUsable = configs.traitsFor(GID.globalClient).map { it.traitId }.toSet()
    // The templates: checked as a scope of their own, inherited by nobody.
    val global = runningGlobal.takeIf { onlyClient != null }
        ?: assemble(null, declaredIn(GID.globalClient), globalUsable)
    val byClient = LinkedHashMap<String, WorkflowRegistry>()
    for ((client, def) in clients) {
        if (onlyClient != null && client != onlyClient) continue
        val own = declaredIn(client)
        // A client declaring no workflow still has its defaults judged: each names a workflow it does not have.
        if (own.isEmpty() && configs.configs.none { it.gedraId.client == client && it.workflowParams.isNotEmpty() }) continue
        // A client sees global's traits through `supportedTraits`, which also admits what it customized.
        val usable = supportedTraits(configs, client, def, overlaidTypes(client), droppedTypes(client))
            .map { it.traitId }.toSet()
        byClient[client] = assemble(client, own, usable)
    }
    return WorkflowRegistries(global, byClient)
}

/**
 * What is wrong with [label] as a backend template, or null: a syntax problem, or a literal `@t` pull that
 * does not resolve for [client]. A pull that guards its own absence (`?:`, a null test) is left to its
 * default, as the fragment service's own check leaves it.
 */
internal fun labelProblem(client: String?, label: String, fragments: WfFragmentLookup): String? {
    val analysis = label.analyzeTemplate(prefix = '%')
    analysis.issues.firstOrNull()?.let { return "does not parse as a template: ${it.message}." }
    for (ref in analysis.refs) {
        val firstDot = ref.key.indexOf('.')
        val secondDot = if (firstDot < 0) -1 else ref.key.indexOf('.', firstDot + 1)
        if (firstDot <= 0 || secondDot < 0 || secondDot == ref.key.length - 1) {
            return "pulls '${ref.key}', which is not a three-part 'file.namespace.key' backend reference."
        }
        val fileId = ref.key.substring(0, firstDot)
        val namespace = ref.key.substring(firstDot + 1, secondDot)
        val key = ref.key.substring(secondDot + 1)
        val hit = fragments.lookup(client, fileId, namespace, key)
        if (hit == null || !hit.found) {
            return "pulls '${ref.key}', but no fragment file '$fileId' is declared."
        }
        if (!hit.backend) {
            return "pulls '${ref.key}' from '$fileId', which is a served (frontend) file; a backend pull names a backend file."
        }
        if (!hit.present && !ref.tolerant) {
            return "pulls '${ref.key}', but '$fileId' has no '$namespace.$key'."
        }
    }
    return null
}

/**
 * What is wrong with [rule], [task]'s rule for when its work is finished (issue #2053), or null: it has to parse, pull no
 * fragment copy, read something, be able to come out `true`, and read only fields that exactly one of the task's traits
 * declares, since their data is read as one map. Not a field of a trait a form holds several entries of (`g-primaryKey`),
 * which has no one value, and not one the server computes (`g-derived`), which the page has no value of for unsaved data.
 * The fields are judged where there is a [store] to find the traits' types in.
 */
private fun doneWhenProblem(rule: WfDoneWhen, task: WfTask, traits: Map<String, GedraTrait>, store: KdrSchemaStore?): String? {
    val paths = try {
        if (rule.expression.pullsFragments) return "pulls copy with '@t', which there is none of where a task is judged."
        rule.paths
    } catch (e: KdrException) {
        return "does not parse: ${e.message}"
    }
    if (paths.isEmpty()) return "reads no field, so it would come out the same for every form."
    val neverTrue = "can never come out as yes, so the task would never be finished. Read a yes-or-no field, or test one, as " +
        "in 'amount > 0' or 'notes != null'."
    if (store == null) return neverTrue.takeIf { !rule.expression.canBeTrue { true } }
    val types = task.traits.mapNotNull { ref ->
        traits[ref.traitId]?.dataSchema?.get(SCH.dRef).toOptStr()?.let { store.types[refName(it)] }?.let { ref.traitId to it }
    }
    paths.firstNotNullOfOrNull { path ->
        val owners = types.filter { (_, type) -> path.substringBefore('.') in type.properties && declaresPath(type, path) }
        when {
            owners.isEmpty() -> "reads '$path', which no trait the task collects has."
            owners.size > 1 -> "reads '$path', which more than one trait of the task has: ${owners.joinToString(", ") { "'${it.first}'" }}."
            owners.single().second.primaryKey.isNotEmpty() ->
                "reads '$path' of the trait '${owners.single().first}', which a form can hold several entries of."
            typesAlong(owners.single().second, path).any { it.derived } ->
                "reads '$path', which the server computes as the form is saved. Write what it is computed from instead."
            else -> null
        }
    }?.let { return it }
    // Each path has one owner by now. One that goes into a value whose fields are not declared is not judged.
    val canBeTrue = rule.expression.canBeTrue { path ->
        val type = types.first { (_, type) -> path.substringBefore('.') in type.properties }.second
        val along = typesAlong(type, path)
        along.size < path.split('.').size || along.last().jsonType.let { it == null || it == SCT.boolean }
    }
    return neverTrue.takeIf { !canBeTrue }
}

/** The types of the values dotted [path] goes through in [type], its own last: fewer where a value declares no fields. */
private fun typesAlong(type: SchType, path: String): List<SchType> = buildList {
    var at = type
    for (segment in path.split('.')) {
        at = at.properties[segment]?.valueType ?: break
        add(at)
    }
}

/**
 * A task display's **leaf** branches (issue #788) -- what can actually be shown: the display itself when it is a
 * single branch, and otherwise every branch of its selector, following a branch that is itself a selector down to
 * its own. Nested selectors are allowed by the resolver, so the boot check has to reach every branch they could
 * choose. [depth] bounds the walk over what is, for stored config, external data.
 */
fun displayBranches(display: Map<String, Any?>, depth: Int = 0): List<Map<String, Any?>> {
    if (depth > maxDisplayDepth) {
        throw KdrException.mkConv("A task display nests selectors more than $maxDisplayDepth deep.")
    }
    if (!display.containsKey(UIB.select)) {
        return listOf(display)
    }
    return (display[UIB.select] as? List<*>).orEmpty()
        .filterIsInstance<Map<*, *>>()
        .flatMap { displayBranches(it.toJsonMapOrEmpty(), depth + 1) }
}

/** How deep a task display's selectors may nest -- far beyond any real use, a guard on bad stored config. */
private const val maxDisplayDepth = 10

/**
 * Why [expression] may not be written where it is, or null when it may (issue #1595): it names a fact about the
 * caller's relation to the form ([RCF]), which only a rule judged for one caller on one form can see -- a task's
 * `saveWhen` and `display`, a CTA filter, and an approval's `approveWhen`. Eligibility, form-fact rules, and locks are
 * about the form whoever looks (a lock's override, about whoever writes), so a test there naming one would read as
 * though nobody owned the form: refused, rather than quietly never true.
 */
fun rowFactProblem(expression: String): String? {
    // The names as the cfact grammar reads them, not a word scan, which would split a rooted name at its colon.
    val named = CFactParser.analyze(expression, emptySet()).names.intersect(RCF.all)
    if (named.isEmpty()) return null
    return "names ${named.sorted()}, a fact about the caller's relation to the form, which only a task's saveWhen or " +
        "display, a CTA filter, or an approval's approveWhen can see"
}

/**
 * The first thing wrong with a task [display] (issue #788), or null: a selector, at any depth, that is not a
 * non-empty list of branches; a leaf branch naming a mode there is not, or a text branch with no text; or a
 * condition anywhere in it that does not parse against [allowed] -- the scope's cfact names, which include the task
 * facts (`kdr:isCta`, `kdr:reviewer`, an approval's cfact) since those are declared too.
 */
fun displayProblem(display: Map<String, Any?>, allowed: Set<String>): String? {
    selectorShapeProblem(display, 0)?.let { return it }
    val branches = try {
        displayBranches(display)
    } catch (e: KdrException) {
        return "is malformed: ${e.message}"
    }
    for (branch in branches) {
        val mode = branch[WDSP.mode].toOptStr() ?: WDSP.defaultMode
        if (mode !in WDSP.modes) {
            return "has a branch with mode '$mode'; a branch is one of ${WDSP.modes.sorted()}."
        }
        if (mode == WDSP.textMode && branch[WDSP.text].toOptStr().isNullOrBlank()) {
            return "has a '${WDSP.textMode}' branch with no ${WDSP.text}."
        }
    }
    for (expression in collectExpressions(display)) {
        analyzeCFactOrAlways(expression, allowed).problems.firstOrNull()?.let {
            return "has a condition that does not parse: ${it.message}"
        }
    }
    return null
}

/** A selector in [node], at any depth down its branches, that is not a non-empty list of objects; or null. */
private fun selectorShapeProblem(node: Map<String, Any?>, depth: Int): String? {
    if (!node.containsKey(UIB.select) || depth > maxDisplayDepth) {
        return null
    }
    val raw = node[UIB.select] as? List<*>
    if (raw.isNullOrEmpty() || raw.any { it !is Map<*, *> }) {
        return "has a '${UIB.select}' that is not a non-empty list of branches."
    }
    return raw.firstNotNullOfOrNull { selectorShapeProblem((it as Map<*, *>).toJsonMapOrEmpty(), depth + 1) }
}
