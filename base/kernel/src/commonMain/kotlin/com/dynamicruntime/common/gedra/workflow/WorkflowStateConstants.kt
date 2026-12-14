package com.dynamicruntime.common.gedra.workflow

/**
 * The wire names of a form's **per-workflow** state (issue #794): the computed [workflowState], and beside it the
 * asserted [workflowEngagement] and -- since #787 -- [workflowApproval], all keyed by [WFD.workflowId].
 *
 * In `base:kernel` for the reason [CDF] is: the forms listing's workflow column (issue #791) and the workflow
 * page draw these, so the frontend reads them by name and a rename here breaks its compile rather than its runtime.
 *
 * ### Separate traits, because they are different kinds of fact
 *
 * A form's core details state is **form-singleton** -- one "is the core details workflow done?" per form. A normal
 * workflow is **many-per-form**, so its state is keyed by the workflow it is about. That much is just the key. The
 * reason there are *several* traits is the state class:
 *
 *  - [workflowState] is `StateTraitClass.derived` -- a projection of the form's data against a workflow
 *    definition, which every recompute rebuilds from scratch and a batch job may overwrite freely.
 *  - [workflowEngagement] is `StateTraitClass.asserted` -- a person chose to put this form into this workflow,
 *    which is exactly the "human act a batch must never recompute away" the state classes were drawn for.
 *  - [workflowApproval] (issue #787) is asserted for the same reason -- a reviewer approved a task -- and keyed
 *    by task as well as workflow, since a workflow may have several approval points.
 *
 * Modelling each act as its own asserted trait is what makes the recompute rule fall out of machinery that
 * already works: `recomputeDerivedStateUnderLock` preserves asserted entries verbatim and replaces derived
 * ones, so an engagement or an approval survives every recompute with no field-level carve-out, and a
 * [workflowState] the deriver stops emitting is implicitly deleted by the same whole-replace.
 */
@Suppress("ConstPropertyName")
object WFS {
    /** The bundle the per-workflow state traits are declared in: `gc.cd.global.workflowState`. */
    const val stateBundle = "workflowState"

    // --- the derived per-workflow projection ---

    /** Generated entry type of the [workflowState] trait. */
    const val workflowStateEntry = "WorkflowStateEntry"

    /** Trait id: one derived entry per workflow this form is being evaluated against. */
    const val workflowState = "kdr:workflowState"

    /**
     * The workflow revision this entry was computed against, as `WfRef` text -- the same bookkeeping
     * [CDF.computedAgainstCoreDetailsRef] keeps, so a stale entry can be told from a current one.
     */
    const val computedAgainstRef = "computedAgainstRef"

    /**
     * Whether the form meets every eligibility test of the workflow (issue #783) -- true exactly when
     * [eligibilityFailures] is empty. Kept beside the list so a listing can filter on it without reading one.
     */
    const val eligible = "eligible"

    /**
     * The eligibility tests the form fails, in the workflow's declaration order (issue #783): each a
     * [workflowEligibilityFailure] naming the test by id. **Not the explanation text** -- that stays on the
     * definition and is found again by id when shown, so a reworded explanation reads correctly without a
     * recompute, and a stored failure never carries text in someone else's language.
     */
    const val eligibilityFailures = "eligibilityFailures"

    /**
     * The workflow's **own** cfacts (issue #784): what its `cfactCalc` functions concluded from the form's data,
     * plus the configured cfact of each approval task approved in the current engagement (issue #787) -- per
     * workflow, so kept on its entry rather than in the form's set. Stored so a later evaluation (the needsReview
     * listing) can work from state alone, without reading the form.
     */
    const val cfacts = "cfacts"

    /**
     * The facts this workflow gives the form (issues #784, #2088): what its form-fact rules give -- the platform's ([WSC])
     * or the client's own -- and the status its CTA's keyword sets. The **attribution** behind the form's merged set,
     * which is what answers "which workflows need review?". Empty unless the form is engaged with the workflow: only an
     * engaged workflow contributes. Named `singletonCfacts` until #2088.
     */
    const val formFacts = "formFacts"

