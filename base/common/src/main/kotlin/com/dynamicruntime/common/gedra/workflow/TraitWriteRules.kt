package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.cfact.CFactParser
import com.dynamicruntime.common.cfact.analyzeCFactOrAlways
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.FTypeDef
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GID
import com.dynamicruntime.common.gedra.GedraConfigCollector
import com.dynamicruntime.common.gedra.GedraConfigIssue
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraGuardAnswer
import com.dynamicruntime.common.gedra.GedraGuardedWrite
import com.dynamicruntime.common.gedra.GedraTrait
import com.dynamicruntime.common.gedra.GedraWriteGuard
import com.dynamicruntime.common.gedra.checkMode
import com.dynamicruntime.common.gedra.issue
import com.dynamicruntime.common.gedra.reportConfigProblem
import com.dynamicruntime.common.startup.BootCheckMode
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * The traits' **write rules** (issue #2065): a trait with a [GedraTrait.writeWhen] is added, changed, or removed only while
 * the rule holds -- a release only once the form is approved, say.
 *
 * **What a rule is judged against:** the form's facts, and those of the workflows it is engaged with (an approval's fact
 * among them), as stored **before** the write, so one request cannot both satisfy a rule and rely on it. Nothing about the
 * caller: a rule is about the form whoever writes, so an administrator, a job, and a write the server sanctions for one
 * field (`GedraWriteGrant`) are all held to it, and nobody may override it. A new form has no facts.
 *
 * **Where it is held:** every write of a form's data. An edit, under the form's lock, by [TraitWriteGuard]; a create and
 * an import, which no guard sees, by [requireAtCreation]. Deleting a form is not a write of its traits.
 *
 * How it differs from a workflow's lock ([TraitLocks]): a lock is a running workflow's hold, from the form's engagement
 * until the workflow lets go, and exempts whoever may save the task that owns the trait. A rule belongs to the trait, so it
 * holds on a form no workflow has started on, and says when the trait may be written rather than by whom.
 *
 * A rule that cannot be judged -- one that does not parse, or names a fact it cannot see -- holds for nothing, so its trait
 * cannot be written until it is fixed ([checkTraitWriteRules] reports it).
 */
object TraitWriteRules {
    /**
     * The traits of [client] whose write rule does not hold on a form whose stored state [states] gives, narrowed to
     * [traitIds] when given. [states] is asked for only when some trait has a rule, since most clients have none.
     */
    fun unmet(cxt: KdrCxt, client: String, traitIds: Set<String>? = null, states: () -> List<Map<String, Any?>>): List<GedraTrait> {
        val ruled = SchemaService.get(cxt).gedraTraitsFor(client)
            .filter { it.writeWhen != null && (traitIds == null || it.traitId in traitIds) }
        if (ruled.isEmpty()) return emptyList()
        val facts = factsOf(states())
        val registry = SchemaService.get(cxt).cfactsFor(client)
        val workflows = WorkflowService.getOrNull(cxt)?.forClient(client)?.workflows?.values.orEmpty().map { it.def }
        val unseen = registry.requestNames + personFacts(workflows, SchemaCollector.get(cxt)?.workflowFunctions.orEmpty())
        return ruled.filterNot { holds(it.writeWhen, registry.names, unseen, facts) }
    }

    /** The traits of [client] a new form may not hold, by their rules: those that do not hold on no facts at all. */
    fun unmetAtCreation(cxt: KdrCxt, client: String, traitIds: Set<String>? = null): List<GedraTrait> =
        unmet(cxt, client, traitIds) { emptyList() }

    /** Refuses [entries] as those of a new form of [client] when one is of a trait a new form may not hold. */
    fun requireAtCreation(cxt: KdrCxt, client: String, entries: List<Map<String, Any?>>) {
        if (entries.isEmpty()) return
        refuse(cxt, client, unmetAtCreation(cxt, client, entries.mapNotNull { it[GE.traitId].toOptStr() }.toSet()))
    }

