package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.context.KdrCxtBase
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.naming.OWNR
import com.dynamicruntime.common.naming.OwnedNameKind
import com.dynamicruntime.common.naming.isOwnedName
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.SchTypeBuilder
import com.dynamicruntime.common.schema.coerceAndValidate
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.schema.schemaDefs
import com.dynamicruntime.common.uiblock.UIB
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.isVariableName
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * The field names of a workflow definition's JSON, and the names of the schema types that describe it
 * (issue #533). Each name matches its value.
 *
 * A definition is **data first**: it is authored as a JSON map -- by the `workflow(...)` builder in source, or
 * arriving as a row, a form, or a generated blob -- validated against [WfDefSchema], and only then read into
 * the Kotlin model. That is what lets every author travel one path, and it is why the string-encoded forms
 * (`"required": "true"`, `"order": "name,expenseReport"`) are accepted: the schema layer's coercion turns them
 * into the boolean and the list, exactly as it does for every other kd2 type.
 */
@Suppress("ConstPropertyName")
object WFD {
    /** The namespace the definition schema's types live in. */
    const val namespace = "kdr.wfdef"

    const val defType = "WfDef"
    const val taskType = "WfTask"
    const val traitRefType = "WfTraitRef"
    const val saveType = "WfSave"
    const val layoutType = "WfLayout"
    const val eligibilityType = "WfEligibility"
    const val formFactType = "WfFormFact"
    const val approvalType = "WfApproval"
    const val lockType = "WfLock"

    const val workflowId = "workflowId"
    const val entry = "entry"
    const val tasks = "tasks"

    /** The workflow function usages a def (global events) or a task (task events) declares (issue #677). */
    const val functions = "functions"

    /** The discriminator on a function usage: which function kind it is (like `traitId` for an entry). */
    const val fn = "fn"

    /** A function usage's run order within its scope's list (issue #677). */
    const val priority = "priority"

    const val id = "id"
    const val label = "label"

    /**
     * On a normal workflow's definition (issue #1662): whether its **Start** is highlighted -- the caller's turn -- for
     * whoever could act on its first task, while a form is eligible for it and not yet in it. The first task is then the
     * workflow's implicit call to action. It routes and never gates: eligibility alone says who may engage.
     */
    const val highlightStart = "highlightStart"

    /**
     * On a normal workflow's definition (issue #1905): the form types (ftypes) it is for, by id. A form of another ftype,
     * or of none, does not have the workflow at all -- not shown, not offered, and nothing of it counted -- which is not
     * eligibility, whose failures are shown with their reasons. Absent, it is for every form; empty, for none.
     */
    const val ftypes = "ftypes"
    const val traits = "traits"

    /**
     * On a task of a creation or core details workflow (issue #1903): whether it also collects the traits of its form's
     * type, after those it lists. See [forFtype].
     */
    const val ftypeTraits = "ftypeTraits"
    const val saves = "saves"
    const val layout = "layout"

    const val traitId = "traitId"
    const val required = "required"

    /**
     * On a task's or a form type's trait entry (issue #2071): whether the trait is shown only once the form has a value for
     * it, read-only. For a trait another workflow collects first; see [WfTraitRef.onlyWithValue].
     */
    const val onlyWithValue = "onlyWithValue"

    const val kind = "kind"

    const val order = "order"
    const val edit = "edit"

    /**
     * A normal workflow's ordered eligibility tests (issue #783): each an [id], a cfact [test] the form must
     * meet, and the [explanation] shown when it does not.
     */
    const val eligibility = "eligibility"

    /** On an eligibility entry: the cfact expression the form's cfacts must match. */
    const val test = "test"

    /** On an eligibility entry: why the form is not eligible when [test] fails -- a template, like a label. */
    const val explanation = "explanation"

    /**
     * A normal workflow's form-fact rules (issues #784, #2088): each gives the form a fact ([cfact]) -- one of the
     * platform's [WSC.declarable], or one the client declares about a form -- while its [kWhen] expression matches the
     * workflow's current cfacts. Named `singletons` until #2088.
     */
    const val formFacts = "formFacts"

    /** On a form-fact rule: the fact it gives the form. */
    const val cfact = "cfact"

    /** On a form-fact rule: the cfact expression over the workflow's current cfacts that gives it. */
    const val kWhen = "when"

    /**
     * On a task: makes it an **approval task** (issue #787) -- a button a reviewer presses rather than traits a
     * person fills in. Holds the [cfact] an approval emits, the [prompt] and [button] copy, and any words of its own
     * around them ([label], [waiting], [confirm], [confirmNote], [unsaved], [failed]).
     */
    const val approval = "approval"

    /** On an approval: the text shown above the button -- a template, evaluated in two passes like a label. */
    const val prompt = "prompt"

    /** On an approval: the button's own text -- a template, like a label. */
    const val button = "button"

    /**
     * On an approval or one of its [steps] (issue #2017): what the confirmation asks before it is given -- a template,
     * like a label, as the three after it are. Absent, "Approve this form?". With [waiting] and [label], these let an
     * approval that is something else, such as committing a decision, say so everywhere it is shown.
     */
    const val confirm = "confirm"

    /** On an approval or a step: the line under [confirm]. Absent, the page says who can reverse an approval. */
    const val confirmNote = "confirmNote"

    /** On an approval or a step: what is shown while unsaved edits keep it from being given. */
    const val unsaved = "unsaved"

    /** On an approval or a step: what leads the reason when giving it fails. */
    const val failed = "failed"

    /**
     * On an approval (issue #1595): who may approve it -- a cfact expression over the facts a task's `saveWhen` sees,
     * [RCF.isOwner] among them. Absent means [WfApproval.defaultApproveWhen]: a reviewer who does not own the form.
     */
    const val approveWhen = "approveWhen"

    /**
     * On an approval (issue #1695): the tasks whose traits the approval shows, read-only, above its prompt, so the
     * reviewer approves what is in front of them. Absent means the nearest earlier task that collects traits
     * ([WfDef.approvalShows]); empty shows none.
     */
    const val showTasks = "showTasks"

    /**
     * On an approval (issue #1875): the traits the approval shows, read-only, above its prompt, by id -- in place of
     * [showTasks] and the default, never beside them. Each is drawn from the form's entry for it, whichever workflow
     * collected it, so a review can show the answers of the form it approves. An approval names these or [showTasks],
     * not both.
     */
    const val showTraits = "showTraits"

    /**
     * On an approval (issue #2054): true to have an edit of what it shows reverse it -- a save that changes a trait the
     * approval shows ([WfDef.approvalShownTraits]) takes it away, with every later step and approval, as an
     * administrator's reversal does, so an approval never stands for data its reviewer did not see. Absent (false), an
     * approval stands whatever is edited after it.
     */
    const val reverseOnEdit = "reverseOnEdit"

    /**
     * On an approval (issue #2067): the traits, by id, removed from the form when an act on it takes the approval away --
     * an administrator's reversal, an edit that reverses it ([reverseOnEdit]), or a withdrawal of the form from the
     * workflow. For data that means something only while the approval stands, such as a release. Only an approval that
     * was given as a whole removes them. Absent, the form's data is left as it is. Not a form's type, a trait whose field
     * a counter fills, one creation or core details requires, or one whose edit would reverse the approval removing it.
     */
    const val removesTraits = "removesTraits"

    /**
     * On an approval (issue #1702): its **ordered steps**, each given by a person in turn -- a step's [id], [label],
     * [prompt], [button], [approveWhen], [waiting], the words around them ([confirm] and the rest), and optional [cfact].
     * Absent, the approval is one implicit step made of its own.
     */
    const val steps = "steps"

    /** On an approval or a step (issues #1702, #2017): who it waits on, for whoever cannot give it -- a template, like a label. */
    const val waiting = "waiting"

    /** The named type of one of an approval's [steps]. */
    const val approvalStepType = "WfApprovalStep"

    /**
     * On a task: how it is shown (issue #788) -- one display branch ([WDSP]), or, usually, a UiBlock **selector**
     * (`select`) choosing among several by the caller's task facts. What turns an approval task into "approved by
     * ...", "waiting on earlier work", the approve button, or "wait for a reviewer", as the case may be.
     */
    const val display = "display"

    /**
     * A normal workflow's three nested, optional time windows (issue #790), outermost first: outside its
     * [lifetime] the workflow is as good as not configured; outside [relevancy] nothing is calculated for it;
     * outside [engagement] no form may newly engage. See [WfWindows]. **Keys of a workflow's parameters, never of
     * its definition** (issue #1356): a workflow's windows are set per client on the client's page ([WfParams]).
     */
    const val lifetime = "lifetime"
    const val relevancy = "relevancy"
    const val engagement = "engagement"

    /** On a time window: its first instant, inclusive. */
    const val start = "start"

    /** On a time window: the instant it closes, exclusive. */
    const val end = "end"

    /**
     * On a normal workflow's task (issue #856): who may save it -- a cfact expression over the same facts the task's
     * display chooses on (the request's, the task's own, and the viewer's from its `viewerCfacts` functions).
     * Enforced by the save endpoint; absent means anyone who can see the form.
     */
    const val saveWhen = "saveWhen"

    /**
     * On a normal workflow's task (issue #2053): when its work is finished -- a script expression over the data of the
     * task's own traits (`finished`), which has to come out `true` exactly. Until it does, the task is not complete even
     * with every trait there, so it stays the call to action and can be saved again as a draft; a later save that makes it
     * false opens the task again. Absent means the traits being there is enough.
     */
    const val doneWhen = "doneWhen"

    /**
     * On a normal workflow's task (issue #1594): the **search keyword** ([CTAK]) its call to action carries while it
     * is the workflow's CTA -- what kind of action it asks for. An approval task carries [CTAK.review] without saying
     * so. A task-level `ctaFilter` function may set one instead, from the form's data.
     */
    const val keyword = "keyword"

    /**
     * A normal workflow's trait locks (issue #857): each a [traitId] the form's data may not change -- by any path --
     * while the form is engaged with the workflow and the lock's [kWhen] condition holds, except by whoever may save
     * its [writableVia] task (issue #856's rule), or by a write that overrides it where [overrideWhen] allows.
     */
    const val locks = "locks"

    /** On a lock: the task, in the same workflow and collecting the locked trait, whose savers the lock exempts. */
    const val writableVia = "writableVia"

    /** On a lock: who may override it -- a cfact expression over the writer's request facts; absent means nobody. */
    const val overrideWhen = "overrideWhen"

    /**
     * A workflow's **alterations of types** (issue #984): qualified type name to an alteration body, in the shape a
     * client's alteration of a type takes -- applied over the client's view of the type, one scope down, for this
     * workflow's pages only. A form's data is not the workflow's (one entry per trait, shared by every workflow on
     * the form), so a workflow may only vary presentation, and for now only a type's field layout: each body holds a
     * `g-layout` and nothing else.
     */
    const val types = "types"

    /**
     * For [types]: each altered layout entry's **basis** -- the inherited entry it replaced when it was made, by type
     * name and field -- so a page can say when the shared copy has changed since the workflow overrode it.
     */
    const val typeBasis = "typeBasis"

    /**
     * The global workflow a client's workflow is made from (issue #1120): its rooted id. A definition naming one is
     * stored as an **overlay** of that template -- only what the client changed -- and expanded over the template's
     * current definition when it is read ([expandWorkflowTemplate]), so the workflow keeps up with its template.
     */
    const val fromTemplate = "fromTemplate"

    /**
     * On a task of a workflow made from a template: how the overlay's parts merge, where it may choose (issue #1120)
     * -- `{"traits": "merge"}` to name only the traits it changes; by default it restates the task's traits.
     */
    const val merge = "merge"

    /** Separates a bundle id from a workflow id in a [WfRef]'s text form. */
    const val refSep = '#'
}

/**
 * The field names of the **resolved** workflow view a `/gedra/<client>/workflow/view` call returns (issue
 * #534) -- the shape the creation page renders. It reuses [WFD]'s names where the meaning is the same
 * (`workflowId`, `entry`, `tasks`, `id`, `label`, `traits`, `traitId`, `required`, `saves`, `kind`, `layout`,
 * `order`, `edit`), and adds only what resolution produces: whether a workflow was found, the workflow's
 * stored [WfRef], each trait's data `$ref` ([schemaRef]) into the `$defs` the view **carries** (a closure of
 * just the types it references), whether the task list shows, and the target
 * facts assembled about each task.
 */
@Suppress("ConstPropertyName")
object WVF {
    /** Whether the call resolved a workflow at all -- false when the client has no such (or no creation) one. */
    const val found = "found"

    /**
     * A line of Markdown help the page shows under the workflow's title (issue #1221), absent when there is none. It is
     * copy, not part of the workflow's definition: the backend file [helpFile] under the client's id as the namespace
     * and the workflow's id as the key -- so a component, a client's configuration, or a deployment flavor can explain
     * a workflow without changing it.
     */
    const val help = "help"

    /** The backend fragment file a workflow's [help] is read from: namespace the client, key the workflow. */
    const val helpFile = "workflowHelp"

    /**
     * A normal workflow's [WfPhase] at the moment of the view (issue #790), by name -- so a page can draw a frozen
     * workflow (`lifetimeOnly`) read-only and offer engaging only when `engageable`. Absent for creation and core
     * details workflow.
     */
    const val phase = "phase"

    /**
     * For a normal workflow viewed against a form (issue #791): whether the form is engaged with it -- so the page
     * offers to engage an eligible form, and draws the tasks as work under way once it is. Absent otherwise.
     */
    const val engaged = "engaged"

    /**
     * On each task of a normal workflow's view (issue #856): whether this caller is one who may save it, by the task's
     * rule for who may ([WFD.saveWhen]) and, on the call to action, its filter (issue #1595) -- the rules the save endpoint
     * enforces. It is **only about who** (issue #2205), so that a page can tell somebody a step is not theirs before the
     * workflow has started: the save endpoint also requires the form to be [engaged] and the workflow to be calculated
     * ([phase]), which a caller offering Save checks beside this. [canApprove], [canTake], and [canRelease] do cover that.
     */
    const val canSave = "canSave"

    /**
     * On the task that is a normal workflow's call to action (issue #1595): who it is waiting on, when the CTA's filter
     * is what keeps this caller from acting -- the filter's label, resolved. Absent when the caller passes it, or the
     * task has none: then [canSave] and the reviewer fact say all there is. Like [canSave], it is about who the step is
     * for, and is given before the form is [engaged] too.
     */
    const val waitingOn = "waitingOn"

    /**
     * On each approval task of a normal workflow's view (issue #1595): whether this caller may approve it now -- the form
     * is [engaged], the workflow is being calculated, and the caller passes its approval's rule ([WFD.approveWhen]) and,
     * on the call to action, its filter. The rules the approve endpoint enforces, so the page offers the button only
     * where it works.
     */
    const val canApprove = "canApprove"

    /**
     * On the task that is a normal workflow's call to action, when a `ctaFilterByUser` function lets its pool take it
     * (issue #1937): whether this caller may take it now -- the workflow is under way on the form, they are in its pool,
     * and nobody who still qualifies is assigned it -- the rule the take endpoint enforces, so the page offers the button
     * only where it works.
     */
    const val canTake = "canTake"

    /**
     * On the same task (issue #1937): whether this caller may give it back to its pool now -- the workflow is under way
     * on the form, and it is assigned to them -- the rule the release endpoint enforces.
     */
    const val canRelease = "canRelease"

    /**
     * On each given step of an approval task's [approval] in a normal workflow's view (issue #1787): whether this caller
     * may reverse it -- the caller administers the form's client, and the workflow is being calculated -- the rule the
     * reverse endpoint enforces, so the page offers the control only where it works.
     */
    const val canReverse = "canReverse"

    /**
     * On each step of an approval task's [approval] that is not given now (issue #1787): the step's latest reversal in
     * the current engagement -- when, by whom (as [approvedByName] names a reviewer), why, and, for one reversed along
     * with an earlier approval, that approval's name (the `approvalName` function's).
     */
    const val reversedAt = "reversedAt"
    const val reversedByName = "reversedByName"
    const val reversedReason = "reversedReason"
    const val reversedWith = "reversedWith"

    /**
     * On a step [reversedAt] by an edit rather than an administrator (issue #2054): the names of the traits the edit
     * changed, as the pages head them, in place of [reversedReason]; [reversedByName] is whoever saved it.
     */
    const val reversedEdited = "reversedEdited"

    /**
     * On a view resolved against a form, and the locks endpoint's answer (issue #857): the traits locked for this
     * caller, each with its `traitId`, the `workflowId` and `label` of the workflow locking it, and [canOverride] --
     * so the page draws them read-only and offers an override only to whoever may make one.
     *
     * With them, the traits whose write rule (`GedraTrait.writeWhen`, issue #2065) does not hold on the form: each has a
     * [writeMessage] in place of a workflow, and nobody may override it. Every such trait of the client's forms is listed,
     * whether the form has it yet or not. A creation view has no list: it leaves such a trait out of its tasks.
     */
    const val lockedTraits = "lockedTraits"
    const val canOverride = "canOverride"

    /** On a [lockedTraits] entry for a trait's write rule (issue #2065): what a person is told, resolved. */
    const val writeMessage = "writeMessage"

    /**
     * On a view resolved against a form, and the locks endpoint's answer (issue #2054): the approvals given now that a
     * save changing a trait would reverse ([WFD.reverseOnEdit]), and the later approvals of their workflows that go with
     * them, one entry per trait and approval -- its `traitId` and [traitName], the `workflowId` and `label` of the
     * approval's workflow, and the [approvalName] (its own label, or its task's) -- so the page can say so where the
     * trait is edited. Absent when an edit reverses nothing. Every workflow the form is engaged with, as [lockedTraits]
     * lists them, since an edit on one page may reverse another workflow's approval.
     */
    const val editReverses = "editReverses"
    const val approvalName = "approvalName"

    /**
     * The names, as the pages head them, of the traits the form holds that would be removed (issue #2067,
     * [WFD.removesTraits]): on an [editReverses] entry, those its approval removes; on a step with [canReverse], all that
     * reversing the step removes. Absent for none.
     */
    const val removes = "removes"

    /**
     * On a step with [canReverse] (issue #2067): the approvals reversing it would reverse beyond the later ones of its
     * workflow, each shown a trait that is removed and reversed by a change to it ([WFD.reverseOnEdit]) -- its
     * [approvalName] and its workflow's `label`. Absent for none.
     */
    const val alsoReverses = "alsoReverses"

    /**
     * On a view resolved against a form, and the locks endpoint's answer (issue #1433): true when the whole form is
     * read-only for this caller -- kept to its owner (`kdr:ownerOnly`), and the caller an editor who is neither its
     * owner nor a reviewer of its current work. Absent (false) otherwise. A view that says so offers no Save.
     */
    const val keptToOwner = "keptToOwner"

    /**
     * On a task that collects its form's ftype's traits and draws the ftype too, where the ftype may still be chosen
     * (issue #1904): what the task draws for each ftype the caller may choose, each its `ftypeId` (absent for no ftype)
     * and its `traits` as the task's are -- so the page redraws as the ftype is chosen, with no request.
     */
    const val byFtype = "byFtype"

    /**
     * On an entry of [byFtype] (issue #1904): true when choosing that ftype settles the form's ftype once it is saved --
     * one that may not be left -- so the page says so as it is chosen. Absent otherwise. Each entry also has the ftype's
     * `label`.
     */
    const val settles = "settles"

    /**
     * On a view resolved against a form (issue #1904): the traits drawn read-only because their value is settled -- the
     * form's ftype, when it may not be left. Absent when there are none. Not sent by a save.
     */
    const val fixedTraits = "fixedTraits"

    /** On a locked trait (issue #857): its name as the pages head it -- its title, else its id humanized. */
    const val traitName = "traitName"

    /**
     * For a normal workflow viewed against a form it is not engaged with (issue #791): whether the form passes its
     * eligibility tests -- so the page offers Engage only when engaging can succeed -- and, when it does not, the
     * [ineligibleReasons], resolved.
     */
    const val eligible = "eligible"
    const val ineligibleReasons = "ineligibleReasons"

    /** The workflow's stored reference, as [WfRef] text -- what a created gedra records under `creationWorkflowId`. */
    const val ref = "ref"

    /**
     * Beside a trait: the JSON-Schema `$ref` into this client's schema for the trait's **data** -- what a
     * field edits. Named apart from [ref] on purpose: the two are both strings and unrelated (a workflow
     * reference against a schema pointer), and one word for both is the collision [ref] would invite.
     */
    const val schemaRef = "schemaRef"

    /** On the view's top level: whether a page shows the task list (more than one task); see [WfDef.showTaskList]. */
    const val showTaskList = "showTaskList"

    /** Beside a trait ref: the target facts assembled about the task (`kdr:taskComplete`, `kdr:taskAvailable`). */
    const val facts = "facts"

    /**
     * On a task: the form's **current entries** for that task's traits, present only when the view resolved
     * against an existing gedra (a core details edit, issue #658) -- what seeds each field with its stored value. A
     * creation view carries none, since there is no form yet. Each is a stored `{traitId, data, ...}` entry.
     */
    const val entries = "entries"

    /**
     * On the view's top level: the caller's **frontend-delivered cfacts** (issue #569), `name -> present` over
     * the whole `toFrontend` vocabulary -- what the page evaluates a trait property's `g-visibleWhen` against, so
     * an admin-only field is hidden from an ordinary caller in a creation workflow exactly as it is on the
     * endpoint form. The same wire name and shape as the endpoint catalog's `cfacts` (`EI.cfacts`), so the
     * frontend gate reads either surface identically.
     */
    const val cfacts = "cfacts"

    /**
     * On the view's top level: the **per-type field layouts** (issue #585), `{ typeName -> g-layout block }` over
     * exactly the types the view's `$defs` closure carries -- the third parallel closure beside the schema and
     * the cfacts, joined to a trait's data type by name on the frontend. The task layout (`WfLayout`) is a
     * different thing, and is not sent: its order is applied to each task's traits before the view is built. The
     * same wire name and shape as the endpoint catalog's `fieldLayouts` (`EI.fieldLayouts`), so a page reads
     * either surface identically.
     */
    const val fieldLayouts = "fieldLayouts"

    /**
     * On an approval (issue #1875): the traits its [WFD.showTraits] names, each a trait ref as a task's are
     * (`traitId`, `schemaRef`), resolved against the view's `$defs`. Beside them, [entries] holds the form's entries
     * for those traits, whichever workflow collected them. And on any approval that alters the layouts of what it
     * shows ([WFD.types]), [fieldLayouts] holds its own layouts for those types, in place of the view's.
     */
    const val shownTraits = "shownTraits"

    /**
     * On a task: its **status** for the task rail (issue #700) -- `complete` / `valid` / `missingTraits` /
     * `invalidTraits` under the core details workflow's own words (`CDF`), plus [problems]. Computed by the resolver
     * from the task's entries and the client's entry union with the same presence and content rules the core details
     * workflow's stored state uses, so the rail and the forms list's status column cannot disagree.
     */
    const val status = "status"

    /**
     * Under [status]: the content failures of the task's present entries, for the rail's invalid-task tooltip.
     * Each is the kernel's one failure wire shape (`SchFailure.toWireMap()`: path, code, message, and the schema
     * author's `userMessage` when the field declares one) plus the `traitId` it belongs to -- so whatever reads a
     * reported failure reads these too, and a tooltip can later point at the field. Empty when the task's data
     * passes its schema.
     */
    const val problems = "problems"

    /**
     * On the view's top level: the id of the **earliest task still needing action** (issue #700) -- the first,
     * in task order, whose [status] is incomplete or invalid; absent when every task is complete and valid. The
     * task rail opens on it when the URL names no task, so a status-chip link lands on the work.
     */
    const val focusTask = "focusTask"

    /**
     * On an **approval task**'s view (issue #787): its approval, resolved for the page -- the [WFD.cfact], the
     * backend-passed [WFD.prompt] and [WFD.button] copy, the current step's own words where it has them ([WFD.waiting],
     * [WFD.confirm], [WFD.confirmNote], [WFD.unsaved], and [WFD.failed], issue #2017), the tasks whose traits it shows
     * ([WFD.showTasks], resolved by `WfDef.approvalShows`, issue #1695), whether it is [approved], and when so `approvedAt` and the
     * approver's [approvedByName] -- the name another person sees them called (issue #1430): their profile's name, else
     * their public name, which is their email while they have chosen no username, and which a member of a client that
     * hides addresses is not sent (issue #1937). Not their user id: the view reaches the form's owner, who could not
     * read the reviewer's user row.
     */
    const val approval = "approval"

    /** Under [approval]: whether the task has been approved -- every one of its steps given (issue #1702). */
    const val approved = "approved"

    /**
     * Under [approval] (issue #1702): its steps in order, each with its `id`, `label`, whether it is [approved], and when
     * so `approvedAt` and [approvedByName]. An approval without steps lists its one implicit step, whose `id` is the
     * task's. What the page draws as the record of the approvals given, and a display template reads as `steps`.
     */
    const val steps = "steps"

    /**
     * Under [approval] (issue #1702): the id of the step to give next -- the first not given -- with its `prompt`,
     * `button`, and `waiting` resolved at the approval's top level. Absent once every step is given.
     */
    const val currentStep = "currentStep"

    /**
     * Under [approval]: the approver's name, for "approved by ..." -- their profile's name, else their email, which only a
     * reader who may see addresses in the client is sent (issue #1937); absent for anyone else when that is all there
     * is. A task's display text may still decide whether to show an email (`contains(approvedByName, "@")`).
     */
    const val approvedByName = "approvedByName"
}

/**
 * The field names of a **workflow-save result** (issue #535) -- the shape `/gedra/<client>/workflow/save`
 * returns, either way. A save is not all-or-nothing at the HTTP level: an incomplete one is a **result**
 * ([saved] false, [unmetTraits] naming what is missing), not an error, the soft-validation shape
 * `docs/design/gedra/entry.md` draws ("Changing a gedra: the patch"). A satisfied create carries the created gedra
 * under [item], the shape `formDoc/create` returns; a satisfied edit carries only the form's `gedraId` (issue #827)
 * -- it signals that the form's state may have moved, as a patch does, and the page re-reads the workflow view rather
 * than rendering from the save.
 */
@Suppress("ConstPropertyName")
object WSF {
    /** Whether the save happened. False means a required trait was missing; see [unmetTraits]. */
    const val saved = "saved"

    /** When not [saved]: the required trait ids no entry satisfied, in the order the task declares them. */
    const val unmetTraits = "unmetTraits"

    /** When [saved] by a create: the created gedra, as `formDoc/create` returns it. */
    const val item = "item"
}

/**
 * The cfact names reported about the task being rendered -- **target facts**, passed to the registry's
 * `assemble` rather than computed from the request (issue #533). Each is declared because something produces
 * it: `complete` and `isCta` by the status engine ([WfTaskFacts], [WFC.isCta] since #785), `reviewer` by a
 * `viewerCfacts` function such as `userHasLabel` (#786), and `available` as a placeholder that is always present
 * until availability rules exist. Eligibility and validity are not declared as task facts -- the cfact registry
 * is additive, so a name costs nothing once something produces it, while a declared name nothing produces
 * reads as a capability the deployment does not have.
 *
 * Every value is under core's root, `kdr` (issue #952): these are declared globally, and a global name is rooted
 * while a client's is bare, so the plain words (`reviewer`, `current`) stay free for clients by construction. The
 * root retired the `wf` prefix that once did the same job by convention.
 */
@Suppress("ConstPropertyName")
object WFC {
    /** The task's required traits are all present, and its data says it is finished where it declares [WFD.doneWhen]. */
    const val taskComplete = "kdr:taskComplete"

    /** The task may be worked on now. **Always present today** -- availability rules are a later step. */
    const val taskAvailable = "kdr:taskAvailable"

    /**
     * The task is the workflow's **CTA** (call to action, issue #785): the earliest task in the list that is not
     * both complete and valid -- where a person's next piece of work is. What a layout tests to draw a task as
     * current, or a later one as waiting on it.
     */
    const val isCta = "kdr:isCta"

    /**
     * The person viewing the task may review it (issue #786): the framework's name for the approval authority a
     * `viewerCfacts` function concludes -- typically `userHasLabel` over a `reviewer` *label*. **Hardwired**, since
     * the approve endpoint (#787) asks for exactly this cfact -- as the needsReview listing will -- though a workflow
     * may still emit other cfacts of its own choosing.
     * Rooted like its neighbors, so a client remains free to declare a cfact called plain `reviewer`.
     */
    const val reviewer = "kdr:reviewer"

    /**
     * The caller passes the task's **CTA filter rule** (issue #1595): present on every task except the workflow's CTA
     * when its rule (`WFS.ctaFilterRule`) names someone other than this caller. The rule's evaluation for one caller,
     * given a name of its own so that nothing has to reshape another fact to carry it: [reviewer] means only what the
     * task's functions say, and a save, an approval, the owner-only rule, and a display branch each test this fact
     * where the filter is meant to narrow them. Never stored, since it is about the caller.
     */
    const val passesCtaFilter = "kdr:passesCtaFilter"
}

/**
 * The facts about the **caller's relation to a form** (issue #1595): a third kind beside the request's facts and the
 * person's, worked out on read from the form's row and the caller, never stored, and needing none of the form's data
 * or state -- so a listing can work them out for every row it already holds. Declared with the platform's facts, and
 * named only where a form's row is in hand for the caller: a task's `saveWhen` and `display`, a CTA filter, and an
 * approval's `approveWhen`. Eligibility, form-fact rules, and locks are about the form whoever looks, so a test there
 * naming one is refused.
 */
@Suppress("ConstPropertyName")
object RCF {
    /**
     * The caller owns the form: is its owning user, or, in production, another user of the same person (so a person's
     * second account is not a second person). On a test instance only the owning user, so one tester's personas can
     * play owner and reviewer.
     */
    const val isOwner = "kdr:isOwner"

    /** Every fact about the caller's relation to a form. */
    val all: Set<String> = setOf(isOwner)
}

/**
 * How a workflow is entered. A closed set, so an enum. [creation] (issue #533), [coreDetails] (issue #656) and
 * [normal] (issue #794) are all built.
 */
@Suppress("EnumEntryName")
enum class WfEntry(
    /** The kind in words, for a message: "core details", where the name is `coreDetails` (issue #1571). */
    val words: String,
) {
    /** Runs when a form document is created: one task, one save, and the save creates the document. */
    creation("creation"),

    /**
     * An owner revisits a form's **core details** -- what every form carries, not all of its data -- outside any one
     * workflow: the second face of the create/edit paradigm (issue #656, named in issue #1571). One to three tasks
     * (`WfDef.coreDetailsMaxTasks`), saves of kind [WfSaveKind.edit], and at most one per scope.
     */
    coreDetails("core details"),

    /**
     * Chosen by the user from the workflows a form is eligible for (issue #794). Many per form, unlike the
     * one-per-form [creation] and [coreDetails]: a form carries per-workflow state for each one it is evaluated
     * against. Multi-stage, so no task ceiling, and its saves are [WfSaveKind.edit] since the form already
     * exists. A task may offer no save at all -- an approval task advances through its own endpoint.
     */
    normal("normal"),
    ;

    companion object {
        /**
         * The kinds a scope has exactly one of: how a form is created, and how its core details are kept, each have one answer
         * per client. Shared by the workflow registry, which shadows by kind, and a template's clone (issue #945),
         * which leaves out the template's workflow of a kind the client declares.
         */
        val singletons: Set<WfEntry> = setOf(creation, coreDetails)
    }
}

/**
 * What a save does. [create] makes a new form (a creation workflow); [edit] updates an existing one (a core details workflow
 * workflow, issue #656). The seam later saves -- submit, approve, export -- land on.
 */
@Suppress("EnumEntryName")
enum class WfSaveKind {
    /** Creates the form document from the entries the task collected. */
    create,

    /** Updates an existing form document with the entries the task collected -- how a core details workflow edits a form. */
    edit,
}

/** How a task's traits are edited. Only [inline] exists; a pop-up editor is a later variation. */
@Suppress("EnumEntryName")
enum class WfEditMode { inline }

/**
 * One trait a task collects, and whether an entry of it must be present for the task to be complete.
 * **Requiredness lives here, on the workflow**, never on the trait's schema: the trait marks its fields
 * optional and the workflow says which entries it needs -- the soft-validation seam `docs/design/gedra/entry.md`
 * draws ("Changing a gedra: the patch").
 *
 * Absent, [required] is true: a workflow names a trait because it wants it. Not so for one shown [onlyWithValue], which
 * this task never asks for.
 */
class WfTraitRef(
    val traitId: String,
    required: Boolean? = null,
    /**
     * Whether the task shows the trait only once the form has a value for it (issue #2071, [WfEngine.traitsWithValue]), and
     * then read-only: the way core details lists what another workflow collects, without offering it to be filled in there
     * first. The task never saves such a trait, and its status does not judge it. Whoever may write it elsewhere -- the
     * workflow that collects it, the raw editor, a patch -- still does. Without it, an optional trait is always shown, and
     * may be filled in, whether or not another workflow collects it too.
     */
    val onlyWithValue: Boolean = false,
) {
    val required: Boolean = required ?: !onlyWithValue

    /** This entry as a definition, a form type, and a template's slots all write it; [of] reads it back. */
    fun toJsonMap(): Map<String, Any?> = buildMap {
        put(WFD.traitId, traitId)
        put(WFD.required, required)
        if (onlyWithValue) put(WFD.onlyWithValue, true)
    }

    companion object {
        fun of(raw: Map<String, Any?>): WfTraitRef =
            WfTraitRef(raw[WFD.traitId].toOptStr().orEmpty(), raw[WFD.required] as? Boolean, raw[WFD.onlyWithValue] == true)

        /**
         * What an overlay's trait entry [over] says without writing it, for one merged into a base's entry (issue #2071):
         * `onlyWithValue: true` with nothing said of `required` means it is not required, as it would read alone. Without
         * this, the base's `required: true`, which every written entry has, would be kept, and the two refused together.
         */
        fun impliedByOverlay(over: Map<String, Any?>): Map<String, Any?> =
            if (over[WFD.onlyWithValue] == true && WFD.required !in over) mapOf(WFD.required to false) else emptyMap()
    }
}

/**
 * What is wrong with how [task], as a message names it, lists [refs] shown [WfTraitRef.onlyWithValue] (issue #2071), or null:
 * one also required, which the task could never be given, and -- when it [savesOnlyThese], offering a save and collecting no
 * form type's traits besides -- every one of them so, which leaves nothing to save.
 */
internal fun onlyWithValueProblem(task: String, refs: List<WfTraitRef>, savesOnlyThese: Boolean): String? {
    refs.firstOrNull { it.onlyWithValue && it.required }?.let {
        return "$task requires the trait '${it.traitId}' and shows it only once it has a value ('${WFD.onlyWithValue}'). " +
            "A trait shown that way is collected by another workflow, so this task can't require it."
    }
    if (savesOnlyThese && refs.isNotEmpty() && refs.all { it.onlyWithValue }) {
        return "$task offers a save, but shows every trait it lists only once it has a value ('${WFD.onlyWithValue}'), " +
            "read-only, so there is nothing to save."
    }
    return null
}

/** What is wrong with [refs] as [task] of a **creation** workflow lists them (issue #2071): a new form has no values. */
internal fun onlyWithValueAtCreation(task: String, refs: List<WfTraitRef>): String? = refs.firstOrNull { it.onlyWithValue }?.let {
    "$task shows the trait '${it.traitId}' only once it has a value ('${WFD.onlyWithValue}'), but it is a creation " +
        "workflow's, and a new form has no values, so the trait would never show."
}

/** One way a task can be saved: what the button says, and what pressing it does. */
class WfSave(val id: String, val label: String, val kind: WfSaveKind)

/**
 * One **eligibility test** of a normal workflow (issue #783): a form is eligible when every test's cfact
 * expression matches the form's cfacts, and each one that does not contributes its [explanation] to the list of
 * reasons shown for why the form is not eligible.
 *
 * The test is a **requirement**, written the way the form should be (`coreDetailsComplete`), so a failing test is
 * the reason. Several small tests rather than one blanket expression, because one expression can only say
 * "not eligible"; an array can say *why* -- Cedar's ran past eight entries.
 *
 * [id] is what a stored failure records, and what finds this entry again to explain it, so it is unique within
 * the workflow; ids tend to say what kind of check they are. [explanation] is a template evaluated in two
 * passes like a label, so it can pull a fragment. [comment] is the author's note on why the test exists (issue
 * #1135): [explanation] is the reader's, shown to whoever is refused.
 */
class WfEligibility(val id: String, val test: String, val explanation: String, val comment: String? = null) {
    fun toJsonMap(): Map<String, Any?> = buildMap {
        put(WFD.id, id)
        comment?.let { put(SCH.dComment, it) }
        put(WFD.test, test)
        put(WFD.explanation, explanation)
    }
}

/**
 * One **form-fact rule** of a normal workflow (issues #784, #2088): give the form the fact [cfact] while [whenExpr] matches
 * the workflow's current cfacts (the form's own, plus what the workflow's `cfactCalc` functions conclude). What turns a
 * workflow's private state into a fact about the whole form: the platform's `Finished` a listing shows (`Needs Review` is
 * the `review` keyword's, issue #1596), or a fact the client declares about a form, which its other workflows' rules can
 * then name -- a step waiting on an inspection another workflow records. Only an engaged workflow's rules contribute.
 */
class WfFormFact(val cfact: String, val whenExpr: String)

/**
 * The words around an approval's button that it may say its own way (issue #2017), each a template evaluated like a label,
 * and null for the page's own: what the confirmation asks ([confirm]) and the line under it ([confirmNote]), what is shown
 * while unsaved edits keep it from being given ([unsaved]), and what leads the reason when giving it fails ([failed]).
 * Written beside the approval's or the step's `prompt` and `button`, not in a map of their own.
 */
class WfApprovalWords(
    val confirm: String? = null,
    val confirmNote: String? = null,
    val unsaved: String? = null,
    val failed: String? = null,
) {
    /** Each word given, by its key, in the order written. */
    fun toJsonMap(): Map<String, String> = buildMap {
        confirm?.let { put(WFD.confirm, it) }
        confirmNote?.let { put(WFD.confirmNote, it) }
        unsaved?.let { put(WFD.unsaved, it) }
        failed?.let { put(WFD.failed, it) }
    }

    companion object {
        /** The words an approval's or a step's map [m] gives. */
        fun of(m: Map<String, Any?>): WfApprovalWords = WfApprovalWords(
            m[WFD.confirm].toOptStr(), m[WFD.confirmNote].toOptStr(), m[WFD.unsaved].toOptStr(), m[WFD.failed].toOptStr(),
        )
    }
}

/**
 * What makes a task an **approval task** (issue #787): instead of collecting traits, it asks a reviewer to approve
 * the form at this point in the workflow. Approving records the fact (who, when) in the form's state, and from then
 * on the workflow's own cfacts include [cfact] -- the name is the task's choice, so a workflow with several approval
 * points can tell them apart (`siteApproved`, `financeApproved`), and one that names `finished` feeds the Finished
 * status through an ordinary form-fact rule. [prompt] is the text above the button and [button] the button's own;
 * both are templates evaluated like a label. An approval is often something else in the client's words (it commits a
 * decision, or files a return), so it may also word the rest of what a person reads of it: [label], [waiting], and [words].
 */
class WfApproval(
    val cfact: String,
    /** The text above the button of an approval without [steps]; a step's own otherwise (issue #1702). */
    val prompt: String,
    /** The button's text of an approval without [steps]; a step's own otherwise (issue #1702). */
    val button: String,
    /**
     * Who may approve (issue #1595), a cfact expression; null for [defaultApproveWhen]. A client says otherwise only on
     * purpose -- `kdr:isOwner` for a step that is the owner's own to confirm -- and the rule then reads that way in its
     * configuration, where a reviewer of the configuration sees it.
     */
    val approveWhen: String? = null,
    /**
     * The tasks whose traits it shows, read-only, above its prompt (issue #1695); null for the default, the nearest
     * earlier task that collects traits ([WfDef.approvalShows]); empty for none.
     */
    val showTasks: List<String>? = null,
    /**
     * The approval's ordered steps (issue #1702), each given by a person in turn; empty for an approval given at once,
     * which is one implicit step ([effectiveSteps]).
     */
    val steps: List<WfApprovalStep> = emptyList(),
    /**
     * The traits it shows, read-only, above its prompt (issue #1875), by id, in place of [showTasks]; null when it names
     * none. See [WFD.showTraits].
     */
    val showTraits: List<String>? = null,
    /**
     * The approval's own alterations of types (issue #1875), by qualified type name: a field layout for what it shows,
     * applied over the workflow's ([WfDef.typeAlterations]) on the approval alone, in the same shape.
     */
    val typeAlterations: Map<String, Map<String, Any?>> = emptyMap(),
    /** The basis of each layout entry the approval alters, as the workflow's [WfDef.typeBasis] (issue #1875). */
    val typeBasis: Map<String, Map<String, Any?>> = emptyMap(),
    /** Whether an edit of what it shows reverses it (issue #2054); see [WFD.reverseOnEdit]. */
    val reverseOnEdit: Boolean = false,
    /** The traits removed from the form when the approval is taken away (issue #2067); see [WFD.removesTraits]. */
    val removesTraits: List<String> = emptyList(),
    /** What its record calls it once given, of an approval without [steps] (issue #2017); null for "Approved". */
    val label: String? = null,
    /** Who it waits on, for whoever cannot give it, of an approval without [steps] (issue #2017); null for the page's words. */
    val waiting: String? = null,
    /** The words around its button, of an approval without [steps] (issue #2017). */
    val words: WfApprovalWords = WfApprovalWords(),
) {
    /**
     * The steps a person gives in turn (issue #1702): [steps], or for an approval without them one implicit step, its id
     * [implicitStepId] -- the task's, so its record is keyed as an approval was before steps -- made of the approval's
     * own [prompt], [button], [approveWhen], [label], [waiting], and [words].
     */
    fun effectiveSteps(implicitStepId: String): List<WfApprovalStep> =
        steps.ifEmpty { listOf(WfApprovalStep(implicitStepId, label, prompt, button, approveWhen, waiting, null, words)) }

    /** Every step's rule for who may give it, the default where a step says none: what a check of who approves reads. */
    val approveWhens: List<String>
        get() = steps.map { it.effectiveApproveWhen }.ifEmpty { listOf(approveWhen ?: defaultApproveWhen) }

    @Suppress("ConstPropertyName")
    companion object {
        /**
         * Who may approve when an approval does not say (issues #787, #1595): a reviewer -- whom the task's
         * `viewerCfacts` functions call one -- who does not own the form. The second-person rule, as a default a
         * client may restate rather than a refusal it cannot configure away.
         */
        const val defaultApproveWhen = "${WFC.reviewer},~${RCF.isOwner}"
    }
}

/**
 * One step of an ordered approval (issue #1702), given by a person in turn: its [id] (unique in the task), its [label]
 * (what the record shows once it is given), its [prompt] and [button], who may give it ([approveWhen], left out the
 * approval's default, [WfApproval.defaultApproveWhen]), who it waits on ([waiting], a template shown to whoever cannot
 * give it), and an optional [cfact], asserted once it is given, so locks, display branches, and eligibility can react to
 * partial progress. The approval's own cfact is asserted once every step is given. [words] are the rest of what a person
 * reads around its button (issue #2017).
 */
class WfApprovalStep(
    val id: String,
    val label: String?,
    val prompt: String,
    val button: String,
    val approveWhen: String?,
    val waiting: String?,
    val cfact: String?,
    val words: WfApprovalWords = WfApprovalWords(),
) {
    /** Who may give the step: [approveWhen], or [WfApproval.defaultApproveWhen]. */
    val effectiveApproveWhen: String get() = approveWhen ?: WfApproval.defaultApproveWhen

    /** The step as written in an approval's `steps` list. */
    fun toJsonMap(): Map<String, Any?> = linkedMapOf<String, Any?>(WFD.id to id).apply {
        label?.let { put(WFD.label, it) }
        put(WFD.prompt, prompt)
        put(WFD.button, button)
        approveWhen?.let { put(WFD.approveWhen, it) }
        waiting?.let { put(WFD.waiting, it) }
        putAll(words.toJsonMap())
        cfact?.let { put(WFD.cfact, it) }
    }
}

/**
 * The key an approval record is filed under among a form's approvals (issue #1702): the task's id for its implicit step,
 * whose [stepId] is the task's own -- as an approval was keyed before steps -- and `<task>.<step>` for a declared step.
 */
fun approvalKey(taskId: String, stepId: String?): String = if (stepId == null || stepId == taskId) taskId else "$taskId.$stepId"

/**
 * What an approval is called where a reversal names it (issue #1787): its task's label, and its step's when it is one of
 * several and has one. An approval given at once ([stepId] is the [taskId]) is called by its own label when it has one (issue
 * #2017), as its record is, else by its task's. Labels as shown, already resolved from copy; a blank one is none. One rule
 * for the view's `reversedWith` and `editReverses` and the page's confirmation, so they name an approval alike.
 */
fun approvalName(taskId: String, taskLabel: String, stepId: String, stepLabel: String?): String {
    val own = stepLabel?.ifBlank { null } ?: return taskLabel
    return if (stepId == taskId) own else "$taskLabel: $own"
}

/**
 * A task's **task layout** -- as opposed to a *field* layout (`SchLayout`, `g-layout`), which presents the fields
 * within one trait's data type (issue #834). [order] names traits to draw first, in that order; every trait of
 * the task it leaves out follows in declaration order (`WfTask.displayOrder`), applied on the backend when the
 * workflow view is built. [edit] has one value, `inline`, and no consumer.
 *
 * **A placeholder, not a design.** How a task arranges its traits has not been designed -- unlike a task's
 * *display* (issue #788), which is, and is chosen by a selector. This holds only what a creation workflow could
 * not do without, and is no declaration of what that design will contain. It has no `mode` -- membership at this
 * level already *is* `WfTask.traits`, and [order] behaves like a field layout's `reorder` -- and it should be
 * neither extended nor renamed ahead of that design.
 */
class WfLayout(val order: List<String>, val edit: WfEditMode = WfEditMode.inline)

/**
 * A task's rule for when its work is finished (issue #2053, [WFD.doneWhen]): [text], a script expression over the data of
 * the task's traits, read as one map. The load holds it to fields exactly one of those traits declares, so which trait a
 * name means is never in question. Parsed once, when first asked; pure, so the page runs it over unsaved values by the
 * rule the server runs it over stored ones.
 */
class WfDoneWhen(val text: String) {
    /** The parsed rule, or a thrown [KdrException] when [text] does not parse, which the load reports. */
    val expression: ScriptExpression by lazy { ScriptExpression.parse(text) }

    /** The dotted paths the rule reads. */
    val paths: Set<String> get() = expression.paths.required + expression.paths.optional

    /**
     * Whether the rule comes out `true` over [traitData], the data of each of the task's traits that is there. A text or a
     * number is not a yes. A field not filled in yet is null, not a fault ([ScriptExpression.evaluate]), so the rest of the
     * rule still decides: `waived || finished` holds with only `finished` answered. A fault is a no, and goes to [onFault]:
     * a task that cannot be judged stays open rather than passing as finished.
     */
    fun holds(traitData: List<Map<String, Any?>>, onFault: (KdrException) -> Unit = {}): Boolean = try {
        expression.evaluate(buildMap { traitData.forEach { putAll(it) } }, absentIsNull = true) == true
    } catch (e: KdrException) {
        onFault(e)
        false
    }
}

/**
 * One **task**: a unit of work in a workflow, collecting some traits and offering some saves -- or, as an
 * **approval task** ([approval], issue #787), collecting nothing and completed by a reviewer's approval.
 *
 * Structural coherence is checked here, where the definition is written: two traits with one id, two saves
 * with one id, or a layout ordering a trait the task does not collect are authoring mistakes with no coherent
 * reading, and are refused rather than collected as a boot problem. Whether the traits exist for the client,
 * and whether the labels' fragments resolve, needs the rest of the deployment and is checked at boot instead.
 */
class WfTask(
    val id: String,
    /** What the task is called -- a template, run through the two-pass evaluation; a literal is a template too. */
    val label: String,
    val traits: List<WfTraitRef>,
    val saves: List<WfSave>,
    val layout: WfLayout? = null,
    functionUsages: List<WfFunctionUsage> = emptyList(),
    /** Present on an **approval task** (issue #787), which collects no traits and offers no saves. */
    val approval: WfApproval? = null,
    /**
     * How the task is shown (issue #788): a display branch ([WDSP]) or a UiBlock selector choosing among several.
     * Kept as data -- the resolver chooses per caller, and a boot check holds its conditions and copy to account.
     */
    val display: Map<String, Any?>? = null,
    /**
     * Who may save the task (issue #856): a cfact expression over its facts and the viewer's, or null for anyone who
     * can see the form. Only a normal workflow's task may declare one, and only one that offers a save.
     */
    val saveWhen: String? = null,
    /** The author's note on the task (issue #1135): its `$comment`, stored and read back, changing nothing. */
    val comment: String? = null,
    /**
     * The search keyword ([CTAK]) the task declares for its call to action (issue #1594), or null. See [ctaKeyword] for
     * what it carries when it declares none.
     */
    val keyword: String? = null,
    /**
     * Whether the task also collects the traits of its form's type (issue #1903), after [traits] and leaving out any
     * another task of the workflow lists. Only a creation or core details workflow's task, at most one of the workflow;
     * [forFtype] says what it then collects.
     */
    val ftypeTraits: Boolean = false,
    /**
     * When the task's work is finished (issue #2053, [WFD.doneWhen]), or null for as soon as its traits are there. Only a
     * normal workflow's task may declare one, and only one that collects traits.
     */
    val doneWhen: WfDoneWhen? = null,
) {
    /** The task-scoped function **usages** this task declares (e.g. `prefillData`), in priority order (issue #677). */
    val functionUsages: List<WfFunctionUsage> = functionUsages.sortedBy { it.priority }

    /**
     * The resolved task-scoped functions, filled in place by the `base:common` second pass once the creation
     * registry is complete (issue #677); empty until then -- the two-pass initialization the design describes.
     */
    var resolvedFunctions: List<WfFunction> = emptyList()

    init {
        if (id.isEmpty()) {
            throw KdrException.mkConv("A workflow task has no id.")
        }
        // A task id is persisted -- a CTA task and an approval are recorded by it -- so it is held to the owner-name
        // rule (issue #921): a variable name, or a rooted one. Which of the two a task may use depends on who owns
        // its workflow, and is checked where the owner is known (`GedraConfigCollector`).
        if (!isOwnedName(OwnedNameKind.task, id)) {
            throw KdrException.mkConv(
                "'$id' cannot be a task id: it has to be ${OwnedNameKind.task.localRule}, or a rooted name.",
            )
        }
        val traitIds = traits.map { it.traitId }
        traitIds.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.firstOrNull()?.let {
            throw KdrException.mkConv("Task '$id' collects the trait '$it' twice.")
        }
        saves.map { it.id }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.firstOrNull()?.let {
            throw KdrException.mkConv("Task '$id' declares the save '$it' twice.")
        }
        layout?.order?.firstOrNull { it !in traitIds }?.let {
            throw KdrException.mkConv(
                "Task '$id' orders the trait '$it' in its layout but does not collect it. A layout arranges " +
                    "what the task collects; it cannot add to it.",
            )
        }
        onlyWithValueProblem("Task '$id'", traits, savesOnlyThese = saves.isNotEmpty() && !ftypeTraits)
            ?.let { throw KdrException.mkConv(it) }
        if (approval != null) {
            // An approval is pressed, not filled in: its completion is the approval itself (issue #787), so a
            // trait or a save on it would be a second, competing idea of what finishing the task means.
            if (traits.isNotEmpty() || ftypeTraits || saves.isNotEmpty()) {
                throw KdrException.mkConv(
                    "Approval task '$id' collects traits or offers saves; an approval task does neither -- it is " +
                        "complete when a reviewer approves it.",
                )
            }
            if (approval.cfact.isBlank()) {
                throw KdrException.mkConv("Approval task '$id' names no cfact for its approval to emit.")
            }
            approvalStepsProblem(approval)?.let { throw KdrException.mkConv(it) }
        }
        if (doneWhen != null) {
            if (doneWhen.text.isBlank()) {
                throw KdrException.mkConv(
                    "Task '$id' has a blank '${WFD.doneWhen}'. Leave it out for a task that is complete once its traits are there.",
                )
            }
            if (traits.isEmpty()) {
                throw KdrException.mkConv(
                    "Task '$id' says when its work is finished ('${WFD.doneWhen}'), but collects no trait to read it from.",
                )
            }
        }
        if (keyword != null && keyword !in CTAK.all) {
            throw KdrException.mkConv(
                "Task '$id' carries the keyword '$keyword', which is not a search keyword. The keywords are: " +
                    "${CTAK.all.joinToString(", ")}.",
            )
        }
    }

    /**
     * The search keyword this task's call to action carries while it is the CTA (issue #1594): the one it declares, or
     * [CTAK.review] for an approval task, which waits on a review by definition. A `ctaFilter` function may replace it.
     */
    val ctaKeyword: String? get() = keyword ?: if (approval != null) CTAK.review else null

    /** An approval task's steps in order (issue #1702): its declared ones, or its one implicit step; none for any other task. */
    val approvalSteps: List<WfApprovalStep> get() = approval?.effectiveSteps(id).orEmpty()

    /** Whether every step of this approval task is given, among the [approvalKey]s of a form's current approvals. */
    fun isApproved(approvalKeys: Collection<String>): Boolean =
        approval != null && approvalSteps.all { approvalKey(id, it.id) in approvalKeys }

    /** The step to give next among [approvalKeys] -- the first not given -- or null once every one is (issue #1702). */
    fun currentStep(approvalKeys: Collection<String>): WfApprovalStep? =
        approvalSteps.firstOrNull { approvalKey(id, it.id) !in approvalKeys }

    /**
     * The current step when this approval task **declares** steps (issue #1702), which its call to action follows: its
     * filter and [WFS.ctaStep]. Null for an approval given at once, whose CTA is as it was before steps.
     */
    fun declaredCurrentStep(approvalKeys: Collection<String>): WfApprovalStep? =
        if (approval?.steps.isNullOrEmpty()) null else currentStep(approvalKeys)

    /** The approval step [stepId] of this task, or null when it has none by that id. */
    fun approvalStep(stepId: String?): WfApprovalStep? = approvalSteps.firstOrNull { it.id == stepId }

    /** The cfacts of this approval task's steps given among [approvalKeys], each that names one (issue #1702). */
    fun givenStepCfacts(approvalKeys: Collection<String>): Set<String> =
        approvalSteps.filter { approvalKey(id, it.id) in approvalKeys }.mapNotNullTo(LinkedHashSet()) { it.cfact }

    /** The record of the last step given, when every step is: who approved the task as a whole, and when (issue #1702). */
    fun lastApproval(approvals: Map<String, Map<String, Any?>>): Map<String, Any?>? =
        if (isApproved(approvals.keys)) approvals[approvalKey(id, approvalSteps.last().id)] else null

    /**
     * What is wrong with [approval]'s steps (issue #1702), or null when nothing is: an approval without steps has its own
     * prompt and button; one with steps says who may give each step there, not on the approval, and its steps have ids
     * unique in the task, each with a prompt and a button. A step's id is a variable name, as a task's is, and not the
     * task's own: a record is filed under `<task>.<step>`, which a dot in either could make ambiguous, and the task's id
     * alone is the key of an approval given at once.
     */
    private fun approvalStepsProblem(approval: WfApproval): String? {
        if (approval.steps.isEmpty()) {
            return if (approval.prompt.isBlank() || approval.button.isBlank()) {
                "Approval task '$id' has no prompt or no button. An approval without steps has both."
            } else null
        }
        if (approval.prompt.isNotBlank() || approval.button.isNotBlank() || approval.approveWhen != null) {
            return "Approval task '$id' has steps, and a prompt, a button, or an approveWhen of its own. With steps, each " +
                "step has its own."
        }
        if (approval.label != null || approval.waiting != null || approval.words.toJsonMap().isNotEmpty()) {
            return "Approval task '$id' has steps, and a label, a waiting text, or other words of its own. With steps, each step " +
                "has its own."
        }
        val ids = HashSet<String>()
        for (step in approval.steps) {
            if (step.id.isBlank()) return "An approval step of task '$id' has no id."
            if (!step.id.isVariableName()) {
                return "'${step.id}' cannot be the id of an approval step of task '$id': it has to be a variable name, a " +
                    "letter or underscore, then letters, digits and underscores."
            }
            if (step.id == id) {
                return "Approval step '${step.id}' of task '$id' has the task's own id, which is the key of an approval " +
                    "given at once. Give the step an id of its own."
            }
            if (!ids.add(step.id)) return "Approval task '$id' has two steps with the id '${step.id}'."
            if (step.prompt.isBlank() || step.button.isBlank()) {
                return "Approval step '${step.id}' of task '$id' has no prompt or no button."
            }
            if (step.cfact != null && step.cfact == approval.cfact) {
                return "Approval step '${step.id}' of task '$id' emits '${step.cfact}', the approval's own cfact, which is " +
                    "asserted once every step is given."
            }
        }
        return null
    }

    /** The traits an entry must be present for, which [WfEngine.taskComplete] checks first. */
    val requiredTraitIds: List<String> get() = traits.filter { it.required }.map { it.traitId }

    /**
     * The traits a save of this task writes, and its status judges: all it lists but those it only shows
     * ([WfTraitRef.onlyWithValue], issue #2071), which another workflow collects.
     */
    val savedTraitIds: List<String> get() = traits.filterNot { it.onlyWithValue }.map { it.traitId }

    /**
     * The traits in the order a page draws them: the layout's order first, then any the layout did not mention
     * in declaration order, so a layout may say "these first" without having to name everything.
     */
    val displayOrder: List<String>
        get() {
            val ordered = layout?.order ?: emptyList()
            return ordered + traits.map { it.traitId }.filter { it !in ordered }
        }

    /** The trait named, or null. */
    fun trait(traitId: String): WfTraitRef? = traits.firstOrNull { it.traitId == traitId }

    /** The save named, or null. */
    fun save(saveId: String): WfSave? = saves.firstOrNull { it.id == saveId }

    /**
     * This task collecting [refs] in place of its own traits, its resolved functions with it; see [forFtype]. Its layout
     * orders those of them it named.
     */
    internal fun collecting(refs: List<WfTraitRef>): WfTask {
        val kept = refs.map { it.traitId }.toSet()
        val order = layout?.let { l -> WfLayout(l.order.filter { it in kept }, l.edit) }
        return WfTask(
            id, label, refs, saves, order, functionUsages, approval, display, saveWhen, comment, keyword, ftypeTraits, doneWhen,
        ).also { it.resolvedFunctions = resolvedFunctions }
    }
}

/**
 * A workflow definition: how it is entered, and the tasks it is made of (issue #533).
 *
 * There are **no states and no transitions**. A task's status is derived from the entries present
 * ([WfEngine]), "who may act" is a cfact, and a form's engagement with a workflow will live in a companion
 * states table -- the model `kdr-design/thoughts-workflow-poc.md` (private `sampwhite/Actions`) describes,
 * replacing the state machine #381
 * shipped and #533 retired. Pure Kotlin in `base/kernel`, so the frontend can read the same definition the
 * backend enforces.
 *
 * A definition is built from validated JSON by [parseWfDef]; constructing one directly is for tests and for
 * code that already holds the parts. It checks what is decidable from itself alone: a legal id, at least one
 * task, unique task ids, and -- for a [WfEntry.creation] workflow -- exactly one task with exactly one save,
 * which is what "the save creates the document" needs to mean anything.
 */
class WfDef(
    /** The base name; its client scope comes from the bundle that declares it, and [WfRef] pairs the two. */
    val workflowId: String,
    val entry: WfEntry,
    tasks: List<WfTask>,
    functionUsages: List<WfFunctionUsage> = emptyList(),
    /**
     * What the workflow is called (issue #719) -- a page's title over its form, written like a task's label: a
     * template evaluated in two passes, so it can pull from a fragment file. Empty when the definition gives
     * none, and a page then falls back to its own generic title ("Edit form", "New form").
     */
    val label: String = "",
    eligibility: List<WfEligibility> = emptyList(),
    formFacts: List<WfFormFact> = emptyList(),
    locks: List<WfLock> = emptyList(),
    /** The workflow's alterations of types, by qualified type name (issue #984); see [WFD.types]. */
    val typeAlterations: Map<String, Map<String, Any?>> = emptyMap(),
    /** The basis of each altered layout entry, by type name and then field (issue #984); see [WFD.typeBasis]. */
    val typeBasis: Map<String, Map<String, Any?>> = emptyMap(),
    /**
     * The author's note on the workflow (issue #1135): its `$comment`, stored and read back, changing nothing. The
     * [label] is the reader's; this is for whoever maintains the definition.
     */
    val comment: String? = null,
    /** The template the workflow was made from (issue #1120), its rooted id; null for one written whole. */
    val fromTemplate: String? = null,
    /**
     * Whether a form eligible for this normal workflow, and not yet in it, highlights its Start for whoever could act on
     * its first task (issue #1662); see [WFD.highlightStart].
     */
    val highlightStart: Boolean = false,
    /** The ftypes a normal workflow is for (issue #1905), by id; null for every form. See [WFD.ftypes] and [appliesTo]. */
    val ftypes: List<String>? = null,
    /**
     * For a workflow made from a template, what is stored of it ([WFD.fromTemplate]): its overlay of the template, as
     * read. Not part of [toJsonMap], which is the workflow as it runs; a store writes this instead.
     */
    val templateOverlay: Map<String, Any?>? = null,
) {
    /** The trait locks (issue #857), in declaration order; only a [WfEntry.normal] workflow may declare any. */
    val locks: List<WfLock> = locks.toList()

    /** The tasks, in the order they are presented. */
    val tasks: List<WfTask> = tasks.toList()

    /** Tasks by id. */
    val tasksById: Map<String, WfTask> = tasks.associateBy { it.id }

    /**
     * Every cfact this workflow's approvals can give, whole and by step (issues #1702, #2056): a name the workflow's own
     * cfacts hold only once that approval is given, which every task of it then holds too. Worked out once, since a
     * listing asks it of every form in the workflow.
     */
    val approvalCfacts: Set<String> by lazy {
        tasks.flatMapTo(LinkedHashSet()) { task ->
            val approval = task.approval ?: return@flatMapTo emptyList()
            task.approvalSteps.mapNotNull { it.cfact } + approval.cfact
        }
    }

    /**
     * The eligibility tests, in declaration order (issue #783) -- the order the reasons are listed in. Only a
     * [WfEntry.normal] workflow has any: creation and core details workflow are not chosen, so there is nothing to be eligible for.
     */
    val eligibility: List<WfEligibility> = eligibility.toList()

    /** The form-fact rules (issues #784, #2088); like [eligibility], only a [WfEntry.normal] workflow has any. */
    val formFacts: List<WfFormFact> = formFacts.toList()

    /** The workflow-global function **usages** this def declares (e.g. `cfactCalc`), in priority order (issue #677). */
    val functionUsages: List<WfFunctionUsage> = functionUsages.sortedBy { it.priority }

    /**
     * The resolved workflow-global functions, filled in place by the `base:common` second pass once the creation
     * registry is complete (issue #677); empty until then -- the two-pass initialization the design describes.
     */
    var resolvedFunctions: List<WfFunction> = emptyList()

    init {
        // Bare for a client's own, `<root>:<name>` for a global one (issue #953) -- the local part a variable name
        // either way. Which form is the owner's is the collector's to judge, since it knows the owner.
        if (!isOwnedName(OwnedNameKind.workflow, workflowId)) {
            throw KdrException.mkConv(
                "'$workflowId' cannot be a workflow id: it has to be a variable name, or '<root>:<name>' with one, " +
                    "since a workflow is addressed by this name from code, from data and from a stored reference.",
            )
        }
        if (tasks.isEmpty()) {
            throw KdrException.mkConv("Workflow '$workflowId' has no tasks.")
        }
        if (tasksById.size != tasks.size) {
            throw KdrException.mkConv("Workflow '$workflowId' has two tasks with the same id.")
        }
        // A workflow varies presentation only (issue #984): a form's data belongs to its traits, which every workflow
        // on the form shares, so nothing a workflow alters may take part in validation -- for now, only a field layout.
        for ((typeName, body) in typeAlterations) {
            val others = body.keys - SCH.layout
            if (others.isNotEmpty()) {
                throw KdrException.mkConv(
                    "Workflow '$workflowId' alters '$typeName' with ${others.joinToString(", ") { "'$it'" }}; a workflow " +
                        "may alter only a type's '${SCH.layout}', since the data a form holds is not the workflow's.",
                )
            }
        }
        if (entry == WfEntry.creation) {
            val task = tasks.singleOrNull()
                ?: throw KdrException.mkConv(
                    "Creation workflow '$workflowId' has ${tasks.size} tasks; a creation workflow has exactly " +
                        "one, since it runs once, when the form is created.",
                )
            val save = task.saves.singleOrNull()
                ?: throw KdrException.mkConv(
                    "Creation workflow '$workflowId' has ${task.saves.size} saves on its task; it has exactly " +
                        "one, and that save creates the form.",
                )
            if (save.kind != WfSaveKind.create) {
                throw KdrException.mkConv(
                    "Creation workflow '$workflowId' saves with '${save.kind}'; its one save has to be " +
                        "'${WfSaveKind.create}', which is what makes it a creation workflow.",
                )
            }
        }
        if (entry == WfEntry.coreDetails) {
            // A core details workflow may have several tasks (a creation workflow may not), but a small, fixed few: it
            // is a questionnaire an owner finishes in one sitting, not a multi-stage process. More than the ceiling is
            // refused rather than silently working, since the design does not group a core details workflow's tasks.
            if (tasks.size > coreDetailsMaxTasks) {
                throw KdrException.mkConv(
                    "Core details workflow '$workflowId' has ${tasks.size} tasks; a core details workflow has at most " +
                        "$coreDetailsMaxTasks, since it is a short questionnaire an owner completes in one sitting.",
                )
            }
            tasks.firstOrNull { it.saves.isEmpty() }?.let {
                throw KdrException.mkConv(
                    "Core details workflow '$workflowId' task '${it.id}' has no save; every core details task needs a save, " +
                        "since a task with no way to persist its edits cannot advance the core details workflow.",
                )
            }
            // A core details workflow edits an existing form; a `create` save would make a second one. So every core details save is
            // an `edit`, the mirror of the creation-only `create` gate above.
            tasks.flatMap { it.saves }.firstOrNull { it.kind != WfSaveKind.edit }?.let {
                throw KdrException.mkConv(
                    "Core details workflow '$workflowId' has a save '${it.id}' of kind '${it.kind}'; a core details workflow " +
                        "edits an existing form, so its saves are '${WfSaveKind.edit}'.",
                )
            }
        }
        if (entry == WfEntry.normal) {
            // A normal workflow runs against a form that already exists -- it is chosen from the workflows that
            // form is eligible for -- so a `create` save would make a second form. Same reasoning as the core details workflow
            // rule above.
            tasks.flatMap { it.saves }.firstOrNull { it.kind != WfSaveKind.edit }?.let {
                throw KdrException.mkConv(
                    "Normal workflow '$workflowId' has a save '${it.id}' of kind '${it.kind}'; a normal workflow " +
                        "runs against an existing form, so its saves are '${WfSaveKind.edit}'.",
                )
            }
            // Deliberately no task ceiling (unlike a core details workflow) and no save-per-task rule (unlike a core details workflow): a
            // normal workflow is a multi-stage process, and a task can legitimately offer no save -- an approval
            // task advances through its own endpoint rather than by persisting collected entries (issue #787).
        }
        if (ftypes != null && entry != WfEntry.normal) {
            throw KdrException.mkConv(
                "Workflow '$workflowId' is bound to form types, which only a normal workflow may be: a ${entry.words} workflow " +
                    "serves every type.",
            )
        }
        if (highlightStart && entry != WfEntry.normal) {
            throw KdrException.mkConv(
                "Workflow '$workflowId' highlights its Start, which only a normal workflow has: a form engages only with one.",
            )
        }
        if (eligibility.isNotEmpty() && entry != WfEntry.normal) {
            throw KdrException.mkConv(
                "${entry.name.replaceFirstChar { it.uppercase() }} workflow '$workflowId' declares eligibility " +
                    "tests; only a normal workflow has them, since only a normal workflow is chosen for a form.",
            )
        }
        val seenEligibility = HashSet<String>()
        for (e in eligibility) {
            // The id is what a stored failure records and what finds this entry again to explain it -- from
            // code, from data and from a stored state entry -- so it follows the workflow id's naming rule.
            if (!e.id.isVariableName()) {
                throw KdrException.mkConv(
                    "'${e.id}' cannot be an eligibility id in workflow '$workflowId': it has to be usable as a " +
                        "variable name, since a stored failure refers to it by name.",
                )
            }
            if (!seenEligibility.add(e.id)) {
                throw KdrException.mkConv(
                    "Workflow '$workflowId' has two eligibility tests with the id '${e.id}'; a stored failure " +
                        "names its test by id, so two with one id could not be told apart.",
                )
            }
            if (e.test.isBlank()) {
                throw KdrException.mkConv(
                    "Eligibility test '${e.id}' in workflow '$workflowId' has no cfact test. Write '#always' " +
                        "for one that always passes, so the intent is explicit.",
                )
            }
        }
        tasks.firstOrNull { it.approval != null }?.let {
            if (entry != WfEntry.normal) {
                throw KdrException.mkConv(
                    "${entry.name.replaceFirstChar { c -> c.uppercase() }} workflow '$workflowId' has an approval " +
                        "task '${it.id}'; only a normal workflow has approval tasks, since an approval is a step a " +
                        "form reaches after it exists and has been put into the workflow.",
                )
            }
        }
        // A keyword rides a call to action, which only an engaged normal workflow has (issue #1594); on a creation or
        // core details workflow it would be kept and never read, so it is refused rather than looking as if it did something.
        tasks.firstOrNull { it.keyword != null }?.let {
            if (entry != WfEntry.normal) {
                throw KdrException.mkConv(
                    "${entry.words.replaceFirstChar { c -> c.uppercase() }} workflow '$workflowId' task '${it.id}' carries " +
                        "a search keyword; only a normal workflow's tasks do, since only it has a call to action.",
                )
            }
        }
        // So does a rule for when a task's work is finished (issue #2053): it keeps the call to action on the task.
        tasks.firstOrNull { it.doneWhen != null }?.let {
            if (entry != WfEntry.normal) {
                throw KdrException.mkConv(
                    "${entry.words.replaceFirstChar { c -> c.uppercase() }} workflow '$workflowId' task '${it.id}' says when its " +
                        "work is finished ('${WFD.doneWhen}'); only a normal workflow's tasks do.",
                )
            }
        }
        if (entry == WfEntry.creation) {
            tasks.firstNotNullOfOrNull { onlyWithValueAtCreation("Task '${it.id}' of workflow '$workflowId'", it.traits) }
                ?.let { throw KdrException.mkConv(it) }
        }
        // The traits of a form's type (issue #1903) are for the workflows that collect whatever a type asks for, of which a
        // client has one each. A normal workflow's steps mean something for particular data, so it lists its traits.
        val byType = tasks.filter { it.ftypeTraits }
        byType.firstOrNull()?.let {
            if (entry == WfEntry.normal) {
                throw KdrException.mkConv(
                    "Normal workflow '$workflowId' task '${it.id}' collects the traits of its form's type; only a creation or " +
                        "core details workflow's task does. A normal workflow lists its traits.",
                )
            }
        }
        if (byType.size > 1) {
            throw KdrException.mkConv(
                "Workflow '$workflowId' has ${byType.size} tasks that collect the traits of their form's type " +
                    "(${byType.joinToString(", ") { "'${it.id}'" }}); at most one does, since each would collect the same.",
            )
        }
        for (task in tasks) {
            val rule = task.saveWhen ?: continue
            // Core details workflow and creation saves keep their own ownership rules (issue #856); a rule there would be ignored,
            // so it is refused rather than left looking as though it protects something.
            if (entry != WfEntry.normal) {
                throw KdrException.mkConv(
                    "${entry.name.replaceFirstChar { it.uppercase() }} workflow '$workflowId' task '${task.id}' says who " +
                        "may save it; only a normal workflow's tasks do.",
                )
            }
            if (rule.isBlank()) {
                throw KdrException.mkConv(
                    "Task '${task.id}' of workflow '$workflowId' has a blank rule for who may save it. Leave it out " +
                        "for anyone who can see the form.",
                )
            }
            if (task.saves.isEmpty()) {
                throw KdrException.mkConv(
                    "Task '${task.id}' of workflow '$workflowId' says who may save it, but offers no save.",
                )
            }
        }
        if (locks.isNotEmpty() && entry != WfEntry.normal) {
            throw KdrException.mkConv(
                "${entry.name.replaceFirstChar { it.uppercase() }} workflow '$workflowId' locks traits; only a normal " +
                    "workflow does, since a lock holds while a form is engaged with it.",
            )
        }
        // What an approval shows (issue #1695) names other tasks of this workflow, as a lock's task does.
        for (task in tasks) {
            for (shown in task.approval?.showTasks.orEmpty()) {
                if (shown == task.id || tasksById[shown] == null) {
                    throw KdrException.mkConv(
                        "Approval task '${task.id}' in workflow '$workflowId' shows task '$shown', which is not another " +
                            "task of the workflow.",
                    )
                }
            }
            val approval = task.approval ?: continue
            // Or it names the traits it shows (issue #1875): one list or the other, since together they would read as
            // two answers to one question.
            val traitsShown = approval.showTraits
            if (traitsShown != null && approval.showTasks != null) {
                throw KdrException.mkConv(
                    "Approval task '${task.id}' in workflow '$workflowId' names both '${WFD.showTasks}' and " +
                        "'${WFD.showTraits}'; name the traits it shows, or the tasks whose traits it shows, not both.",
                )
            }
            traitsShown?.groupingBy { it }?.eachCount()?.filterValues { it > 1 }?.keys?.firstOrNull()?.let {
                throw KdrException.mkConv("Approval task '${task.id}' in workflow '$workflowId' shows trait '$it' twice.")
            }
            // What it shows is what an edit reverses it on (issue #2054): showing nothing, no edit ever would.
            if (approval.reverseOnEdit && approvalShownTraits(task).isEmpty()) {
                throw KdrException.mkConv(
                    "Approval task '${task.id}' in workflow '$workflowId' reverses on an edit of what it shows " +
                        "('${WFD.reverseOnEdit}'), but shows no trait; name what it shows, or leave '${WFD.reverseOnEdit}' out.",
                )
            }
            approval.removesTraits.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.firstOrNull()?.let {
                throw KdrException.mkConv(
                    "Approval task '${task.id}' in workflow '$workflowId' names trait '$it' twice in '${WFD.removesTraits}'.",
                )
            }
            // Its own layouts vary presentation only, as the workflow's do.
            for ((typeName, body) in approval.typeAlterations) {
                val others = body.keys - SCH.layout
                if (others.isNotEmpty()) {
                    throw KdrException.mkConv(
                        "Approval task '${task.id}' in workflow '$workflowId' alters '$typeName' with " +
                            "${others.joinToString(", ") { "'$it'" }}; an approval may alter only a type's '${SCH.layout}'.",
                    )
                }
            }
        }
        val lockedTraits = HashSet<String>()
        for (lock in locks) {
            if (!lockedTraits.add(lock.traitId)) {
                throw KdrException.mkConv("Workflow '$workflowId' locks trait '${lock.traitId}' twice; write one lock.")
            }
            val via = tasksById[lock.writableVia]
                ?: throw KdrException.mkConv(
                    "The lock on trait '${lock.traitId}' in workflow '$workflowId' is writable via task " +
                        "'${lock.writableVia}', which the workflow does not have.",
                )
            if (lock.traitId !in via.savedTraitIds) {
                throw KdrException.mkConv(
                    "The lock on trait '${lock.traitId}' in workflow '$workflowId' is writable via task '${via.id}', " +
                        "which does not collect it -- the task a lock names is the one that owns the trait.",
                )
            }
            // A task anyone may save exempts everyone, so the lock would hold for nobody: a mistake, not an intent.
            if (via.saveWhen == null) {
                throw KdrException.mkConv(
                    "The lock on trait '${lock.traitId}' in workflow '$workflowId' is writable via task '${via.id}', " +
                        "which says nothing about who may save it -- so the lock would hold for nobody. Give the task " +
                        "a saveWhen rule.",
                )
            }
            if (lock.whenExpr.isBlank()) {
                throw KdrException.mkConv(
                    "The lock on trait '${lock.traitId}' in workflow '$workflowId' has no condition. Write '#always' " +
                        "for one that holds whenever the form is engaged, so the intent is explicit.",
                )
            }
        }
        if (formFacts.isNotEmpty() && entry != WfEntry.normal) {
            throw KdrException.mkConv(
                "${entry.name.replaceFirstChar { it.uppercase() }} workflow '$workflowId' has form-fact rules " +
                    "('${WFD.formFacts}'); only a normal workflow has them, since only an engaged workflow gives the form one.",
            )
        }
        val seenFormFacts = HashSet<String>()
        for (r in formFacts) {
            // A status the keywords set (issue #1596) is not a workflow's to declare: there is one mechanism for it.
            CTAK.keywords.firstOrNull { it.statusCfact == r.cfact }?.let { kw ->
                throw KdrException.mkConv(
                    "Workflow '$workflowId' gives the form '${r.cfact}', which the '${kw.name}' search keyword sets: " +
                        "a workflow whose call to action carries it has it on the form. Give the task the keyword instead " +
                        "(an approval task carries '${CTAK.review}' already).",
                )
            }
            // The platform's facts each carry behavior in code, so of those a rule may give only the ones on the list. A
            // client's own (a bare name, issue #2088) means nothing to the platform: it only lets a test name it, and whether
            // the client declares it, about a form, is the load's to check, since only the load can see the declarations.
            if (OWNR.rootSep in r.cfact && r.cfact !in WSC.declarable) {
                throw KdrException.mkConv(
                    "Workflow '$workflowId' gives the form '${r.cfact}'; of the platform's facts a workflow may give only " +
                        "${WSC.declarable.sorted()}, since each carries behavior in code. A fact of the client's own may be " +
                        "given too.",
                )
            }
            if (!seenFormFacts.add(r.cfact)) {
                throw KdrException.mkConv(
                    "Workflow '$workflowId' has two rules giving the form '${r.cfact}'; write one, with the conditions " +
                        "joined by '|'.",
                )
            }
            if (r.whenExpr.isBlank()) {
                throw KdrException.mkConv(
                    "The '${r.cfact}' rule in workflow '$workflowId' has no condition. Write '#always' for one " +
                        "that always gives it, so the intent is explicit.",
                )
            }
        }
    }

    /** The task named, or null. */
    fun task(id: String): WfTask? = tasksById[id]

    /** This workflow with [tasks] in place of its own, its resolved functions with it; see [forFtype]. */
    internal fun withTasks(tasks: List<WfTask>): WfDef = WfDef(
        workflowId, entry, tasks, functionUsages, label, eligibility, formFacts, locks, typeAlterations, typeBasis, comment,
        fromTemplate, highlightStart, ftypes, templateOverlay,
    ).also { it.resolvedFunctions = resolvedFunctions }

    /** This workflow bound to [kept] of its ftypes (issue #1905): what a load keeps of a list naming an ftype not defined. */
    fun withFtypes(kept: List<String>): WfDef = WfDef(
        workflowId, entry, tasks, functionUsages, label, eligibility, formFacts, locks, typeAlterations, typeBasis, comment,
        fromTemplate, highlightStart, kept, templateOverlay,
    ).also { it.resolvedFunctions = resolvedFunctions }

    /**
     * The tasks whose traits approval task [task] shows, read-only, above its prompt (issue #1695), so a reviewer
     * approves what is in front of them: those its approval names ([WfApproval.showTasks]), else the nearest task before
     * it that collects traits -- the work it approves, as a review's acceptance follows the review. A task that only shows
     * its traits ([WfTraitRef.onlyWithValue], issue #2071) collects none, so it is passed over. Empty for a task that is no
     * approval, one that names none, or one that names its traits instead ([WfApproval.showTraits], issue #1875).
     */
    fun approvalShows(task: WfTask): List<String> {
        val approval = task.approval ?: return emptyList()
        // Traits named in its place show no task's (issue #1875).
        if (approval.showTraits != null) return emptyList()
        approval.showTasks?.let { return it }
        val before = tasks.takeWhile { it.id != task.id }
        return listOfNotNull(before.lastOrNull { it.savedTraitIds.isNotEmpty() }?.id)
    }

    /**
     * The traits approval task [task] shows (issues #1695, #1875): those it names ([WfApproval.showTraits]), else the
     * traits of the tasks it shows ([approvalShows]). What its own layouts may reach, and, for one that reverses on an
     * edit, what an edit reverses it on (issue #2054). Empty for a task that is no approval.
     */
    fun approvalShownTraits(task: WfTask): List<String> {
        val approval = task.approval ?: return emptyList()
        return approval.showTraits ?: approvalShows(task).mapNotNull { tasksById[it] }.flatMap { t -> t.traits.map { it.traitId } }
    }

    /**
     * Whether a page shows the list of tasks: **behavior, not configuration** -- a workflow with one task has
     * no list to show, so the list appears when there is more than one, and no attribute overrides it until
     * something asks for one.
     */
    val showTaskList: Boolean get() = tasks.size > 1

    override fun toString(): String = "$workflowId (${entry.name}, ${tasks.size} task(s))"

    @Suppress("ConstPropertyName")
    companion object {
        /**
         * The most tasks a [WfEntry.coreDetails] workflow may have. The design expects a core details workflow to be a short
         * questionnaire an owner finishes in one sitting -- "I do not expect there to ever be more than three"
         * -- so a core details workflow with more is refused rather than silently split into task groups it does not have.
         */
        const val coreDetailsMaxTasks = 3
    }
}

/**
 * The schema a workflow definition is validated against before it becomes a [WfDef] (issue #533) -- the
 * "definition is schema-validated JSON" half of the design. One set of types for the source builder and for
 * a definition arriving as data, so nothing hand-parses and the two cannot disagree.
 *
 * The array-valued properties declare `allowCoerce`, because it defaults off for arrays and on for scalars: a
 * `"tasks"` given as JSON text, or an `"order"` given as `"a,b,c"`, is meant to be accepted, and the schema
 * has to say so where the default says otherwise.
 */
object WfDefSchema {
    /**
     * The properties of the words around an approval's button (issue #2017, [WfApprovalWords]), the same on an approval and
     * on one of its steps: [what] names which, and [more] ends each description.
     */
    private fun SchTypeBuilder.approvalWordProperties(what: String, more: String = "") {
        fun word(key: String, text: String) = property(key, "$text $more".trim())
        word(WFD.confirm, "What the button asks before the $what is given -- a template, like a label. Absent, \"Approve this form?\".")
        word(
            WFD.confirmNote,
            "The line under that question -- a template. Absent, it says who can reverse an approval. With reverseOnEdit, the page " +
                "adds that a saved change reverses it.",
        )
        word(WFD.unsaved, "What is shown while unsaved changes keep the $what from being given -- a template.")
        word(WFD.failed, "What is shown, before the reason, when giving the $what fails -- a template.")
    }

    /** The `$defs` of the definition schema, under [WFD.namespace]. */
    fun defs(cxt: KdrCxtBase): Map<String, Any?> = schemaDefs(cxt, WFD.namespace) {
        type(WFD.traitRefType) {
            type = SCT.kObject
            description = "One trait a task collects, and whether an entry of it is required for completeness -- or one it " +
                "only shows, once the form has a value for it."
            property(WFD.traitId, "The trait this task collects.", required = true)
            property(
                WFD.required,
                "Whether an entry of this trait must be present for the task to be complete; true when absent, unless " +
                    "`${WFD.onlyWithValue}` is true.",
            ) { type = SCT.boolean }
            property(
                WFD.onlyWithValue,
                "Whether the task shows the trait only once the form has a value for it, and then read-only: for a trait " +
                    "another workflow collects first. The task never saves the trait, so it can't also be required. Without " +
                    "this, an optional trait is always shown, and can be filled in here.",
            ) {
                type = SCT.boolean
                allowCoerce = false
            }
        }
        type(WFD.saveType) {
            type = SCT.kObject
            description = "One way a task is saved: the button's label, and what pressing it does."
            property(WFD.id, "Stable id of this save, unique within the task.", required = true)
            property(WFD.label, "What the save is called -- a template, evaluated in two passes.", required = true)
            property(WFD.kind, "What the save does.", required = true) { options(WfSaveKind.entries) }
        }
        type(WFD.layoutType) {
            type = SCT.kObject
            description = "The minimum a page needs to draw a task."
            property(WFD.order, "Trait ids in the order they are drawn; traits not named follow in declaration order.") {
                type = SCT.array
                allowCoerce = true
                items { type = SCT.string }
            }
            property(WFD.edit, "How the task's traits are edited.") { options(WfEditMode.entries) }
        }
        type(WFD.eligibilityType) {
            type = SCT.kObject
            description = "One eligibility test of a normal workflow: a cfact requirement and the reason shown when it is not met."
            property(WFD.id, "Stable id of this test, unique within the workflow; what a stored failure records.", required = true)
            commentProperty()
            property(WFD.test, "The cfact expression a form's cfacts must match for this test to pass.", required = true)
            property(WFD.explanation, "Why the form is not eligible when the test fails -- a template, evaluated in two passes.", required = true)
        }
        type(WFD.formFactType) {
            type = SCT.kObject
            description = "One form-fact rule of a normal workflow: a fact it gives the form, and when."
            property(
                WFD.cfact,
                "The fact given to the form: the platform's finished or ownerOnly, or one the client declares about a form.",
                required = true,
            )
            property(WFD.kWhen, "The cfact expression over the workflow's current cfacts that gives it.", required = true)
        }
        type(WFD.approvalStepType) {
            type = SCT.kObject
            description = "One step of an ordered approval: who may give it, the copy around its button, and who it waits on."
            property(WFD.id, "The step's id, unique in its task, and not the task's own: what its record is kept under.", required = true)
            property(WFD.label, "What the record shows once the step is given -- a template, like a task's label.")
            property(WFD.prompt, "The text above the step's button -- a template, evaluated in two passes.", required = true)
            property(WFD.button, "The step's button text -- a template, evaluated in two passes.", required = true)
            property(
                WFD.approveWhen,
                "Who may give the step: a cfact expression over the caller's task and viewer facts and kdr:isOwner. " +
                    "Absent means a reviewer who does not own the form (${WfApproval.defaultApproveWhen}).",
            )
            property(WFD.waiting, "Who the step waits on, for whoever cannot give it -- a template, like a label.")
            approvalWordProperties("step")
            property(WFD.cfact, "A cfact the workflow gains once this step is given, before the approval's own.")
        }
        type(WFD.approvalType) {
            type = SCT.kObject
            description = "What makes a task an approval task: the cfact an approval emits, and the copy around its button."
            property(WFD.cfact, "The cfact the workflow gains once this task is approved.", required = true)
            property(
                WFD.prompt,
                "The text above the approve button -- a template, evaluated in two passes. Required without steps; with " +
                    "steps, each step has its own.",
            )
            property(
                WFD.button,
                "The approve button's own text -- a template, evaluated in two passes. Required without steps; with steps, " +
                    "each step has its own.",
            )
            property(
                WFD.approveWhen,
                "Who may approve: a cfact expression over the caller's task and viewer facts and kdr:isOwner. Absent means " +
                    "a reviewer who does not own the form (${WfApproval.defaultApproveWhen}). With steps, each step has its own.",
            )
            property(
                WFD.label,
                "What the record shows once the approval is given, before who gave it and when -- a template, like a task's " +
                    "label. Absent, \"Approved\". With steps, each step has its own.",
            )
            property(
                WFD.waiting,
                "Who the approval waits on, for whoever cannot give it, on the form and in the forms list -- a template, like " +
                    "a label. With steps, each step has its own.",
            )
            approvalWordProperties("approval", "With steps, each step has its own.")
            property(
                WFD.steps,
                "The approval's ordered steps, each given by a person in turn. Absent, the approval is given at once.",
            ) {
                type = SCT.array
                items { ref(WFD.approvalStepType) }
            }
            property(
                WFD.showTasks,
                "The tasks whose traits the approval shows, read-only, above its prompt. Absent means the nearest earlier " +
                    "task that collects traits; empty shows none. Not beside showTraits.",
            ) {
                type = SCT.array
                items { type = SCT.string }
            }
            property(
                WFD.showTraits,
                "The traits the approval shows, read-only, above its prompt, by id, from the form's entries whichever " +
                    "workflow collected them -- in place of the tasks' traits it would otherwise show. Not beside showTasks.",
            ) {
                type = SCT.array
                items { type = SCT.string }
            }
            property(
                WFD.reverseOnEdit,
                "True to have a save that changes a trait the approval shows reverse it, with every later step and " +
                    "approval, so it is given again on what was changed. Absent, an approval stands whatever is edited after it.",
            ) {
                type = SCT.boolean
            }
            property(
                WFD.removesTraits,
                "The traits, by id, removed from the form when the approval is taken away once it was given: by an " +
                    "administrator's reversal, by an edit that reverses it, or by withdrawing the form from the workflow. For " +
                    "data that means something only while the approval stands. Absent, the form's data is left as it is.",
            ) {
                type = SCT.array
                items { type = SCT.string }
            }
            property(
                WFD.types,
                "The approval's own alterations of types, by qualified type name, in the shape a workflow's take: a field " +
                    "layout (g-layout) for what it shows, over the workflow's, on the approval alone.",
            ) {
                type = SCT.kObject
            }
            property(
                WFD.typeBasis,
                "For each layout entry the approval alters, the entry it replaced when it was made, by type name and then field.",
            ) {
                type = SCT.kObject
            }
        }
        type(WFD.lockType) {
            type = SCT.kObject
            description = "A trait lock: while the form is engaged and the condition holds, only the named task's savers may change the trait, unless a write overrides it."
            property(WFD.traitId, "The trait locked.", required = true)
            property(WFD.kWhen, "When it holds, beyond the form being engaged: a cfact expression over the form's and the workflow's facts.", required = true)
            property(WFD.writableVia, "The task, collecting the trait, whose savers the lock exempts.", required = true)
            property(WFD.overrideWhen, "Who may override it: a cfact expression over the writer's request facts. Absent means nobody.")
        }
        type(WFD.taskType) {
            type = SCT.kObject
            description = "One task of a workflow: the traits it collects and the saves it offers -- or, with an approval, none, completed by a reviewer."
            property(WFD.id, "Stable id of this task, unique within the workflow.", required = true)
            commentProperty()
            property(WFD.label, "What the task is called -- a template, evaluated in two passes.", required = true)
            property(WFD.traits, "The traits this task collects.", required = true) {
                type = SCT.array
                allowCoerce = true
                items { ref(WFD.traitRefType) }
            }
            property(
                WFD.ftypeTraits,
                "A creation or core details workflow task's: whether it also collects the traits of its form's type, after " +
                    "those it lists, leaving out any another task of the workflow lists. At most one task of a workflow.",
            ) {
                type = SCT.boolean
                allowCoerce = false
            }
            property(WFD.saves, "The saves this task offers.", required = true) {
                type = SCT.array
                allowCoerce = true
                items { ref(WFD.saveType) }
            }
            property(WFD.layout, "How the task is drawn; declaration order and inline editing when absent.") {
                ref(WFD.layoutType)
            }
            property(WFD.functions, "Task-scoped function usages (e.g. prefillData); each a { fn, ... } block validated by its own kind.") {
                type = SCT.array
                allowCoerce = true
                items { type = SCT.kObject }
            }
            property(WFD.approval, "Makes this an approval task: it collects no traits and is complete when a reviewer approves it.") {
                ref(WFD.approvalType)
            }
            property(WFD.display, "How the task is shown: a display branch (mode, text, disabled), or a selector choosing among several by the caller's task facts.") {
                type = SCT.kObject
                additionalProperties = true
            }
            property(WFD.saveWhen, "A normal workflow task's rule for who may save it: a cfact expression over the caller's task and viewer facts. Absent means anyone who can see the form.")
            property(
                WFD.doneWhen,
                "A normal workflow task's rule for when its work is finished: a script expression over the fields of the traits it " +
                    "collects, written bare (finished). Until it comes out true the task is not complete, so it can be saved as " +
                    "a draft, and a save that makes it false again reopens it. Each field it reads is one that exactly one of " +
                    "the task's traits has, and not one the server computes. A field not filled in yet is null. Absent, the " +
                    "task is complete once its required traits are there.",
            )
            property(
                WFD.keyword,
                "A normal workflow task's search keyword: what kind of action its call to action asks for. An approval task " +
                    "carries 'review' without saying so.",
            ) {
                CTAK.all.forEach { option(it) }
            }
        }
        type(WFD.defType) {
            type = SCT.kObject
            description = "A workflow definition: how it is entered, and its tasks."
            property(WFD.workflowId, "The workflow's base name; its client comes from the bundle declaring it.", required = true)
            property(WFD.entry, "How the workflow is entered.", required = true) { options(WfEntry.entries) }
            commentProperty()
            property(WFD.label, "What the workflow is called -- a page's title, a template evaluated in two passes like a task's label. Optional; absent, a page uses its own generic title.")
            property(WFD.tasks, "The tasks, in presentation order.", required = true) {
                type = SCT.array
                allowCoerce = true
                items { ref(WFD.taskType) }
            }
            property(WFD.functions, "Workflow-global function usages (e.g. cfactCalc); each a { fn, ... } block validated by its own kind.") {
                type = SCT.array
                allowCoerce = true
                items { type = SCT.kObject }
            }
            property(WFD.eligibility, "A normal workflow's eligibility tests, in the order their reasons are listed. Every one is evaluated; an empty list of failures means eligible.") {
                type = SCT.array
                allowCoerce = true
                items { ref(WFD.eligibilityType) }
            }
            property(WFD.formFacts, "A normal workflow's form-fact rules: the facts it gives the form while the form is engaged.") {
                type = SCT.array
                allowCoerce = true
                items { ref(WFD.formFactType) }
            }
            property(WFD.locks, "A normal workflow's trait locks: what the form's data may not change while it is engaged, and who is exempt or may override.") {
                type = SCT.array
                allowCoerce = true
                items { ref(WFD.lockType) }
            }
            property(WFD.types, "The workflow's alterations of types, by qualified type name: each the shape a client's alteration takes, for this workflow's pages only. For now each holds a field layout (g-layout) and nothing else.") {
                type = SCT.kObject
            }
            property(WFD.typeBasis, "For each altered layout entry, the inherited entry it replaced when it was made, by type name and then field -- what a page compares to say the shared copy has changed since.") {
                type = SCT.kObject
            }
            property(WFD.fromTemplate, "The global workflow this one was made from, by its rooted id. Stored, such a workflow is an overlay of the template's current definition.")
            property(
                WFD.highlightStart,
                "A normal workflow's: whether its Start is highlighted, as their turn, for whoever could act on its first " +
                    "task, while a form is eligible for it and not yet in it. It never decides who may engage.",
            ) {
                type = SCT.boolean
                allowCoerce = false
            }
            property(
                WFD.ftypes,
                "A normal workflow's: the form types it is for, by id. A form of another type, or of none, does not have " +
                    "the workflow at all; that is not eligibility, whose failures are shown with their reasons. Left out, it " +
                    "is for every form.",
            ) {
                type = SCT.array
                uniqueItems = true
                items { type = SCT.string }
            }
        }
    }

    // Parsed once and kept: the schema is a constant of the runtime, and a definition arriving mid-run should
    // not reparse it. A benign race on first use produces the same value twice.
    private var parsed: Map<String, SchType>? = null

    /** The compiled types, keyed by qualified name (`wfdef.WfDef`). */
    fun types(cxt: KdrCxtBase): Map<String, SchType> =
        parsed ?: parseSchemaTypes(defs(cxt)).also { parsed = it }

    /** The compiled definition type. */
    fun defType(cxt: KdrCxtBase): SchType = types(cxt).getValue("${WFD.namespace}.${WFD.defType}")
}

/**
 * A workflow definition back as its JSON form (issue #613): the inverse of [parseWfDef], so a definition built
 * in source can be stored and read back through the same parser. It mirrors what [WfDefBuilder]/[WfTaskBuilder]
 * emit exactly -- the same keys, `enum.name` for every enum -- because that shape is the one [parseWfDef]
 * accepts; a divergence would store a definition that no longer round-trips. Pure over the model, so it lives
 * beside the parser rather than in a service.
 */
fun WfDef.toJsonMap(): Map<String, Any?> = buildMap {
    put(WFD.workflowId, workflowId)
    put(WFD.entry, entry.name)
    comment?.let { put(SCH.dComment, it) }
    fromTemplate?.let { put(WFD.fromTemplate, it) }
    // Emitted when set, as the builder does -- a stored definition that dropped it would lose its page title.
    if (label.isNotEmpty()) put(WFD.label, label)
    if (highlightStart) put(WFD.highlightStart, true)
    ftypes?.let { put(WFD.ftypes, it) }
    put(
        WFD.tasks,
        tasks.map { task ->
            buildMap {
                put(WFD.id, task.id)
                task.comment?.let { put(SCH.dComment, it) }
                put(WFD.label, task.label)
                put(WFD.traits, task.traits.map { it.toJsonMap() })
                if (task.ftypeTraits) put(WFD.ftypeTraits, true)
                put(WFD.saves, task.saves.map { linkedMapOf(WFD.id to it.id, WFD.label to it.label, WFD.kind to it.kind.name) })
                task.layout?.let { put(WFD.layout, linkedMapOf(WFD.order to it.order, WFD.edit to it.edit.name)) }
                // A usage re-emits its own initialization data, so a code-built and a stored definition
                // round-trip identically (issue #677).
                if (task.functionUsages.isNotEmpty()) put(WFD.functions, task.functionUsages.map { it.toJsonMap() })
                task.approval?.let {
                    put(
                        WFD.approval,
                        linkedMapOf<String, Any?>(WFD.cfact to it.cfact).apply {
                            if (it.steps.isEmpty()) {
                                put(WFD.prompt, it.prompt)
                                put(WFD.button, it.button)
                            }
                            it.label?.let { label -> put(WFD.label, label) }
                            it.waiting?.let { waiting -> put(WFD.waiting, waiting) }
                            putAll(it.words.toJsonMap())
                            it.approveWhen?.let { rule -> put(WFD.approveWhen, rule) }
                            it.showTasks?.let { shown -> put(WFD.showTasks, shown) }
                            it.showTraits?.let { shown -> put(WFD.showTraits, shown) }
                            if (it.reverseOnEdit) put(WFD.reverseOnEdit, true)
                            if (it.removesTraits.isNotEmpty()) put(WFD.removesTraits, it.removesTraits)
                            if (it.steps.isNotEmpty()) put(WFD.steps, it.steps.map { step -> step.toJsonMap() })
                            if (it.typeAlterations.isNotEmpty()) put(WFD.types, it.typeAlterations)
                            if (it.typeBasis.isNotEmpty()) put(WFD.typeBasis, it.typeBasis)
                        },
                    )
                }
                task.display?.let { put(WFD.display, it) }
                task.saveWhen?.let { put(WFD.saveWhen, it) }
                task.doneWhen?.let { put(WFD.doneWhen, it.text) }
                task.keyword?.let { put(WFD.keyword, it) }
            }
        },
    )
    if (functionUsages.isNotEmpty()) put(WFD.functions, functionUsages.map { it.toJsonMap() })
    if (eligibility.isNotEmpty()) put(WFD.eligibility, eligibility.map { it.toJsonMap() })
    if (formFacts.isNotEmpty()) {
        put(WFD.formFacts, formFacts.map { linkedMapOf(WFD.cfact to it.cfact, WFD.kWhen to it.whenExpr) })
    }
    if (locks.isNotEmpty()) put(WFD.locks, locks.map { it.toJsonMap() })
    if (typeAlterations.isNotEmpty()) put(WFD.types, typeAlterations)
    if (typeBasis.isNotEmpty()) put(WFD.typeBasis, typeBasis)
}

/**
 * Reads a workflow definition from its JSON form: validates and coerces [raw] against [WfDefSchema], refusing
 * it with every failure named, then builds the [WfDef] -- whose own constructor checks the structural rules
 * a schema cannot state (unique ids, the creation shape).
 */
fun parseWfDef(cxt: KdrCxtBase, raw: Map<String, Any?>, templateOverlay: Map<String, Any?>? = null): WfDef {
    val result = coerceAndValidate(WfDefSchema.defType(cxt), raw)
    if (result.failures.isNotEmpty()) {
        val id = raw[WFD.workflowId].toOptStr() ?: "(no id)"
        throw KdrException.mkConv(
            "Workflow definition '$id' is not valid: " +
                result.failures.joinToString("; ") { "${it.path.ifEmpty { "(root)" }}: ${it.message}" },
        )
    }
    // A function's own `{fn, ...}` shape is validated by its kind in `base:common`, not here: the kernel keeps
    // each usage as data and the common second pass resolves it once the creation registry is complete (#677).
    fun usagesOf(raw: Any?): List<WfFunctionUsage> = raw.toJsonListOfMaps().map { WfFunctionUsage(it) }
    val m = result.value.toJsonMapOrEmpty()
    return WfDef(
        workflowId = m[WFD.workflowId].toOptStr() ?: "",
        entry = enumNamed(WfEntry.entries, m[WFD.entry]),
        label = m[WFD.label].toOptStr() ?: "",
        comment = m[SCH.dComment].toOptStr(),
        highlightStart = m[WFD.highlightStart] == true,
        ftypes = m[WFD.ftypes]?.let { list -> (list as? List<*>).orEmpty().mapNotNull { it.toOptStr() } },
        tasks = m[WFD.tasks].toJsonListOfMaps().map { t ->
            WfTask(
                id = t[WFD.id].toOptStr() ?: "",
                label = t[WFD.label].toOptStr() ?: "",
                traits = t[WFD.traits].toJsonListOfMaps().map { WfTraitRef.of(it) },
                saves = t[WFD.saves].toJsonListOfMaps().map { s ->
                    WfSave(s[WFD.id].toOptStr() ?: "", s[WFD.label].toOptStr() ?: "", enumNamed(WfSaveKind.entries, s[WFD.kind]))
                },
                layout = (t[WFD.layout] as? Map<*, *>)?.let { l ->
                    val lm = l.toJsonMapOrEmpty()
                    WfLayout(
                        order = (lm[WFD.order] as? List<*>)?.mapNotNull { it.toOptStr() } ?: emptyList(),
                        edit = lm[WFD.edit]?.let { enumNamed(WfEditMode.entries, it) } ?: WfEditMode.inline,
                    )
                },
                functionUsages = usagesOf(t[WFD.functions]),
                approval = (t[WFD.approval] as? Map<*, *>)?.let { a ->
                    val am = a.toJsonMapOrEmpty()
                    WfApproval(
                        am[WFD.cfact].toOptStr() ?: "", am[WFD.prompt].toOptStr() ?: "", am[WFD.button].toOptStr() ?: "",
                        // Blank arrives absent, as a blank saveWhen does: the default rule.
                        approveWhen = am[WFD.approveWhen].toOptStr(),
                        // Absent is the default; an empty list shows none.
                        showTasks = (am[WFD.showTasks] as? List<*>)?.mapNotNull { it.toOptStr() },
                        steps = (am[WFD.steps] as? List<*>).orEmpty().map { s ->
                            val sm = s.toJsonMapOrEmpty()
                            WfApprovalStep(
                                sm[WFD.id].toOptStr() ?: "", sm[WFD.label].toOptStr(), sm[WFD.prompt].toOptStr() ?: "",
                                sm[WFD.button].toOptStr() ?: "", sm[WFD.approveWhen].toOptStr(), sm[WFD.waiting].toOptStr(),
                                sm[WFD.cfact].toOptStr(), WfApprovalWords.of(sm),
                            )
                        },
                        showTraits = (am[WFD.showTraits] as? List<*>)?.mapNotNull { it.toOptStr() },
                        typeAlterations = am[WFD.types].toJsonMapOrEmpty().mapValues { it.value.toJsonMapOrEmpty() },
                        typeBasis = am[WFD.typeBasis].toJsonMapOrEmpty().mapValues { it.value.toJsonMapOrEmpty() },
                        reverseOnEdit = am[WFD.reverseOnEdit] == true,
                        removesTraits = (am[WFD.removesTraits] as? List<*>).orEmpty().mapNotNull { it.toOptStr() },
                        label = am[WFD.label].toOptStr(),
                        waiting = am[WFD.waiting].toOptStr(),
                        words = WfApprovalWords.of(am),
                    )
                },
                display = (t[WFD.display] as? Map<*, *>)?.toJsonMapOrEmpty(),
                // A blank rule arrives absent -- the schema layer reads a blank optional string that way -- which is
                // "anyone who can see the form", the same as leaving it out.
                saveWhen = t[WFD.saveWhen].toOptStr(),
                comment = t[SCH.dComment].toOptStr(),
                keyword = t[WFD.keyword].toOptStr(),
                ftypeTraits = t[WFD.ftypeTraits] == true,
                // Blank arrives absent too.
                doneWhen = t[WFD.doneWhen].toOptStr()?.let { WfDoneWhen(it) },
            )
        },
        functionUsages = usagesOf(m[WFD.functions]),
        eligibility = m[WFD.eligibility].toJsonListOfMaps().map { e ->
            WfEligibility(
                e[WFD.id].toOptStr() ?: "",
                e[WFD.test].toOptStr() ?: "",
                e[WFD.explanation].toOptStr() ?: "",
                e[SCH.dComment].toOptStr(),
            )
        },
        formFacts = m[WFD.formFacts].toJsonListOfMaps().map { r ->
            WfFormFact(r[WFD.cfact].toOptStr() ?: "", r[WFD.kWhen].toOptStr() ?: "")
        },
        locks = m[WFD.locks].toJsonListOfMaps().map { l ->
            WfLock(
                traitId = l[WFD.traitId].toOptStr() ?: "",
                whenExpr = l[WFD.kWhen].toOptStr() ?: "",
                writableVia = l[WFD.writableVia].toOptStr() ?: "",
                overrideWhen = l[WFD.overrideWhen].toOptStr(),
            )
        },
        typeAlterations = m[WFD.types].toJsonMapOrEmpty().mapValues { it.value.toJsonMapOrEmpty() },
        typeBasis = m[WFD.typeBasis].toJsonMapOrEmpty().mapValues { it.value.toJsonMapOrEmpty() },
        fromTemplate = m[WFD.fromTemplate].toOptStr(),
        templateOverlay = templateOverlay,
    )
}

/**
 * A trait lock of a normal workflow (issue #857); see [WFD.locks]. [whenExpr] is when it holds beyond the form being
 * engaged; [writableVia] the task whose savers it exempts; [overrideWhen] who may override it, or null for nobody.
 */
class WfLock(val traitId: String, val whenExpr: String, val writableVia: String, val overrideWhen: String? = null) {
    fun toJsonMap(): Map<String, Any?> = buildMap {
        put(WFD.traitId, traitId)
        put(WFD.kWhen, whenExpr)
        put(WFD.writableVia, writableVia)
        overrideWhen?.let { put(WFD.overrideWhen, it) }
    }
}

/**
 * The traits each task restricts with a save rule ([WfTask.saveWhen], issue #856) that no lock of this workflow covers
 * (issue #857), keyed by task id in task order -- empty when every such trait is locked. A save rule governs only the
 * task's own save, so a trait it leaves unlocked can still be changed through the raw editor and the patch endpoint by
 * someone the rule refuses -- almost never what the rule's author meant, so the backend reports each as a config
 * problem, refusing the boot wherever config is checked strictly. A trait's write rule (`GedraTrait.writeWhen`, issue
 * #2065) does not stand in for the lock: it says when the trait may be written, and not by whom.
 */
fun WfDef.unlockedSaveRuleTraits(): Map<String, List<String>> {
    if (entry != WfEntry.normal) return emptyMap()
    val locked = locks.map { it.traitId }.toSet()
    return tasks.filter { it.saveWhen != null }
        .associate { task -> task.id to task.savedTraitIds.filter { it !in locked } }
        .filterValues { it.isNotEmpty() }
}

/** The entry of [entries] whose name is [value]; the schema's closed option list has already admitted it. */
private fun <E : Enum<E>> enumNamed(entries: List<E>, value: Any?): E {
    val name = value.toOptStr()
    return entries.firstOrNull { it.name == name }
        ?: throw KdrException.mkConv("'$name' is not one of ${entries.map { it.name }}.")
}

/**
 * Authors a workflow definition in source (issue #533). It produces the **JSON map**, not the model: the map
 * goes through [parseWfDef] like a definition from any other source, so the builder is a convenience over
 * the data form rather than a second path into the model.
 */
class WfDefBuilder(private val workflowId: String, private val entry: WfEntry) {
    private val tasks = mutableListOf<Map<String, Any?>>()
    private val functions = mutableListOf<Map<String, Any?>>()
    private val eligibility = mutableListOf<Map<String, Any?>>()
    private val formFacts = mutableListOf<Map<String, Any?>>()
    private val locks = mutableListOf<Map<String, Any?>>()
    private val types = linkedMapOf<String, Map<String, Any?>>()

    /**
     * What the workflow is called (issue #719): a page's title over its form. A template like a task's label,
     * so `%{@t("file.namespace.key")}` pulls it from a fragment file and the boot checks the pull resolves.
     * Leave unset for a page's own generic title.
     */
    var label: String? = null

    /** The author's note on the workflow (issue #1135), stored as its `$comment`; it changes nothing. */
    var comment: String? = null

    /**
     * Highlight the workflow's Start for whoever could act on its first task, while a form is eligible for it and not yet
     * in it (issue #1662); see [WFD.highlightStart]. A normal workflow's only.
     */
    var highlightStart: Boolean = false

    /**
     * The form types (ftypes) the workflow is for (issue #1905), by id; see [WFD.ftypes]. A normal workflow's only; null
     * for every form.
     */
    var ftypes: List<String>? = null

    /**
     * Alters the type [typeName] for this workflow's pages (issue #984): [alteration] in the shape a client's
     * alteration takes -- for now a `g-layout` only, merged with the client's layout by field.
     */
    fun alterType(typeName: String, alteration: Map<String, Any?>) {
        types[typeName] = alteration
    }

    /** Declares a task. */
    fun task(id: String, label: String, build: WfTaskBuilder.() -> Unit) {
        tasks.add(WfTaskBuilder(id, label).apply(build).build())
    }

    /**
     * Declares a workflow-global function usage (a `cfactCalc`, e.g.). Takes the function's **initialization
     * data** -- the `{fn, ...}` map a per-`fn` builder in `base:common` emits (issue #677) -- since this builder
     * produces the JSON form and the function's own kind validates it at parse.
     */
    fun function(initData: Map<String, Any?>) {
        functions.add(initData)
    }

    /**
     * An eligibility test (issue #783), in the order the reasons are listed: the form must meet the cfact [test],
     * and [explanation] -- a template, like a label -- says why it is not eligible when it does not.
     */
    fun eligibility(id: String, test: String, explanation: String, comment: String? = null) {
        eligibility.add(WfEligibility(id, test, explanation, comment).toJsonMap())
    }

    /**
     * A form-fact rule (issues #784, #2088): give the form [cfact] -- one of [WSC.declarable], or a fact the client declares
     * about a form -- while [whenExpr] matches the workflow's current cfacts, and only while the form is engaged.
     */
    fun formFact(cfact: String, whenExpr: String) {
        formFacts.add(linkedMapOf(WFD.cfact to cfact, WFD.kWhen to whenExpr))
    }

    /**
     * Locks [traitId] on a form engaged with this workflow (issue #857): while [whenCfacts] -- a cfact expression over
     * the form's facts and the workflow's own -- holds, only whoever may save task [writableVia] (which collects the
     * trait and says who may save it) may change it, by any path. [overrideWhen], over the writer's request facts,
     * says who may override it with an explicit reason; null means nobody.
     */
    fun lock(traitId: String, writableVia: String, whenCfacts: String = "#always", overrideWhen: String? = null) {
        locks.add(WfLock(traitId, whenCfacts, writableVia, overrideWhen).toJsonMap())
    }

    /** The definition as JSON, ready for [parseWfDef]. */
    fun build(): Map<String, Any?> = buildMap {
        put(WFD.workflowId, workflowId)
        put(WFD.entry, entry.name)
        comment?.let { put(SCH.dComment, it) }
        label?.let { put(WFD.label, it) }
        if (highlightStart) put(WFD.highlightStart, true)
        ftypes?.let { put(WFD.ftypes, it) }
        put(WFD.tasks, tasks.toList())
        if (functions.isNotEmpty()) put(WFD.functions, functions.toList())
        if (eligibility.isNotEmpty()) put(WFD.eligibility, eligibility.toList())
        if (formFacts.isNotEmpty()) put(WFD.formFacts, formFacts.toList())
        if (locks.isNotEmpty()) put(WFD.locks, locks.toList())
        if (types.isNotEmpty()) put(WFD.types, types.toMap())
    }
}

/** Authors one task's JSON; see [WfDefBuilder]. */
class WfTaskBuilder(private val id: String, private val label: String) {
    private val traits = mutableListOf<Map<String, Any?>>()
    private val saves = mutableListOf<Map<String, Any?>>()
    private var layout: Map<String, Any?>? = null
    private val functions = mutableListOf<Map<String, Any?>>()
    private var approval: Map<String, Any?>? = null
    private var display: Map<String, Any?>? = null
    private var saveWhen: String? = null
    private var doneWhen: String? = null
    private var keyword: String? = null

    /**
     * Whether the task also collects the traits of its form's type (issue #1903), after those it lists. A creation or core
     * details workflow's, at most one task of it; see [forFtype].
     */
    var ftypeTraits: Boolean = false

    /** The author's note on the task (issue #1135), stored as its `$comment`; it changes nothing. */
    var comment: String? = null

    /**
     * Declares a task-scoped function usage (a `prefillData`, e.g.) -- the `{fn, ...}` initialization data a
     * per-`fn` builder in `base:common` emits (issue #677), validated by its kind at parse.
     */
    fun function(initData: Map<String, Any?>) {
        functions.add(initData)
    }

    /**
     * A trait this task collects; required unless said otherwise -- or, [onlyWithValue], one it shows read-only once the
     * form has a value for it, and never asks for (issue #2071).
     */
    fun trait(traitId: String, required: Boolean? = null, onlyWithValue: Boolean = false) {
        traits.add(WfTraitRef(traitId, required, onlyWithValue).toJsonMap())
    }

    /** A save this task offers. */
    fun save(id: String, label: String, kind: WfSaveKind = WfSaveKind.create) {
        saves.add(linkedMapOf(WFD.id to id, WFD.label to label, WFD.kind to kind.name))
    }

    /**
     * Makes this an **approval task** (issue #787): no traits and no saves -- a reviewer approves it, which emits
     * [cfact] into the workflow's cfacts. [prompt] is the text above the button and [button] the button's; both are
     * templates, like a label. [approveWhen] says who may approve (issue #1595); left out, a reviewer who does not own
     * the form ([WfApproval.defaultApproveWhen]). [showTasks] names the tasks whose traits it shows above its prompt
     * (issue #1695); left out, the nearest earlier task that collects traits. [showTraits] names the traits it shows
     * instead (issue #1875), never beside [showTasks]. [reverseOnEdit] has a save that changes what it shows reverse it
     * (issue #2054). [removesTraits] names the traits removed from the form when it is taken away (issue #2067). [label]
     * (what its record says once given), [waiting] (who it waits on), and [words] say an approval that is something else,
     * such as a commit, in its own words (issue #2017).
     */
    fun approval(
        cfact: String,
        prompt: String,
        button: String,
        approveWhen: String? = null,
        showTasks: List<String>? = null,
        showTraits: List<String>? = null,
        reverseOnEdit: Boolean = false,
        removesTraits: List<String> = emptyList(),
        label: String? = null,
        waiting: String? = null,
        words: WfApprovalWords = WfApprovalWords(),
    ) {
        approval = linkedMapOf<String, Any?>(WFD.cfact to cfact, WFD.prompt to prompt, WFD.button to button).apply {
            label?.let { put(WFD.label, it) }
            waiting?.let { put(WFD.waiting, it) }
            putAll(words.toJsonMap())
            approveWhen?.let { put(WFD.approveWhen, it) }
            showTasks?.let { put(WFD.showTasks, it) }
            showTraits?.let { put(WFD.showTraits, it) }
            if (reverseOnEdit) put(WFD.reverseOnEdit, true)
            if (removesTraits.isNotEmpty()) put(WFD.removesTraits, removesTraits)
        }
    }

    /**
     * Makes this an approval task given in **ordered steps** (issue #1702): each of [steps] by a person in turn, then
     * [cfact] once every one is given. [showTasks], [showTraits], [reverseOnEdit], and [removesTraits] as for a single
     * approval; the traits are removed when one that had every step given loses any of them.
     */
    fun approvalSteps(
        cfact: String,
        steps: List<WfApprovalStep>,
        showTasks: List<String>? = null,
        showTraits: List<String>? = null,
        reverseOnEdit: Boolean = false,
        removesTraits: List<String> = emptyList(),
    ) {
        approval = linkedMapOf<String, Any?>(WFD.cfact to cfact).apply {
            showTasks?.let { put(WFD.showTasks, it) }
            showTraits?.let { put(WFD.showTraits, it) }
            if (reverseOnEdit) put(WFD.reverseOnEdit, true)
            if (removesTraits.isNotEmpty()) put(WFD.removesTraits, removesTraits)
            put(WFD.steps, steps.map { it.toJsonMap() })
        }
    }

    /**
     * Who may save the task (issue #856): [cfacts], a cfact expression over the caller's task facts and viewer facts
     * -- `kdr:reviewer` from a `userHasLabel` function on this task, say. The save endpoint refuses anyone it does not
     * admit, and the view tells the page whether the caller may, so the page offers Save only where it can succeed.
     * A normal workflow's task only.
     */
    fun saveWhen(cfacts: String) {
        saveWhen = cfacts
    }

    /**
     * When the task's work is finished (issue #2053): [script], a script expression over the fields of the traits it
     * collects -- `finished`, a yes/no field, say. Until it comes out true the task stays the call to action, so whoever
     * may save it can keep saving drafts, and a save that makes it false opens the task again. A normal workflow's task only.
     */
    fun doneWhen(script: String) {
        doneWhen = script
    }

    /**
     * The search keyword ([CTAK]) the task's call to action carries while it is the CTA (issue #1594) -- what kind of
     * action it asks for. An approval task carries [CTAK.review] without this. A normal workflow's task only.
     */
    fun keyword(keyword: String) {
        this.keyword = keyword
    }

    /**
     * How the task is shown (issue #788): the branches [WfDisplayBuilder] collects, tried **in order** against the
     * caller's task facts -- the first whose condition holds is what the view delivers.
     */
    fun display(build: WfDisplayBuilder.() -> Unit) {
        display = WfDisplayBuilder().apply(build).build()
    }

    /** How the task is drawn; traits not named in [order] follow in declaration order. */
    fun layout(order: List<String>, edit: WfEditMode = WfEditMode.inline) {
        layout = linkedMapOf(WFD.order to order, WFD.edit to edit.name)
    }

    fun build(): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>(WFD.id to id)
        comment?.let { out[SCH.dComment] = it }
        out[WFD.label] = label
        out[WFD.traits] = traits.toList()
        if (ftypeTraits) out[WFD.ftypeTraits] = true
        out[WFD.saves] = saves.toList()
        layout?.let { out[WFD.layout] = it }
        if (functions.isNotEmpty()) out[WFD.functions] = functions.toList()
        approval?.let { out[WFD.approval] = it }
        display?.let { out[WFD.display] = it }
        saveWhen?.let { out[WFD.saveWhen] = it }
        doneWhen?.let { out[WFD.doneWhen] = it }
        keyword?.let { out[WFD.keyword] = it }
        return out
    }
}