    /**
     * The workflow's **CTA** task id (issue #785): the earliest task, in list order, that is not both complete and
     * valid -- where the listing's link for an engaged workflow points. Absent when [tasksDone].
     */
    const val ctaTask = "ctaTask"

    /** The [ctaTask]'s general status: complete, valid, and the traits behind each ([workflowCtaStatus]). */
    const val ctaStatus = "ctaStatus"

    /**
     * The [ctaTask]'s current approval step (issue #1702), when it is an approval with steps: the first step not yet
     * given. Its rule for who may give it is the [ctaFilterRule], with any a `ctaFilter` function set, and its `waiting`
     * the [ctaFilterLabel] when no function set one. Absent for any other task, and for an approval given at once.
     */
    const val ctaStep = "ctaStep"

    /** The named type of [ctaStatus]. */
    const val workflowCtaStatus = "WorkflowCtaStatus"

    /**
     * The [ctaTask]'s search keyword ([CTAK], issue #1594): what kind of action the CTA asks for -- the task's own, or
     * [CTAK.review] for an approval task, unless a `ctaFilter` function set one. Absent when it carries none.
     */
    const val ctaKeyword = "ctaKeyword"

    /**
     * Who may act on the [ctaTask] (issues #1594, #1595), as a **rule, not a status**: a cfact expression naming only
     * facts about the person (and `kdr:isOwner`), which a `ctaFilter` function concluded from the form's data, joined
     * with the rule of an approval's current step ([ctaStep], issue #1702). What is stored is the expression, never its
     * result -- the answer differs for each caller, so it is evaluated as each one asks, against their facts
     * (`passesCtaFilterRule`, which gives `kdr:passesCtaFilter`). It narrows the task's `saveWhen` and `approveWhen`,
     * never widens them. Stored so a surface that reads state alone (a listing, the Needs Review popover) can evaluate
     * it without the form's data; anything deciding permission works it out again from the data as it stands, since a
     * stored copy lags the data until the next recompute. Absent when nothing set one.
     */
    const val ctaFilterRule = "ctaFilterRule"

    /**
     * The [ctaFilterRule]'s label (issue #1594): a template saying who the CTA waits on, for a page to give as the reason.
     * Where no function sets one, an approval's own `waiting` (issues #1702, #2017), which may stand without a rule.
     */
    const val ctaFilterLabel = "ctaFilterLabel"

    /**
     * The user the [ctaTask] waits on (issue #1937), by id: whom a `ctaFilterByUser` function found named in the form's
     * data, active and holding [ctaAssigneeLabels] when the state was computed. While that user still qualifies the step
     * waits on them alone, and the [ctaFilterRule] holds [ctaAssigneeFact] for them; once they are disabled, or lose one
     * of those labels, it waits on whoever [ctaFallbackRule] admits, with no write to the form needed. Absent when the
     * step is assigned to nobody.
     */
    const val ctaAssignee = "ctaAssignee"

    /** The client's fact holding for the [ctaAssignee] alone (issue #1937), which the [ctaFilterRule] may name. */
    const val ctaAssigneeFact = "ctaAssigneeFact"

    /**
     * The labels the user field naming the [ctaAssignee] requires (issue #1937), which they must still hold for the step
     * to wait on them. Absent when the field requires none.
     */
    const val ctaAssigneeLabels = "ctaAssigneeLabels"

    /**
     * Who may act on the [ctaTask] once its [ctaAssignee] no longer qualifies (issue #1937): the rule its function would
     * have set with nobody assigned, joined with an approval step's as the [ctaFilterRule] is. Absent with no assignee.
     */
    const val ctaFallbackRule = "ctaFallbackRule"

