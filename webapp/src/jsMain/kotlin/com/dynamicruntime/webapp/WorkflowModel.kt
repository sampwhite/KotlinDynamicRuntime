package com.dynamicruntime.webapp

import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.gedra.DSV
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.gedra.GSRC
import com.dynamicruntime.common.gedra.headingLine
import com.dynamicruntime.common.gedra.workflow.CDF
import com.dynamicruntime.common.gedra.workflow.WDSP
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfApprovalWords
import com.dynamicruntime.common.gedra.workflow.WfDoneWhen
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfPhase
import com.dynamicruntime.common.gedra.workflow.approvalName
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SLDM
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.SchLayout
import com.dynamicruntime.common.schema.SchLayoutMode
import com.dynamicruntime.common.schema.SchLayoutField
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseDeliveredLayouts
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.schema.refName
import com.dynamicruntime.common.util.analyzeTemplate
import com.dynamicruntime.common.util.formatDayPart
import com.dynamicruntime.common.util.parseDateOrNull
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.util.humanizeFieldName
import com.dynamicruntime.common.gedra.workflow.LockNames
import com.dynamicruntime.common.gedra.workflow.TraitLockCopy
import com.dynamicruntime.common.gedra.workflow.WriteRuleNames
import com.dynamicruntime.common.util.joinAsPhrase
import com.dynamicruntime.common.gedra.workflow.WfSaveKind

/**
 * The frontend's model of a resolved workflow (issue #536) — the `/gedra/workflow/view` response parsed into what the
 * create page, and the edit page for a core details workflow or a normal workflow, renders. **Self-contained**: each
 * trait's schema comes from the view's own `$defs`, resolved here with the same kernel `parseSchemaTypes` the endpoint
 * catalog uses, so the page needs no second fetch and a workflow that narrows a trait renders the narrowed shape.
 *
 * These are pure maps-in, model-out functions with no React and no server, so they carry the `jsNodeTest`
 * coverage the issue asks for; the component that renders them is driven in a browser.
 */
class WfTraitView(
    val traitId: String,
    val required: Boolean,
    /** The trait's data type, resolved from the view's `$defs` — what a field renders and validates against. */
    val type: SchType,
    /** The qualified name [type] was resolved under -- the key the view's `fieldLayouts` are joined on. */
    val typeName: String,
    /**
     * The data type's field layout (issue #585), joined from the view's `fieldLayouts` by [typeName]; null when
     * the type declares none, and the trait then renders from its schema alone.
     */
    val fieldLayout: SchLayout?,
    /**
     * Whether the task only shows the trait (issue #2071): another workflow collects it, and the view sends it here once the
     * form has a value for it. Drawn read-only, from what is stored, and neither sent nor judged by this task.
     */
    val onlyWithValue: Boolean = false,
)

/**
 * The layout `label` a trait's section shows as its heading on a workflow form (issues #1520, #1534), inline Markdown
 * and all, its heading marks taken off -- or null when it says nothing (none, blank, or marks alone, issue #1541), and
 * the trait's name by the rule (`traitNameOf`) stands in, as on every other page. Judged by `headingLine`, not
 * `headingName`: a label holding a `${…}` template is kept, since the form is the one place that fills it in. Pure.
 */
fun traitSectionLabel(trait: WfTraitView): String? =
    trait.fieldLayout?.label?.takeIf { headingLine(it).isNotBlank() }?.trimStart('#')?.trim()

/** One save option a task offers: what a button says and what it does (`WfSaveKind.name`, e.g. create/edit). */
class WfSaveView(val id: String, val label: String, val kind: String)

/**
 * One content failure a task's data has (issue #700): which trait, the field [path] within its data, and the
 * wording to show -- the schema author's `userMessage` when the field declares one, else the validator's
 * `message`, the same rule a reported failure is read by anywhere else.
 */
class WfProblem(val failure: RefusedFailure) {
    val traitId: String get() = failure.traitId
    val path: String get() = failure.path
    val message: String get() = failure.userMessage ?: failure.message
}

/**
 * A task's status for the task rail (issue #700), as the view computed it: presence ([complete], [missingTraits])
 * and content ([valid], [invalidTraits], [problems]) kept apart, so "needs information" and "has a problem" draw
 * as different marks. Null on a task the view carried none for. [unfinished] is a task with everything there whose
 * data does not say it is finished (issue #2053, `doneWhen`): a draft, not [complete], with nothing missing.
 */
class WfTaskStatus(
    val complete: Boolean,
    val valid: Boolean,
    val missingTraits: List<String>,
    val invalidTraits: List<String>,
    val problems: List<WfProblem>,
    val unfinished: Boolean = false,
)

/**
 * One task of the workflow: its traits in the order the page draws them, its saves, and — when the view was
 * resolved against an existing form (a core details edit, issue #659) — that task's **current entries**, the source a
 * page seeds its fields from. A creation view carries none, so [entries] defaults empty.
 */
data class WfTaskView(
    val id: String,
    val label: String,
    val traits: List<WfTraitView>,
    val saves: List<WfSaveView>,
    val entries: List<Map<String, Any?>> = emptyList(),
    /** The task's status for the rail (issue #700), as the view computed it; null when it carried none. */
    val status: WfTaskStatus? = null,
    /** The task's rule for when its work is finished (issue #2053), which [localTaskStatus] runs over unsaved values; null for none. */
    val doneWhen: WfDoneWhen? = null,
    /**
     * Whether this caller is one who may save the task (issue #856), by its rule for who may -- the rule the save endpoint
     * enforces. Only who (issue #2205): that a normal workflow is under way on the form is [WorkflowView.underWay], which
     * [WorkflowView.canWork] asks too. True when the view says nothing (creation, or the core details workflow).
     */
    val canSave: Boolean = true,
    /**
     * Who this task is waiting on, when the CTA's filter is what keeps this caller from acting on it (issue #1595):
     * the filter's label, resolved -- what the page says in place of a general "someone else". Null otherwise.
     */
    val waitingOn: String? = null,
    /**
     * Whether this caller may approve the task now (issue #1595), by its approval's rule for who may -- by default a
     * reviewer who does not own the form -- the CTA's filter, and that the workflow is under way on the form (issue
     * #2205): what the approve endpoint enforces, and what an approval's button is shown to. False on a task that is not
     * an approval task.
     */
    val canApprove: Boolean = false,
    /**
     * Whether this caller may take the task from its pool (issue #1937), naming themselves in the field that assigns it:
     * they are in the pool, and nobody who still qualifies has it. What the take endpoint enforces.
     */
    val canTake: Boolean = false,
    /** Whether this caller may give the task back to its pool (issue #1937): it is assigned to them. */
    val canRelease: Boolean = false,
    /**
     * How the task is shown (issue #788): the one branch of its display selector that applies to this caller, chosen
     * on the backend -- the page never sees the others or their conditions. Null when the task declares no display,
     * which means its own rendering.
     */
    val display: WfTaskDisplay? = null,
    /** An approval task's approval (issue #787), as the view resolved it; null on any other task. */
    val approval: WfApprovalView? = null,
    /** The task's facts for this caller (issues #786, #788) -- `kdr:reviewer` for a reviewer, `kdr:isCta`, and so on. */
    val facts: Set<String> = emptySet(),
    /**
     * Where the task draws the form's ftype and collects its traits, and the ftype may still be chosen (issue #1904): what
     * it draws for each ftype the caller may choose, by id, `""` for none. Empty on any other task; see [drawnFor].
     */
    val byFtype: Map<String, List<WfTraitView>> = emptyMap(),
    /** Of [byFtype]'s ftypes, those that settle the form's ftype once it is saved, by id to label (issue #1904). */
    val settlingFtypes: Map<String, String> = emptyMap(),
) {
    /** Every trait the task may draw: [traits], then those only another ftype brings. */
    val allTraits: List<WfTraitView> get() = (traits + byFtype.values.flatten()).distinctBy { it.traitId }

    /**
     * Whether this caller is a reviewer of the task (issue #787). The approve button follows [canApprove] instead
     * (issue #1595), since an approval's rule may name the owner rather than a reviewer.
     */
    val isReviewer: Boolean get() = WFC.reviewer in facts

    /** Whether the task is shown disabled (issue #788): greyed, nothing in it actionable, its rail entry inert. */
    val isDisabled: Boolean get() = display?.disabled == true
}

/**
 * One task display branch (issue #788), as the view delivers it: its [mode] (`WDSP.textMode` or `WDSP.defaultMode`),
 * the [text] a text branch shows -- `%{…}` already resolved, `${'$'}{…}` left for [displayTextOf] -- and whether the
 * task is [disabled].
 */
class WfTaskDisplay(val mode: String, val text: String?, val disabled: Boolean)

