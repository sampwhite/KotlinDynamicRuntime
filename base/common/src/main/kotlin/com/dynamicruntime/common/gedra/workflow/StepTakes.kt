package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.SchModuleBuilder
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GedraDataRow
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEdit
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.GedraPatchTarget
import com.dynamicruntime.common.gedra.GedraWriteGrant
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.ReadScopeRules
import com.dynamicruntime.common.user.UserFieldUsers
import com.dynamicruntime.common.util.toOptStr

/**
 * A step a person takes from its pool, and gives back (issue #1937). A `ctaFilterByUser` function with
 * [CFU.selfAssign] assigns its step to the user a field of the form names and, while it names nobody who qualifies,
 * waits on a **pool** -- everyone holding the labels the field requires for this form, such as every adjuster of the
 * claim's region. Then anyone in the pool may **take** the step: the take names them in the field, so the step waits on
 * them alone, and the other people in the pool stop seeing it as theirs. Its assignee may **give it back**, clearing
 * the field, so it waits on the pool again.
 *
 * **Who may is the pool, not the field's editors.** Setting a user field otherwise takes an editor or an administrator,
 * who may name anyone it allows, and a lock may keep the trait to the task that collects it (a claim's routing, which
 * only a claims manager changes once routed). A take is narrower -- a person naming themselves, whom the field's own
 * labels already allow -- so it is a rule of its own, judged here, and the write it makes is sanctioned for that one
 * field ([GedraWriteGrant]): the trait lock and the editors-only rule let it through, and the field's check of whom it
 * names still holds. Reassigning someone else's step stays with the task that sets the field.
 *
 * **Judged under the form's lock**, against its data as it then stands: the step is the workflow's call to action, and,
 * to take it, nobody who still qualifies is assigned it -- so of two people pressing at once, the second is refused
 * (409), told who took it, never silently replacing the first. A take or a give-back is recorded on the workflow's trail
 * ([WFS.stepTakenEvent], [WFS.stepReleasedEvent]).
 *
 * What a page offers ([offer]) is the same rule asked of the form as the view reads it, so the button and the refusal
 * agree.
 */
@Suppress("EnumEntryName")
object StepTakes {
    /** What a caller may do with a step's assignment. */
    enum class Act { take, release }

    /** The function on [task] that lets its pool take it ([CFU.selfAssign]), or null when none does. */
    fun selfAssignFn(task: WfTask): CtaFilterByUserFn? =
        task.ctaFilterFns().filterIsInstance<CtaFilterByUserFn>().firstOrNull { it.selfAssign }

    /**
     * What the caller of [judge] may do with [task]'s assignment, on a form of [client]: [Act.release] when the step is
     * the call to action and assigned to them; [Act.take] when it is the call to action, assigned to nobody who still
     * qualifies, and they are in its pool; null otherwise, and for a task whose pool may not take it.
     */
    fun offer(
        cxt: KdrCxt,
        client: String,
        judge: WorkflowTaskJudge,
        task: WfTask,
        checks: AssigneeChecks = AssigneeChecks(cxt),
    ): Act? {
        if (selfAssignFn(task) == null || task.id != judge.ctaTaskId || !cxt.userProfile.isRowBacked) return null
        val cta = judge.cta ?: return null
        val holder = holderOf(cta, checks)
        return when (holder) {
            cxt.userProfile.userId -> Act.release
            null if cta.pool?.let { checks.inPool(it, client) } == true -> Act.take
            else -> null
        }
    }

    /** The user [cta] is assigned to, while they still qualify: whoever holds the step now. */
    private fun holderOf(cta: CtaAssignment, checks: AssigneeChecks): Long? =
        cta.assignee?.takeIf { checks.qualifies(it.userId, it.labels) }?.userId