    /** The [ctaFallbackRule]'s label (issue #1937): who the CTA waits on once its assignee no longer qualifies. */
    const val ctaFallbackLabel = "ctaFallbackLabel"

    /**
     * The client's fact holding for anyone who could be assigned the [ctaTask] (issue #1937): a user holding
     * [ctaPoolLabels], the labels the user field requires as resolved for this form. The [ctaFilterRule] and the
     * [ctaFallbackRule] may name it, so with nobody assigned the step waits on the pool -- every adjuster of the claim's
     * region. Absent for a function with no pool.
     */
    const val ctaPoolFact = "ctaPoolFact"

    /** The labels anyone in the pool holds (issue #1937), for whom the [ctaPoolFact] holds. Absent when there are none. */
    const val ctaPoolLabels = "ctaPoolLabels"

    /**
     * Whether anyone in the pool may take the [ctaTask] while nobody is assigned it, and its assignee give it back (issue
     * #1937): `true` when the function setting the pool lets it (`selfAssign`). Absent otherwise, and with no pool.
     */
    const val ctaPoolTakes = "ctaPoolTakes"

    /**
     * The client's facts the [ctaTask] holds for particular users (issue #1937): a list of `{`[namedFact]`,`
     * [namedUsers]`}`, each the users a field of the form names -- everyone who assessed a claim, held `isAssessor` on
     * its approval, so its rule can say `~isAssessor`. Stored so a listing, which reads state alone, holds them as the
     * gate does. Absent when the task holds none.
     */
    const val ctaNamedFacts = "ctaNamedFacts"

    /** In a [ctaNamedFacts] entry: the client's fact it holds. */
    const val namedFact = "fact"

    /** In a [ctaNamedFacts] entry: the ids of the users it holds the fact for. */
    const val namedUsers = "users"

    /**
     * Every task is complete and valid, so there is no [ctaTask] (issue #785). Explicit rather than read from an
     * absent [ctaTask], which would be ambiguous with "not computed" -- the CTA is computed for engaged workflows
     * only, so a non-engaged entry carries neither.
     */
    const val tasksDone = "tasksDone"

    // --- approvals (issue #787) ---

    /** Generated entry type of the [workflowApproval] trait. */
    const val workflowApprovalEntry = "WorkflowApprovalEntry"

    /**
     * Trait id: one **asserted** entry per approved approval task, keyed by workflow and task (issue #787). Apart
     * from the derived [workflowState] -- an approval is a person's act, which no recompute may compute away.
     */
    const val workflowApproval = "kdr:workflowApproval"

    /** On an approval: the approval task it records; with [WFD.workflowId], the entry's primary key. */
    const val taskId = "taskId"

    /**
     * On an approval (issue #1702): the step of the approval task it records; with [WFD.workflowId] and [taskId], the
     * entry's primary key. An approval without steps has one implicit step whose id is the task's.
     */
    const val stepId = "stepId"

    /** On an approval: when it was approved. */
    const val approvedAt = "approvedAt"

    /** On an approval: the numeric userId of the reviewer who approved it. */
    const val approvedBy = "approvedBy"

    /** The named type of one [eligibilityFailures] element. */
    const val workflowEligibilityFailure = "WorkflowEligibilityFailure"

    /**
     * On a failure: the values captured when the test was evaluated, which its explanation may reference. Empty
     * until ambient capture arrives (the follow-up #783 names); declared now so a stored failure's shape does
     * not change when it does.
     */
    const val captured = "captured"

    // --- the asserted engagement ---

    /** Generated entry type of the [workflowEngagement] trait. */
    const val workflowEngagementEntry = "WorkflowEngagementEntry"

    /** Trait id: one asserted entry per workflow a person has put this form into. */
    const val workflowEngagement = "kdr:workflowEngagement"

    /**
     * Whether the form is currently engaged with the workflow. A field rather than mere entry presence, so
     * disengaging leaves the trail behind ([events]) instead of erasing that it ever happened.
     */
    const val engaged = "engaged"

