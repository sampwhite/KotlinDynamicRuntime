package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GedraDataRow
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraStateChange
import com.dynamicruntime.common.sql.SqlTopicUtil
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import kotlin.time.Instant

/**
 * Putting a form into a normal workflow, and taking it back out (issue #794) -- the write half of
 * [WFS.workflowEngagement].
 *
 * Engagement is an **asserted** state entry, so every recompute preserves it verbatim; what this writes is the
 * fact, and the derived [WFS.workflowState] entries follow from the recompute that runs after.
 *
 * ### What engagement gates, and what it does not
 *
 * Engagement records that a form is in a normal workflow. As things stand (issue #829), it gates **that workflow's own
 * work**, each by the slice that added it rather than by one standing rule: saving and approving its tasks (issues
 * #856, #787), its trait locks, which hold only while the form is engaged (#857), and -- once the engagement window has
 * closed -- whether the workflow is shown for the form at all, since only an engaged form still sees it (#790). It does
 * **not** gate the form: reading it, and writing its data through the core details workflow, a raw patch or an import,
 * are the same engaged or not (bar the locks an engagement holds). Of the form's own state, what stands before engaging
 * is the workflow's window and its own eligibility tests -- nothing else, the core details workflow included, unless a
 * workflow's tests name it; the caller must of course also be admitted to the form, on the form's own client.
 *
 * ### Why disengaging does not delete
 *
 * Disengaging sets [WFS.engaged] false and records a [WFS.disengagedEvent] rather than removing the entry: that
 * a form was once in a workflow is part of its history, and an entry that vanished would take the reason with
 * it. The entry is declared open, so each slice records its own milestones against the same workflow ([withEvent];
 * an approval appends `approved`, issue #787).
 */
object WorkflowEngagement {
    /**
     * Sets whether the form [row] is engaged with [workflowId], recording the transition, and recomputes the
     * form's derived state so the per-workflow entries follow. Returns the form's state entries as they stand
     * afterwards.
     *
     * One locked read-modify-write ([GedraDataService.changeState]): the engagement is merged into the state as
     * it stands *under the lock*, so two engagements at once cannot each write back a set missing the other,
     * and a state row this creates belongs to the form's owner rather than to whoever engaged it. [row] is the
     * form as the caller was admitted to it.
     *
     * **Engaging is gated on eligibility** (issue #783) when [def] -- the workflow's definition -- is given: a form
     * that fails any of its tests is refused, and the refusal carries every reason. The verdict is the one the
     * workflow's own [WFS.workflowState] entry holds as [GedraDataService.changeState] has **just recomputed**
     * it under the lock -- current with the definition and the data, not as last stored -- so the gate and the
     * stored state are one computation and cannot disagree (which facts a workflow's eligibility sees is subtle:
     * its peers' singletons, never its own). Disengaging is never gated: taking a form out of a workflow needs no
     * qualification.
     *
     * Either way the approvals given until now no longer count ([WorkflowApprovals.of]), so the traits each lists to go with
     * it go from the form, in the same transaction ([ApprovalRemovals], issue #2067). One [def] does not describe -- a
     * workflow deleted, or past its lifetime -- removes nothing.
     */
    fun setEngaged(
        cxt: KdrCxt,
        row: GedraDataRow,
        workflowId: String,
        engaged: Boolean,
        def: WfDef?,
    ): List<Map<String, Any?>> {
        // The actor and the moment, taken before the owner binding -- they are who did it, not whose form it is.
        val at = cxt.instanceNow()
        val by = cxt.userProfile.userId
        val registry = SchemaService.get(cxt).cfactsFor(row.client)
        return GedraDataService.get(cxt).changeStateAndData(cxt, row) { form, current ->
            // A form kept to its owner (issue #1433) is not put into or taken out of a workflow by an editor who may not
            // change it: taking it out of the workflow that keeps it so would be a way around the rule.
            OwnerOnly.requireMayChange(cxt, row, current)
            if (engaged && def != null) {
                // Read off the freshly derived entry. Falling back to an evaluation is only for an entry that is
                // somehow absent -- the deriver emits one for every declared normal workflow.
                val entry = current.firstOrNull {
                    it[GE.traitId].toOptStr() == WFS.workflowState &&
                        it[GE.data].toJsonMapOrEmpty()[WFD.workflowId].toOptStr() == workflowId
                }?.get(GE.data)?.toJsonMapOrEmpty()
                val failures = entry?.get(WFS.eligibilityFailures)?.toJsonListOfMaps()?.mapNotNull { it[WFD.id].toOptStr() }
                    ?: WorkflowEligibility.failures(registry, def, WorkflowEligibility.formFacts(current))
                if (failures.isNotEmpty()) {
                    val reasons = WorkflowEligibility.explain(cxt, def, failures)
                    throw KdrException.mkInput(
                        "This form is not eligible for workflow '$workflowId': " + reasons.joinToString(" ") +
                            " (failed: ${failures.joinToString(", ")}).",
                    )
                }
            }
            val held = ApprovalRemovals.heldIn(form.entries)
            val removed = def?.let { ApprovalRemovals.removedBy(it, WorkflowApprovals.of(current, workflowId).keys, emptySet(), held) }
                .orEmpty().values.flatMapTo(LinkedHashSet()) { it }
            val next = withEngagement(current, workflowId, engaged, stampAfter(current, workflowId, at), by, removed)
            val taken = ApprovalEdits.alsoReversed(cxt, form.client, ApprovalRemovals.Taken(next, removed), held, at, by)
            GedraStateChange(taken.states, taken.removed)
        }
    }