/**
 * Authors a task's display selector (issue #788): branches tried in the order they are declared, the first whose
 * cfact expression the caller's task facts satisfy winning. It produces the UiBlock selector shape --
 * `{select: [{cfactExpression, mode, text, disabled}, ...]}` -- so the resolver needs no workflow knowledge.
 */
class WfDisplayBuilder {
    private val branches = mutableListOf<Map<String, Any?>>()

    /** A branch shown when [cfacts] -- a cfact expression -- matches the caller's task facts. */
    fun whenCfacts(cfacts: String, build: WfDisplayBranchBuilder.() -> Unit) {
        branches.add(WfDisplayBranchBuilder(cfacts).apply(build).build())
    }

    /** The unguarded last branch: shown when nothing before it matched. */
    fun otherwise(build: WfDisplayBranchBuilder.() -> Unit) {
        branches.add(WfDisplayBranchBuilder(null).apply(build).build())
    }

    fun build(): Map<String, Any?> = linkedMapOf(UIB.select to branches.toList())
}

/** One display branch; see [WfDisplayBuilder]. */
class WfDisplayBranchBuilder(private val cfacts: String?) {
    private var mode: String = WDSP.defaultMode
    private var text: String? = null

    /**
     * Show the task greyed, and its rail link not clickable. A disabled [text] branch is also the reason the forms list
     * gives for a save the task's rule keeps the caller from (issue #2088).
     */
    var disabled: Boolean = false