/**
 * An approval task's approval (issue #787): the backend-passed [prompt] and [button] copy, whether it is [approved],
 * and once it is, [approvedByName] (the approver's profile name, else their email, issue #1430) and [approvedAt]. [data] is the
 * whole block as it arrived -- what a display's `${'$'}{…}` placeholders are filled from.
 *
 * Given in ordered [steps] (issue #1702), one implicit step when it declares none: [prompt] and [button] are those of
 * the [currentStep], which [waiting] says who gives, and the approver and time are the last step's. Its [words] are the
 * [currentStep]'s own around its button (issue #2017), backend-passed; [approveQuestion] and its neighbors read them.
 */
class WfApprovalView(
    val prompt: String,
    val button: String,
    val approved: Boolean,
    val approvedByName: String?,
    val approvedAt: String?,
    val data: Map<String, Any?>,
    /** The tasks whose traits it shows above its prompt (issue #1695), as the backend resolved them. */
    val showTasks: List<String> = emptyList(),
    /** Its steps in order (issue #1702), given or not. */
    val steps: List<WfApprovalStepView> = emptyList(),
    /** The id of the step to give next, the one the approve names; null once every step is given. */
    val currentStep: String? = null,
    /** Who the [currentStep] waits on, backend-passed; null when it says nothing. */
    val waiting: String? = null,
    /**
     * The traits it names to show (issue #1875), in place of [showTasks]'s; null when it names none, and an empty list
     * when it names an empty list, which shows nothing.
     */
    val shownTraits: List<WfTraitView>? = null,
    /** The form's values of [shownTraits], by trait id, from the entries the view sent beside them. */
    val shownValues: Map<String, Map<String, Any?>> = emptyMap(),
    /** Its own layouts of what it shows (issue #1875), by type name, in place of the view's; null when it has none. */
    val fieldLayouts: Map<String, SchLayout>? = null,
    /** Whether a saved change to what it shows reverses it (issue #2054). */
    val reverseOnEdit: Boolean = false,
    /** What the [currentStep] says in its own words around its button (issue #2017); null where the page says its own. */
    val words: WfApprovalWords = WfApprovalWords(),
)

/**
 * One step of an approval (issue #1702): its [id], its [label] (what its record says once given; null for an approval
 * given at once), whether it is [approved], and once it is, by whom and when -- and whether this caller may reverse it
 * ([canReverse], issue #1787). A step reversed in this engagement and not given again says who reversed it, when, why
 * ([reversedReason]), and, reversed along with an earlier approval, which ([reversedWith]). One an edit reversed (issue
 * #2054) names the traits it changed ([reversedEdited]) in place of a reason, and who saved it as [reversedByName]. One
 * that may be reversed says what that would take from the form ([removes], issue #2067) and the approvals it would reverse
 * elsewhere ([alsoReverses], each “name” of its workflow).
 */
class WfApprovalStepView(
    val id: String,
    val label: String?,
    val approved: Boolean,
    val approvedByName: String?,
    val approvedAt: String?,
    val canReverse: Boolean = false,
    val reversedByName: String? = null,
    val reversedAt: String? = null,
    val reversedReason: String? = null,
    val reversedWith: String? = null,
    val reversedEdited: List<String> = emptyList(),
    val removes: List<String> = emptyList(),
    val alsoReverses: List<String> = emptyList(),
)

/**
 * A resolved workflow view, ready to render (issue #536, #659). It serves the **creation** workflow (no form yet), and
 * a **core details workflow** or a **normal** workflow (issue #791) resolved against an existing form (each task seeded
 * from its current [WfTaskView.entries]); [entry] says which (`WfEntry.name`, e.g.
 * `"creation"`/`"coreDetails"`/`"normal"`).
 */
data class WorkflowView(
    val workflowId: String,
    val entry: String,
    val showTaskList: Boolean,
    val tasks: List<WfTaskView>,
    /**
     * What the workflow is called (issue #719), resolved like a task's label -- the page's title over the form.
     * Empty when the definition gives none, and the page then uses its own generic title.
     */
    val label: String = "",
    /**
     * Markdown help shown under the title (issue #1221) -- copy kept beside the workflow rather than in it, so a
     * deployment can explain a workflow without changing it. Empty for none.
     */
    val help: String = "",
    /**
     * The caller's frontend-delivered cfacts (issue #569), `name -> present`, which each rendered trait's
     * [SchemaForm] evaluates a property's `g-visibleWhen` against — so an admin-only field is hidden from an
     * ordinary caller. The same shape the endpoint catalog delivers.
     */
    val cfacts: Map<String, Boolean>,
    /**
     * The per-type field layouts the view delivered (issue #585), keyed by qualified type name like its `$defs` --
     * the same shape the endpoint catalog carries. Each trait's own is already joined onto [WfTraitView.fieldLayout];
     * this is the whole closure, for a renderer that reaches a nested type by name.
     */
    val fieldLayouts: Map<String, SchLayout> = emptyMap(),
    /**
     * The counters a field of the view's types names that give their ids when a form is saved (issue #1852), by id: the
     * page asks none of theirs for an id as a create opens, and draws no field of theirs until it holds one.
     */
    val countersOnSave: Set<String> = emptySet(),
    /**
     * The earliest task still needing action (issue #700) -- the first, in order, whose status is incomplete or
     * invalid -- or null when every task is done. What the rail opens on when the URL names no task.
     */
    val focusTask: String? = null,
    /** A normal workflow's [WfPhase] name (issue #790); null for creation and core details workflow. */
    val phase: String? = null,
    /** For a normal workflow viewed against a form: whether the form is engaged with it (issue #791). */
    val engaged: Boolean? = null,
    /** For a normal workflow the form is not engaged with: whether it passes the eligibility tests (issue #791). */
    val eligible: Boolean? = null,
    /** When it does not: why, resolved -- what the page lists in place of an Engage that would fail. */
    val ineligibleReasons: List<String> = emptyList(),
    /**
     * The form's traits locked for this caller (issue #857), or held by their write rules (issue #2065), by trait id -- each
     * with every lock on it, since two workflows may lock one trait; drawn read-only and left out of a save.
     */
    val lockedTraits: Map<String, List<TraitLock>> = emptyMap(),
    /** The approvals a saved change to each trait would reverse (issue #2054), by trait id; said where the trait is edited. */
    val editReverses: Map<String, List<EditReverse>> = emptyMap(),
    /**
     * Whether the whole form is read-only for this caller (issue #1433): kept to its owner, and the caller an editor who
     * is neither its owner nor a reviewer of its current work. Every task then arrives unsaveable.
     */
    val keptToOwner: Boolean = false,
    /**
     * The traits drawn read-only because their value is settled (issue #1904) -- the form's ftype, when it may not be
     * left -- and left out of a save.
     */
    val fixedTraits: Set<String> = emptySet(),
    /**
     * The Design View block (issue #972): where the workflow and each type the page draws were declared. Present only
     * when this caller asked for Design View and the backend honored it -- null on every ordinary view.
     */
    val design: WfDesign? = null,
) {
    /** A normal workflow (issue #791): one a form is put into, rather than the creation or the core details workflow. */
    val isNormal: Boolean get() = entry == WfEntry.normal.name

    /**
     * Whether this normal workflow is under way on the form (issue #2205): the form is engaged with it, and it is still
     * calculated (not frozen). Until then, and after, nothing in it can be saved or approved, whoever asks.
     */
    val underWay: Boolean
        get() = isNormal && engaged == true && (phase == WfPhase.relevant.name || phase == WfPhase.engageable.name)

    /**
     * Whether this normal workflow's tasks may be worked on now: it is [underWay], and has at least one task this caller
     * can edit ([isEditable]).
     */
    val canWork: Boolean get() = !isNormal || (underWay && tasks.any { isEditable(it, isEdit = true) })

    /**
     * Whether [task] is someone else's to complete (issue #856), which its panel says rather than leave a read-only step
     * among editable ones looking broken -- before the workflow is started too, so whoever opens it learns the step is not
     * theirs. Not once the workflow has closed (issue #2205), when nobody completes it and the page says so above the
     * steps, nor of a form kept to its owner, which is said once too (issue #1433).
     */
    fun isSomeoneElses(task: WfTaskView): Boolean =
        !task.canSave && task.traits.isNotEmpty() && !keptToOwner && (engaged != true || underWay)

    /**
     * Whether [task] is one this caller can edit here: it offers a save of the page's kind -- an `edit` against a form
     * ([isEdit]), else a `create` (issue #817) -- they may make it (issue #856), it is not shown disabled (issue #832),
     * and not every trait it collects is locked for them (issue #857). What decides its fields, its Save and the page's
     * Edit. [isEdit] has no default: a create page and a form page answer differently, and a forgotten argument must
     * not quietly pick one.
     */
    fun isEditable(task: WfTaskView, isEdit: Boolean): Boolean =
        task.canSave && !task.isDisabled && saveOfKind(task, isEdit) != null &&
            (task.traits.isEmpty() || task.traits.any { writes(it) })

    /**
     * Whether a save may write [trait] of a task here: not one locked for this caller (issue #857) -- not theirs to send, and
     * a save naming it is refused whole -- one whose value is settled (issue #1904), or one the task only shows (issue #2071).
     */
    fun writes(trait: WfTraitView): Boolean =
        trait.traitId !in lockedTraits && trait.traitId !in fixedTraits && !trait.onlyWithValue

    /** The traits a save of [task] sends: those it draws and [writes]. */
    fun savedTraits(task: WfTaskView): List<WfTraitView> = task.traits.filter { writes(it) }

    /**
     * The traits of [task] its whole check judges when the caller leaves it (issue #718): those a save of it sends, while
     * the caller may save it on this page ([isEditable]), and none of a step they may only read -- its required fields
     * are not theirs to fill in, so flagging them would only say the step is not done, which its waiting line says.
     */
    fun checkedTraits(task: WfTaskView, isEdit: Boolean): List<WfTraitView> =
        if (isEditable(task, isEdit)) savedTraits(task) else emptyList()

    /**
     * Whether the page offers Edit (issue #857 UI pass): the workflow can be worked on, and -- when one task is shown
     * at a time ([shown]) -- that task is editable, so Edit never leads to a step that is still read-only. Null
     * [shown] means every task is on the page, and then one of them has to be (issue #817: a creation workflow
     * opened against a form has none).
     */
    fun offersEdit(shown: WfTaskView?): Boolean =
        canWork && (shown?.let { isEditable(it, isEdit = true) } ?: tasks.any { isEditable(it, isEdit = true) })

    /**
     * Whether the form may be put into this normal workflow from here: not yet engaged, eligible, and engagement is open.
     *
     * Offering Engage here -- on the form's own page, once it is eligible, which for a workflow that tests the core
     * details workflow means once the core details are complete -- is the current **best-guess presentation**,
     * not a direction (issue #829): a large client may well need a different UI, and an API integration may engage a
     * form as soon as the engage endpoint allows. The endpoint's gates -- the engagement window and the eligibility
     * tests -- are the rule; this only mirrors them, so a page does not offer what the endpoint would refuse.
     */
    val canEngage: Boolean get() =
        isNormal && engaged == false && eligible == true && phase == WfPhase.engageable.name && !keptToOwner
}