    /**
     * [current] with [event] appended to the [workflowId] engagement entry's trail -- the way a later step records a
     * milestone against the workflow (an approval, issue #787), which is what the open trail was declared for.
     * Everything else rides through unchanged. The entry must exist: a milestone happens in a workflow the form is
     * in, and the caller has already checked that it is.
     */
    fun withEvent(current: List<Map<String, Any?>>, workflowId: String, event: Map<String, Any?>): List<Map<String, Any?>> =
        current.map { entry ->
            if (!isEngagementFor(entry, workflowId)) {
                entry
            } else {
                val data = entry[GE.data].toJsonMapOrEmpty()
                mapOf(
                    GE.traitId to WFS.workflowEngagement,
                    GE.data to data + (WFS.events to data[WFS.events].toJsonListOfMaps() + listOf(event)),
                )
            }
        }

    /**
     * The stamp for a new step on [workflowId]'s engagement, taken under the form's lock (issue #1267): [now], moved a
     * millisecond past the newest stamp already there ([newestWorkflowStamp], which a report reads as the workflow's
     * last activity, issue #1787) when it has not passed it. So the steps' stamps increase as
     * their events do, and a reader of the stamps alone -- a report, the view -- sees the true order, even for steps
     * taken inside one millisecond.
     */
    fun stampAfter(entries: List<Map<String, Any?>>, workflowId: String, now: Instant): Instant =
        SqlTopicUtil.advancePast(now, newestWorkflowStamp(entries, workflowId))

    /** Whether [entries] hold an engagement entry for [workflowId], engaged or not. */
    fun hasEngagement(entries: List<Map<String, Any?>>, workflowId: String): Boolean =
        entries.any { isEngagementFor(it, workflowId) }

    /** Whether the state [entry] is the engagement entry for [workflowId]. */
    fun isEngagementFor(entry: Map<String, Any?>, workflowId: String): Boolean = isEngagementEntryFor(entry, workflowId)

    /**
     * [current] with the [workflowId] engagement entry set to [engaged] and its transition recorded -- every
     * other entry carried through as it stands, since `writeState` replaces the whole set.
     *
     * Pure, so the merge rule is testable without a database: an entry that exists keeps what it holds and has
     * its trail extended; one that does not is created with this event as its first. Disengaging **keeps** the
     * entry and records the transition rather than removing it -- that a form was once in a workflow is part of
     * its history.
     *
     * [at] and [by] are the moment and the actor; `lastEngagedAt`/`lastEngagedBy` move only on an *engage*, so
     * "since when, and who put it here" survives a later disengage, while the event is appended either way. [removed] are
     * the traits that go from the form with the approvals this ends (issue #2067), recorded on the event.
     */
    fun withEngagement(
        current: List<Map<String, Any?>>,
        workflowId: String,
        engaged: Boolean,
        at: Instant,
        by: Long,
        removed: Set<String> = emptySet(),
    ): List<Map<String, Any?>> {
        val existing = current.firstOrNull { isEngagementFor(it, workflowId) }?.get(GE.data).toJsonMapOrEmpty()
        val event = linkedMapOf<String, Any?>(
            WFS.kind to if (engaged) WFS.engagedEvent else WFS.disengagedEvent,
            WFS.at to at,
            WFS.by to by,
        )
        if (removed.isNotEmpty()) event[WFS.removedTraits] = removed.toList()
        val updated = linkedMapOf<String, Any?>(
            WFD.workflowId to workflowId,
            WFS.engaged to engaged,
            // Appended, never replaced: the trail is the evolution of this form's relationship with the workflow.
            WFS.events to existing[WFS.events].toJsonListOfMaps() + listOf(event),
        )
        if (engaged) {
            updated[WFS.lastEngagedAt] = at
            updated[WFS.lastEngagedBy] = by
        }
        // Anything a later slice wrote on the entry and this one does not know about rides through unchanged.
        for ((k, v) in existing) {
            if (k !in updated) {
                updated[k] = v
            }
        }
        val others = current.filterNot { isEngagementFor(it, workflowId) }
            .map { mapOf(GE.traitId to it[GE.traitId], GE.data to it[GE.data].toJsonMapOrEmpty()) }
        return others + listOf(mapOf(GE.traitId to WFS.workflowEngagement, GE.data to updated))
    }
}