    /** Show [template] in place of the task's own rendering. */
    fun text(template: String) {
        mode = WDSP.textMode
        text = template
    }

    /** Show the task's own rendering -- the default, and what an approval's reviewer is given. */
    fun defaultRendering() {
        mode = WDSP.defaultMode
        text = null
    }

    fun build(): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        cfacts?.let { put(UIB.cfactExpression, it) }
        put(WDSP.mode, mode)
        text?.let { put(WDSP.text, it) }
        if (disabled) put(WDSP.disabled, true)
    }
}

/**
 * Task status, **derived** (issue #533) -- the one idea kept from the #381 engine: computed from the form's entries,
 * never authored. The parts that do not depend on who is looking are stored as derived values in the form's gedra
 * states (the CTA's status, `WFS.ctaStatus`; the core details completion entry) so a search can filter on them without
 * recomputing; anything that depends on the acting user is computed per request.
 *
 * Completeness is **presence of an entry, not a judgment of its content**: a required trait is satisfied when
 * an entry of that trait is present with a non-null [GE.data], whatever shape that data takes. A trait whose
 * payload is legitimately empty must be able to satisfy a gate, or the save is blocked forever; judging
 * content is what validity (issue #700, judged beside this in `WorkflowTaskStatus`) and review are for. The one
 * exception is a task that says when its work is finished ([WfTask.doneWhen], issue #2053): it is complete only once its
 * data says so too, which is an answer its author asked for rather than a judgment of the rest. Pure over plain
 * maps, so the frontend can run the identical check against a draft.
 */