/** The ftype [values] hold, by trait id, as the page has it now (issue #1904): `""` for none. */
fun chosenFtype(values: Map<String, Map<String, Any?>>): String = values[GT.ftype]?.get(GT.ftypeField).toOptStr().orEmpty()

/**
 * [view] as the page draws it while [values] hold what they do (issue #1904): each task that switches with the ftype
 * ([WfTaskView.byFtype]) draws the traits of the ftype chosen, or the traits it arrived with when the choice is none it
 * offers. What is checked, required, saved, and counted as unsaved is then what is drawn. [view] itself when no task
 * switches. Pure.
 */
fun drawnFor(view: WorkflowView, values: Map<String, Map<String, Any?>>): WorkflowView {
    if (view.tasks.all { it.byFtype.isEmpty() }) return view
    val chosen = chosenFtype(values)
    return view.copy(tasks = view.tasks.map { t -> t.byFtype[chosen]?.let { t.copy(traits = it) } ?: t })
}

/**
 * The values a page opened with [given] as its ftype starts from (issue #1904): [seeded] with the ftype set to it, when a
 * task of [view] offers it and nothing was stored. [seeded] itself otherwise -- a given ftype the caller may not choose is
 * not drawn, rather than refused at the save.
 */
fun withGivenFtype(view: WorkflowView, seeded: Map<String, Map<String, Any?>>, given: String?): Map<String, Map<String, Any?>> {
    if (given.isNullOrEmpty() || chosenFtype(seeded).isNotEmpty() || view.tasks.none { given in it.byFtype }) return seeded
    return seeded + (GT.ftype to (seeded[GT.ftype].orEmpty() + (GT.ftypeField to given)))
}

/**
 * What a form says under its type when the type can't be changed later (issue #1904), from the shell's copy (the home
 * file's `ftype` namespace): [settles] while such a type is chosen, a template over `type`, and [settled] once it is.
 * As shipped until the copy arrives.
 */
data class FtypeWords(val settles: String = HFRAG.defaultFtypeSettles, val settled: String = HFRAG.defaultFtypeSettled) {
    companion object {
        fun of(copy: Copy): FtypeWords = FtypeWords(
            settles = copy.opt(HFRAG.ftypeNs, HFRAG.ftypeSettles)?.ifBlank { null } ?: HFRAG.defaultFtypeSettles,
            settled = copy.opt(HFRAG.ftypeNs, HFRAG.ftypeSettled)?.ifBlank { null } ?: HFRAG.defaultFtypeSettled,
        )
    }
}

/**
 * The note under the form's ftype in [task] of [view] while it is [editable] -- being edited, the ftype aside -- (issue
 * #1904), or null for none: that it is settled, on a form whose ftype may not be left, else that the ftype chosen in
 * [values] will be once the form is saved. Where a person learns that a choice can't be undone, worked out from the
 * configuration so no copy has to repeat it. Pure.
 */
fun ftypeNote(
    view: WorkflowView,
    task: WfTaskView,
    values: Map<String, Map<String, Any?>>,
    editable: Boolean,
    words: FtypeWords = FtypeWords(),
): String? {
    if (!editable) return null
    if (GT.ftype in view.fixedTraits) return words.settled
    val label = task.settlingFtypes[chosenFtype(values)] ?: return null
    return words.settles.analyzeTemplate(evaluateWith = mapOf("type" to label)).value ?: words.settles
}

/** A task's [WVF.status] map as a [WfTaskStatus], or null when the task carried none. */
private fun parseTaskStatus(raw: Any?): WfTaskStatus? {
    val s = raw.toJsonMapOrEmpty()
    if (s.isEmpty()) return null
    return WfTaskStatus(
        complete = s[CDF.complete] == true,
        valid = s[CDF.valid] == true,
        missingTraits = s[CDF.missingTraits].toJsonListOfStrings(),
        invalidTraits = s[CDF.invalidTraits].toJsonListOfStrings(),
        // Each problem is the kernel's own failure wire map (`SchFailure.toWireMap`) plus the trait it belongs to,
        // read by the same constants every other reported failure is.
        problems = s[WVF.problems].toJsonListOfMaps().map {
            WfProblem(refusedFailure(it[GE.traitId].toOptStr().orEmpty(), it))
        },
        unfinished = s[CDF.unfinished] == true,
    )
}

/**
 * Parses a `/gedra/workflow/view` `results` map into a [WorkflowView], or **null** when the caller has no such workflow
 * (`found=false`) — the signal the page uses (a create page falls back to the trait picker; a core details workflow
 * edit page reports there is no core details workflow). Each trait's `schemaRef` is resolved against the view's
 * `$defs`; a ref that names no carried type is a fault, since the view is supposed to carry every type it points at.
 */