    /**
     * Makes [act] on [task] of [declared] for the form [row], as the caller on [cxt]: names them in the field that assigns
     * the step, or clears it, judging under the form's lock whether they may (see the object). Returns the form's state
     * entries as they then stand.
     */
    fun act(cxt: KdrCxt, row: GedraDataRow, declared: WfDeclared, task: WfTask, act: Act): List<Map<String, Any?>> {
        val workflowId = declared.def.workflowId
        val fn = selfAssignFn(task) ?: throw KdrException.mkInput(
            "Task '${task.id}' of workflow '$workflowId' is not one a person takes: it has no ${CFU.fn} function " +
                "setting ${CFU.selfAssign}.",
        )
        if (!cxt.userProfile.isRowBacked) {
            throw KdrException("Only a person can take a step or give it back.", code = EXC.notAuthorized)
        }
        val me = cxt.userProfile.userId
        val requestFacts = SchemaService.get(cxt).cfactsFor(row.client).assemble(cxt)
        val rowFacts = RowCfacts.of(cxt, row.userId)
        val at = cxt.instanceNow()
        val underLock = { current: GedraDataRow, states: List<Map<String, Any?>> ->
            if (workflowId !in engagedWorkflowIds(states)) {
                throw KdrException.mkInput("This form is not in workflow '$workflowId', so none of its steps can be taken.")
            }
            val judge = WorkflowTaskJudge(
                cxt, current.client, declared, taskEntriesOf(declared, current.entries), WorkflowApprovals.of(states, workflowId),
                requestFacts, rowFacts, current.entries, storedTaskFacts(states, workflowId),
            )
            if (task.id != judge.ctaTaskId) {
                throw KdrException(
                    "Task '${task.id}' is not the step this form waits on, so it cannot be taken or given back now.",
                    code = EXC.conflict,
                )
            }
            val checks = AssigneeChecks(cxt)
            val holder = judge.cta?.let { holderOf(it, checks) }
            when (act) {
                Act.take -> when {
                    holder == me -> throw KdrException("You have already taken this step.", code = EXC.conflict)
                    holder != null -> {
                        val name = UserFieldUsers.shownNamesOf(cxt, current.client, listOf(holder))[holder]
                        throw KdrException(
                            "Already taken by ${name ?: "someone else"}: this step now waits on them.",
                            code = EXC.conflict,
                        )
                    }
                    judge.cta?.pool?.let { checks.inPool(it, current.client) } != true -> throw KdrException(
                        "You are not among the people who may take this step.",
                        code = EXC.notAuthorized,
                    )
                }
                Act.release -> if (holder != me) {
                    throw KdrException("This step is not assigned to you, so you cannot give it back.", code = EXC.conflict)
                }
            }
        }
        // A merge of the one field: the taker's id, or the field cleared (owned, and not supplied).
        val edit = when (act) {
            Act.take -> GedraEdit(GedraEditAction.addOrMerge, fn.trait, data = mapOf(fn.valuePath to me.toString()))
            Act.release -> GedraEdit(GedraEditAction.addOrMerge, fn.trait, data = emptyMap(), owns = setOf(fn.valuePath))
        }
        val kind = if (act == Act.take) WFS.stepTakenEvent else WFS.stepReleasedEvent
        val trail = { states: List<Map<String, Any?>> ->
            val event = linkedMapOf<String, Any?>(
                WFS.kind to kind,
                WFS.at to WorkflowEngagement.stampAfter(states, workflowId, at),
                WFS.by to me,
                WFS.note to task.id,
            )
            WorkflowEngagement.withEvent(states, workflowId, event)
        }
        val target = GedraPatchTarget(row.gedraId, listOf(edit), underLock, grant = GedraWriteGrant(fn.trait, fn.valuePath, trail))
        val service = GedraDataService.get(cxt)
        val scope = ReadScopeRules.forCaller(cxt)
        service.patchGedras(cxt, mapOf(GedraDataType.formDoc to listOf(target)), scope)
        return service.readState(cxt, row.gedraId, scope)
    }
}

/**
 * The endpoints taking a step from its pool and giving it back (issue #1937), in the gedra module: [StepTakes] judges and
 * writes; these resolve the form, the workflow, and the task, as the approve endpoint does.
 */
fun SchModuleBuilder.stepTakeEndpoints(stateTargetRow: (KdrCxt, Map<String, Any?>) -> GedraDataRow) {
    fun handle(c: KdrCxt, request: Map<String, Any?>, act: StepTakes.Act): Map<String, Any?> {
        val workflowId = request[GDF.workflowId].toOptStr() ?: throw KdrException.mkInput("A ${GDF.workflowId} is required.")
        val taskId = request[GDF.taskId].toOptStr() ?: throw KdrException.mkInput("A ${GDF.taskId} is required.")
        val row = stateTargetRow(c, request)
        val declared = WorkflowPhases.liveFor(c, WorkflowService.get(c).forClient(row.client), workflowId)
            ?.takeIf { it.def.entry == WfEntry.normal }
            ?: throw KdrException.mkInput("'$workflowId' is not a normal workflow of client '${row.client}'.")
        // A frozen workflow (past its relevancy, issue #790) assigns nobody anew, nor does one not for a form of this type.
        WorkflowPhases.requireCalculated(c, row.client, declared.def, if (act == StepTakes.Act.take) "taken" else "given back")
        WorkflowPhases.requireForForm(declared, row.entries)
        val task = declared.def.task(taskId) ?: throw KdrException.mkInput("'$taskId' is not a task of workflow '$workflowId'.")
        val states = StepTakes.act(c, row, declared, task, act)
        return mapOf(GDF.gedraId to row.gedraId.fullId, GDF.states to WorkflowPhases.shownStates(c, row.client, states, row.entries))
    }
    for (act in StepTakes.Act.entries) {
        val take = act == StepTakes.Act.take
        generalEndpoint(
            if (take) GEP.workflowTake else GEP.workflowRelease,
            if (take) {
                "Takes a step of a normal workflow from its pool, as a person in it, naming them in the user field that assigns " +
                    "the step, and answers with the form's state as it then stands. Refused when someone who still " +
                    "qualifies has taken it."
            } else {
                "Gives a step of a normal workflow back to its pool, as the person it is assigned to, clearing the user " +
                    "field that names them, and answers with the form's state as it then stands."
            },
            HttpMethod.POST,
            outputRef = GEP.workflowStatesType,
            inputFields = {
                field(GDF.gedraId, if (take) "The form whose step to take." else "The form whose step to give back.", required = true)
                field(GDF.workflowId, "The normal workflow the step belongs to.", required = true)
                field(GDF.taskId, "The step: the workflow's current task.", required = true)
            },
            publicApi = true,
            needsClientConfig = true,
        ) { c, request -> handle(c, request, act) }
    }
}
