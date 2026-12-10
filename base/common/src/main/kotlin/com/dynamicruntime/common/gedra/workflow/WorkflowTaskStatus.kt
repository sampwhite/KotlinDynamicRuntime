package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.schema.LogSchema
import com.dynamicruntime.common.schema.SchFailure

/**
 * One task's general status (issues #700, #785): whether its required traits are all present ([complete]) and
 * whether the present ones pass their schema ([valid]), with the traits behind each answer -- or, for an approval
 * task (issue #787), [complete] when approved and always [valid]. [failures] keeps the
 * content failures themselves, for a surface that shows them (the task rail's tooltip).
 *
 * A task that says when its work is finished ([WfTask.doneWhen], issue #2053) is [complete] only once its data says so.
 * [unfinished] is that alone keeping it open: every required trait is there, and the rule does not hold.
 */
class WfTaskStatus(
    val complete: Boolean,
    val valid: Boolean,
    val missingTraits: List<String>,
    val invalidTraits: List<String>,
    val failures: Map<String, List<SchFailure>>,
    val unfinished: Boolean = false,
) {
    /** Neither incomplete nor invalid: nothing here for a person to do. */
    val done: Boolean get() = complete && valid

    /** The stored form -- what the workflow state keeps as [WFS.ctaStatus], in the core details workflow's own words. */
    fun toStateMap(): Map<String, Any?> = linkedMapOf<String, Any?>(
        CDF.complete to complete,
        CDF.valid to valid,
        CDF.missingTraits to missingTraits,
        CDF.invalidTraits to invalidTraits,
    ).apply { if (unfinished) put(CDF.unfinished, true) }
}

/**
 * The **one** computation of task status and of a workflow's **CTA** (call to action, issue #785) -- shared by
 * the per-workflow deriver that stores it, the workflow view's task rail and `focusTask`, and the `kdr:isCta` task
 * cfact, so none of them can disagree about where a person's next piece of work is.
 *
 * Presence from the same engine every completeness check uses ([WfEngine]); content from the core details workflow's
 * one validity rule ([coreDetailsContentFailures]), so "valid" means what it means on a save. Who may save a task by
 * `kdr:isCta`, and so a trait lock writable via it, follow from this too: they open and close with the step.
 */
object WorkflowTaskStatus {
    /**
     * [task]'s status over the form's [entries] (only the entries of the traits it saves matter, and none of a trait it
     * only shows, issue #2071, which the workflow that collects it judges). An **approval task**
     * (issue #787) collects no traits, so presence cannot judge it: it is complete exactly when [approved], and
     * always valid -- which is what lets it be the CTA until a reviewer approves it, and not after. With [declared],
     * the workflow the task is in, its form requirements count toward valid (issue #1022, [coreDetailsContentFailures]).
     */
    fun of(
        cxt: KdrCxt,
        client: String,
        task: WfTask,
        entries: List<Map<String, Any?>>,
        approved: Boolean = false,
        declared: WfDeclared? = null,
    ): WfTaskStatus {
        if (task.approval != null) {
            return WfTaskStatus(approved, true, emptyList(), emptyList(), emptyMap())
        }
        val missing = WfEngine.missingTraits(task.requiredTraitIds, entries)
        val failures = coreDetailsContentFailures(cxt, client, task.savedTraitIds.toSet(), entries, declared)
        val finished = WfEngine.saysFinished(task, entries) { e ->
            LogSchema.warn(cxt) {
                "Task '${task.id}' of client '$client' could not judge its '${WFD.doneWhen}' ('${task.doneWhen?.text}'); " +
                    "taking it as not finished: ${e.message}"
            }
        }
        return WfTaskStatus(
            missing.isEmpty() && finished, failures.isEmpty(), missing, failures.keys.toList(), failures,
            unfinished = missing.isEmpty() && !finished,
        )
    }

    /**
     * The CTA among [statuses] (in task order): the **earliest** task that is not both complete and valid, or null
     * when every task is done. Earliest rather than, say, the most incomplete, because a workflow's tasks are
     * ordered as the work is done -- the first unfinished one is where to go next.
     *
     * A plain task with no traits is complete and valid by this rule, so it is never the CTA; an approval task
     * (issue #787) is judged by its approval instead ([of]), so it is the CTA until approved.
     */
    fun <T> cta(statuses: List<Pair<T, WfTaskStatus>>): Pair<T, WfTaskStatus>? = statuses.firstOrNull { !it.second.done }

    /**
     * [declared]'s CTA task and its status over the form's [entries], or null when every task is done. Lazy: tasks
     * past the CTA are never validated, since the deriver runs this on every write.
     */
    fun ctaOf(
        cxt: KdrCxt,
        client: String,
        declared: WfDeclared,
        entries: List<Map<String, Any?>>,
        /** The [approvalKey]s of the form's current approvals: an approval task is done once all its steps are among them. */
        approvalKeys: Set<String> = emptySet(),
    ): Pair<WfTask, WfTaskStatus>? =
        declared.def.tasks.asSequence().map { it to of(cxt, client, it, entries, it.isApproved(approvalKeys), declared) }
            .firstOrNull { !it.second.done }
}