fun parseWorkflowView(results: Map<String, Any?>): WorkflowView? {
    if (results[WVF.found] != true) return null
    val defTypes = parseSchemaTypes(results[SCH.dDefs].toJsonMapOrEmpty())
    // The third closure (issue #585), keyed like `$defs`; a trait's layout is the entry under its type name.
    val fieldLayouts = parseDeliveredLayouts(results[WVF.fieldLayouts])
    val tasks = results[WFD.tasks].toJsonListOfMaps().map { t ->
        WfTaskView(
            id = t[WFD.id].toOptStr() ?: "",
            label = t[WFD.label].toOptStr() ?: "",
            traits = t[WFD.traits].toJsonListOfMaps().map { parseTraitRef(it, defTypes, fieldLayouts) },
            saves = t[WFD.saves].toJsonListOfMaps().map { s ->
                WfSaveView(s[WFD.id].toOptStr() ?: "", s[WFD.label].toOptStr() ?: "", s[WFD.kind].toOptStr() ?: "")
            },
            // Present only for a core details view resolved against a form (issue #659) -- the seed for each field.
            entries = t[WVF.entries].toJsonListOfMaps(),
            status = parseTaskStatus(t[WVF.status]),
            doneWhen = t[WFD.doneWhen].toOptStr()?.let { WfDoneWhen(it) },
            canSave = t[WVF.canSave] != false,
            waitingOn = t[WVF.waitingOn].toOptStr(),
            canApprove = t[WVF.canApprove] == true,
            canTake = t[WVF.canTake] == true,
            canRelease = t[WVF.canRelease] == true,
            display = parseTaskDisplay(t[WFD.display]),
            approval = parseApproval(t[WVF.approval], defTypes, fieldLayouts),
            facts = t[WVF.facts].toJsonListOfStrings().toSet(),
            byFtype = t[WVF.byFtype].toJsonListOfMaps().associate { alt ->
                alt[FTYPE.ftypeId].toOptStr().orEmpty() to
                    alt[WFD.traits].toJsonListOfMaps().map { parseTraitRef(it, defTypes, fieldLayouts) }
            },
            settlingFtypes = t[WVF.byFtype].toJsonListOfMaps().filter { it[WVF.settles] == true }.associate { alt ->
                val id = alt[FTYPE.ftypeId].toOptStr().orEmpty()
                id to (alt[FTYPE.label].toOptStr() ?: id)
            },
        )
    }
    val cfacts = results[WVF.cfacts].toJsonMapOrEmpty().mapValues { it.value == true }
    return WorkflowView(
        workflowId = results[WFD.workflowId].toOptStr() ?: "",
        entry = results[WFD.entry].toOptStr() ?: "",
        showTaskList = results[WVF.showTaskList] == true,
        tasks = tasks,
        label = results[WFD.label].toOptStr().orEmpty(),
        help = results[WVF.help].toOptStr().orEmpty(),
        cfacts = cfacts,
        fieldLayouts = fieldLayouts,
        countersOnSave = countersOnSaveOf(results[CTR.counters]),
        focusTask = results[WVF.focusTask].toOptStr(),
        phase = results[WVF.phase].toOptStr(),
        engaged = results[WVF.engaged] as? Boolean,
        eligible = results[WVF.eligible] as? Boolean,
        lockedTraits = parseTraitLocks(results[WVF.lockedTraits]).groupBy { it.traitId },
        editReverses = parseEditReverses(results[WVF.editReverses]).groupBy { it.traitId },
        keptToOwner = results[WVF.keptToOwner] == true,
        fixedTraits = results[WVF.fixedTraits].toJsonListOfStrings().toSet(),
        ineligibleReasons = results[WVF.ineligibleReasons].toJsonListOfStrings(),
        design = parseWfDesign(results[DSV.designBlock]),
    )
}

/**
 * One trait ref of the view -- a task's, or one an approval names (issue #1875) -- resolved against the view's
 * [defTypes], its layout joined from [layouts] by type name. A ref that names no carried type is a fault.
 */
private fun parseTraitRef(tr: Map<String, Any?>, defTypes: Map<String, SchType>, layouts: Map<String, SchLayout>): WfTraitView {
    val ref = tr[WVF.schemaRef].toOptStr() ?: ""
    val name = refName(ref)
        ?: error($$"Workflow view trait '$${tr[WFD.traitId]}' has a schemaRef '$$ref' that is not a local $defs pointer.")
    val type = defTypes[name]
        ?: error($$"Workflow view references '$$name', which its own $defs does not carry.")
    return WfTraitView(
        tr[WFD.traitId].toOptStr() ?: "", tr[WFD.required] == true, type, name, layouts[name], tr[WFD.onlyWithValue] == true,
    )
}

/** A task's delivered display branch (issue #788), or null when it carried none -- the task's own rendering. */
fun parseTaskDisplay(raw: Any?): WfTaskDisplay? {
    val m = raw as? Map<*, *> ?: return null
    val d = m.toJsonMapOrEmpty()
    return WfTaskDisplay(
        mode = d[WDSP.mode].toOptStr() ?: WDSP.defaultMode,
        text = d[WDSP.text].toOptStr(),
        disabled = d[WDSP.disabled] == true,
    )
}

/**
 * An approval task's delivered approval (issue #787), or null on a task that is not one. The traits it names (issue
 * #1875) resolve against the view's [defTypes], with its own layouts when it sent them, else the view's [viewLayouts].
 */
fun parseApproval(
    raw: Any?,
    defTypes: Map<String, SchType> = emptyMap(),
    viewLayouts: Map<String, SchLayout> = emptyMap(),
): WfApprovalView? {
    val m = raw as? Map<*, *> ?: return null
    val a = m.toJsonMapOrEmpty()
    val ownLayouts = if (WVF.fieldLayouts in a) parseDeliveredLayouts(a[WVF.fieldLayouts]) else null
    return WfApprovalView(
        prompt = a[WFD.prompt].toOptStr().orEmpty(),
        button = a[WFD.button].toOptStr().orEmpty(),
        approved = a[WVF.approved] == true,
        approvedByName = a[WVF.approvedByName].toOptStr(),
        approvedAt = a[WFS.approvedAt].toOptStr(),
        data = a,
        showTasks = (a[WFD.showTasks] as? List<*>).orEmpty().mapNotNull { it.toOptStr() },
        steps = a[WVF.steps].toJsonListOfMaps().map { st ->
            WfApprovalStepView(
                id = st[WFD.id].toOptStr().orEmpty(),
                label = st[WFD.label].toOptStr()?.ifBlank { null },
                approved = st[WVF.approved] == true,
                approvedByName = st[WVF.approvedByName].toOptStr(),
                approvedAt = st[WFS.approvedAt].toOptStr(),
                canReverse = st[WVF.canReverse] == true,
                reversedByName = st[WVF.reversedByName].toOptStr(),
                reversedAt = st[WVF.reversedAt].toOptStr(),
                reversedReason = st[WVF.reversedReason].toOptStr()?.ifBlank { null },
                reversedWith = st[WVF.reversedWith].toOptStr()?.ifBlank { null },
                reversedEdited = st[WVF.reversedEdited].toJsonListOfStrings(),
                removes = st[WVF.removes].toJsonListOfStrings(),
                alsoReverses = st[WVF.alsoReverses].toJsonListOfMaps().mapNotNull { a ->
                    a[WVF.approvalName].toOptStr()?.let { "“$it” of ${a[WFD.label].toOptStr() ?: ""}".trimEnd().removeSuffix(" of") }
                },
            )
        },
        currentStep = a[WVF.currentStep].toOptStr(),
        waiting = a[WFD.waiting].toOptStr()?.ifBlank { null },
        shownTraits = if (WVF.shownTraits in a) {
            a[WVF.shownTraits].toJsonListOfMaps().map { parseTraitRef(it, defTypes, ownLayouts ?: viewLayouts) }
        } else {
            null
        },
        shownValues = a[WVF.entries].toJsonListOfMaps()
            .mapNotNull { e -> e[GE.traitId].toOptStr()?.let { it to e[GE.data].toJsonMapOrEmpty() } }.toMap(),
        fieldLayouts = ownLayouts,
        reverseOnEdit = a[WFD.reverseOnEdit] == true,
        words = WfApprovalWords.of(a),
    )
}

/**
 * The traits an approval task shows, read-only, above its prompt: those it names (issue #1875), else those of the tasks
 * it shows (issue #1695; the backend's resolution: named, else the nearest earlier task that collects traits), each
 * once, in the view's order -- laid out with the approval's own layouts when it has them. None on a task that is no
 * approval, or one its display disables -- a step greyed until something is done has nothing yet to approve. Pure, and
 * covered under `jsNodeTest`.
 */
fun approvalShownTraits(view: WorkflowView, task: WfTaskView): List<WfTraitView> {
    val approval = task.approval ?: return emptyList()
    if (task.isDisabled) return emptyList()
    approval.shownTraits?.let { return it }
    val shows = approval.showTasks
    val traits = view.tasks.filter { it.id in shows && it.id != task.id }.flatMap { it.traits }.distinctBy { it.traitId }
    val own = approval.fieldLayouts ?: return traits
    return traits.map { WfTraitView(it.traitId, it.required, it.type, it.typeName, own[it.typeName], it.onlyWithValue) }
}

/**
 * The text a task shows in place of its own rendering (issue #788), or null when its display is not a text branch.
 * `%{…}` arrived resolved; `${'$'}{…}` is filled here by the kernel's `analyzeTemplate` from the task's own view data -- its
 * approval block, so "approved by `${'$'}{approvedByName}`" names the approver. The approver's name is not always there
 * (their account since removed), so it reads "a reviewer" when absent; and a placeholder nothing can fill is dropped,
 * never shown as template syntax, rather than failing the page. Pure, and covered under `jsNodeTest`.
 */
fun displayTextOf(task: WfTaskView): String? {
    val display = task.display?.takeIf { it.mode == WDSP.textMode } ?: return null
    val text = display.text ?: return null
    val data = mapOf<String, Any?>(WVF.approvedByName to "a reviewer") + (task.approval?.data ?: emptyMap()).filterValues { it != null }
    return text.analyzeTemplate(evaluateWith = data).value ?: text.replace(unfilledPlaceholder, "")
}

/** A `${'$'}{…}` block, for dropping one [displayTextOf] could not fill. */
private val unfilledPlaceholder = Regex("""\$\{[^}]*\}""")

