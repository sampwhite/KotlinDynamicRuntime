package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.cfact.CFactDef
import com.dynamicruntime.common.cfact.CFactParser
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.GedraConfigCollector
import com.dynamicruntime.common.gedra.GedraConfigIssue
import com.dynamicruntime.common.gedra.checkMode
import com.dynamicruntime.common.gedra.declaredFtypes
import com.dynamicruntime.common.gedra.issue
import com.dynamicruntime.common.gedra.reportConfigProblem
import com.dynamicruntime.common.startup.BootCheckMode
import com.dynamicruntime.common.uiblock.collectExpressions

/**
 * The places a client's configuration writes a test of facts (issue #2088), each with the cscopes of cfact it sees -- what
 * [checkCScopes] holds a test written there to, and what the facts reference lists. A test naming a cfact of another
 * cscope would be judged where that fact is never present, so it would be silently never true (or, negated, always).
 *
 * A CTA filter and a trait's `writeWhen` are not here: each is held to a finer rule of its own (`ctaFilterProblem`,
 * `TraitWriteRules.problemOf`), since a listing judges a filter without the form, and a write rule without the caller.
 */
@Suppress("EnumEntryName")
enum class CFactPlace(
    /** The place in words, for a message: "an eligibility test". */
    val words: String,
    /** The cscopes of cfact a test written here sees. */
    val sees: Set<CScope>,
) {
    /** A normal workflow's eligibility test: about the form alone, so the answer can be kept with the form. */
    eligibility("an eligibility test", setOf(CScope.form)),

    /** A form-fact rule's condition: the form's facts and the workflow's own. */
    formFactRule("a form-fact rule", setOf(CScope.form, CScope.engagement)),

    /** A lock's condition: the form's facts and the workflow's own. */
    lock("a lock's condition", setOf(CScope.form, CScope.engagement)),

    /** A lock's override: about whoever is writing. */
    lockOverride("a lock's override", setOf(CScope.caller)),

    /**
     * A task's `saveWhen`, an approval's `approveWhen`, and a task's display branches: judged for one person, on one task
     * of one form, so they see every cscope.
     */
    task("a task's saveWhen, approveWhen, or display", CScope.entries.toSet()),

    /** A form type's `setWhen`: about whoever is writing. */
    ftypeSetWhen("a form type's setWhen", setOf(CScope.caller)),

    /**
     * A trait's `readWhen` (issue #2077): judged for one caller on one form, outside any task -- the caller's facts, the
     * form's, and those of every workflow the form is in.
     */
    readWhen("a trait's readWhen", setOf(CScope.caller, CScope.engagement, CScope.form)),
    ;

    /** The cscopes this place sees, in words: "the caller or a form". */
    val seesWords: String get() = sees.sortedBy { it.ordinal }.joinToString(" or ") { it.words }
}

/**
 * Why [expression], written at [place], names a fact it never sees, or null when it does not (issue #2088): every declared
 * name it writes is of a cscope [place] sees. A name [defs] does not declare is left to the parse checks, which refuse it.
 */
fun cscopeProblem(expression: String, defs: Map<String, CFactDef>, place: CFactPlace): String? {
    // The names as the cfact grammar reads them, not a word scan, which would split a rooted name at its colon.
    val unseen = CFactParser.analyze(expression, emptySet()).names.mapNotNull { defs[it] }.filter { it.scope !in place.sees }
    if (unseen.isEmpty()) return null
    val named = unseen.joinToString(", ") { "'${it.name}' (about ${it.scope.words})" }
    return "names $named, which ${place.words} never sees: it sees only facts about ${place.seesWords}, so the test could " +
        "never be judged on it"
}

/**
 * The cscope of the cfacts a function of [event] gives, in a workflow entered by [entry] (issue #2088), or null for an
 * event that gives none: a `cfactCalc` function's cfacts are the form's in the core details workflow, where they join the
 * form's set, and the engagement's in a normal one (a creation workflow's are never worked out, so it gives none); a
 * `viewerCfacts` or `ctaFilter` function's are about the person looking at a task.
 */
fun givenCScope(event: WfEventType, entry: WfEntry): CScope? = when (event) {
    WfEventType.cfactCalc -> when (entry) {
        WfEntry.normal -> CScope.engagement
        WfEntry.coreDetails -> CScope.form
        // Never run: a form is created by its one save, and its facts are worked out by the core details workflow.
        WfEntry.creation -> null
    }
    WfEventType.viewerCfacts, WfEventType.ctaFilter -> CScope.task
    else -> null
}

/**
 * Checks the cscopes of a client's cfacts (issue #2088) at both ends: **what gives a cfact** gives only one of its own
 * cscope -- a workflow's functions ([givenCScope]), an approval (the engagement's), and a form-fact rule (the form's) --
 * and **a test** names only cfacts of the cscopes its place sees ([CFactPlace]). A user label gives only a fact about the caller,
 * which the declaration itself refuses otherwise (`CFactDef`).
 *
 * Reported, not dropped: a problem is a test that can never hold, or a fact given where no test looks, and the workflow
 * runs as it would have before cscopes were declared. Judged by the origin of the configuration that holds it, as every
 * load check is, so it refuses a write's trial, and a source configuration's boot outside production. Run after the
 * workflows are built, over those [registryOf] admitted, so a workflow another check dropped is not reported twice.
 */
