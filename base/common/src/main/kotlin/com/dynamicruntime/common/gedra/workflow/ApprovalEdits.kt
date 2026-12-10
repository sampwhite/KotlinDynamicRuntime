package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GedraDataRow
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraGuardedWrite
import com.dynamicruntime.common.gedra.GedraWriteGuard
import com.dynamicruntime.common.gedra.formTraitName
import com.dynamicruntime.common.gedra.traitDataTypeIn
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.util.jsonEqualsInAnyOrder
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import kotlin.time.Instant

/**
 * Approvals an edit reverses (issue #2054). An approval that says so ([WfApproval.reverseOnEdit]) stands for the data
 * its reviewer was shown ([WfDef.approvalShownTraits]): a save that changes a trait it shows takes it away, with every
 * later step and approval of its workflow, as an administrator's reversal does ([WorkflowApprovals.reverse]) -- so the
 * changed data is approved again, by a reviewer who sees it. Whoever saves, by whatever path: a trait lock decides who may
 * change the trait, and this keeps the approval true to it. An approval that does not say so stands whatever is edited
 * after it, as every approval did before.
 *
 * Only a change of what a person supplies counts. A save re-sending what is stored changes no trait, and a field the
 * server fills -- `g-derived` (computed values, stamps) or `g-writers` (who wrote the entry) -- is left out of the
 * comparison, so a different person re-saving the same assessment, or a recompute, reverses nothing. Neither does taking
 * a later step or giving it back ([StepTakes]), which names the taker in a user field of a trait the approval may show: who
 * does the next step is not what was approved. Naming someone there by hand is an edit like any other.
 */
object ApprovalEdits {
    /**
     * An approval of an engaged workflow given now that an edit would reverse: its workflow ([declared]), its [task], the
     * traits it shows, and the key of its first step given ([firstGiven]), from which a reversal takes it away.
     */
    class Standing(val declared: WfDeclared, val task: WfTask, val shownTraits: List<String>, val firstGiven: String)

    /**
     * Whether any workflow of [registry] has an approval that an edit of one of [traitIds] would reverse: the cheap look
     * from configuration alone, before a form's state is read.
     */
    fun anyReverses(registry: WorkflowRegistry, traitIds: Set<String>): Boolean = registry.workflows.values.any { d ->
        d.def.tasks.any { task -> task.approval?.reverseOnEdit == true && d.def.approvalShownTraits(task).any { it in traitIds } }
    }

    /**
     * The approvals given now on a form of [client] whose state is [states] that an edit of what they show would reverse:
     * one per approval task of each workflow the form is engaged with, while that workflow is live, as a reversal by an
     * administrator judges them ([WorkflowApprovals.of]).
     */
    fun standing(cxt: KdrCxt, client: String, states: List<Map<String, Any?>>): List<Standing> {
        val registry = WorkflowService.get(cxt).forClient(client)
        return engagedWorkflowIds(states).flatMap { workflowId ->
            val declared = WorkflowPhases.live(cxt, registry, workflowId) ?: return@flatMap emptyList()
            val def = declared.def
            val reversing = def.tasks.filter { it.approval?.reverseOnEdit == true }
            if (reversing.isEmpty()) return@flatMap emptyList()
            val approvals = WorkflowApprovals.of(states, workflowId)
            reversing.mapNotNull { task ->
                val first = task.approvalSteps.map { approvalKey(task.id, it.id) }.firstOrNull { it in approvals } ?: return@mapNotNull null
                Standing(declared, task, def.approvalShownTraits(task), first)
            }
        }
    }

    /**
     * Of [changedTraits], those whose entries on [row] change in [entries] in what a person supplies: compared with the
     * fields the server fills left out ([serverFilled]). A trait whose entries go or come counts. Compared as JSON values
     * in any order ([jsonEqualsInAnyOrder]), so neither the order of the entries or of a map's keys, nor the type a value
     * arrived as, makes a change.
     */
    fun editedTraits(cxt: KdrCxt, row: GedraDataRow, entries: List<Map<String, Any?>>, changedTraits: Set<String>): Set<String> {
        val union = GedraDataService.get(cxt).entryUnion(cxt, row.client, row.kind)
        return changedTraits.filterTo(LinkedHashSet()) { traitId ->
            val filled = serverFilled(traitDataTypeIn(union, traitId))
            fun dataIn(of: List<Map<String, Any?>>) =
                of.filter { it[GE.traitId].toOptStr() == traitId }.map { it[GE.data].toJsonMapOrEmpty() }
            !jsonEqualsInAnyOrder(dataIn(row.entries), dataIn(entries), ignoreKeys = filled)
        }
    }

    /** The top-level properties of a trait's data [type] the server fills: its `g-derived` and `g-writers` ones. */
    private fun serverFilled(type: SchType?): Set<String> =
        type?.properties.orEmpty().filterValues { it.valueType.derived || it.valueType.writers }.keys