    /** Throws what [unmet] rules of [client] say of a write they refuse; nothing for none. */
    fun refuse(cxt: KdrCxt, client: String, unmet: List<GedraTrait>) {
        if (unmet.isEmpty()) return
        throw KdrException(TraitLockCopy.writeRefused(namesOf(cxt, client, unmet)), code = EXC.conflict)
    }

    /**
     * [unmet] as the pages read them, beside the locked traits ([TraitLocks.describe]): each with what its rule says, in
     * place of a workflow. Only the traits [client]'s forms support, and any [held] on the form besides, since a rule on a
     * trait the client does not use is nothing to its pages.
     */
    fun describe(cxt: KdrCxt, client: String, unmet: List<GedraTrait>, held: Set<String> = emptySet()): List<Map<String, Any?>> {
        if (unmet.isEmpty()) return emptyList()
        val supported = ClientService.get(cxt).present(client)
            ?.let { def -> SchemaService.get(cxt).supportedGedraTraitsFor(client, def).map { it.traitId }.toSet() }.orEmpty()
        val shown = unmet.filter { it.traitId in supported || it.traitId in held }
        return shown.zip(namesOf(cxt, client, shown)).map { (trait, names) ->
            linkedMapOf(
                WFD.traitId to trait.traitId,
                WVF.traitName to names.trait,
                WVF.writeMessage to names.message,
                WVF.canOverride to false,
            )
        }
    }

    /**
     * Each trait's name and what its rule says when it does not hold: its message, resolved here for the client, or the
     * default.
     *
     * Theme: #TPLPS.
     */
    private fun namesOf(cxt: KdrCxt, client: String, traits: List<GedraTrait>): List<WriteRuleNames> {
        val resolve = copyResolver(cxt, client)
        return traits.map { trait ->
            val name = TraitLocks.traitName(cxt, client, trait.traitId)
            WriteRuleNames(
                name,
                trait.writeMessage?.let(resolve)?.takeIf { it.isNotBlank() } ?: TraitLockCopy.defaultWriteMessage(name),
            )
        }
    }

    /**
     * The facts a rule sees in a form's stored [states]: the form's own, and the workflows' own of those it is engaged with.
     * A workflow's singleton facts are among the form's already.
     */
    internal fun factsOf(states: List<Map<String, Any?>>): Set<String> = buildSet {
        addAll(WorkflowEligibility.formFacts(states))
        for (workflowId in engagedWorkflowIds(states)) {
            addAll(previousEntry(states, workflowId)[WFS.cfacts].toJsonListOrEmpty().mapNotNull { it.toOptStr() })
        }
    }

    /** Whether [rule] holds on [facts]: never, when it has a [problemOf]. */
    internal fun holds(rule: String?, names: Set<String>, unseen: Set<String>, facts: Set<String>): Boolean =
        problemOf(rule, names, unseen) == null && analyzeCFactOrAlways(rule, names, evaluateWith = facts).value == true

    /**
     * Whether [rule] could come to hold on a form that never has a fact of [without]: some choice of the other facts it
     * names satisfies it. A rule naming more of them than anyone writes is taken to, rather than tried every way.
     */
    internal fun canHoldWithout(rule: String, names: Set<String>, unseen: Set<String>, without: Set<String>): Boolean {
        val open = CFactParser.analyze(rule, names).names.filter { it !in without }
        if (open.size > 10) return true
        return (0 until (1 shl open.size)).any { bits ->
            holds(rule, names, unseen, open.filterIndexedTo(HashSet()) { i, _ -> bits and (1 shl i) != 0 })
        }
    }

    /**
     * What is wrong with [rule], as the rest of a sentence about it, or null: it does not parse against the client's fact
     * [names], or it names a fact that is never among a form's or a workflow's -- one about the caller ([unseen], and
     * `kdr:isOwner`) or about a task being shown. Such a name would read as absent, so a negated one would always hold.
     */
    internal fun problemOf(rule: String?, names: Set<String>, unseen: Set<String>): String? {
        if (rule == null) return null
        analyzeCFactOrAlways(rule, names).problems.firstOrNull()?.let { return "does not parse: ${it.message}" }
        val named = CFactParser.analyze(rule, emptySet()).names.filter { it in unseen || it in taskFacts || it in RCF.all }
        if (named.isEmpty()) return null
        return "names ${named.sorted()}, which is about the caller or a task. A write rule sees only the facts of the form and " +
            "of the workflows it is in."
    }