/**
 * The line an approved approval task shows in its own rendering (issue #787): who approved it and on what day, as far
 * as the view says. A name that is an email -- an approver with no name on their profile -- is left out (issue #1430):
 * no author chose this wording, and the reader may not be one who should see it. A workflow's own display text can
 * show it, deciding with `contains(approvedByName, "@")`. Pure, and covered under `jsNodeTest`.
 */
fun approvedLine(approval: WfApprovalView): String = givenLine("Approved", approval.approvedByName, approval.approvedAt)

/**
 * The lines an approval's given steps show (issue #1702), one per step given, in order: its label, then who gave it
 * and on what day, as [approvedLine] says them. An approval given at once may have a label too (issue #2017: "Final
 * decision by Robin on ..."); without one it has no line here, and its [approvedLine] says it all. Pure, and covered under
 * `jsNodeTest`.
 */
fun givenStepLines(approval: WfApprovalView): List<String> = approval.steps.mapNotNull(::givenStepLine)

/** One given step's line in [givenStepLines]: its label, then who gave it and on what day; null for one not given or unlabeled. */
fun givenStepLine(step: WfApprovalStepView): String? =
    step.label?.takeIf { step.approved }?.let { givenLine(it, step.approvedByName, step.approvedAt) }

/**
 * The line a step reversed and not given again shows (issue #1787), above the approval's prompt: "Approval reversed by
 * Ada on Nov 11: <reason>." -- named by its label for a step that has one, saying "with “<approval>”" when it went with
 * an earlier approval's reversal, and leaving out a name that is an email, as [approvedLine] does. One an edit reversed
 * (issue #2054) says what was changed in place of a reason: "...: Assessment was changed." Null for a step not
 * reversed. Pure, and covered under `jsNodeTest`.
 */
fun reversedLine(step: WfApprovalStepView): String? {
    // Reversed by an edit (issue #2054): what was changed stands for the reason.
    val reason = step.reversedReason ?: step.reversedEdited.takeIf { it.isNotEmpty() }?.let {
        "${joinedNames(it, "and")} ${if (it.size == 1) "was" else "were"} changed"
    } ?: return null
    val head = givenLine("${step.label ?: "Approval"} reversed", step.reversedByName, step.reversedAt).removeSuffix(".")
    val with = step.reversedWith?.let { ", with “$it”" }.orEmpty()
    return "$head$with: $reason" + (if (reason.last() in ".!?") "" else ".")
}

/**
 * The approvals given now that reversing step [stepId] of task [taskId] would take away with it (issue #1787): every
 * later step of that task, and every step of a later task, that is approved -- each named by `approvalName`, in the
 * workflow's order. Pure, and covered under `jsNodeTest`.
 */
fun reversalTakesWith(view: WorkflowView, taskId: String, stepId: String): List<String> {
    var after = false
    return view.tasks.flatMap { task ->
        task.approval?.steps.orEmpty().mapNotNull { step ->
            val later = after
            if (task.id == taskId && step.id == stepId) after = true
            if (later && step.approved) approvalName(task.id, task.label, step.id, step.label) else null
        }
    }
}

/** What the approve's confirmation asks: [approval]'s own words (issue #2017), else with the client's word for a [form]. */
fun approveQuestion(approval: WfApprovalView, form: String): String =
    approval.words.confirm?.ifBlank { null } ?: "Approve this $form?"

/**
 * Why an approval not given yet can be given by nobody on [wf]'s form now (issue #2205), or null when it can and so waits
 * on someone: the form is not in the workflow yet, or the workflow is not open. A view drawn with no form at hand says what
 * the approval says of itself. It speaks of the step and never of approving, since an approval may be something else in the
 * client's words (issue #2017), such as committing a decision.
 */
fun approvalNotUnderWay(wf: WorkflowView): String? = when {
    wf.underWay || wf.engaged == null -> null
    wf.engaged == false -> "This step opens once the workflow has been started."
    else -> "The workflow is not open, so this step cannot be completed."
}

/** What is said while unsaved edits keep [approval] from being given: its own words (issue #2017), else the page's. */
fun approveUnsavedText(approval: WfApprovalView): String =
    approval.words.unsaved?.ifBlank { null } ?: "Save or undo your changes before approving."

/** What leads the reason when giving [approval] fails: its own words (issue #2017), else with the client's word for a [form]. */
fun approveFailedText(approval: WfApprovalView, form: String): String =
    approval.words.failed?.ifBlank { null } ?: "Couldn't approve the $form."

/**
 * What the approve's confirmation says under its question: [approval]'s own words (issue #2017), else about undoing it
 * (issue #2054) -- an administrator can reverse any approval, and one with [WfApprovalView.reverseOnEdit] is reversed by a
 * saved change to what it shows too, which is said after its own words as well, since it is how the approval behaves and not
 * a way of wording it. Pure, and covered under `jsNodeTest`.
 */
fun approveConfirmText(approval: WfApprovalView): String {
    val note = approval.words.confirmNote?.trim()?.ifEmpty { null }
    return when {
        note == null && approval.reverseOnEdit ->
            "An administrator can reverse an approval, and a saved change to what it shows reverses it too."
        note == null -> "Only an administrator can reverse an approval."
        approval.reverseOnEdit -> "$note${if (note.last() in ".!?") "" else "."} A saved change to what is shown here reverses it."
        else -> note
    }
}

/**
 * What reversing an approval asks before it is done (issue #1787): that it has to be given again, and which later
 * approvals go with it ([reversalTakesWith]), with any elsewhere that a removal reverses; and the traits it takes from
 * the form (issue #2067). One with a label is called by it, as its record is. Pure, and covered under `jsNodeTest`.
 */
fun reversalQuestion(view: WorkflowView, taskId: String, stepId: String): String {
    val step = view.tasks.firstOrNull { it.id == taskId }?.approval?.steps?.firstOrNull { it.id == stepId }
    val quoted = reversalTakesWith(view, taskId, stepId).map { "“$it”" } + step?.alsoReverses.orEmpty()
    val also = if (quoted.isEmpty()) "" else " It also reverses ${joinedNames(quoted, "and")}."
    return "Reverse ${step?.label?.let { "“$it”" } ?: "this approval"}? It has to be given again.$also" +
        removesLine(step?.removes.orEmpty())
}

/** " It also removes Release from the form." for the traits [names] (issue #2067), or nothing for none. */
private fun removesLine(names: List<String>): String =
    if (names.isEmpty()) "" else " It also removes ${joinedNames(names.distinct(), "and")} from the form."

/** "[what] by <name> on <day>.", as far as known, leaving out a name that is an email (issue #1430). */
private fun givenLine(what: String, approvedByName: String?, approvedAt: String?): String {
    val day = approvedAt?.let { it.parseDateOrNull()?.formatDayPart() }
    val name = approvedByName?.takeUnless { "@" in it }
    return what.trimEnd('.') + (name?.let { " by $it" } ?: "") + (day?.let { " on $it" } ?: "") + "."
}

/**
 * The save [task] offers for the page's mode (issue #817): its `edit` save against an existing form ([isEdit]), else
 * its `create` save -- never another kind in their place, and null when it has none. A creation task opened against
 * a form, or a normal task that declares no save, therefore draws no Save rather than posting the wrong one. Pure,
 * and covered under `jsNodeTest`.
 */
fun saveOfKind(task: WfTaskView, isEdit: Boolean): WfSaveView? {
    val wanted = if (isEdit) WfSaveKind.edit.name else WfSaveKind.create.name
    return task.saves.firstOrNull { it.kind == wanted }
}

/**
 * The task the core details page opens on (issue #700): the one the URL names when it is a task of the view, else the
 * view's earliest task needing action, else the first task. Null only for a view with no tasks.
 */
fun initialTaskFor(view: WorkflowView, requested: String?): String? {
    val ids = view.tasks.map { it.id }
    return requested?.takeIf { it in ids } ?: view.focusTask?.takeIf { it in ids } ?: ids.firstOrNull()
}

/**
 * The mark a rail entry draws for a task (issue #700). Absence and invalidity are different marks: a task missing
 * a required trait is [incomplete] whatever else is wrong with it -- the orange check means "complete, but with a
 * problem", so it must not be drawn on a task that is not complete; its problems still reach the tooltip.
 */
@Suppress("EnumEntryName")
enum class RailMark { incomplete, invalid, complete }

fun railMark(status: WfTaskStatus?): RailMark = when {
    status == null || !status.complete -> RailMark.incomplete
    !status.valid -> RailMark.invalid
    else -> RailMark.complete
}

/**
 * Whether the shown step says it asks nothing more of anyone (issue #1694): its rail entry draws the green check
 * ([shownMark]) and nothing in it is unsaved -- while there is, Save is what to do, and the line would claim more than
 * the stored data says. Never "complete": the step can still be changed. Pure, and covered under `jsNodeTest`.
 */