    /**
     * State [states] with the approvals [standing] names taken away for an edit of [edited], by [by] at [at]: in each
     * workflow, from the earliest of them in the workflow's order on, every approval that counts
     * ([WorkflowApprovals.reversedWith]), each with its event on the trail naming the traits edited that it showed.
     */
    fun reversed(
        states: List<Map<String, Any?>>,
        standing: List<Standing>,
        edited: Set<String>,
        at: Instant,
        by: Long?,
    ): List<Map<String, Any?>> = standing.groupBy { it.declared.def.workflowId }.entries.fold(states) { acc, (workflowId, ones) ->
        val def = ones.first().declared.def
        val order = WorkflowApprovals.keysInOrder(def)
        val from = ones.minBy { order.indexOf(it.firstGiven) }.firstGiven
        val reversed = WorkflowApprovals.reversedWith(def, WorkflowApprovals.of(acc, workflowId), from)
        if (reversed.isEmpty()) return@fold acc
        val shown = ones.flatMapTo(LinkedHashSet()) { it.shownTraits }
        WorkflowApprovals.takeAway(acc, workflowId, reversed, from, at, by, WFS.editedTraits to edited.filter { it in shown })
    }

    /**
     * What the pages say about [states]'s approvals before a save (issue #2054), as [WVF.editReverses] lists them: one
     * entry per trait and approval an edit of it would reverse, in [client]'s wording -- the approval that reverses on the
     * edit, and each later one of its workflow given now, which goes with it ([WorkflowApprovals.reversedWith]). Empty
     * when an edit reverses nothing.
     *
     * Theme: #TPLPS.
     */
    fun describe(cxt: KdrCxt, client: String, states: List<Map<String, Any?>>): List<Map<String, Any?>> {
        val standing = standing(cxt, client, states)
        if (standing.isEmpty()) return emptyList()
        val resolve = copyResolver(cxt, client)
        val described = LinkedHashMap<Triple<String, String, String>, Map<String, Any?>>()
        for (s in standing) {
            val def = s.declared.def
            val taken = WorkflowApprovals.reversedWith(def, WorkflowApprovals.of(states, def.workflowId), s.firstGiven).toSet()
            // The approvals taken, each once however many of its steps are given, in the workflow's order.
            val tasks = def.tasks.filter { t -> t.approvalSteps.any { approvalKey(t.id, it.id) in taken } }
            for (traitId in s.shownTraits.distinct()) {
                for (task in tasks) {
                    described.getOrPut(Triple(traitId, def.workflowId, task.id)) {
                        linkedMapOf(
                            WFD.traitId to traitId,
                            WVF.traitName to formTraitName(cxt, client, traitId),
                            WFD.workflowId to def.workflowId,
                            WFD.label to workflowLabel(def, resolve),
                            // By its own label when it is given at once and has one (issue #2017); one in steps has none.
                            WVF.approvalName to approvalName(task.id, resolve(task.label), task.id, task.approval?.label?.let(resolve)),
                        )
                    }
                }
            }
        }
        return described.values.toList()
    }
}

/**
 * The guard that reverses approvals on an edit (issue #2054), registered after the trait lock's so an override's event
 * comes first on the trail. It refuses nothing: on a patch that changes, in what a person supplies, a trait an approval
 * given now shows ([ApprovalEdits]), it hands back the reversal to record with the write, as the lock guard hands back
 * an override's trail. The recompute that follows the write puts the call to action back on the reversed approval and
 * takes away the cfacts it gave. A delete reverses nothing: the form is gone. Neither does a recompute of computed
 * values, which only checks the guards; its changes are the server's in any case.
 */
object ApprovalEditGuard : GedraWriteGuard {
    override fun check(cxt: KdrCxt, write: GedraGuardedWrite): ((List<Map<String, Any?>>) -> List<Map<String, Any?>>)? {
        if (write.deletesGedra || write.changedTraits.isEmpty()) return null
        // A step taken or given back (issue #1937): who does a step, not an edit of what was approved.
        if (write.grant?.covers(write.changedTraits) == true) return null
        val row = write.row
        // Cheap first, from configuration alone: most clients have no approval that reverses on an edit.
        if (!ApprovalEdits.anyReverses(WorkflowService.get(cxt).forClient(row.client), write.changedTraits)) return null
        val edited = ApprovalEdits.editedTraits(cxt, row, write.entries, write.changedTraits)
        if (edited.isEmpty()) return null
        val standing = ApprovalEdits.standing(cxt, row.client, write.states).filter { s -> s.shownTraits.any { it in edited } }
        if (standing.isEmpty()) return null
        // Whoever saves, taken now: the state is written later, as the form's owner.
        val at = cxt.instanceNow()
        val by = cxt.userProfile.userId
        return { states -> ApprovalEdits.reversed(states, standing, edited, at, by) }
    }
}