    /** The facts about a task as it is shown, worked out for whoever looks and never stored. */
    internal val taskFacts = setOf(WFC.taskComplete, WFC.taskAvailable, WFC.isCta, WFC.reviewer, WFC.passesCtaFilter)

    /**
     * The client's own facts that [workflows] give only to a person -- what a `viewerCfacts` or a `ctaFilter` function says
     * of whoever looks -- and never to a form: not one a `cfactCalc` function or an approval gives as well.
     */
    internal fun personFacts(workflows: Collection<WfDef>, creations: Collection<WfFunctionCreation>): Set<String> {
        val byFn = creations.associateBy { it.fn }
        val emitted = workflows.flatMap { def -> def.functionUsages + def.tasks.flatMap { it.functionUsages } }
            .mapNotNull { usage -> byFn[usage.fn]?.let { it.event to it.emittedCfacts(usage) } }
        val (person, form) = emitted.partition { (event, _) -> event == WfEventType.viewerCfacts || event == WfEventType.ctaFilter }
        return buildSet {
            addAll(person.flatMap { it.second })
            removeAll(form.flatMap { it.second })
            removeAll(workflows.flatMap { it.approvalCfacts })
        }
    }

    /**
     * The facts a form has only once it is in, or through, one of the normal workflows among [workflows], or once its core
     * details are complete: an approval's, a workflow's singleton, and what a normal workflow's `cfactCalc` function gives
     * and core details' own do not.
     */
    internal fun factsAfterCoreDetails(workflows: Collection<WfDef>, creations: Collection<WfFunctionCreation>): Set<String> {
        val calc = creations.filter { it.event == WfEventType.cfactCalc }.associateBy { it.fn }
        fun given(defs: List<WfDef>) = defs.flatMap { it.functionUsages }.flatMap { u -> calc[u.fn]?.emittedCfacts(u).orEmpty() }.toSet()
        val (normal, others) = workflows.partition { it.entry == WfEntry.normal }
        return buildSet {
            addAll(given(normal))
            addAll(normal.flatMap { it.approvalCfacts })
            removeAll(given(others))
            addAll(WSC.all)
            add(CDF.coreDetailsComplete)
        }
    }
}

/**
 * Holds an edit to the write rules of the traits it changes (issue #2065), under the form's lock, on every edit path; see
 * [TraitWriteRules]. Before the lock's guard, so a trait held by both is not answered with an offer to override the lock,
 * which the rule would then refuse.
 */
object TraitWriteGuard : GedraWriteGuard {
    override fun check(cxt: KdrCxt, write: GedraGuardedWrite): GedraGuardAnswer? {
        if (write.deletesGedra || write.changedTraits.isEmpty()) return null
        val client = write.row.client
        TraitWriteRules.refuse(cxt, client, TraitWriteRules.unmet(cxt, client, write.changedTraits) { write.states })
        return null
    }
}

/**
 * Checks the write rules of the traits [configs] declares (issue #2065), and the creation workflows they bear on:
 *
 * - **A rule that cannot be judged** ([TraitWriteRules.problemOf]), and a message whose copy does not resolve. The trait is
 *   kept; with a broken rule, nothing may write it.
 * - **A message with no rule**, which nobody would be told: most likely the rule was left out, or misspelled.
 * - **A trait other things than forms may carry**: only a form has facts for a rule to be judged by.
 * - **A trait creation requires that a new form may not hold**, whether the creation workflow or a form type requires it.
 *   It is left out of creation.
 * - **A trait core details requires that only a later workflow lets be written**, whichever of the two requires it. Core
 *   details could not be completed first, and a workflow waiting on them, the approval the rule asks for among them, could
 *   never start.
 * - **A shared trait whose rule a client's workflow makes one nothing can meet.** A global trait is checked where it is
 *   declared, with no client's workflows, and a client's may give a fact the rule names only to a person.
 *
 * Run after the workflows are built, since a rule may not name a fact only their functions give a person.
 */
