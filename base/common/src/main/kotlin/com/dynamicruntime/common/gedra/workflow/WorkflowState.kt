package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.gedra.GCFG
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GedraStateContext
import com.dynamicruntime.common.gedra.GedraStateDeriver
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.StateTraitClass
import com.dynamicruntime.common.gedra.ftypeOf
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.cfact.CFactDef
import com.dynamicruntime.common.context.timed
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * A form's **per-workflow** state (issue #794), declared globally as state schema always is: the derived
 * [WFS.workflowState] projection, and beside it the asserted [WFS.workflowEngagement] and [WFS.workflowApproval]
 * (issue #787), all keyed by [WFD.workflowId] -- an approval by its task as well.
 *
 * All are **keyed**, where the core details workflow's [CDF.coreDetailsCompletion] is form-singleton, and for the
 * reason that file gives: creation and core details workflow are the one-per-form front end of a form's data, while a
 * normal workflow is many-per-form, so its state is about *a* workflow rather than about the form.
 *
 * Splitting each act out as its own asserted trait is what keeps the recompute rule simple. Every recompute
 * preserves asserted entries verbatim and replaces derived ones wholesale, so an engagement or approval survives with no
 * field-level carve-out, and a [WFS.workflowState] entry the deriver stops emitting is implicitly deleted by
 * the same whole-replace -- which is exactly the batch-job rule the design asks for, arrived at without a batch
 * job.
 */
fun workflowStateConfig(cxt: KdrCxt): GedraConfig = gedraConfig(cxt, WFS.stateBundle, GCFG.globalNamespace) {
    // A **named** interior type rather than an object inlined under `items`: the codebase's rule for a structure
    // inside a trait is to name it and `$ref` it -- the reason `siteVisit` names `SiteAddress` instead of
    // inlining an address -- so a client can narrow it later and the shape has somewhere to be referenced from.
    type(WFS.workflowEventEntry) {
        type = SCT.kObject
        description = "One thing that happened between a form and a workflow."
        property(WFS.kind, "What happened, e.g. 'engaged'.", required = true)
        property(WFS.at, "When it happened.", required = true) { dateTime() }
        property(WFS.by, "Numeric userId of whoever did it, when a person did.") { type = SCT.integer }
        property(WFS.note, "Anything the producer wanted recorded beside the milestone.")
        // Open for the same reason the entry is: a later milestone carries its own detail.
        additionalProperties = true
    }

    // Named for the same reason: a failure is a structure inside the entry, and one a later slice extends.
    type(WFS.workflowEligibilityFailure) {
        type = SCT.kObject
        description = "One eligibility test a form fails, named by id; its explanation is found again on the definition."
        property(WFD.id, "The failing test's id, unique within its workflow.", required = true)
        property(WFS.captured, "Values captured when the test was evaluated, for its explanation to reference.") {
            type = SCT.kObject
            additionalProperties = true
        }
        additionalProperties = true
    }

    // Named like the failure type: a structure inside the entry that the listing (#791) reads.
    type(WFS.workflowCtaStatus) {
        type = SCT.kObject
        description = "The general status of a workflow's CTA task: complete, valid, and the traits behind each."
        property(
            CDF.complete,
            "Every trait the task requires has an entry present, and the task's data says it is finished where the task asks.",
            required = true,
        ) { type = SCT.boolean }
        property(CDF.valid, "The present entries of the task's traits pass their schema.", required = true) { type = SCT.boolean }
        property(CDF.missingTraits, "Required traits of the task with no entry present.") {
            type = SCT.array
            items { type = SCT.string }
        }
        property(CDF.invalidTraits, "Traits of the task whose present entries fail their schema.") {
            type = SCT.array
            items { type = SCT.string }
        }
        property(CDF.unfinished, "True when only the task's '${WFD.doneWhen}' keeps it from being complete.") { type = SCT.boolean }
        additionalProperties = true
    }

    stateTrait(
        WFS.workflowStateEntry, WFS.workflowState, setOf(GedraDataType.formDoc),
        StateTraitClass.derived,
        "What a normal workflow currently computes about one form -- a derived projection, one entry per " +
            "workflow, rebuilt whole on every recompute.",
    ) {
        primaryKey(WFD.workflowId)
        property(WFD.workflowId, "The workflow this entry is about; the entry's primary key.", required = true)
        property(WFS.computedAgainstRef, "The workflow revision this was computed against, as WfRef text.")
        property(WFS.cfacts, "The workflow's own cfacts, as its cfactCalc functions concluded them from the form's data.") {
            type = SCT.array
            items { type = SCT.string }
        }
        property(WFS.formFacts, "The facts this workflow gives the form, the platform's or the client's own; empty unless engaged.") {
            type = SCT.array
            items { type = SCT.string }
        }
        property(WFS.ctaTask, "The workflow's call-to-action task: the earliest not both complete and valid. Engaged workflows only; absent when every task is done.")
        property(
            WFS.ctaStep,
            "The CTA's current approval step, when its task is an approval with steps: the first step not yet given.",
        )
        property(WFS.ctaStatus, "The CTA task's general status.") { ref(WFS.workflowCtaStatus) }
        property(WFS.tasksDone, "Every task is complete and valid, so there is no CTA. Engaged workflows only.") { type = SCT.boolean }
        property(WFS.ctaKeyword, "The CTA's search keyword: what kind of action it asks for. Absent when it carries none.") {
            CTAK.all.forEach { option(it) }
        }
        property(
            WFS.ctaFilterRule,
            "Who may act on the CTA: a cfact expression naming only facts about the person, concluded from the form's data. " +
                "It narrows the task's saveWhen.",
        )
        property(WFS.ctaFilterLabel, "The CTA filter's label: a template saying who the CTA waits on.")
        property(WFS.ctaAssignee, "The user the CTA waits on, by id, when a function assigned it to one. Absent otherwise.") {
            type = SCT.integer
        }
        property(WFS.ctaAssigneeFact, "The client's fact holding for the assignee alone, which the filter rule may name.")
        property(WFS.ctaAssigneeLabels, "The labels the assignee must still hold: those the user field naming them requires.") {
            type = SCT.array
            items { type = SCT.string }
        }
        property(WFS.ctaFallbackRule, "Who may act on the CTA once its assignee no longer qualifies: the rule with nobody assigned.")
        property(WFS.ctaFallbackLabel, "The fallback rule's label: who the CTA waits on once its assignee no longer qualifies.")
        property(WFS.ctaPoolFact, "The client's fact holding for anyone who could be assigned the CTA, which its rules may name.")
        property(WFS.ctaPoolLabels, "The labels anyone who could be assigned the CTA holds: those the user field requires.") {
            type = SCT.array
            items { type = SCT.string }
        }
        property(WFS.ctaPoolTakes, "Whether anyone in the pool may take the CTA while nobody is assigned it.") { type = SCT.boolean }
        property(WFS.ctaNamedFacts, "The client's facts the CTA holds for particular users, each with whom it holds for.") {
            type = SCT.array
            items {
                type = SCT.kObject
                property(WFS.namedFact, "The client's fact.", required = true)
                property(WFS.namedUsers, "The ids of the users it holds for.", required = true) {
                    type = SCT.array
                    items { type = SCT.integer }
                }
            }
        }
        property(WFS.eligible, "Whether the form meets every eligibility test of the workflow.") { type = SCT.boolean }
        property(WFS.eligibilityFailures, "The eligibility tests the form fails, in the workflow's order; empty when eligible.") {
            type = SCT.array
            items { ref(WFS.workflowEligibilityFailure) }
        }
        // Open, because this entry is the one every later slice adds to: eligibility failures (#783), the CTA
        // task and its status (#785), and whatever the time windows (#790) need to record. Declaring it open
        // now means those slices add a field rather than reshaping a closed type every consumer has parsed.
        additionalProperties = true
    }

    stateTrait(
        WFS.workflowEngagementEntry, WFS.workflowEngagement, setOf(GedraDataType.formDoc),
        StateTraitClass.asserted,
        "That a person put this form into a workflow, and the trail of what has happened to it since -- an " +
            "asserted fact a recompute or a batch job must never compute away.",
    ) {
        primaryKey(WFD.workflowId)
        property(WFD.workflowId, "The workflow this form is engaged with; the entry's primary key.", required = true)
        property(WFS.engaged, "Whether the form is engaged with the workflow right now.", required = true) {
            type = SCT.boolean
        }
        property(WFS.lastEngagedAt, "When the form was last engaged with this workflow.") { dateTime() }
        property(WFS.lastEngagedBy, "Numeric userId of whoever last engaged it.") { type = SCT.integer }
        property(
            WFS.events,
            "What has happened between this form and this workflow, oldest first -- an append-only trail.",
        ) {
            type = SCT.array
            items { ref(WFS.workflowEventEntry) }
        }
        // Open so a later slice can record against this entry without reshaping a type every consumer parsed.
        additionalProperties = true
    }

    stateTrait(
        WFS.workflowApprovalEntry, WFS.workflowApproval, setOf(GedraDataType.formDoc),
        StateTraitClass.asserted,
        "That a reviewer approved an approval task of a workflow for this form, and when -- an asserted fact a " +
            "recompute or a batch job must never compute away.",
    ) {
        primaryKey(WFD.workflowId, WFS.taskId, WFS.stepId)
        property(
            WFD.workflowId, "The workflow the approval belongs to; with the task and the step, the entry's primary key.",
            required = true,
        )
        property(WFS.taskId, "The approval task approved.", required = true)
        // Issue #1702: an approval given at once has one step, whose id is the task's.
        property(WFS.stepId, "The step of the approval given: one of the task's steps, or the task's own id.", required = true)
        property(WFS.approvedAt, "When it was approved.", required = true) { dateTime() }
        property(WFS.approvedBy, "Numeric userId of the reviewer who approved it.", required = true) { type = SCT.integer }
        // Open, as the other per-workflow entries are: a revocation or a comment would add a field here.
        additionalProperties = true
    }
}

/**
 * Declares the framework singleton cfacts ([WSC]) globally (issue #784), so every scope's expressions -- an
 * eligibility test, a `g-visibleWhen`, a search -- may name them, and so the frontend receives them. Declared by
 * the framework rather than by any workflow, since the list is hardwired: a workflow may only emit these. With them,
 * each search keyword's workflow cfact (issue #1596), which a workflow's display branches may name.
 */
fun addWorkflowSingletonCFacts(collector: SchemaCollector) {
    for (keyword in CTAK.keywords) {
        collector.addCFact(
            CFactDef(
                keyword.workflowCfact, WFGRP.workflow,
                "True, about a workflow, while its call to action carries the `${keyword.name}` search keyword -- in the " +
                    "workflow's own facts, for its display branches. The form's status for it is `${keyword.statusCfact}`.",
                scope = CScope.engagement,
            ),
        )
    }
    collector.addCFact(
        CFactDef(
            WSC.needsReview, WSC.group,
            "True, about a form, when a workflow it is engaged with is waiting on a review: its call to action carries " +
                "the `review` search keyword, which an approval task carries without saying so.",
            toFrontend = true,
            scope = CScope.form,
        ),
    )
    collector.addCFact(
        CFactDef(
            WSC.finished, WSC.group,
            "True, about a form, when a workflow it is engaged with has finished -- contributed by that " +
                "workflow's form-fact rule.",
            toFrontend = true,
            scope = CScope.form,
        ),
    )
    collector.addCFact(
        CFactDef(
            WSC.ownerOnly, WSC.group,
            "True, about a form, when it is kept to its owner: an editor may change it only as its owner or as a " +
                "reviewer of an engaged workflow's current task -- contributed by a workflow's form-fact rule.",
            toFrontend = true,
            scope = CScope.form,
        ),
    )
}

/**
 * Computes a form's per-workflow [WFS.workflowState] entries (issue #794) -- one per normal workflow the form is being
 * evaluated against. Registered as a production [GedraStateDeriver] (no `featureName`), so it runs inside the same
 * create/patch/import transaction the core details workflow's deriver does, and on the standalone recompute.
 *
 * ### What it emits, and what that makes the implicit delete
 *
 * An entry for every [WfEntry.normal] workflow in the form's client registry, **plus** one for any workflow the
 * form is *engaged* with. Everything else is simply not emitted -- and since a recompute replaces the derived
 * entries wholesale, not emitting is what deletes. That is the design's "a `workflowId` entry the batch job does
 * not refresh is implicitly deleted", arrived at with no batch job and no delete statement.
 *
 * The engagement half is why this deriver needs [GedraStateContext.currentState]: engagement is an *asserted*
 * entry ([WFS.workflowEngagement]) that a recompute preserves but a deriver cannot otherwise see. A form engaged
 * with a workflow whose definition this node no longer carries still keeps a row -- bare, with no
 * [WFS.computedAgainstRef], since there is no definition left to compute against -- rather than silently losing
 * the workflow it is engaged with because configuration changed underneath it.
 *
 * A declared workflow's entry also carries, in this order of computation:
 *
 *  1. **Its own cfacts** (issue #784): what its `cfactCalc` functions conclude from the form's data, plus the
 *     configured cfact of each approval task a reviewer has approved (issue #787), plus its CTA keyword's
 *     ([CtaKeyword.workflowCfact], `kdr:ctaReview`, issue #1596) -- [WFS.cfacts], per workflow and so kept on its
 *     entry, not in the form's set. The CTA is worked out first, for that.
 *  2. **The facts it gives the form** ([WFS.formFacts]): each of its [WfDef.formFacts] rules
 *     whose condition matches its *current* cfacts -- the form's (from the derivers before this one) plus its
 *     own -- and the status its CTA's search keyword sets ([CtaKeyword.statusCfact]: `review` sets Needs Review,
 *     issue #1596). Only an **engaged** workflow contributes; the union is emitted as a [GT.cfacts] contribution,
 *     which the recompute merges into the form's one set beside the core details workflow's.
 *  3. **Its eligibility** (issue #783): [WFS.eligible] and the ids of the tests the form fails, against the
 *     form's cfacts **plus the facts every *other* engaged workflow gives the form** -- so one workflow can gate on
 *     another (a form already `finished` somewhere else, say). Never its own: a workflow's own `finished` must
 *     not make it ineligible for itself once engaged, which would read as "ineligible" where "finished" is
 *     meant (issue #784 review). No cycle either way: a form-fact rule never reads eligibility.
 *
 * An **engaged** workflow's entry also carries its **CTA** (issue #785): [WFS.ctaTask], the earliest task not
 * both complete and valid, with its [WFS.ctaStatus] -- or [WFS.tasksDone] when there is none -- and, for an approval
 * with steps, the step it waits on ([WFS.ctaStep], issue #1702). With the CTA go what it
 * carries (issue #1594, [ctaAssignment]): its search keyword ([WFS.ctaKeyword]) and, when a `ctaFilter` function set
 * one, who may act on it ([WFS.ctaFilterRule], with its [WFS.ctaFilterLabel]). Engaged only: the
 * CTA is where an engaged workflow's link points, and a workflow the form has not entered has no work under way
 * (its view computes the same answer live, from the same [WorkflowTaskStatus]).
 *
 * See [WorkflowEligibility] for why only the form's own cfacts, never the caller's.
 *
 * ### Form types (issue #1905)
 *
 * A workflow bound to form types ([WfDef.ftypes]) is emitted only for a form of one of them, judged on the form's stored
 * type. For any other form it is as a workflow outside its lifetime: no entry and no form facts, its engagement and
 * approvals kept, and back as it was if the form's type comes back to one of its own.
 *
 * ### Time windows (issue #790)
 *
 * Each workflow's [WfPhase] is taken once, on the instance clock (see [WorkflowPhases]). Outside its **lifetime** a workflow is not emitted at
 * all, engaged or not: it is as good as not configured, and it gives the form no facts -- though the form's
 * engagement and approvals, being asserted, are kept for when it returns. A workflow **deleted** from the
 * configuration is the same (issue #1354): deleting one is how it passes its lifetime without an end date. Past its **relevancy** nothing is
 * calculated: a form not engaged with it loses its entry (the design's implicit delete), and an engaged form's
 * entry is **frozen** -- carried forward from [GedraStateContext.currentState] exactly as last calculated, form facts
 * and all, so the form still reads Finished or Needs Review while the workflow lives. That carry-forward is the
 * one deliberate exception to a deriver never reading its own last answer: the design says nothing is calculated
 * there, so the last calculation is the answer. The workflow's endpoints refuse saves and approvals while frozen,
 * so the data cannot move underneath it.
 */
/**
 * An engaged workflow's call to action as the deriver works it out (issues #785, #1594, #1702): its [task] and [status],
 * what it carries ([assigned]), and for an approval in steps the [step] it waits on.
 */
private data class DerivedCta(val task: WfTask, val status: WfTaskStatus, val assigned: CtaAssignment, val step: WfApprovalStep?)

object WorkflowStateDeriver : GedraStateDeriver {
    override val appliesTo: Set<GedraDataType> = setOf(GedraDataType.formDoc)

    override fun derive(cxt: KdrCxt, state: GedraStateContext): List<Map<String, Any?>> {
        // A workflow bound to form types the form is not of (issue #1905) is not the form's at all: as one past its lifetime,
        // it is not emitted and contributes nothing, and the form's engagement and approvals, asserted, are kept for when the
        // form's type is one of them again. Judged on the form's stored type, whoever is writing.
        val ftype = ftypeOf(state.row.entries)
        val normal = WorkflowService.get(cxt).forClient(state.row.client).workflows.values
            .filter { it.def.entry == WfEntry.normal && it.def.appliesTo(ftype) }
            .associateBy { it.def.workflowId }
        // The workflows this form is engaged with, read off the asserted entries the recompute preserves.
        val engaged = engagedWorkflowIds(state.currentState)
        // Where each stands in its time windows (issue #790), at one moment for the whole recompute. Outside its
        // lifetime a workflow is as good as not configured, so it is not emitted -- even for an engaged form,
        // whose engagement (asserted) survives regardless. Past its relevancy only an engaged form keeps an entry,
        // frozen as last calculated; everything else is calculated below.
        val now = cxt.instanceNow()
        val phases = normal.mapValues { (_, w) -> WorkflowPhases.phaseAt(cxt, state.row.client, w.def, now) }
        val declared = normal.filterKeys { phases.getValue(it).calculates }
        val frozen = normal.keys.filter { phases.getValue(it) == WfPhase.lifetimeOnly && it in engaged }
            .associateWith { previousEntry(state.currentState, it) }
        // In registry order. A workflow the registry no longer offers -- deleted from the configuration -- is not emitted
        // either, even for a form engaged with it: deleted is past its lifetime, the way a workflow disappears (issue
        // #1354). Its engagement and approvals, being asserted, are kept, so putting it back brings the form's state back.
        val ids = normal.keys.filter { it in declared || it in frozen }
        val registry = SchemaService.get(cxt).cfactsFor(state.row.client)
        val formFacts = WorkflowEligibility.formFacts(state.derivedThisPass)

        // Approvals (issue #787) are asserted entries the recompute preserves; read them once for every workflow.
        val approvals = declared.mapValues { (id, _) -> WorkflowApprovals.of(state.currentState, id) }
        // Each engaged workflow's CTA (issue #785) and what it carries (issue #1594), from the form's data now: first,
        // since its search keyword (issue #1596) gives the workflow a fact of its own and the form a status.
        // Each workflow's work its own span when timed (issue #2002), with the workflow's id: a form in many workflows, or a
        // workflow whose functions read much of a big form, shows which.
        val ctas = declared.filterKeys { it in engaged }.mapValues { (id, w) ->
            cxt.timed("workflow.cta", id) {
                WorkflowTaskStatus.ctaOf(cxt, state.row.client, w, state.row.entries, approvals.getValue(id).keys)?.let { (task, status) ->
                    val step = task.declaredCurrentStep(approvals.getValue(id).keys)
                    DerivedCta(task, status, ctaAssignment(cxt, registry, state.row.client, id, task, state.row.entries, step), step)
                }
            }
        }
        // The keyword the CTA carries, when it is one on the list.
        fun keywordOf(workflowId: String): CtaKeyword? = CTAK.of(ctas[workflowId]?.assigned?.keyword)
        // Each declared workflow's own cfacts: its functions', its approvals', and its CTA keyword's (`kdr:ctaReview`).
        val own = declared.mapValues { (id, w) ->
            buildSet {
                addAll(cxt.timed("workflow.cfacts", id) { runCfactCalc(cxt, w.def, state.row.entries, state.row.client) })
                addAll(WorkflowApprovals.cfacts(w.def, approvals.getValue(id)))
                keywordOf(id)?.let { add(it.workflowCfact) }
            }
        }
        // The facts an engaged workflow gives the form: what its rules give over its current cfacts, and the status its
        // CTA keyword sets (`review` sets Needs Review) -- the one way a form comes to need review. A frozen workflow
        // still contributes what it last did: the form reads Finished after the review closes.
        val given = declared.mapValues { (id, w) ->
            if (id in engaged) {
                WorkflowFormFactRules.emitted(registry, w.def, formFacts + own.getValue(id)) + listOfNotNull(keywordOf(id)?.statusCfact)
            } else {
                emptyList()
            }
        } + frozen.mapValues { (_, entry) ->
            entry[WFS.formFacts].toJsonListOrEmpty().mapNotNull { it.toOptStr() }
        }
        // What the engaged workflows contribute to the form's set, in declaration order, once each.
        val contributed = LinkedHashSet<String>().apply { given.values.forEach { addAll(it) } }
        // Eligibility sees the earlier derivers' facts and what the *other* engaged workflows contribute -- a
        // workflow is gated by its peers, never by itself.
        fun eligibilityFacts(workflowId: String): Set<String> =
            formFacts + given.filterKeys { it != workflowId }.values.flatten()

        val out = ids.map { workflowId ->
            // Frozen: its last calculated entry, carried forward as it stood.
            frozen[workflowId]?.let { return@map mapOf(GE.traitId to WFS.workflowState, GE.data to it) }
            val data = linkedMapOf<String, Any?>(WFD.workflowId to workflowId)
            declared[workflowId]?.let { it ->
                data[WFS.computedAgainstRef] = it.ref.text
                data[WFS.cfacts] = own.getValue(workflowId).sorted()
                data[WFS.formFacts] = given.getValue(workflowId)
                if (workflowId in engaged) {
                    val cta = ctas[workflowId]
                    data[WFS.tasksDone] = cta == null
                    cta?.let { (task, status, assigned, step) ->
                        data[WFS.ctaTask] = task.id
                        step?.let { data[WFS.ctaStep] = it.id }
                        data[WFS.ctaStatus] = status.toStateMap()
                        // Who may act on it, and what kind of action it is (issue #1594), from the form's data now.
                        assigned.keyword?.let { k -> data[WFS.ctaKeyword] = k }
                        // The filter is stored as the rule it is, never as whether anyone passes it.
                        assigned.filterRule?.let { f -> data[WFS.ctaFilterRule] = f }
                        assigned.filterLabel?.let { l -> data[WFS.ctaFilterLabel] = l }
                        // And the user it waits on (issue #1937), with whom it waits on once they no longer qualify.
                        assigned.assignee?.let { a ->
                            data[WFS.ctaAssignee] = a.userId
                            data[WFS.ctaAssigneeFact] = a.fact
                            a.labels.takeIf { it.isNotEmpty() }?.let { l -> data[WFS.ctaAssigneeLabels] = l }
                            a.fallbackRule?.let { f -> data[WFS.ctaFallbackRule] = f }
                            a.fallbackLabel?.let { l -> data[WFS.ctaFallbackLabel] = l }
                        }
                        // And who could be assigned it, which its rules may name.
                        assigned.pool?.let { p ->
                            data[WFS.ctaPoolFact] = p.fact
                            p.labels.takeIf { it.isNotEmpty() }?.let { l -> data[WFS.ctaPoolLabels] = l }
                            if (p.takes) data[WFS.ctaPoolTakes] = true
                        }
                        // And the facts it holds for particular users (issue #1937): who assessed it, on its approval.
                        if (assigned.named.isNotEmpty()) {
                            data[WFS.ctaNamedFacts] = assigned.named.map { (fact, users) ->
                                mapOf(WFS.namedFact to fact, WFS.namedUsers to users)
                            }
                        }
                    }
                }
                val failures = cxt.timed("workflow.eligibility", workflowId) {
                    WorkflowEligibility.failures(registry, it.def, eligibilityFacts(workflowId))
                }
                data[WFS.eligible] = failures.isEmpty()
                data[WFS.eligibilityFailures] = WorkflowEligibility.failureEntries(failures)
            }
            mapOf(GE.traitId to WFS.workflowState, GE.data to data)
        }
        // The contribution to the form's one cfacts set; the recompute merges it with the core details workflow's.
        return if (contributed.isEmpty()) out else out + mapOf(GE.traitId to GT.cfacts, GE.data to mapOf(GT.facts to contributed.toList()))
    }
}

/**
 * The stored [WFS.workflowState] entry for [workflowId] among [entries] (issue #790), or a bare one naming only the
 * workflow when there is none -- what a frozen workflow carries forward.
 */
fun previousEntry(entries: List<Map<String, Any?>>, workflowId: String): Map<String, Any?> = entries
    .firstOrNull { it[GE.traitId].toOptStr() == WFS.workflowState && it[GE.data].toJsonMapOrEmpty()[WFD.workflowId].toOptStr() == workflowId }
    ?.get(GE.data)?.toJsonMapOrEmpty()
    ?: mapOf(WFD.workflowId to workflowId)