object WfEngine {
    /** The [requiredTraitIds] no entry in [entries] satisfies, in the order given. */
    fun missingTraits(requiredTraitIds: List<String>, entries: List<Map<String, Any?>>): List<String> {
        val satisfied = entries.mapNotNull { entry ->
            if (entry[GE.data] != null) entry[GE.traitId].toOptStr() else null
        }.toSet()
        return requiredTraitIds.filter { it !in satisfied }
    }

    /**
     * The traits [entries] hold a **value** for (issue #2071): an entry with something a person gave in its data. What
     * [WfTraitRef.onlyWithValue] goes by. A form that draws an optional trait stores it untouched, so none of these is one:
     * an empty entry (`{}`), empty text, an empty list or object, and a field of the trait the server fills in itself
     * ([filledByServer], by trait id: a derived value, a counter's id, what a `g-onWrite` function writes).
     */
    fun traitsWithValue(
        entries: List<Map<String, Any?>>,
        filledByServer: (traitId: String) -> Set<String> = { emptySet() },
    ): Set<String> = entries.mapNotNullTo(LinkedHashSet()) { entry ->
        val traitId = entry[GE.traitId].toOptStr() ?: return@mapNotNullTo null
        val data = entry[GE.data] as? Map<*, *> ?: return@mapNotNullTo null
        val filled = filledByServer(traitId)
        traitId.takeIf { data.any { (field, value) -> field !in filled && holdsValue(value) } }
    }