fun checkTraitWriteRules(
    cxt: KdrCxt,
    configs: GedraConfigCollector,
    creations: Collection<WfFunctionCreation>,
    issues: MutableList<GedraConfigIssue>,
    /** Check only this client's declarations, as a reload and a trial do; null checks them all. */
    onlyClient: String?,
    /** The workflows a client has, as just built. */
    registryOf: (client: String) -> WorkflowRegistry,
    cfactNamesOf: (client: String) -> Set<String>,
    fragments: WfFragmentLookup,
) {
    val requestNames = SchemaService.get(cxt).cfactsFor(GID.globalClient).requestNames
    val owners = configs.configs.map { it.gedraId.client }.distinct().filter { onlyClient == null || it == onlyClient }
    for (client in owners) {
        val visible = configs.traitsFor(client)
        if (visible.none { it.writeWhen != null || it.writeMessage != null }) continue
        val names = cfactNamesOf(client)
        val registry = registryOf(client)
        // The client's own facts about the caller too (issue #2076).
        val labelFacts = labelFactNames(configs, client)
        val unseen = buildSet {
            addAll(requestNames)
            addAll(labelFacts)
            addAll(TraitWriteRules.personFacts(registry.workflows.values.map { it.def }, creations))
        }
        for (bundle in configs.configs.filter { it.gedraId.client == client && it.checkMode(cxt) != BootCheckMode.off }) {
            // Only the declarations in force: one another stands over is nobody's rule.
            for (trait in bundle.traits.values.filter { t -> visible.any { it === t } }) {
                val named = "Trait '${trait.traitId}' (config '${bundle.name}')"
                fun report(problem: String, degradedTo: String) =
                    reportConfigProblem(cxt, bundle.issue("$named $problem", degradedTo, GCEL.trait, trait.traitId), issues)
                if (trait.writeWhen == null) {
                    if (trait.writeMessage != null) {
                        report(
                            "has a ${CCT.writeMessage} and no ${CCT.writeWhen}, so there is no rule for it to explain.",
                            "Keeping the trait; it may be written at any time.",
                        )
                    }
                    continue
                }
                TraitWriteRules.problemOf(trait.writeWhen, names, unseen)?.let {
                    report("has a ${CCT.writeWhen} that $it", "Keeping the trait; nothing may write it until the rule is fixed.")
                }
                if (trait.appliesTo.any { it != GedraDataType.formDoc }) {
                    report(
                        "has a ${CCT.writeWhen}, and applies to ${trait.appliesTo.map { it.name }.sorted()}. A write rule is judged " +
                            "by a form's facts, so its trait may apply only to '${GedraDataType.formDoc.name}'.",
                        "Keeping the trait; on anything but a form, its rule is judged on no facts.",
                    )
                }
                trait.writeMessage?.let { labelProblem(client.takeIf { c -> c != GID.globalClient }, it, fragments) }?.let {
                    report("has a ${CCT.writeMessage} that $it", "Showing the message as it is written.")
                }
            }
        }
        fun report(workflow: WfDeclared, problem: String, degradedTo: String) = reportConfigProblem(
            cxt,
            workflow.bundle.issue("Workflow '${workflow.ref}' $problem", degradedTo, GCEL.workflow, workflow.def.workflowId),
            issues,
        )
        // A global trait, sound where it is declared, that a fact this client's workflows give a person makes unwritable.
        for (trait in visible.filter { configs.isGlobalTrait(it.traitId) && client != GID.globalClient }) {
            val rule = trait.writeWhen ?: continue
            if (TraitWriteRules.problemOf(rule, names, requestNames) != null) continue
            val personal = CFactParser.analyze(rule, names).names.filter { it in unseen }.toSet()
            val giver = registry.workflows.values.firstOrNull { w ->
                w.bundle.checkMode(cxt) != BootCheckMode.off && TraitWriteRules.personFacts(listOf(w.def), creations).any { it in personal }
            } ?: continue
            report(
                giver,
                "gives ${personal.sorted()} only to a person, and the ${CCT.writeWhen} ('$rule') of the shared trait " +
                    "'${trait.traitId}' names it. A write rule sees only the facts of the form and of the workflows it is in. " +
                    "Give the person's fact a name of its own.",
                "Keeping the workflow; nothing may write the trait in client '$client'.",
            )
        }
        // The rules that can be judged; one that cannot is reported already.
        val judged = visible.filter { it.writeWhen != null && TraitWriteRules.problemOf(it.writeWhen, names, unseen) == null }
        fun reportRequired(workflow: WfDeclared, trait: GedraTrait, problem: String, degradedTo: String) =
            reportRequiredTrait(cxt, configs, client, issues, workflow, trait, problem, degradedTo)
        registry.creation?.takeIf { it.bundle.checkMode(cxt) != BootCheckMode.off }?.let { creation ->
            for (trait in judged.filterNot { TraitWriteRules.holds(it.writeWhen, names, unseen, emptySet()) }) {
                reportRequired(
                    creation, trait,
                    "but the trait's ${CCT.writeWhen} ('${trait.writeWhen}') does not let a new form hold it: a new form has no facts.",
                    "Leaving the trait out of creation.",
                )
            }
        }
        registry.coreDetails?.takeIf { it.bundle.checkMode(cxt) != BootCheckMode.off }?.let { core ->
            val later = TraitWriteRules.factsAfterCoreDetails(registry.workflows.values.map { it.def }, creations)
            for (trait in judged) {
                val rule = trait.writeWhen ?: continue
                if (TraitWriteRules.canHoldWithout(rule, names, unseen, later)) continue
                reportRequired(
                    core, trait,
                    "but the trait's ${CCT.writeWhen} ('$rule') lets it be written only once another workflow, or core details being " +
                        "complete, gives the form a fact. Core details could not be completed before that, nor a workflow that " +
                        "waits for them started.",
                    "Keeping the trait required; a form's core details stay incomplete until it has one.",
                )
            }
        }
    }
}