fun stepSatisfied(shownMark: RailMark, unsaved: Boolean): Boolean = shownMark == RailMark.complete && !unsaved

/**
 * The task a **Next** link opens (issue #1694), or null when there is none to offer: the task after [shownId] in
 * [tasks], when the shown task is complete ([shownMark], as its rail entry marks it) and that next task is available.
 * Next asks nothing about whether the viewer may act on it -- it opens as choosing it in the rail does, editable or
 * read-only for them -- so on a workflow whose tasks are all complete it steps forward one at a time. A disabled task
 * ([WfTaskView.isDisabled]: its display greys it until something is done) is not available, as its rail entry is inert;
 * when tasks gain an availability of their own (a date before which one cannot be opened), it belongs here too. Pure,
 * and covered under `jsNodeTest`.
 */
fun nextTaskAfter(tasks: List<WfTaskView>, shownId: String?, shownMark: RailMark): WfTaskView? {
    if (shownMark != RailMark.complete) return null
    val index = tasks.indexOfFirst { it.id == shownId }.takeIf { it >= 0 } ?: return null
    return tasks.getOrNull(index + 1)?.takeIf { !it.isDisabled }
}

/**
 * What a rail mark means, in words, for the entry's tooltip and screen-reader label (issue #700): unsaved edits,
 * the required traits still missing (named by [nameOf] -- the rail passes the same heading the panel uses, so
 * the two agree; the default humanizes the id) or, with none missing, that the task is not finished yet (issue #2053), each
 * friendly problem as [problemText] has it -- with the label its form gives the field, for the rail -- or, when nothing
 * else applies, [satisfied], that the step asks nothing more (issue #1694: never "Complete", since it can still be
 * changed). One line each, in that order.
 */
fun railExplanation(
    status: WfTaskStatus?,
    unsaved: Boolean,
    satisfied: String = WorkflowCellWords().stepSatisfied,
    problemText: (WfProblem) -> String = { it.message },
    nameOf: (String) -> String = ::humanizeFieldName,
): String {
    val lines = buildList {
        if (unsaved) add("Unsaved changes")
        if (status == null || !status.complete) {
            val missing = status?.missingTraits.orEmpty()
            add(
                when {
                    missing.isNotEmpty() -> "Needs information: " + missing.joinToString(", ") { nameOf(it) }
                    status?.unfinished == true -> "Not finished yet"
                    else -> "Not started"
                },
            )
        }
        status?.problems?.forEach { add(problemText(it)) }
        if (isEmpty()) add(satisfied)
    }
    return lines.joinToString("\n")
}

/**
 * Whether a task has edits not yet saved (issue #700): any of its traits' working [values] differ from the last
 * [stored] ones. Client-side only -- the backend has no notion of an unsaved draft -- and orthogonal to the
 * status mark, so the rail overlays it as a badge rather than drawing it as a fourth state. The same answer
 * gates the task's Save (issue #717): a task with nothing unsaved has nothing to save.
 *
 * Compared through [comparableValues] (issue #718): a text box holds what was typed as a string against a
 * stored number, and a cleared box holds `""` against an absent key, so a raw comparison read a value typed
 * back as its original, or a field emptied that was never set, as an edit.
 *
 * A trait the task only shows (issue #2071) is never its unsaved work, though another task of the page may be changing it.
 *
 * [sent] is a trait's values as a save would send them: without the text of a field its computed values have taken off the
 * form (issue #2126), which the form keeps and no save would store.
 */
fun taskUnsaved(
    task: WfTaskView,
    values: Map<String, Map<String, Any?>>,
    stored: Map<String, Map<String, Any?>>,
    sent: (WfTraitView, Map<String, Any?>) -> Map<String, Any?> = { _, values -> values },
): Boolean = task.traits.filterNot { it.onlyWithValue }.any { trait ->
    val working: Map<String, Any?> = values[trait.traitId] ?: emptyMap()
    val kept: Map<String, Any?> = stored[trait.traitId] ?: emptyMap()
    comparableValues(sent(trait, working)) != comparableValues(sent(trait, kept))
}

/**
 * A form's values in a shape two copies can be compared in (issue #718), whichever side came from a widget and
 * which from the wire: a null or blank string is dropped (what `emptyIsAbsent` makes of it on the way out), a
 * scalar becomes its text (`"2025"` typed and `2025` stored are one value), and maps and lists are walked. A
 * comparison aid only -- nothing sent is built from this.
 */
fun comparableValues(values: Map<String, Any?>): Map<String, Any?> = buildMap {
    for ((k, v) in values) {
        val c = comparableValue(v) ?: continue
        put(k, c)
    }
}

private fun comparableValue(value: Any?): Any? = when (value) {
    null -> null
    is String -> value.takeIf { it.isNotBlank() }
    is Map<*, *> -> comparableValues(value.toJsonMapOrEmpty())
    is List<*> -> value.map { comparableValue(it) }
    else -> value.toString()
}

/**
 * A task's status computed from its **working** values (issue #718), for the rail while the task holds unsaved
 * edits -- the client's projection of the verdict the server will give once they are saved, by the server's
 * own rule (`WfEngine.missingTraits`, `CoreDetailsStateDeriver` and its `coreDetailsContentFailures`) so a save does not
 * flip the mark. Presence is an **entry being there, not its data being filled in** (issue #826): a save sends
 * every trait of the task ([workflowSaveEntries]), an untouched one as `{}`, and a present-but-empty entry
 * satisfies a required trait -- what a trait *requires of its content* is its schema's `required` fields. So an
 * empty required trait is judged like any other, by its schema, rather than counted missing for being empty.
 * Content is the kernel's failures on the data, worded as a reported problem is (the author's `userMessage` first).
 *
 * One reading differs, on purpose. A stored entry lacking a required field is **invalid** to the server: it was stored
 * before the field was required (issue #2139), since a save refuses to leave one out. Here the data is *unsaved*: a
 * required field left empty is exactly the "needs information" the mark exists to show, so it makes the trait
 * **missing** rather than invalid. Either way the task still asks for something.
 *
 * A task with a rule for when its work is finished ([WfTaskView.doneWhen], issue #2053) is judged by it too, over the values
 * as a save would coerce them.
 */
fun localTaskStatus(
    task: WfTaskView,
    values: Map<String, Map<String, Any?>>,
    /** The workflow's field layouts, whose form requirements count as the server's do (issue #1022). */
    layouts: Map<String, SchLayout> = emptyMap(),
    /** The fields of a trait a counter gives an id at the save (issue #1852), which are not missing. */
    givenAtSave: (WfTraitView) -> Set<String> = { emptySet() },
    /** What a trait's form worked out from its working values (issue #2126). */
    workedOut: (WfTraitView) -> Map<String, WorkedOut> = { emptyMap() },
): WfTaskStatus {
    val missing = mutableListOf<String>()
    val problems = mutableListOf<WfProblem>()
    val data = mutableListOf<Map<String, Any?>>()
    for (trait in task.traits) {
        // One the task only shows is not its to judge (issue #2071), as the server does not.
        if (trait.onlyWithValue) continue
        val working = values[trait.traitId] ?: emptyMap()
        // An optional trait left empty has nothing to judge. A required one is judged by its schema, empty or not.
        if (!trait.required && comparableValues(working).isEmpty()) continue
        val check = checkFormInput(trait.type, working, layouts, givenAtSave(trait), workedOut(trait))
        val failures = check.failures
        data.add(check.coerced.toJsonMapOrEmpty())
        if (failures.any { it.code == SchFailCode.missingRequired }) missing.add(trait.traitId)
        failures.filter { it.code != SchFailCode.missingRequired }.forEach {
            problems.add(WfProblem(RefusedFailure(trait.traitId, it.path, it.code.name, it.message, it.userMessage, it.options)))
        }
    }
    val finished = task.doneWhen?.holds(data) ?: true
    return WfTaskStatus(
        complete = missing.isEmpty() && finished,
        valid = problems.isEmpty(),
        missingTraits = missing,
        invalidTraits = problems.map { it.traitId }.distinct(),
        problems = problems,
        unfinished = missing.isEmpty() && !finished,
    )
}

/**
 * The failures a task's panel shows for one trait (issue #718): before the trait has been checked as a whole (a
 * Save, or the task being left), only those on fields the user has **committed** -- a first blur must not flag
 * every untouched required field below it; after, all of them. A failure on a field beneath a committed one
 * (an element of a list the user touched) counts as committed.
 */
fun shownFailures(all: List<SchFailure>, committed: Set<String>, wholeTraitChecked: Boolean): List<SchFailure> =
    if (wholeTraitChecked) all else all.filter { f -> committed.any { c -> f.path == c || f.path.startsWith("$c.") || f.path.startsWith("$c[") } }