    /**
     * When the form was last engaged with the workflow, and by whom ([lastEngagedBy]). Kept beside [engaged]
     * rather than only in a trail, so "since when, and who" is answerable without walking history.
     */
    const val lastEngagedAt = "lastEngagedAt"

    /** Numeric userId of whoever last engaged the form with the workflow. */
    const val lastEngagedBy = "lastEngagedBy"

    /**
     * The evolution of this form's relationship with this workflow, oldest first: an append-only trail of what
     * happened and who did it. Deliberately **open** -- the entry takes additional properties and an event's
     * [kind] is not a closed set -- because each slice adds the milestones it records (`approved`, issue #787)
     * and none of them should need this trait redefined to say so.
     */
    const val events = "events"

    /** The named type of one [events] element. Named rather than inlined, the way `SiteAddress` is. */
    const val workflowEventEntry = "WorkflowEventEntry"

    /** On an event: what happened, e.g. [engagedEvent]. Open, so a later slice names its own milestone. */
    const val kind = "kind"

    /** On an event: when it happened. */
    const val at = "at"

    /** On an event: the numeric userId of whoever did it, when a person did. */
    const val by = "by"

    /** On an event: free text a producer wanted to record beside the milestone. */
    const val note = "note"

    // --- the event kinds written today; a later slice adds its own ---

    /** [kind] of the event recording that a form was put into the workflow. */
    const val engagedEvent = "engaged"

    /** [kind] of the event recording that a form was taken back out of the workflow. */
    const val disengagedEvent = "disengaged"

    /** [kind] of the event recording an approval (issue #787); its [note] is its `approvalKey`: the task, and the step (#1702). */
    const val approvedEvent = "approved"

    /**
     * An event kind (issue #857): a write overrode one of the workflow's trait locks. Its [note] names the traits and
     * the reason the writer gave -- the record an override leaves, since it is never silent.
     */
    const val lockOverriddenEvent = "lockOverridden"

    /**
     * An event kind (issue #1787): an administrator reversed the approval its [note] names -- its `approvalKey`, the
     * task and the step -- giving [reason]. One is written for each approval a reversal takes away: the one chosen
     * ([reversedFrom]) and every later step and approval of the workflow that went with it, since the approval record
     * itself is removed and the trail is what remembers it.
     */
    const val approvalReversedEvent = "approvalReversed"

    /**
     * An event kind (issue #1937): a person in a step's pool took it, naming themselves in the user field that assigns
     * it. Its [note] is the task's id; [by] is who took it.
     */
    const val stepTakenEvent = "stepTaken"

    /**
     * An event kind (issue #1937): the person a step was assigned to gave it back to its pool. Its [note] is the task's
     * id; [by] is who gave it back.
     */
    const val stepReleasedEvent = "stepReleased"

    /** On an [approvalReversedEvent]: why the administrator reversed it, in their words. */
    const val reason = "reason"

    /**
     * On an [approvalReversedEvent]: the `approvalKey` the administrator chose to reverse -- the event's own [note] for
     * that one, an earlier one for a later approval reversed along with it. For one an edit reversed, the earliest
     * approval the edit reversed.
     */
    const val reversedFrom = "reversedFrom"

    /**
     * On an [approvalReversedEvent] an edit made (issue #2054), in place of a [reason]: the ids of the traits the edit
     * changed that the approval it reversed ([reversedFrom]) shows. [by] is whoever saved the edit.
     */
    const val editedTraits = "editedTraits"

    /**
     * On the event of an act that took an approval away (issue #2067): the ids of the traits it removed from the form,
     * which the approval lists (`removesTraits`) and the form held. On an [approvalReversedEvent], the traits of the
     * approval its [note] names, on the first of its steps reversed; on a [disengagedEvent], and on the [engagedEvent] of a
     * form engaged anew while engaged, those of every approval that ended with it. Absent when none was.
     */
    const val removedTraits = "removedTraits"
}

