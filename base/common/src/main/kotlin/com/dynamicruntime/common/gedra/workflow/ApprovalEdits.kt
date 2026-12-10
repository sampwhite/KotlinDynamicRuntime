package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GedraDataRow
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraGuardAnswer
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
     * State [states] of a form of [client], holding the traits [held], after an edit of [edited] by [by] at [at]: with every
     * approval that shows one of them and reverses on an edit taken away ([reversed]), and the traits those remove
     * ([ApprovalRemovals], issue #2067). A trait removed is as changed as one edited, so the approvals that show it go the
     * same way, until none is left to reverse. [hitFirst] is the approvals the edit itself reverses, for a caller that has
     * already worked them out of [states].
     */
    fun reverseFor(
        cxt: KdrCxt,
        client: String,
        states: List<Map<String, Any?>>,
        edited: Set<String>,
        held: Set<String>,
        at: Instant,
        by: Long?,
        hitFirst: List<Standing>? = null,
    ): ApprovalRemovals.Taken {
        var now = states
        val removed = LinkedHashSet<String>()
        var changed = edited
        var known = hitFirst
        while (changed.isNotEmpty()) {
            val hit = known ?: standing(cxt, client, now).filter { s -> s.shownTraits.any { it in changed } }
            known = null
            if (hit.isEmpty()) break
            val taken = reversed(now, hit, changed, held - removed, at, by)
            now = taken.states
            removed += taken.removed
            changed = taken.removed
        }
        return ApprovalRemovals.Taken(now, removed)
    }

    /**
     * [taken] with what its removals reverse in turn ([reverseFor]), for an act other than an edit: a reversal, or a
     * withdrawal.
     */
    fun alsoReversed(
        cxt: KdrCxt,
        client: String,
        taken: ApprovalRemovals.Taken,
        held: Set<String>,
        at: Instant,
        by: Long?,
    ): ApprovalRemovals.Taken {
        val more = reverseFor(cxt, client, taken.states, taken.removed, held - taken.removed, at, by)
        return ApprovalRemovals.Taken(more.states, taken.removed + more.removed)
    }

    /**
     * State [states] with the approvals [standing] names taken away for an edit of [edited], by [by] at [at]: in each
     * workflow, from the earliest of them in the workflow's order on, every approval that counts
     * ([WorkflowApprovals.reversedWith]), each with its event on the trail naming the traits edited that it showed.
     */
    private fun reversed(
        states: List<Map<String, Any?>>,
        standing: List<Standing>,
        edited: Set<String>,
        held: Set<String>,
        at: Instant,
        by: Long?,
    ): ApprovalRemovals.Taken {
        val none = ApprovalRemovals.Taken(states, emptySet())
        return standing.groupBy { it.declared.def.workflowId }.entries.fold(none) { acc, (workflowId, ones) ->
            val def = ones.first().declared.def
            val order = WorkflowApprovals.keysInOrder(def)
            val from = ones.minBy { order.indexOf(it.firstGiven) }.firstGiven
            val reversed = WorkflowApprovals.reversedWith(def, WorkflowApprovals.of(acc.states, workflowId), from)
            if (reversed.isEmpty()) return@fold acc
            val shown = ones.flatMapTo(LinkedHashSet()) { it.shownTraits }
            val why = WFS.editedTraits to edited.filter { it in shown }
            val taken = WorkflowApprovals.takeAway(acc.states, def, reversed, from, held - acc.removed, at, by, why)
            ApprovalRemovals.Taken(taken.states, acc.removed + taken.removed)
        }
    }

    /**
     * What the pages say about the approvals of a form before a save (issue #2054), as [WVF.editReverses] lists them: one
     * entry per trait and approval an edit of it would reverse, in [client]'s wording -- the approval that reverses on the
     * edit, each later one of its workflow given now, which goes with it ([WorkflowApprovals.reversedWith]), and any a
     * removal then reverses -- with the names of the traits that approval removes ([WVF.removes], issue #2067). Worked out
     * by reversing them in the form's [states], holding [entries], so it says what the save does: once for each set of
     * approvals a trait's edit reverses, since what follows depends on those alone. Empty when an edit reverses nothing.
     *
     * A trait in [unwritable] -- one the caller may not write now, past a lock or its write rule (issue #2073) -- has no
     * entry, since no save of theirs changes it. What an entry says is unchanged by it: it is the same save whoever makes it.
     *
     * Theme: #TPLPS.
     */
    fun describe(
        cxt: KdrCxt,
        client: String,
        states: List<Map<String, Any?>>,
        entries: List<Map<String, Any?>>,
        unwritable: Set<String> = emptySet(),
    ): List<Map<String, Any?>> {
        val standing = standing(cxt, client, states)
        if (standing.isEmpty()) return emptyList()
        val resolve = copyResolver(cxt, client)
        val held = ApprovalRemovals.heldIn(entries)
        val at = cxt.instanceNow()
        val lostByHit = HashMap<Set<Standing>, List<ApprovalRemovals.Lost>>()
        return standing.flatMapTo(LinkedHashSet()) { it.shownTraits }.filter { it !in unwritable }.flatMap { traitId ->
            val hit = standing.filter { traitId in it.shownTraits }
            val gone = lostByHit.getOrPut(hit.toSet()) {
                val after = reverseFor(cxt, client, states, setOf(traitId), held, at, by = null, hitFirst = hit).states
                ApprovalRemovals.lost(cxt, client, states, after, held)
            }
            gone.map { lost ->
                linkedMapOf<String, Any?>(
                    WFD.traitId to traitId,
                    WVF.traitName to formTraitName(cxt, client, traitId),
                    WFD.workflowId to lost.def.workflowId,
                    WFD.label to workflowLabel(lost.def, resolve),
                    WVF.approvalName to ApprovalRemovals.nameOf(lost.task, resolve),
                ).apply {
                    if (lost.removes.isNotEmpty()) put(WVF.removes, lost.removes.map { formTraitName(cxt, client, it) })
                }
            }
        }
    }
}

