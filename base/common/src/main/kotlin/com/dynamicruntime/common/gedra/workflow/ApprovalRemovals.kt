package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GID
import com.dynamicruntime.common.gedra.GedraConfigCollector
import com.dynamicruntime.common.gedra.GedraConfigIssue
import com.dynamicruntime.common.gedra.checkMode
import com.dynamicruntime.common.gedra.formTraitName
import com.dynamicruntime.common.gedra.issue
import com.dynamicruntime.common.gedra.reportConfigProblem
import com.dynamicruntime.common.startup.BootCheckMode
import com.dynamicruntime.common.util.toOptStr

/**
 * The traits that go with an approval taken away (issue #2067). Some data means something only while an approval stands,
 * such as a release set once a form is approved; an approval that lists such traits ([WfApproval.removesTraits]) has them
 * removed from the form by whatever **act on the form** takes it away:
 *
 * - an administrator's reversal ([WorkflowApprovals.reverse]), with each later approval reversed along with it;
 * - an edit that reverses it ([ApprovalEditGuard]), whoever saves and by whatever path;
 * - a withdrawal of the form from the workflow ([WorkflowEngagement.setEngaged]), or engaging it anew, which starts its
 *   approvals over.
 *
 * Only an approval that was given **as a whole** removes them: one in steps that was never finished gave nothing to take
 * back. A removal is written in the act's own transaction, and is the server's: no lock or write rule on the trait is asked
 * about it. A recompute, a change of configuration, and a workflow reaching the end of its lifetime remove nothing, so a
 * mistake in a configuration cannot take data from many forms.
 *
 * A removed trait may be one another approval shows and is reversed by a change to ([WfApproval.reverseOnEdit], issue
 * #2054). What its reviewer saw is gone, so it is reversed too, and removes its own ([ApprovalEdits.reverseFor]).
 */
object ApprovalRemovals {
    /** State with approvals taken away, and the traits that go from the form with them. */
    class Taken(val states: List<Map<String, Any?>>, val removed: Set<String>)

    /** The ids of the traits [entries] hold. */
    fun heldIn(entries: List<Map<String, Any?>>): Set<String> = entries.mapNotNullTo(LinkedHashSet()) { it[GE.traitId].toOptStr() }

    /**
     * Of the traits a form holds ([held]), those removed as [def]'s approvals given go from [before] to [after] (both as
     * `approvalKey`s), by the id of the approval task removing them: the first, for a trait two of them list.
     */
    fun removedBy(def: WfDef, before: Collection<String>, after: Collection<String>, held: Set<String>): Map<String, List<String>> {
        val seen = HashSet<String>()
        return def.tasks.filter { it.isApproved(before) && !it.isApproved(after) }
            .associate { task -> task.id to task.approval?.removesTraits.orEmpty().filter { it in held && seen.add(it) } }
            .filterValues { it.isNotEmpty() }
    }

    /** An approval lost: [task] of [def], and the traits it takes from the form ([removes]). */
    class Lost(val def: WfDef, val task: WfTask, val removes: List<String>)

    /**
     * The approvals of a form of [client] that are given in its state [before], in whole or in part, and not as they were
     * in [after], in the order of the workflows the form is in: what a page says an act would do, read off what it does.
     */
    fun lost(
        cxt: KdrCxt,
        client: String,
        before: List<Map<String, Any?>>,
        after: List<Map<String, Any?>>,
        held: Set<String>,
    ): List<Lost> {
        val registry = WorkflowService.get(cxt).forClient(client)
        return engagedWorkflowIds(before).flatMap { workflowId ->
            val def = WorkflowPhases.live(cxt, registry, workflowId)?.def ?: return@flatMap emptyList()
            val had = WorkflowApprovals.of(before, workflowId).keys
            val has = WorkflowApprovals.of(after, workflowId).keys
            val gone = had - has
            if (gone.isEmpty()) return@flatMap emptyList()
            val removes = removedBy(def, had, has, held)
            def.tasks.filter { t -> t.approvalSteps.any { approvalKey(t.id, it.id) in gone } }
                .map { Lost(def, it, removes[it.id].orEmpty()) }
        }
    }

    /**
     * What reversing each approval of [def] given now would do beyond reversing it and the later ones of its workflow
     * (issue #2067), by `approvalKey`, as the view adds it to the step: the names of the traits removed ([WVF.removes]) and
     * the other approvals reversed for showing one of them ([WVF.alsoReverses]). A step with neither has no entry.
     *
     * Theme: #TPLPS.
     */
    fun describeReversals(
        cxt: KdrCxt,
        client: String,
        def: WfDef,
        states: List<Map<String, Any?>>,
        entries: List<Map<String, Any?>>,
        /** Traits the caller may not read (issue #2077): a reversal removing one does not name it to them. */
        hidden: Set<String> = emptySet(),
    ): Map<String, Map<String, Any?>> {
        // Cheap first: nothing is removed, and so nothing more is reversed, where no approval of the workflow lists a trait.
        val held = heldIn(entries)
        if (def.tasks.none { t -> t.approval?.removesTraits.orEmpty().any { it in held } }) return emptyMap()
        val resolve = copyResolver(cxt, client)
        val given = WorkflowApprovals.of(states, def.workflowId)
        val at = cxt.instanceNow()
        return given.keys.associateWith { key ->
            val taken = WorkflowApprovals.reverseFrom(cxt, client, def, states, key, held, at, by = null, reason = "")
            val with = WorkflowApprovals.reversedWith(def, given, key).toSet()
            val others = lost(cxt, client, states, taken.states, held).filterNot { l ->
                l.def.workflowId == def.workflowId && l.task.approvalSteps.any { approvalKey(l.task.id, it.id) in with }
            }
            val removed = taken.removed.filterNot { it in hidden }
            buildMap {
                if (removed.isNotEmpty()) put(WVF.removes, removed.map { formTraitName(cxt, client, it) })
                if (others.isNotEmpty()) {
                    put(
                        WVF.alsoReverses,
                        others.map { mapOf(WVF.approvalName to nameOf(it.task, resolve), WFD.label to workflowLabel(it.def, resolve)) },
                    )
                }
            }
        }.filterValues { it.isNotEmpty() }
    }

