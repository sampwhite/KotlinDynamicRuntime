package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.cfact.CFactPredicate
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.uiblock.filterByCFacts
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * What stands behind a form's **Needs Review** or **Finished** chip (issue #789): the engaged workflows emitting
 * that framework singleton cfact, each with its name and what its current task asks of the person looking.
 *
 * ### From stored state alone
 *
 * The design's constraint: this must not pull in the form's data. Everything comes from the form's **state** --
 * each workflow's stored entry says which singletons it emits (`singletonCfacts`), its current task (`ctaTask`) and
 * that task's status (`ctaStatus`) -- plus what can be asked of the **caller** without the form: their request
 * cfacts and the task's `viewerCfacts` functions (a reviewer is decided by the viewer's labels), and the caller's
 * relation to the form ([RCF.isOwner]), which the row it already holds says. That is enough to
 * resolve the CTA task's display for this caller, since the facts a display chooses on are exactly these: it is the
 * CTA (so `kdr:isCta`), it is not yet approved (a CTA never is), whether it is complete (stored), the workflow's
 * approvals given so far (stored, issue #2056), and the viewer's own. The acting user is the whole reason the text is
 * fetched from the backend rather than read off the listing.
 */
object SingletonWorkflows {
    /**
     * The workflows [states] say emit [cfact], as [cxt]'s caller sees them. [client] is the form's; [states] its
     * state entries, already read in the caller's scope; [rowFacts] the caller's relation to it ([RowCfacts], issue
     * #1595), which a display or a stored CTA filter may name -- worked out from the form's owner, not its data.
     */
    fun of(
        cxt: KdrCxt,
        client: String,
        states: List<Map<String, Any?>>,
        cfact: String,
        rowFacts: Set<String>,
    ): List<Map<String, Any?>> {
        val registry = WorkflowService.get(cxt).forClient(client)
        val cfacts = SchemaService.get(cxt).cfactsFor(client)
        // The request's facts and the caller's relation to this one form: per form, as the call is.
        val callerFacts = cfacts.assemble(cxt) + rowFacts
        val viewer = ViewerCfacts(cxt, client)
        // Whether a step's assignee still qualifies (issue #1937), asked once per user however many workflows name them.
        val assignees = AssigneeChecks(cxt)
        val fragments = MarkdownFragmentService.get(cxt)
        fun label(text: String): String = fragments.backendPass(cxt, text)
        // The facts the form holds (issue #2088), which every workflow's step sees: worked out once.
        val formFacts by lazy { WorkflowEligibility.formFacts(states) }

        return states
            .filter { it[GE.traitId].toOptStr() == WFS.workflowState }
            .map { it[GE.data].toJsonMapOrEmpty() }
            .filter { data -> data[WFS.formFacts].toJsonListOrEmpty().any { it.toOptStr() == cfact } }
            .mapNotNull { data ->
                val workflowId = data[WFD.workflowId].toOptStr() ?: return@mapNotNull null
                // A retired workflow contributes no singletons, so a declared one is always found; skip if not. Nor
                // does one outside its lifetime (issue #790), though its entry lingers until the form's next recompute, nor
                // one the caller does not see (issue #1384).
                val def = WorkflowPhases.liveFor(cxt, registry, workflowId)?.def ?: return@mapNotNull null
                val out = linkedMapOf<String, Any?>(
                    WFD.workflowId to workflowId,
                    WFD.label to (def.label.takeIf { it.isNotBlank() }?.let { label(it) } ?: workflowId),
                )
                // A frozen workflow (past its relevancy) still stands behind the chip, but nothing can be done in it
                // -- its saves and approvals are refused -- so it is listed without an action.
                val task = data[WFS.ctaTask].toOptStr()
                    ?.takeIf { WorkflowPhases.of(cxt, registry.client, def).calculates }
                    ?.let { def.task(it) }
                if (task != null) {
                    val viewerFacts = viewer.forTask(task)
                    // The CTA's filter rule (issue #1595) as the state stores it, evaluated for this caller: this listing
                    // reads state alone, so it shows who the step is for as of the last recompute. Permission (the approve
                    // endpoint, the judge) works the rule out again from the form's data.
                    val passes = passesCta(cxt, cfacts, client, CtaAssignment.ofState(data), callerFacts + viewerFacts, assignees)
                    // The CTA's task facts, from state: available, the CTA, complete as stored, and the form's and the
                    // workflow's stored facts (issue #2088), the approvals given among them.
                    val taskFacts = stateCtaTaskFacts(data, passes, formFacts)
                    out[WFS.ctaTask] = task.id
                    // What the action's display branches read: the caller's facts, the task's, and the viewer's for it.
                    val actionFacts = buildSet {
                        addAll(callerFacts)
                        addAll(taskFacts)
                        addAll(viewerFacts)
                    }
                    out[SWF.actionText] = actionText(task, actionFacts, cfacts::parse, ::label, data[WFS.ctaStep].toOptStr())
                    // A reviewer of the current work, as the owner-only rule asks it: the functions' reviewer, and the rule.
                    out[SWF.isReviewer] = WFC.reviewer in viewerFacts && passes
                }
                out
            }
    }

    /**
     * What [task] asks of a caller with [facts], in words: its display branch for them when it declares one -- the
     * text of a text branch, or for the task's own rendering its approval button (an approval task: the button of
     * [stepId], the step the state says it waits on, issue #1702, else of its first) or its label -- and its label when it
     * declares none.
     *
     * A branch's text may carry `${…}` blocks, which the layout rule leaves for the frontend to resolve against
     * the **form's data** -- exactly what this listing never reads. Such a text cannot be finished here or in the
     * popover, so the task's own words stand in for it rather than a half-rendered template.
     */
    fun actionText(
        task: WfTask,
        facts: Set<String>,
        parse: (String) -> CFactPredicate,
        label: (String) -> String,
        stepId: String? = null,
    ): String {
        fun own() = label((task.approvalStep(stepId) ?: task.approvalSteps.firstOrNull())?.button ?: task.label)
        val branch = displayBranchFor(task, facts, parse)
        val mode = branch[WDSP.mode].toOptStr() ?: WDSP.defaultMode
        if (mode != WDSP.textMode) return own()
        val text = branch[WDSP.text].toOptStr()?.let(label) ?: return own()
        return if (needsFormData(text)) own() else text
    }

    /**
     * The note [task]'s display shows a caller with [facts] in place of the task (issue #2088), as its template: the text of
     * the branch chosen for them when that branch is a disabled text one -- the step is not theirs to act on now, and the
     * note says why. Null for any other branch, and for a task with no display.
     */
    fun displayNote(task: WfTask, facts: Set<String>, parse: (String) -> CFactPredicate): String? {
        val branch = displayBranchFor(task, facts, parse)
        if (branch[WDSP.mode].toOptStr() != WDSP.textMode || branch[WDSP.disabled] != true) return null
        return branch[WDSP.text].toOptStr()?.takeIf { it.isNotBlank() }
    }

    /** The branch of [task]'s display chosen for a caller with [facts]; empty when it has no display. */
    private fun displayBranchFor(task: WfTask, facts: Set<String>, parse: (String) -> CFactPredicate): Map<String, Any?> =
        task.display?.let { filterByCFacts(mapOf(WFD.display to it), facts, parse)[WFD.display] }.toJsonMapOrEmpty()

    /**
     * Whether [text] still holds a frontend `${…}` block after the backend pass.
     *
     * Theme: #TPLPS.
     */
    fun needsFormData(text: String): Boolean = $$"${" in text
}