/**
 * The guard that reverses approvals on an edit (issue #2054), registered after the trait lock's so an override's event
 * comes first on the trail. It refuses nothing: on a patch that changes, in what a person supplies, a trait an approval
 * given now shows ([ApprovalEdits]), it hands back the reversal to record with the write, as the lock guard hands back
 * an override's trail, and the traits that go with the approvals (issue #2067). The recompute that follows the write puts
 * the call to action back on the reversed approval and takes away the cfacts it gave. A delete reverses nothing: the form
 * is gone. Neither does a recompute of computed values, which only checks the guards; its changes are the server's in any
 * case.
 */
object ApprovalEditGuard : GedraWriteGuard {
    override fun check(cxt: KdrCxt, write: GedraGuardedWrite): GedraGuardAnswer? {
        if (write.deletesGedra || write.changedTraits.isEmpty()) return null
        // A step taken or given back (issue #1937): who does a step, not an edit of what was approved.
        if (write.grant?.covers(write.changedTraits) == true) return null
        val row = write.row
        // Cheap first, from configuration alone: most clients have no approval that reverses on an edit.
        if (!ApprovalEdits.anyReverses(WorkflowService.get(cxt).forClient(row.client), write.changedTraits)) return null
        val edited = ApprovalEdits.editedTraits(cxt, row, write.entries, write.changedTraits)
        if (edited.isEmpty()) return null
        if (ApprovalEdits.standing(cxt, row.client, write.states).none { s -> s.shownTraits.any { it in edited } }) return null
        // Whoever saves, taken now: the state is written later, as the form's owner.
        val at = cxt.instanceNow()
        val by = cxt.userProfile.userId
        // What the form would hold after the edit, so a trait the same save writes goes too. Reversed again when the state
        // is written, over what the guards before this one recorded, which takes away the same approvals.
        val held = ApprovalRemovals.heldIn(write.entries)
        fun reverse(states: List<Map<String, Any?>>) = ApprovalEdits.reverseFor(cxt, row.client, states, edited, held, at, by)
        return GedraGuardAnswer(reverse(write.states).removed) { states -> reverse(states).states }
    }
}