fun checkCScopes(
    cxt: KdrCxt,
    configs: GedraConfigCollector,
    creations: Collection<WfFunctionCreation>,
    issues: MutableList<GedraConfigIssue>,
    /** Check only this client's declarations, as a reload and a trial do; null checks them all. */
    onlyClient: String?,
    /** The workflows a client has, as just built. */
    registryOf: (client: String) -> WorkflowRegistry,
    /** The cfacts a client declares, the platform's with them: the node's, or a trial's candidate. */
    cfactsOf: (client: String) -> Map<String, CFactDef>,
) {
    val byFn = creations.associateBy { it.fn }
    val owners = configs.configs.map { it.gedraId.client }.distinct().filter { onlyClient == null || it == onlyClient }
    for (client in owners) {
        val defs = cfactsOf(client)
        for (w in registryOf(client).workflows.values) {
            if (w.bundle.gedraId.client != client || w.bundle.checkMode(cxt) == BootCheckMode.off) continue
            fun report(problem: String) = reportConfigProblem(
                cxt,
                w.bundle.issue(
                    "Workflow '${w.ref}' $problem.",
                    "Keeping the workflow; the test can never be judged on that fact.",
                    GCEL.workflow, w.def.workflowId,
                ),
                issues,
            )
            fun gives(where: String, name: String, scope: CScope) {
                val def = defs[name] ?: return
                if (def.scope != scope) {
                    report(
                        "gives '$name' $where, which is about ${scope.words}, but the fact is declared about ${def.scope.words} " +
                            "(scope '${def.scope.name}'). Declare it with the scope '${scope.name}'",
                    )
                }
            }
            fun names(where: String, expression: String?, place: CFactPlace) {
                expression?.let { cscopeProblem(it, defs, place) }?.let { report("has $where that $it") }
            }
            val def = w.def
            // What gives a fact.
            for (usage in def.functionUsages + def.tasks.flatMap { it.functionUsages }) {
                val creation = byFn[usage.fn] ?: continue
                val scope = givenCScope(creation.event, def.entry) ?: continue
                creation.emittedCfacts(usage).forEach { gives("by its '${usage.fn}' function", it, scope) }
            }
            def.approvalCfacts.forEach { gives("by an approval", it, CScope.engagement) }
            def.formFacts.forEach { gives("by a form-fact rule", it.cfact, CScope.form) }
            // Where a test is written.
            def.eligibility.forEach { names("an eligibility test '${it.id}'", it.test, CFactPlace.eligibility) }
            def.formFacts.forEach { names("a '${it.cfact}' form-fact rule", it.whenExpr, CFactPlace.formFactRule) }
            for (lock in def.locks) {
                names("a lock on trait '${lock.traitId}'", lock.whenExpr, CFactPlace.lock)
                names("an override of the lock on trait '${lock.traitId}'", lock.overrideWhen, CFactPlace.lockOverride)
            }
            for (task in def.tasks) {
                names("a rule for who may save task '${task.id}'", task.saveWhen, CFactPlace.task)
                task.approval?.approveWhens?.forEach { names("a rule for who may approve task '${task.id}'", it, CFactPlace.task) }
                task.display?.let { display ->
                    collectExpressions(display).forEach { names("a display on task '${task.id}'", it, CFactPlace.task) }
                }
            }
        }
        val visible = configs.traitsFor(client)
        for (bundle in configs.configs.filter { it.gedraId.client == client && it.checkMode(cxt) != BootCheckMode.off }) {
            // Only the declarations in force: one another stands over is nobody's rule.
            for (trait in bundle.traits.values.filter { t -> t.readWhen != null && visible.any { it === t } }) {
                val problem = trait.readWhen?.let { cscopeProblem(it, defs, CFactPlace.readWhen) } ?: continue
                reportConfigProblem(
                    cxt,
                    bundle.issue(
                        "Trait '${trait.traitId}' (config '${bundle.name}') has a ${CCT.readWhen} that $problem.",
                        "Keeping the trait; only the client's administrators may read it until the rule is fixed.",
                        GCEL.trait, trait.traitId,
                    ),
                    issues,
                )
            }
            for (ftype in declaredFtypes(configs, client).filter { t -> bundle.ftypes.any { it === t } }) {
                val problem = ftype.setWhen?.let { cscopeProblem(it, defs, CFactPlace.ftypeSetWhen) } ?: continue
                reportConfigProblem(
                    cxt,
                    bundle.issue(
                        "Form type '${ftype.ftypeId}' (config '${bundle.name}') has a ${FTYPE.setWhen} that $problem.",
                        "Keeping the form type; the test can never be judged on that fact.",
                        GCEL.ftype, ftype.ftypeId,
                    ),
                    issues,
                )
            }
        }
    }
}