/**
 * Whether a stored entry is a **supplied default** (`source=prefill`, issue #679/#710), not entered data.
 *
 * The one seam where presentation asks "is this a default" (issue #829). The defaults design deliberately kept the
 * presentation -- the chip, "Use it", the reset, the summary line -- off any particular source: `prefill` is the only
 * supplier today, but others may come, and a new one joins by being recognised here, not at each place that presents
 * a default.
 */
private fun isPrefillEntry(entry: Map<String, Any?>): Boolean = entry[GE.source].toOptStr() == GSRC.prefill

/**
 * How a supplied default for [field] of [trait] is presented (issue #709/#710), from the trait's `g-layout`
 * [SchLayoutField.defaultMode]; [SLDM.filled] when the layout says nothing -- the surface's fallback lives here,
 * so a layout carries the mode only to override it.
 */
fun defaultModeOf(trait: WfTraitView, field: String): String =
    trait.fieldLayout?.fieldFor(field)?.defaultMode ?: SLDM.filled

/**
 * How a resolved view's **supplied defaults** are presented (issue #710). A default is any entry with
 * `source=prefill`; each of its fields is handled by that field's [defaultModeOf]:
 *  - **`filled`** seeds the working value ([working]) -- shown in the control, marked as a default;
 *  - **`offer`** does *not* seed; its value is held in [offered] for a "use it" link, so the control stays empty.
 *
 * [modes] records the mode of every defaulted field, so the form can mark it. Entered (`source=user`) entries go
 * whole into [working], as before -- a real value is never a default.
 */
class PrefillPresentation(
    val working: Map<String, Map<String, Any?>>,
    val offered: Map<String, Map<String, Any?>>,
    val modes: Map<String, Map<String, String>>,
)

/** Splits [view]'s entries into the [PrefillPresentation] the form seeds and marks from (issue #710). */
fun prefillPresentationOf(view: WorkflowView): PrefillPresentation {
    val working = LinkedHashMap<String, Map<String, Any?>>()
    val offered = LinkedHashMap<String, Map<String, Any?>>()
    val modes = LinkedHashMap<String, Map<String, String>>()
    for (task in view.tasks) {
        val traitById = task.allTraits.associateBy { it.traitId }
        for (entry in task.entries) {
            val traitId = entry[GE.traitId].toOptStr() ?: continue
            val data = entry[GE.data].toJsonMapOrEmpty()
            if (!isPrefillEntry(entry)) {
                working[traitId] = data
                continue
            }
            val trait = traitById[traitId]
            val filled = LinkedHashMap<String, Any?>()
            val offer = LinkedHashMap<String, Any?>()
            val fieldModes = LinkedHashMap<String, String>()
            for ((field, value) in data) {
                val mode = trait?.let { defaultModeOf(it, field) } ?: SLDM.filled
                fieldModes[field] = mode
                if (mode == SLDM.offer) offer[field] = value else filled[field] = value
            }
            if (filled.isNotEmpty()) working[traitId] = filled
            if (offer.isNotEmpty()) offered[traitId] = offer
            modes[traitId] = fieldModes
        }
    }
    return PrefillPresentation(working, offered, modes)
}

/**
 * Every task's seed values in one map, keyed by trait id (trait ids are unique across a workflow's tasks) -- what
 * the form starts from, and what it re-snapshots from the view the page re-reads after a core details edit save (issue
 * #827). Supplied defaults are split by mode ([prefillPresentationOf]): a `filled` default seeds, an `offer` one
 * does not (it is offered, not entered), so the seed and the presented form never disagree about "unsaved".
 */
fun seedValuesOf(view: WorkflowView): Map<String, Map<String, Any?>> = prefillPresentationOf(view).working

/** Whether a value reads as empty for a supplied default (absent, or text a user has cleared) -- an unapplied
 *  `offer`, the same reading [SchemaForm] uses to decide whether to draw the "Use it" link (issue #710). */
private fun isBlankPrefillValue(value: Any?): Boolean = value == null || (value is String && value.isBlank())

/**
 * How many of [task]'s supplied defaults are still **pending** (issue #710): a `filled` field the user has not
 * yet touched (still in [suggestedByTrait]), or an `offer` field not yet applied (its value in [valuesByTrait]
 * still empty). This is the count the "N fields filled from your account" line reports, and it falls to zero as
 * the user accepts, edits, or saves them -- so the line disappears once nothing is left to confirm. Pure, so a
 * `jsNodeTest` can pin it; the React form owns the state it reads.
 */
fun pendingDefaultCount(
    task: WfTaskView,
    presentation: PrefillPresentation,
    suggestedByTrait: Map<String, Set<String>>,
    valuesByTrait: Map<String, Map<String, Any?>>,
    resolvedTraits: Set<String> = emptySet(),
): Int {
    var pending = 0
    for (trait in task.traits) {
        if (trait.traitId in resolvedTraits) continue
        val modes = presentation.modes[trait.traitId] ?: continue
        val suggested = suggestedByTrait[trait.traitId] ?: emptySet()
        val values = valuesByTrait[trait.traitId] ?: emptyMap()
        for ((field, mode) in modes) {
            val isPending = if (mode == SLDM.offer) isBlankPrefillValue(values[field]) else field in suggested
            if (isPending) pending++
        }
    }
    return pending
}

/** The fields of [traitId] a form starts marking as suggested (issue #710): its `filled` defaults, shown as
 *  suggestions until the user touches them. An `offer` field is not seeded, so it is not "suggested" -- it is
 *  offered -- and is absent here. Empty when the trait carries no default. */
fun suggestedFilledFields(presentation: PrefillPresentation, traitId: String): Set<String> =
    presentation.modes[traitId]?.filterValues { it == SLDM.filled }?.keys ?: emptySet()

/**
 * What a save sends of a trait's [payload] under its [layout] (issue #1071): only the fields an `authoritative` layout
 * lists -- the ones the form shows, which an edit save writes, refusing any other -- and the whole payload otherwise.
 * Pure.
 */
fun shownPayload(payload: Map<String, Any?>, layout: SchLayout?): Map<String, Any?> =
    if (layout?.mode == SchLayoutMode.authoritative) payload.filterKeys { it in layout.fieldNames } else payload

/**
 * The `entries` a save posts, from the values collected per trait (issue #536): each is a `{traitId, data}`
 * entry, the shape the save endpoint stores. A trait with no values collected is still sent as an empty entry,
 * so the gate sees it as present-but-empty rather than missing only because the page skipped it — the same
 * presence rule the backend applies.
 */
fun workflowSaveEntries(valuesByTrait: Map<String, Map<String, Any?>>): List<Map<String, Any?>> =
    valuesByTrait.map { (traitId, data) -> mapOf(GE.traitId to traitId, GE.data to data) }

/**
 * The body a workflow save posts: which workflow, task and save, and the collected entries. A core details workflow `edit`
 * save (issue #659) also carries the [gedraId] of the form it updates; a create save omits it (null). [counterTokens]
 * are those of the ids a counter issued for the page (issue #1849).
 */
fun workflowSaveBody(
    workflowId: String,
    taskId: String,
    saveId: String,
    entries: List<Map<String, Any?>>,
    gedraId: String? = null,
    forUserRef: String? = null,
    counterTokens: List<String> = emptyList(),
): Map<String, Any?> = buildMap {
    put(GDF.workflowId, workflowId)
    put(GDF.taskId, taskId)
    put(GDF.saveId, saveId)
    put(GDF.entries, entries)
    gedraId?.let { put(GDF.gedraId, it) }
    // Create the form for another user (issue #727): a create save only, so a picked user rides the body just
    // as the plain create sends `user`; an edit save passes null.
    forUserRef?.trim()?.ifEmpty { null }?.let { put(EI.user, it) }
    // The tokens of the ids the page asked a counter for (issue #1849), which a save storing them must send.
    if (counterTokens.isNotEmpty()) put(CTR.counterTokens, counterTokens)
}

/**
 * The outcome of a save: whether it happened, the required trait ids left unmet, and -- on a create -- the created
 * form, whose id the page returns to the listing with. An edit carries none of the form (issue #827): it says only
 * that the form's state may have moved, and the page re-reads the view to show what changed.
 */
class WorkflowSaveOutcome(
    val saved: Boolean,
    val unmetTraits: List<String>,
    val item: Map<String, Any?>,
)

/** Reads a `/gedra/workflow/save` `results` map into a [WorkflowSaveOutcome]. */
fun parseSaveOutcome(results: Map<String, Any?>): WorkflowSaveOutcome = WorkflowSaveOutcome(
    saved = results[WSF.saved] == true,
    unmetTraits = results[WSF.unmetTraits].toJsonListOfStrings(),
    item = results[WSF.item].toJsonMapOrEmpty(),
)