    /**
     * The approval task, of [defs], whose [WfApproval.removesTraits] would remove [traitId] when an edit of it reverses
     * the approvals that show it (with [WfApproval.reverseOnEdit]) -- each with the later ones of its workflow, and in turn
     * those that show a trait removed -- or null when none would. Read from configuration alone, so it assumes every
     * approval given.
     */
    fun removerOnEdit(defs: List<WfDef>, traitId: String): Pair<WfDef, WfTask>? {
        val reversed = HashSet<Pair<String, String>>()
        val removed = HashSet<String>()
        var changed = setOf(traitId)
        while (changed.isNotEmpty()) {
            val next = LinkedHashSet<String>()
            for (def in defs) {
                val first = def.tasks.indexOfFirst { t ->
                    t.approval?.reverseOnEdit == true && def.approvalShownTraits(t).any { it in changed }
                }
                if (first < 0) continue
                for (task in def.tasks.drop(first).filter { it.approval != null }) {
                    if (!reversed.add(def.workflowId to task.id)) continue
                    for (t in task.approval?.removesTraits.orEmpty()) {
                        if (t == traitId) return def to task
                        if (removed.add(t)) next += t
                    }
                }
            }
            changed = next
        }
        return null
    }

    /** [task]'s approval as a page names it: by its own label when it is given at once and has one (issue #2017). */
    fun nameOf(task: WfTask, resolve: (String) -> String): String =
        approvalName(task.id, resolve(task.label), task.id, task.approval?.label?.let(resolve))
}

/**
 * Checks the traits the approvals of [configs]' workflows remove (issue #2067), each kept and reported:
 *
 * - **One creation or core details requires**, in the workflow itself or for a form type: taking the approval away would
 *   leave the form incomplete.
 * - **One whose own edit would remove it**: an approval that reverses on an edit of a trait it shows, where that reversal
 *   -- with the later approvals of its workflow, and those elsewhere a removal reverses in turn -- removes the same trait,
 *   so the edit is lost as it is saved.
 *
 * That the client has the trait at all, and that it is not a form's type or one a counter fills, is checked with the rest
 * of the workflow, which is dropped without it (`buildWorkflowRegistries`). Run after the workflows are built, as it reads
 * several of a client's together.
 */
fun checkApprovalRemovals(
    cxt: KdrCxt,
    configs: GedraConfigCollector,
    issues: MutableList<GedraConfigIssue>,
    /** Check only this client's workflows, as a reload and a trial do; null checks them all. */
    onlyClient: String?,
    /** The workflows a client has, as just built. */
    registryOf: (client: String) -> WorkflowRegistry,
) {
    val owners = configs.configs.map { it.gedraId.client }.distinct()
        .filter { it != GID.globalClient && (onlyClient == null || it == onlyClient) }
    for (client in owners) {
        val registry = registryOf(client)
        val ftypes = configs.configs.filter { it.gedraId.client == client }.flatMap { it.ftypes }
        val collecting = listOfNotNull(registry.creation, registry.coreDetails)
        val defs = registry.workflows.values.map { it.def }
        for (workflow in registry.workflows.values.filter { it.bundle.checkMode(cxt) != BootCheckMode.off }) {
            fun report(task: WfTask, problem: String, degradedTo: String) = reportConfigProblem(
                cxt,
                workflow.bundle.issue(
                    "Workflow '${workflow.ref}' has an approval task '${task.id}' $problem", degradedTo, GCEL.workflow,
                    workflow.def.workflowId,
                ),
                issues,
            )
            for (task in workflow.def.tasks) {
                val approval = task.approval ?: continue
                for (traitId in approval.removesTraits) {
                    for (collector in collecting) {
                        fun requiredOf(def: WfDef) = def.tasks.any { traitId in it.requiredTraitIds }
                        val requiredFor = when {
                            requiredOf(collector.def.forFtype(null)) -> ""
                            else -> ftypes.firstOrNull { requiredOf(collector.def.forFtype(it)) }
                                ?.let { " for the form type '${it.ftypeId}'" }
                        } ?: continue
                        report(
                            task,
                            "that removes the trait '$traitId' (${WFD.removesTraits}) when the approval is taken away, but workflow " +
                                "'${collector.ref}' of client '$client' requires it$requiredFor, so the form would be left incomplete. " +
                                "Make the trait optional there, or leave it out here.",
                            "Keeping the workflow; a form whose approval is taken away is left without the trait.",
                        )
                    }
                }
                if (!approval.reverseOnEdit) continue
                for (traitId in workflow.def.approvalShownTraits(task).distinct()) {
                    val by = ApprovalRemovals.removerOnEdit(defs, traitId) ?: continue
                    report(
                        task,
                        "that is reversed by an edit of the trait '$traitId' it shows, and that reversal removes the trait " +
                            "(${WFD.removesTraits} of approval task '${by.second.id}' of workflow '${by.first.workflowId}'), so " +
                            "the edit would be lost as it is saved. Leave the trait out of one or the other.",
                        "Keeping the workflow; an edit of the trait is lost with the approval it reverses.",
                    )
                }
            }
        }
    }
}