    /** Whether [value] is something given rather than nothing: not null, empty text, or an empty list or object. */
    private fun holdsValue(value: Any?): Boolean = when (value) {
        null -> false
        is String -> value.isNotBlank()
        is Map<*, *> -> value.values.any { holdsValue(it) }
        is List<*> -> value.any { holdsValue(it) }
        else -> true
    }

    /**
     * Whether [entries] say [task]'s work is finished ([WfTask.doneWhen], issue #2053): true of a task that declares no such
     * rule. [onFault] is told of a rule that could not be judged, which is not finished.
     */
    fun saysFinished(task: WfTask, entries: List<Map<String, Any?>>, onFault: (KdrException) -> Unit = {}): Boolean {
        val rule = task.doneWhen ?: return true
        val data = entries.filter { e -> task.traits.any { it.traitId == e[GE.traitId].toOptStr() } }.map { it[GE.data].toJsonMapOrEmpty() }
        return rule.holds(data, onFault)
    }

    /** Whether every required trait of [task] is present in [entries], and they say its work is finished ([saysFinished]). */
    fun taskComplete(task: WfTask, entries: List<Map<String, Any?>>): Boolean =
        missingTraits(task.requiredTraitIds, entries).isEmpty() && saysFinished(task, entries)
}

/**
 * The keys of one task **display branch** (issue #788) -- what a [WFD.display] selector chooses among, and what the
 * view delivers for the frontend to draw.
 */