/**
 * A trait locked for this caller on a form (issue #857): which workflow locks it ([workflowId], [label]) and whether
 * this caller may override the lock with a reason ([canOverride]). Or, with a [writeMessage], a trait whose write rule does
 * not hold on the form (issue #2065): no workflow's, and nobody's to override.
 */
class TraitLock(
    val traitId: String,
    val workflowId: String,
    val label: String,
    val canOverride: Boolean,
    /** The trait's name as the server's refusals give it, by the rule every page names a trait with (issue #1520). */
    val name: String = humanizeFieldName(traitId),
    /** What the trait's write rule says (issue #2065), when that is what holds it; null for a workflow's lock. */
    val writeMessage: String? = null,
) {
    /** How a lock message names this lock -- the wording the backend's refusals share ([TraitLockCopy]). */
    val names: LockNames get() = LockNames(name, label)
}

/** The workflows' locks among these, without the traits' write rules (issue #2065). */
fun List<TraitLock>.workflowLocks(): List<TraitLock> = filter { it.writeMessage == null }

/**
 * Whether overriding a lock among these could save something: one this caller may override, on a trait no write rule holds
 * as well (issue #2065), since nobody may override a rule.
 */
fun List<TraitLock>.anyOverridable(): Boolean {
    val ruled = filter { it.writeMessage != null }.mapTo(HashSet()) { it.traitId }
    return any { it.canOverride && it.traitId !in ruled }
}

/** The write rules among these (issue #2065), as the backend's refusal names them ([TraitLockCopy.writeRefused]). */
fun List<TraitLock>.writeRules(): List<WriteRuleNames> = mapNotNull { l -> l.writeMessage?.let { WriteRuleNames(l.name, it) } }

/**
 * What a page says of one trait [held] for this caller, a line each: what its write rule says (issue #2065), then the
 * workflows locking it (issue #857) -- "Locked while this claim is in the Settlement workflow." -- with [form] the client's
 * word for a form. Empty for a trait not held. Pure, and covered under `jsNodeTest`.
 */
fun heldLines(held: List<TraitLock>, form: String = "form"): List<String> = buildList {
    addAll(held.mapNotNull { it.writeMessage })
    val workflows = held.workflowLocks().map { it.label }
    if (workflows.isNotEmpty()) add(TraitLockCopy.lockedWhile(workflows, form) + ".")
}

/**
 * The raw editor's notice of the traits its caller may not change: each write rule (issue #2065), naming its trait,
 * then the workflows' locks (issue #857) together, and whether one may be overridden. Empty when nothing is held. Pure, and
 * covered under `jsNodeTest`.
 */
fun heldNotice(held: List<TraitLock>, form: String = "form"): List<String> = buildList {
    addAll(held.writeRules().map { it.line })
    val locks = held.workflowLocks()
    if (locks.isNotEmpty()) {
        val byWorkflow = locks.groupBy({ it.label }, { it.name })
        add(
            byWorkflow.entries.joinToString(" ") { (workflow, traits) ->
                "${TraitLockCopy.lockedWhile(listOf(workflow), form)}: ${joinAsPhrase(traits)}."
            } + " Changes to ${if (locks.map { it.traitId }.distinct().size == 1) "it" else "them"} can't be saved" +
                if (held.anyOverridable()) " unless you override the lock, by Save." else ".",
        )
    }
}

/**
 * The locks endpoint's answer (issues #857, #1433): the traits locked for this caller, and whether the whole form is
 * ([keptToOwner]) -- kept to its owner from them.
 */
class FormLocks(
    val traits: List<TraitLock> = emptyList(),
    val keptToOwner: Boolean = false,
    /** The approvals a saved change to a trait would reverse (issue #2054). */
    val editReverses: List<EditReverse> = emptyList(),
)

/** The locks endpoint's results as [FormLocks] (issue #1433). Pure, and covered under `jsNodeTest`. */
fun parseFormLocks(results: Map<String, Any?>): FormLocks = FormLocks(
    parseTraitLocks(results[WVF.lockedTraits]), results[WVF.keptToOwner] == true, parseEditReverses(results[WVF.editReverses]),
)

/**
 * An approval given now that a saved change to a trait would reverse (issue #2054): the trait ([traitId], and its
 * [traitName] as the pages head it), the approval's name ([approvalName], as the backend gives it), its workflow
 * ([workflowId], named [workflowLabel]), and the names of the traits it takes from the form ([removes], issue #2067).
 */
class EditReverse(
    val traitId: String,
    val traitName: String,
    val approvalName: String,
    val workflowId: String = "",
    val workflowLabel: String = "",
    val removes: List<String> = emptyList(),
)

/** A view's or the locks endpoint's `editReverses` (issue #2054). Pure, and covered under `jsNodeTest`. */
fun parseEditReverses(raw: Any?): List<EditReverse> = raw.toJsonListOfMaps().mapNotNull { r ->
    val traitId = r[WFD.traitId].toOptStr() ?: return@mapNotNull null
    val workflowId = r[WFD.workflowId].toOptStr().orEmpty()
    EditReverse(
        traitId, r[WVF.traitName].toOptStr() ?: humanizeFieldName(traitId), r[WVF.approvalName].toOptStr().orEmpty(),
        workflowId, r[WFD.label].toOptStr()?.ifBlank { null } ?: workflowId, r[WVF.removes].toJsonListOfStrings(),
    )
}

/**
 * The line under a trait a saved change to would reverse [reverses] (issue #2054), on a workflow's task: "Saving a
 * change here reverses “Approve the outcome”, which then has to be given again." Each approval is named once, and by
 * its workflow too when they come from more than one ([approvalNames]); then the traits they take from the form (issue
 * #2067). Null for none. Pure, and covered under `jsNodeTest`.
 */
fun editReversesHere(reverses: List<EditReverse>): String? {
    val names = approvalNames(reverses).values.distinct().ifEmpty { return null }
    return "Saving a change here reverses ${joinedNames(names, "and")}, which then " +
        "${if (names.size == 1) "has" else "have"} to be given again." + removesLine(reverses.flatMap { it.removes })
}

/**
 * The raw editor's lines for [reverses] (issue #2054), one per approval, naming the traits a change to would reverse it:
 * "Saving a change to Assessment or Evidence reverses “Approve the outcome”, which then has to be given again." An
 * approval is told apart by its workflow as well as its name, so two workflows' approvals of one name are two lines,
 * each naming its workflow, and each ends with the traits it takes from the form (issue #2067). The server lists only
 * the traits this caller may write now (issue #2073), so nothing here filters out a locked one. Pure, and covered under
 * `jsNodeTest`.
 */
fun editReversesLines(reverses: List<EditReverse>): List<String> {
    val names = approvalNames(reverses)
    return reverses.groupBy { it.workflowId to it.approvalName }.map { (key, ones) ->
        "Saving a change to ${joinedNames(ones.map { it.traitName }.distinct(), "or")} reverses ${names.getValue(key)}, " +
            "which then has to be given again." + removesLine(ones.flatMap { it.removes })
    }
}

/**
 * Each approval of [reverses], by workflow and name, as a sentence quotes it: “Approve”, or “Approve” of Settlement
 * when the approvals come from more than one workflow, so two of one name are told apart.
 */
private fun approvalNames(reverses: List<EditReverse>): Map<Pair<String, String>, String> {
    val severalWorkflows = reverses.map { it.workflowId }.distinct().size > 1
    return reverses.associate { r ->
        (r.workflowId to r.approvalName) to ("“${r.approvalName}”" + if (severalWorkflows) " of ${r.workflowLabel}" else "")
    }
}

/** [names] joined for a sentence with [conjunction]: "A", "A and B", "A, B, and C" (the serial comma). */
private fun joinedNames(names: List<String>, conjunction: String): String = when (names.size) {
    0 -> ""
    1 -> names.single()
    2 -> "${names[0]} $conjunction ${names[1]}"
    else -> "${names.dropLast(1).joinToString(", ")}, $conjunction ${names.last()}"
}

/** A view's or the locks endpoint's `lockedTraits` (issue #857). Pure, and covered under `jsNodeTest`. */
fun parseTraitLocks(raw: Any?): List<TraitLock> = raw.toJsonListOfMaps().mapNotNull { l ->
    TraitLock(
        traitId = l[WFD.traitId].toOptStr() ?: return@mapNotNull null,
        workflowId = l[WFD.workflowId].toOptStr().orEmpty(),
        label = l[WFD.label].toOptStr().orEmpty(),
        canOverride = l[WVF.canOverride] == true,
        name = l[WVF.traitName].toOptStr() ?: humanizeFieldName(l[WFD.traitId].toOptStr().orEmpty()),
        writeMessage = l[WVF.writeMessage].toOptStr(),
    )
}