/**
 * The **framework singleton cfacts** about a form (issue #784): a hardwired list, because each carries code behavior --
 * a status chip, a listing, a search. Most a workflow maps its own cfacts onto ([declarable], `WfDef.formFacts`); a
 * fact of the client's own that a workflow gives the form (issue #2088) is no status, and no chip, listing, or search
 * reads it. A **status** one is set by a search keyword instead ([CtaKeyword.statusCfact], issue #1596): [needsReview] is
 * set while an engaged workflow's call to action carries `review`, and no workflow declares it.
 *
 * Emitted by an **engaged** workflow, merged into the form's single `cfacts` state set, and attributed on the
 * workflow's own state entry ([WFS.formFacts]). In `base:kernel` so the frontend names them identically.
 */
@Suppress("ConstPropertyName")
object WSC {
    /**
     * Some workflow the form is engaged with is waiting on a review: its call to action carries the `review` keyword
     * ([CTAK.review], issue #1596). Drives the `Needs Review` chip (#789). Set by the keyword, never by a workflow's rule.
     */
    const val needsReview = "kdr:needsReview"

    /** Some workflow the form is engaged with has finished. Drives the `Finished` chip (#789). */
    const val finished = "kdr:finished"

    /**
     * The form is kept to its owner (issue #1433): an editor (#1432) may change it only as its owner or as a reviewer of
     * an engaged workflow's current task. Administrators are unaffected, and an ordinary user reaches only their own
     * forms anyway. Enforced by `OwnerOnlyGuard` on the write, and shown as [WVF.keptToOwner] on the locks answer and the
     * workflow view.
     */
    const val ownerOnly = "kdr:ownerOnly"

    /** The friendly group these present under in the cfact catalog. */
    const val group = "Workflow"

    /** The whole list. */
    val all: Set<String> = setOf(needsReview, finished, ownerOnly)

    /** What a workflow's rule may emit (`WfDef.formFacts`): all but the status cfacts the keywords set ([CTAK.statusCfacts]). */
    val declarable: Set<String> = all - CTAK.statusCfacts
}

/**
 * The fields of what stands behind a form's Needs Review / Finished chip (issue #789) -- the answer of
 * `GEP.formDocSingletonWorkflows`: one entry per engaged workflow emitting the chip's singleton cfact.
 */
@Suppress("ConstPropertyName")
object SWF {
    /** The engaged workflows emitting the cfact, in the form's state order. */
    const val workflows = "workflows"

    /**
     * On a workflow: what its current task asks of the caller, in words -- the CTA task's display resolved for this
     * caller from stored state (an approval task's button text for a reviewer, "wait for a reviewer" for anyone
     * else), falling back to the task's label. Absent when the workflow has no current task.
     */
    const val actionText = "actionText"

    /**
     * On a step waiting on the caller (issue #1662): `true` when the step is a workflow's Start -- the first task of one
     * that highlights it, on a form eligible for it and not yet in it -- so taking it engages the form first. Absent
     * on the current task of an engaged workflow.
     */
    const val startsWorkflow = "startsWorkflow"

    /**
     * On a step waiting on the caller (issue #1937): `true` when the step is assigned to them -- the user field of a
     * `ctaFilterByUser` function names them -- rather than waiting on them as one of many. Absent otherwise.
     */
    const val assignedToYou = "assignedToYou"

    /**
     * On a step waiting on the caller (issue #1937): `true` when they may take it as one of its pool, nobody having taken
     * it -- its pool may take it ([WFS.ctaPoolTakes]), and they are in it -- a different ask from a step assigned to them,
     * though both are theirs to do. Absent otherwise.
     */
    const val unassigned = "unassigned"

    /** On a workflow: whether the caller is a reviewer of its current task (`WFC.reviewer` from its functions). */
    const val isReviewer = "isReviewer"
}