@Suppress("ConstPropertyName")
object WDSP {
    /** How the task is drawn: [textMode] or [defaultMode]; [defaultMode] when absent. */
    const val mode = "mode"

    /** [mode]: draw [text] in place of the task's own rendering. */
    const val textMode = "text"

    /** [mode]: draw the task's own rendering -- its traits and saves, or an approval task's button. */
    const val defaultMode = "default"

    /** The modes a branch may name. */
    val modes: Set<String> = setOf(textMode, defaultMode)

    /**
     * The text a [textMode] branch shows -- a template like a label: `%{…}` pulls resolve on the backend, and
     * `${'$'}{…}` is left for the frontend to substitute from the task view's own data (an approval's
     * `approvedByName`, say), per the layout rule that frontend substitution lives only in a layout.
     */
    const val text = "text"

    /**
     * Whether the task is shown disabled -- greyed, and its rail link not clickable. A disabled text branch is also the
     * reason the forms list gives for a save the task's rule keeps the caller from (issue #2088).
     */
    const val disabled = "disabled"
}

/**
 * The target facts about one task (issue #533) -- what a view passes to the cfact registry's `assemble`
 * beside the request's own facts, so a selector can choose on them. Today that is a task's display selector
 * (issue #788); selectors are to come down to field layouts too, choosing which one a task's traits render with.
 *
 * [WFC.taskAvailable] is **always present**: a placeholder that keeps the shape visible until availability
 * rules (dates, prior tasks) exist. Said here so nobody reads it as computed. [WFC.isCta] is the caller's to
 * say (issue #785): which task is the CTA is a judgment over the whole task list, and content validity, which
 * needs the client's schema -- neither is this one task's to decide. So is `approved`, for an **approval task**
 * (issue #787): it collects no traits, so trait presence would call it complete before anyone approved it --
 * its completion is the approval, which lives in the form's state. An approved approval task also carries its
 * **own approval cfact** (issue #788), so a display selector can say `acmeAuditApproved` rather than the
 * generic `kdr:taskComplete`.
 */
object WfTaskFacts {
    fun of(
        task: WfTask,
        entries: List<Map<String, Any?>>,
        isCta: Boolean = false,
        approved: Boolean = false,
        /** The cfacts of the steps given so far (issue #1702), present while the approval is not yet whole. */
        stepCfacts: Set<String> = emptySet(),
    ): Set<String> {
        val facts = LinkedHashSet<String>()
        facts.add(WFC.taskAvailable)
        val complete = if (task.approval != null) approved else WfEngine.taskComplete(task, entries)
        if (complete) {
            facts.add(WFC.taskComplete)
        }
        if (approved) {
            task.approval?.let { facts.add(it.cfact) }
        }
        facts.addAll(stepCfacts)
        if (isCta) {
            facts.add(WFC.isCta)
        }
        return facts
    }
}