/**
 * Reports that [workflow] of [client] requires [trait] though [problem] says it should not (issues #2065, #2077), where it
 * is made optional: the workflow itself, or else each of the client's form types that requires it there.
 */
internal fun reportRequiredTrait(
    cxt: KdrCxt,
    configs: GedraConfigCollector,
    client: String,
    issues: MutableList<GedraConfigIssue>,
    workflow: WfDeclared,
    trait: GedraTrait,
    problem: String,
    degradedTo: String,
) {
    fun requiredOf(type: FTypeDef?) = workflow.def.forFtype(type).tasks.any { trait.traitId in it.requiredTraitIds }
    if (requiredOf(null)) {
        val message = "Workflow '${workflow.ref}' requires the trait '${trait.traitId}', $problem Make the trait optional there."
        reportConfigProblem(cxt, workflow.bundle.issue(message, degradedTo, GCEL.workflow, workflow.def.workflowId), issues)
        return
    }
    for (bundle in configs.configs.filter { it.gedraId.client == client && it.checkMode(cxt) != BootCheckMode.off }) {
        for (type in bundle.ftypes.filter { requiredOf(it) }) {
            val message = "Form type '${type.ftypeId}' of client '$client' (config '${bundle.name}') requires the trait " +
                "'${trait.traitId}', which workflow '${workflow.ref}' collects for it, $problem Make the trait optional in " +
                "the form type."
            reportConfigProblem(cxt, bundle.issue(message, degradedTo, GCEL.ftype, type.ftypeId), issues)
        }
    }
}

/**
 * The client's own facts about the caller that [configs] declares for [client]: those a user label gives (issue #2076), read
 * from its declarations so a trial judges the configuration it is trying.
 */
internal fun labelFactNames(configs: GedraConfigCollector, client: String): List<String> =
    configs.configs.filter { it.gedraId.client == client }.flatMap { it.cfacts }.filter { it.userLabel != null }.map { it.name }
