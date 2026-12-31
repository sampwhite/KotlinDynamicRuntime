package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.traitNameOf
import com.dynamicruntime.common.gedra.workflow.TraitLockCopy
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfPhase
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.schema.LAYSTR
import com.dynamicruntime.common.schema.SLDM
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.util.analyzeTemplate
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.await
import kotlin.js.Promise
import kotlinx.coroutines.launch
import react.ChildrenBuilder
import react.FC
import react.Props
import react.dom.html.ReactHTML.button
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.h1
import react.dom.html.ReactHTML.h2
import react.dom.html.ReactHTML.p
import react.dom.html.ReactHTML.span
import react.Key
import react.dom.html.ReactHTML.ul
import react.dom.html.ReactHTML.li
import react.useEffect
import react.useRef
import react.useState
import web.cssom.ClassName
import com.dynamicruntime.common.counter.counterFieldsOf
import com.dynamicruntime.common.util.escapeMarkdown
import com.dynamicruntime.common.util.humanizeFieldName
import com.dynamicruntime.common.util.toJsonListOfMaps

private val wfFormScope = MainScope()

/** Between a trait's id and a field of it, in the key its uniqueness is asked under (issue #1851). */
private const val uniqueKeyMark = '\u0000'

external interface WorkflowFormProps : Props {
    /** The resolved workflow view to render -- a creation workflow, or a core details workflow resolved against a form. */
    var view: WorkflowView

    /** The form a core details edit updates (issue #659); null for a creation workflow, which makes a new form. */
    var gedraId: String?

    /**
     * The client whose copy of the workflow save to post to (issue #714): the form's own, when it is another
     * client's than the caller's and that client has a copy; null posts to the shared path, bound to the
     * caller's own client. The page derives it from the view it fetched (`clientOfResolvedPath`), so the save
     * goes where the view came from.
     */
    var client: String?

    /**
     * Whether a core details edit opens already in edit mode (issue #694): the forms-list status chip's direct-to-edit
     * link sets it; the "View Info" action leaves it unset for the read-only view. Ignored for a creation form,
     * which is always editable.
     */
    var initialEditing: Boolean?

    /**
     * Opens the **raw** editor for this form (issue #694), offered as a "Raw edit" link on the core details workflow's
     * read-only view. The core details workflow is an on-boarding *subset* of traits; the raw editor edits every trait,
     * including ones set by API or other workflows. Null when the caller's surface has no patch endpoint (a control
     * that could only fail is not shown), or for a creation form.
     */
    var onRawEdit: (() -> Unit)?

    /**
     * Opens the raw **read-only** view of this form (issue #726), offered as "View raw" beside "Raw edit" on the
     * core details workflow's read-only view: every trait, looked at rather than edited. Null for a creation form, which has no
     * stored form to view yet.
     */
    var onRawView: (() -> Unit)?

    /**
     * The task the rail shows (issue #700), for a multi-task core details workflow; ignored (every task renders) for a
     * single-task core details workflow or a creation form. The page chooses it from the URL or the view's earliest
     * task needing action.
     */
    var activeTask: String?

    /** Called when the user picks a task in the rail (issue #700); the page owns the choice, since it rides the
     *  address. Unset (with a single task) means no rail. */
    var onSelectTask: ((String) -> Unit)?

    /**
     * Told whether any task holds edits not yet saved (issue #700), each time that changes -- what the page arms
     * the leave guard on. Client-side: a working value differing from the last stored one.
     */
    var onDirtyChange: ((Boolean) -> Unit)?

    /**
     * Whether a **create** workflow may be run for another user (issue #727): true for an administrator, so the
     * creation form offers the [FormUserPicker] and the create save carries the chosen user. Ignored for a
     * core details edit (that acts on an existing form). Absent/false hides the picker -- the ordinary self-create.
     */
    var allowCreateForUser: Boolean?

    /**
     * The ftype a creation page was opened with (issue #1904), from its address: chosen as the page opens when a task
     * offers it. Null or empty for none.
     */
    var givenFtype: String?

    /**
     * Puts the form into this **normal workflow** (issue #791), offered as Engage in place of Edit when the view
     * says the form may engage ([WorkflowView.canEngage]). The page owns the call and the reload after it.
     */
    var onEngage: (() -> Unit)?

    /**
     * Told that an approval of task `taskId` has settled (issue #832) -- given or reversed (issue #1787; `refusal` null),
     * or refused by the endpoint (a 4xx: already approved, not the current step, not a reviewer, nothing to reverse).
     * Either way the form's state may have moved, so the page reads the view again, staying on that step, and keeps any
     * [approveRefusal] across the reload so it is still shown by the step it concerns. A failure that never reached a
     * verdict (the network, a 5xx) is not reported here: the form shows it itself, since a reload would only fail too.
     * Unset for a view with no approval.
     */
    var onApproveSettled: ((taskId: String, refusal: ApproveRefusal?) -> Unit)?

    /** The refusal the last approval came back with (issue #832), kept by the page across the reload that followed. */
    var approveRefusal: ApproveRefusal?

    /**
     * Re-reads the view after task `taskId`'s edit save (issue #827), staying on that task. A save says only that the
     * form's state may have moved -- saving one task can move another's mark, a lock, the task needing action -- so the
     * page reads the whole view again **in place**: the form is not remounted, so the other tasks' unsaved edits
     * survive. Resolves with the fresh view once the page holds it, null when the form no longer resolves; rejects
     * when the read fails. Unset for a creation form, whose save leaves the page.
     */
    var refreshView: ((taskId: String) -> Promise<WorkflowView?>)?

    /**
     * Re-reads the view in place after a Design View edit of the workflow's copy has saved (issue #984), so the change
     * shows without a reload or a remount. Unset where the page has no such read; the edit then shows on the next.
     */
    var onDesignEdited: (() -> Unit)?

    /**
     * Turns Design View on or off (issue #1577): the page's toggle from [useDesignViewSwitch], which re-reads the view
     * with or without the explanation. Unset, the header draws no switch.
     */
    var onDesignToggle: (() -> Unit)?

    /**
     * Draws the page for an ftype in Design View (issue #1903): told the type's id, `DSV.noFtype`, or empty for the
     * form's own. The page re-reads the view in place. Unset, the choice is not offered.
     */
    var onDrawnFtype: ((String) -> Unit)?
}

/**
 * An approval's refusal (issue #832) and the task it concerns -- shown by that task's button, and nowhere else -- led by
 * what could not be done: given, or reversed (issue #1787).
 */
class ApproveRefusal(val taskId: String, val error: DisplayError, val lead: String)

/**
 * Renders a resolved workflow and saves it (issues #536, #659). Each trait a task collects is drawn from *its
 * own resolved schema* (carried in the view's `$defs`) through the shared [SchemaForm], in the workflow's order
 * with its `required` flags. It serves two shapes on one component, matching the backend's one view/save
 * endpoint:
 *
 *  - **Creation** (`gedraId == null`): one task, always editable, its `create` save makes the form; on success
 *    the page returns to the listing it was launched from with the new row flashed (issue #758), through the
 *    one shared return every create surface uses (`formsCreateReturn`).
 *  - **Core details edit** (`gedraId != null`): the form's one-to-three tasks, each seeded from its current entries,
 *    shown **read-only with an Edit toggle** ("View Info"); editing reveals each task's `edit` save, which updates the
 *    form. Saving does not gate on completeness -- incomplete core details are recorded as state, not
 *    refused -- so a required trait left empty comes back only through the status column, not as a block here.
 *
 * A field the schema rejects is a per-trait validation failure shown against that field. A required trait is met
 * by an entry being **present**, even with empty data (issue #826), and this page sends one for every trait -- an
 * untouched one as `{}` -- so from here the create gate is met whenever the save passes validation; what a trait
 * needs of its content is its schema's required fields, which fail as validation. A create save that does omit a
 * required trait (an API caller can) returns `saved=false` naming the unmet traits, and each named section says so.
 */
val WorkflowForm = FC<WorkflowFormProps> { props ->
    // The view as it arrived; what the page draws ([wf], below) follows the ftype chosen in it (issue #1904).
    val base = props.view
    val gedraId = props.gedraId
    val isEdit = gedraId != null
    // A link in the workflow's copy to a document opens it in the app (issue #1136).
    val shellFacts = useShellFacts()
    // What the client calls a form (issue #1940): the page's own sentences about the form say it in that word.
    val form = shellFacts.formWords.form
    val copyLinks = shellFacts.copyLinkResolver()

    // Seed every task's fields from its current entries (empty for a creation view). Trait ids are unique across
    // a workflow's tasks, so one map serves them all.
    val presentation = prefillPresentationOf(base)
    val seeded: Map<String, Map<String, Any?>> = presentation.working

    // A creation form is always editable; a core details edit starts read-only (the "View Info" view) unless the URL
    // asked for edit mode (issue #694, the forms-list chip's direct-to-edit link).
    // A normal workflow's tasks are worked on only once the form is engaged and while the workflow is still
    // calculated (issue #791): before, the page offers Engage; after it closes (frozen), what it recorded stands.
    // The one task on screen when the core details workflow shows a task at a time (issue #700), else null -- what Edit is offered on.
    val railMode = isEdit && base.tasks.size > 1 && props.onSelectTask != null
    fun shownIn(view: WorkflowView) =
        if (railMode) view.tasks.firstOrNull { it.id == props.activeTask } ?: view.tasks.firstOrNull() else null
    var editing by useState(if (isEdit) props.initialEditing == true && base.offersEdit(shownIn(base)) else true)
    // The user a create is being made for (issue #727), when an admin picked one; null is the self-create.
    // Meaningful only on a creation form; a core details edit never reads it.
    var pickedUser by useState<AdminUser?>(null)
    // Each of the four states a save settles is also held by its setter, which a save's continuation updates with a
    // transform: it runs after two round trips (the save, then the view's re-read, issue #827), and the values its
    // closure captured at the click are stale by then if the user typed on meanwhile.
    // A page opened with its ftype given (issue #1904) starts with it chosen.
    val valuesState = useState(withGivenFtype(base, seeded, props.givenFtype))
    var valuesByTrait by valuesState
    // What the page draws: each task that switches with the ftype draws the one chosen now (issue #1904), so everything
    // below -- the checks, the required marks, the save, and "unsaved" -- goes by what is drawn. What was typed for
    // another ftype stays in [valuesByTrait], drawn again if it is chosen again, and is not sent.
    val wf = drawnFor(base, valuesByTrait)
    val shownTask = shownIn(wf)
    // The page's data grids (issue #1885), each in its trait's scope: saved with its task, their unsaved rows unsaved.
    val drafts = useTableDrafts()
    val updateValues = valuesState.component2()
    // The ids a counter issued for this form (issue #1849), asked for while the form can be saved -- as a create opens,
    // or as an edit starts on a form whose counter field is empty -- so the person sees them before saving, with the
    // tokens the save sends back to store them. Keyed by the fields still lacking one, so a view read again in place
    // that adds one asks for it, and typing asks nothing. Each ask uses up an id, so an id is asked for only once the form
    // draws its field, and kept for the rest of the visit (issue #2112): changing an answer back puts it back. A counter
    // that gives its ids at save (issue #1852) is asked nothing here: a create leaves its field to the server, and an edit
    // asks at Save.
    val keptIdsState = useState<List<KeptId>>(emptyList())
    val keptIds by keptIdsState
    val updateKeptIds = keptIdsState.component2()
    // How this page's forms decide which fields they draw, as each section's [SchemaForm] does, so what is given an id is
    // judged by the same plan that draws the field, or leaves it off.
    val fieldOpts = FormOpts(
        friendly = true, gateAllows = buildCfactGate(wf.cfacts), fieldLayouts = wf.fieldLayouts, countersOnSave = wf.countersOnSave,
        derivedRootIsTraitData = true,
    )

    /** The same for the section of the trait [traitId] when it holds [held], its computed values worked out (issue #2126). */
    fun optsFor(traitId: String, type: SchType, held: Map<String, Any?>): FormOpts =
        fieldOpts.workingOn(type, held, FormTables(drafts, traitId))

    /** [held], [trait]'s values, as a save sends them: without the text of a field its computed values have taken off the form. */
    fun sentOf(trait: WfTraitView, held: Map<String, Any?>): Map<String, Any?> =
        withoutRuledOut(held, optsFor(trait.traitId, trait.type, held).workedOut)
    var counterError by useState<DisplayError?>(null)
    val savedTypes = wf.tasks.flatMap { wf.savedTraits(it) }.associate { it.traitId to it.type }
    val counterSlots = if (isEdit && !editing) {
        emptyList()
    } else {
        savedTypes.flatMap { (traitId, type) ->
            val held = valuesByTrait[traitId] ?: emptyMap()
            counterSlotsToFill(listOf(traitId to type), optsFor(traitId, type, held)) { held }
        }
    }
    // Which supplied `filled` defaults are still suggestions (issue #710), by trait: seeded from the view's
    // filled defaults, a field leaving the set the first time it is touched (below) and a "reset" putting it
    // back. `offer` defaults are not seeded here -- they are not shown until applied, so they are never
    // "suggested". Empty for a form that carries no prefill, which is every form but the demo today.
    val suggestedState = useState(base.tasks.flatMap { it.allTraits }.associate { t ->
        t.traitId to suggestedFilledFields(presentation, t.traitId)
    }.filterValues { it.isNotEmpty() })
    var suggestedByTrait by suggestedState
    val updateSuggested = suggestedState.component2()
    // Traits whose defaults are settled: once a task saves, its fields are stored as the user's own, so they
    // drop every default affordance (chip, "Use it", "reset") and read as ordinary fields (issue #710). The
    // `presentation` re-derives from the view the page re-reads after a save (issue #827), which returns those
    // entries as `source=user`, carrying nothing to present; this covers a save whose re-read failed.
    val resolvedState = useState(emptySet<String>())
    val resolvedTraits by resolvedState
    val updateResolved = resolvedState.component2()
    // The last-stored values, refreshed on each successful save -- what "unsaved" is measured against, so after a
    // save the saved task reads as clean rather than as differing from the first-render `seeded` snapshot.
    val storedState = useState(seeded)
    val stored by storedState
    val updateStored = storedState.component2()

    /** The id for each of [slots]: the one this form stores there, which never changes, else one kept, else the next. */
    suspend fun counterIdsFor(slots: List<CounterSlot>): List<KeptId> =
        idsFor(slots, storedIds(slots, stored, props.client) + keptIds, client = props.client) { id ->
            updateKeptIds { keptWith(it, listOf(id)) }
        }

    useEffect(counterSlots.joinToString { "${it.traitId}.${it.field}" }) {
        counterError = null
        if (counterSlots.isEmpty()) return@useEffect
        try {
            // Every id asked for before any lands, so one landing does not start the ask over (see `useCounterIds`).
            val ids = counterIdsFor(counterSlots)
            updateValues { current ->
                ids.fold(current) { acc, id ->
                    val values = acc[id.slot.traitId].orEmpty()
                    val wanted = savedTypes[id.slot.traitId]
                        ?.let { wantsId(it, values, id.slot.field, optsFor(id.slot.traitId, it, values)) } == true
                    if (wanted) acc + (id.slot.traitId to (values + (id.slot.field to id.value))) else acc
                }
            }
        } catch (e: CancellationException) {
            throw e // the answers changed while it was asking, or the page was left
        } catch (e: Throwable) {
            counterError = userFacingError(e)
        }
    }
    // A view read again in place may draw a trait this form has not: its form's type was changed by a save, or Design View
    // draws another type (issue #1903). Seeded from that view as the first was, or its stored data would be drawn empty and
    // a save would replace it. One drawn before keeps what it holds, typed or not. Every trait a switch of ftype may draw
    // counts (issue #1904), since the first view seeded them all.
    val drawnTraits = useRef(base.tasks.flatMap { it.allTraits }.map { it.traitId }.toSet())
    useEffect(base) {
        val drawn = drawnTraits.current ?: emptySet()
        val arrived = base.tasks.flatMap { it.allTraits }.map { it.traitId }.toSet() - drawn
        if (arrived.isEmpty()) return@useEffect
        drawnTraits.current = drawn + arrived
        val values = presentation.working.filterKeys { it in arrived }
        updateValues { it + values }
        updateStored { it + values }
        val suggested = arrived.associateWith { suggestedFilledFields(presentation, it) }.filterValues { it.isNotEmpty() }
        updateSuggested { it + suggested }
    }
    // An approval in flight (issue #832), by task, and a failure that never reached a verdict -- the network, a 5xx --
    // shown by that task's button. A refusal instead goes to the page, which reloads (see `onApproveSettled`).
    var approvingTask by useState<String?>(null)
    var approveFailure by useState<ApproveRefusal?>(null)
    // The approval being reversed (issue #1787), as `<task>.<step>`, while its request runs.
    var reversingKey by useState<String?>(null)
    var failuresByTrait by useState<Map<String, List<SchFailure>>>(emptyMap())
    // Commit-time validation (issue #718): per trait, the fields the user has committed (blurred, or picked), and
    // the traits checked as a whole -- by a Save, or by leaving the task. `failuresByTrait` always holds a trait's
    // full check; these two decide how much of it the panel shows, so a first blur does not flag every untouched
    // required field beneath it.
    var committedByTrait by useState<Map<String, Set<String>>>(emptyMap())
    var wholeChecked by useState<Set<String>>(emptySet())
    // Traits with a field committed since the last render, checked once the commit's new value is in `valuesByTrait`.
    var pendingChecks by useState<Set<String>>(emptySet())
    var unmetTraits by useState<Set<String>>(emptySet())
    var savingTask by useState<String?>(null)
    var runError by useState<DisplayError?>(null)
    // The save the server refused, whose fields the form marks (issue #2111).
    var refusedSave by useState<RefusedSave?>(null)
    // The task whose Save the page's own check stopped, so that Save can say where to look (issue #2111).
    var stoppedTask by useState<String?>(null)
    // A save that landed but whose re-read of the view failed (issue #827): said beside the save rather than as a failed
    // save, since the data is stored -- only what the page shows of the form's state may be behind.
    var refreshError by useState<DisplayError?>(null)
    // Whether a core details edit has saved since the page opened -- the "✓ Saved." beside the header's actions.
    var justSaved by useState(false)

    // Design View (issue #972): on when this session asked for it and the backend answered with its block, which it
    // does only for a client administrator. What is selected and the two display switches are the page's own state.
    var designSelected by useState<DesignTarget?>(null)
    var designShowAllIds by useState(false)
    var designShowHidden by useState(true)
    val designSession = wf.design?.takeIf { designViewRequested() }?.let {
        DesignSession(
            it, designSelected, { t -> designSelected = t }, designShowAllIds, designShowHidden,
            // The form's client when it is another client's (issue #714's surface client): Design View reads and
            // saves there, as the view and the save do.
            workflowId = wf.workflowId, client = props.client, afterEdit = { props.onDesignEdited?.invoke() },
            isEdit = isEdit,
        )
    }
    // The inspector is fixed to the window's right edge; the page makes room for it rather than being covered.
    val designOpen = designSession != null
    useEffect(designOpen) {
        if (!designOpen) return@useEffect
        // An effect is a coroutine React cancels when it re-runs or the page unmounts (see DebugChoicePage): the
        // class is held for as long as this effect is, and removed in `finally`.
        document.body?.classList?.add(designOpenClass)
        try {
            awaitCancellation()
        } finally {
            document.body?.classList?.remove(designOpenClass)
        }
    }

    // Whether any task holds unsaved edits (issue #700): reported to the page when it changes, so the page can
    // arm the leave guard while there is something to lose and disarm it once saved or reverted.
    val anyUnsaved = isEdit && (wf.tasks.any { taskUnsaved(it, valuesByTrait, stored, ::sentOf) } || drafts.anyDirty())
    useEffect(anyUnsaved) { props.onDirtyChange?.invoke(anyUnsaved) }

    fun valuesOf(traitId: String): Map<String, Any?> = valuesByTrait[traitId] ?: emptyMap()

    /** How the section of [trait] is drawn as it stands ([optsFor]). */
    fun optsOf(trait: WfTraitView): FormOpts = optsFor(trait.traitId, trait.type, valuesOf(trait.traitId))

    /** Whether [task] holds edits not yet saved: its fields' values, or its traits' grids' rows (issue #1885). */
    fun taskHasUnsaved(task: WfTaskView): Boolean =
        taskUnsaved(task, valuesByTrait, stored, ::sentOf) || drafts.anyDirty(wf.savedTraits(task).map { it.traitId }.toSet())

    /** The fields of [trait] a counter gives an id when this form is saved (issue #1852); none of a trait not written here. */
    fun givenAtSave(trait: WfTraitView): Set<String> = when {
        wf.countersOnSave.isEmpty() || !wf.writes(trait) -> emptySet()
        else -> fieldsGivenAtSave(trait.type, valuesOf(trait.traitId), optsOf(trait))
    }

    // A unique field (issue #1851): asked about as it is left, of the forms of whoever this form is or is being made for. A
    // trait locked here, or only shown, is not this caller's to change, so it is not asked about.
    val uniqueChecks = useUniqueChecks(
        props.client, gedraId.takeIf { isEdit }, pickedUser?.ref.takeIf { !isEdit },
        // Where the form draws the field now: on the task shown, and not one its layout or a gate leaves out.
        pathOf = { traitId, field ->
            val shown = shownTask?.let { listOf(it) } ?: wf.tasks
            shown.firstNotNullOfOrNull { t -> t.traits.firstOrNull { it.traitId == traitId } }
                ?.takeIf { drawsField(it.type, valuesOf(traitId), field, optsOf(it)) }
                ?.let { "$traitId$uniqueKeyMark$field" }
        },
    ) { key ->
        val traitId = key.substringBefore(uniqueKeyMark)
        wf.tasks.firstNotNullOfOrNull { t -> t.traits.firstOrNull { it.traitId == traitId && wf.writes(it) } }
            ?.let { uniqueAskOf(traitId, it.type, key.substringAfter(uniqueKeyMark), valuesOf(traitId)) }
    }

    /** The unique fields of the trait [traitId] whose value is taken, as failures of its form. */
    fun takenIn(traitId: String): List<SchFailure> = uniqueChecks.failures
        .filter { it.path.substringBefore(uniqueKeyMark) == traitId }
        .map { it.copy(path = it.path.substringAfter(uniqueKeyMark)) }

    /**
     * What this form says of [failure], found in [values]: the way to the field as it labels it, led by the trait's name when
     * [task] has others, and then the words it has for it.
     */
    fun failureText(task: WfTaskView, failure: RefusedFailure, values: Map<String, Any?>): String {
        val trait = wf.tasks.firstNotNullOfOrNull { t -> t.traits.firstOrNull { it.traitId == failure.traitId } }
            ?: return labeledMessage(
                listOf(humanizeFieldName(failure.traitId), failure.path).filter { it.isNotEmpty() }.joinToString(", "),
                failure.userMessage ?: failure.message,
            )
        val opts = FormOpts(friendly = true, fieldLayouts = wf.fieldLayouts, entryLabel = shellFacts.entryLabel)
        val alone = task.traits.singleOrNull()?.traitId == failure.traitId
        val label = listOfNotNull(
            traitName(trait).takeUnless { alone }, failureLabel(trait.type, values, failure.path, opts).ifEmpty { null },
        ).joinToString(", ")
        return labeledMessage(label, failureWords(trait.type, values, failure, opts))
    }

    /** [trait]'s values as they stand, checked as its save would be. */
    fun checkTrait(trait: WfTraitView, values: Map<String, Any?> = valuesOf(trait.traitId)): InputCheck {
        val opts = optsFor(trait.traitId, trait.type, values)
        val check = checkFormInput(trait.type, values, wf.fieldLayouts, givenAtSave(trait), opts.workedOut)
        if (!isEdit) return check
        return withoutUnseen(check, trait.type, stored[trait.traitId].orEmpty()) { drawsFailure(trait.type, values, it, opts) }
    }

    // The per-field supplied-default descriptors for a trait's form (issue #710): each defaulted field's mode, an
    // `offer`'s value for its "Use it" link, whether a `filled` default is still a suggestion, and -- once the
    // user has touched it -- a reset that restores the value and the mark. Applying an offer needs no callback:
    // it runs through the field's ordinary edit path in SchemaForm, so only the reset is wired here.
    fun prefillFor(traitId: String): Map<String, FieldPrefill> {
        if (traitId in resolvedTraits) return emptyMap()
        val modes = presentation.modes[traitId] ?: return emptyMap()
        val suggested = suggestedByTrait[traitId] ?: emptySet()
        val filledValues = presentation.working[traitId] ?: emptyMap()
        val offered = presentation.offered[traitId] ?: emptyMap()
        return modes.mapValues { (field, mode) ->
            if (mode == SLDM.offer) {
                FieldPrefill(mode = SLDM.offer, offeredValue = offered[field])
            } else {
                val isSuggested = field in suggested
                FieldPrefill(
                    mode = SLDM.filled,
                    suggested = isSuggested,
                    // Only a touched field offers a reset -- an untouched one already shows its suggestion.
                    onReset = if (isSuggested) null else ({
                        valuesByTrait = valuesByTrait +
                            (traitId to (valuesOf(traitId) + (field to filledValues[field])))
                        suggestedByTrait = suggestedByTrait +
                            (traitId to ((suggestedByTrait[traitId] ?: emptySet()) + field))
                    }),
                )
            }
        }
    }

    // The line shown when a task still holds supplied defaults (issue #710): the wording is overridable per
    // client through a task trait's layout `strings` (LAYSTR.prefillSummary), else the frontend's own copy;
    // both template over `${'$'}{count}`. Fail-safe: a broken override renders as written rather than blanking.
    fun prefillSummaryText(task: WfTaskView, count: Int): String {
        val override = task.traits.firstNotNullOfOrNull { it.fieldLayout?.strings?.get(LAYSTR.prefillSummary) }
        if (override != null) {
            return override.analyzeTemplate(evaluateWith = mapOf("count" to count)).value ?: override
        }
        val default = if (count == 1) LAYSTR.defaultPrefillOne else LAYSTR.defaultPrefillMany
        return default.analyzeTemplate(evaluateWith = mapOf("count" to count)).value ?: default
    }

    // The save a task offers for this page's mode -- its edit save against an existing form, else its create save --
    // or none (issue #817): falling back to another kind would post a create against an existing form, and a task
    // with no save of this kind (a normal workflow's approval step, say) has nothing to post.
    fun saveFor(task: WfTaskView): WfSaveView? = saveOfKind(task, isEdit)

    fun onSave(task: WfTaskView, byTrait: Map<String, Map<String, Any?>> = valuesByTrait) {
        // Client-side schema check per trait first; a failure keeps the save from leaving. A Save checks the
        // task's traits as a whole, so every failure shows from here on (issue #718), and a clean check clears
        // what an earlier one left.
        // Only the traits this task writes here (`savedTraits`): any other stays as stored.
        val checks = wf.savedTraits(task)
            .associate { it.traitId to checkTrait(it, byTrait[it.traitId] ?: emptyMap()) }
        failuresByTrait = failuresByTrait + checks.mapValues { it.value.failures }
        wholeChecked = wholeChecked + checks.keys
        if (checks.values.any { it.failures.isNotEmpty() }) {
            // Said beside Save as well as at each field, which may be scrolled away. What an earlier save was told is past.
            runError = null
            stoppedTask = task.id
            return
        }
        stoppedTask = null

        // An edit sends only the fields its form shows (issue #1071): where the layout lists them, the save writes those
        // and refuses any other, so the hidden answers the page was seeded with stay home.
        val entries = workflowSaveEntries(
            checks.mapValues { (traitId, check) ->
                val layout = task.traits.firstOrNull { it.traitId == traitId }?.let { wf.fieldLayouts[it.typeName] }
                shownPayload(check.payload ?: emptyMap(), layout.takeIf { isEdit })
            },
        )
        // A create save may be for another user (issue #727) when an admin picked one; an edit ignores it.
        val forUserRef = if (isEdit) null else pickedUser?.ref
        val save = saveFor(task) ?: return
        // An edit that adds a field a counter fills at save (issue #1852) asks for its id now, once the check has passed,
        // since the server gives one only on a create; a create leaves the field to the server.
        val atSave = if (isEdit) {
            task.traits.flatMap { trait ->
                val fields = givenAtSave(trait)
                counterFieldsOf(trait.type).filterKeys { it in fields }.map { (field, id) -> CounterSlot(trait.traitId, field, id) }
            }
        } else {
            emptyList()
        }
        // What this save sends, by trait, as the working values held it at the click -- what "stored" becomes for them.
        // Not a trait the task only shows (issue #2071): another task here may hold unsaved changes to it.
        val savedTraitIds = wf.savedTraits(task).map { it.traitId }.toSet()
        var sent = byTrait.filterKeys { it in savedTraitIds }
        val hidden = wf.savedTraits(task).associate { it.traitId to optsFor(it.traitId, it.type, sent[it.traitId].orEmpty()).workedOut }
        savingTask = task.id
        runError = null
        uniqueChecks.saving()
        refusedSave = null
        refreshError = null
        // The address this save was launched under (#758 review): a create returns to the listing only while the
        // user is still on this page, and carries *this* listing context home -- not whatever page a slow
        // response finds them on.
        val launched = routeParams()
        wfFormScope.launch {
            // Set when the create's return is under way: the page is about to unmount, so Save stays busy rather
            // than coming back live for the tick before the router hears of the move -- a second click there would
            // make a second form. The sibling create pages skip the same reset for the same reason.
            var leaving = false
            try {
                // As the ids of a form that opens are: one its counter will not issue leaves its field empty, said under
                // the form, and the save goes on, refused by the server if the field is required. Each id issued is put in
                // the form with its token, so a save refused after this sends the same id again rather than another.
                val given = atSave.mapNotNull { slot ->
                    try {
                        counterIdsFor(listOf(slot)).single()
                    } catch (e: Throwable) {
                        counterError = userFacingError(e)
                        null
                    }
                }
                fun withGiven(values: Map<String, Map<String, Any?>>) = given.fold(values) { acc, id ->
                    acc + (id.slot.traitId to (acc[id.slot.traitId].orEmpty() + (id.slot.field to id.value)))
                }
                if (given.isNotEmpty()) {
                    sent = withGiven(sent)
                    updateValues { withGiven(it) }
                }
                val body = workflowSaveBody(
                    wf.workflowId, task.id, save.id, given.fold(entries) { acc, id -> withCounterId(acc, id.slot, id.value) },
                    gedraId, forUserRef, keptWith(keptIds, given).mapNotNull { it.token },
                )
                val outcome = WorkflowApi.save(body, props.client)
                if (!outcome.saved) {
                    // The create gate: the required traits still empty.
                    unmetTraits = outcome.unmetTraits.toSet()
                } else if (!isEdit) {
                    // A create goes straight back to the listing it was launched from, the new row flashed (issue
                    // #758) -- the same return the trait-picker create makes (#663, #669), which this surface
                    // never got: it stopped on an in-place "Form created" page instead. A form whose core details workflow still
                    // needs information says so on its row's status chip, which links into the core details editor.
                    // The ids counters gave it at save (issue #1852), which the person has not seen: the listing names them.
                    val givenIds = idsGivenAtSave(outcome.item[GDF.entries].toJsonListOfMaps(), wf.countersOnSave) { traitId ->
                        wf.tasks.firstNotNullOfOrNull { t -> t.traits.firstOrNull { it.traitId == traitId }?.type }
                    }
                    formsCreateReturn(launched, routeParams(), outcome.item[GDF.gedraId] as? String, givenIds = givenIds)?.let {
                        leaving = true
                        navigate(it)
                    }
                } else {
                    justSaved = true
                    // A core details edit stays on the form and in edit mode -- a multi-task core details workflow is saved one task
                    // at a time, so exiting or re-seeding the whole form here would discard the other tasks'
                    // in-progress edits. The save answers only that the form's state may have moved (issue #827),
                    // so the page re-reads the whole view in place, and the stored snapshot is re-taken from it --
                    // the same presented shape the seed used (filled prefill defaults seeded, offer ones held aside;
                    // issues #679/#710) -- then only *this* task's (possibly server-canonicalized) values are pushed
                    // into the fields; other tasks keep what the user has typed. The rail's marks, locks and
                    // approvals follow from the fresh view the page now holds. "Done" returns to read-only.
                    // Every state below is updated by transform, never from this closure's click-time values: the
                    // user may have typed on during the two round trips, and that must survive. A field of the saved
                    // task takes its stored value only while it still holds what was sent.
                    val refresh = props.refreshView
                    val refreshed = refresh?.let { apiResult { it(task.id).await() } }
                    val fresh = refreshed?.valueOrNull()
                    if (fresh != null) {
                        val storedNow = seedValuesOf(fresh)
                        updateStored { storedNow }
                        updateValues { current ->
                            // With what the form was keeping out of sight (issue #2126), which it keeps.
                            current + storedNow.filterKeys { it in savedTraitIds && current[it] == sent[it] }
                                .mapValues { (traitId, now) -> keepingRuledOut(now, sent[traitId].orEmpty(), hidden[traitId].orEmpty()) }
                        }
                    } else {
                        // The save landed but the view was not read back: what was sent is what is stored, so the
                        // task reads as saved. When a re-read was asked and failed, the note beside the save says
                        // the rest of the page may be behind; with none wired there is nothing to report.
                        if (refreshed != null) {
                            refreshError = refreshed.failureOrNull()?.let { userFacingError(it) }
                                ?: DisplayError.expected("The $form no longer resolves.")
                        }
                        updateStored { it + sent }
                    }
                    // The saved task's fields are now the user's own stored data, not pending defaults, so
                    // drop their default affordances and summary (issue #710): out of the suggested set, and
                    // into the resolved set so `prefillFor` and the count stop treating them as defaults.
                    updateSuggested { current -> current.filterKeys { it !in savedTraitIds } }
                    updateResolved { it + savedTraitIds }
                }
            } catch (e: Throwable) {
                runError = if (uniqueChecks.refused(e)) {
                    null
                } else {
                    refusedSave = RefusedSave(sent, refusedFailures(e))
                    saveError(e) { failureText(task, it, sent[it.traitId].orEmpty()) }
                }
            } finally {
                if (!leaving) savingTask = null
            }
        }
    }

    /**
     * A task's Save (issue #1885): its traits' grids first -- each changed table saved as a new file and set in its
     * field -- then the save, from the values with those files in them.
     */
    fun onSaveClicked(task: WfTaskView) {
        if (savingTask != null || !drafts.beginSave()) return
        val scopes = wf.savedTraits(task).map { it.traitId }.toSet()
        val atClick = valuesByTrait
        // Busy from the click, through the grids' uploads, so a second click cannot save twice. The save marks it again
        // once it sends, and clears it however it ends.
        savingTask = task.id
        wfFormScope.launch {
            val flushed = try {
                drafts.flushAll(scopes)
            } catch (e: Throwable) {
                runError = userFacingError(e)
                savingTask = null
                return@launch
            } finally {
                drafts.endSave()
            }
            savingTask = null
            val refusal = flushed.refusal
            if (refusal != null) {
                runError = DisplayError.expected(refusal)
                return@launch
            }
            if (flushed.updates.isEmpty()) {
                onSave(task, atClick)
                return@launch
            }
            fun merged(byTrait: Map<String, Map<String, Any?>>) =
                byTrait + scopes.associateWith { applyTableUpdates(byTrait[it] ?: emptyMap(), flushed.updates, it) }
            updateValues { merged(it) }
            onSave(task, merged(atClick))
        }
    }

    // A field committed (issue #718): remember it, and have its whole trait re-checked from the working values -- the
    // panel shows the committed fields' failures now and the rest once the trait is checked as a whole.
    // The check waits for the next render rather than running here: a choice, checkbox, date, or file emits its new
    // value and commits in the same handler, so this closure still holds the value from *before* the pick. Checked
    // here, a first pick of a required choice was flagged as missing, and each later pick judged by the one before.
    fun onFieldCommit(trait: WfTraitView, path: String) {
        committedByTrait = committedByTrait + (trait.traitId to (committedByTrait[trait.traitId].orEmpty() + path))
        pendingChecks = pendingChecks + trait.traitId
        uniqueChecks.left("${trait.traitId}$uniqueKeyMark$path")
    }
    useEffect(pendingChecks) {
        if (pendingChecks.isEmpty()) return@useEffect
        val traits = wf.tasks.flatMap { it.traits }.filter { it.traitId in pendingChecks }
        failuresByTrait = failuresByTrait + traits.associate { it.traitId to checkTrait(it).failures }
        pendingChecks = emptySet()
    }
    /** What the server said of [trait]'s values as they stand: a value taken, or what it refused a save for. */
    fun serverSaid(trait: WfTraitView): Pair<List<SchFailure>, List<SchFailure>> =
        takenIn(trait.traitId) to refusedInTrait(refusedSave, trait.traitId, trait.type, valuesOf(trait.traitId))

    // The task whose Save its own check stopped, while it is the one in view and that check still finds something wrong.
    val stopped = wf.tasks.firstOrNull { it.id == stoppedTask && it.id == (shownTask ?: it).id }
        ?.takeIf { task -> wf.savedTraits(task).any { failuresByTrait[it.traitId].orEmpty().isNotEmpty() } }
    // Once it finds nothing, that Save is past: a field flagged later, as it is left, says nothing beside Save.
    useEffect(stopped == null) { if (stopped == null) stoppedTask = null }
    // Beside that Save: every field marked above, the server's marks with the check's, and in words what is wrong where the
    // form draws no field to mark.
    val stoppedError = stopped?.let { task ->
        val wrong = wf.savedTraits(task).flatMap { trait ->
            val (taken, refused) = serverSaid(trait)
            withServerFailures(failuresByTrait[trait.traitId].orEmpty(), taken, refused).orEmpty()
                .distinctBy { it.path }.map { trait to it }
        }
        val (marked, unseen) = wrong.partition { (trait, f) -> drawsFailure(trait.type, valuesOf(trait.traitId), f, optsOf(trait)) }
        stoppedSave(
            marked.size,
            unseen.map { (trait, f) ->
                failureText(
                    task, RefusedFailure(trait.traitId, f.path, f.code.name, f.message, f.userMessage, f.options),
                    valuesOf(trait.traitId),
                )
            },
        )
    }

    // Leaving a task in the rail checks it as a whole (issue #718): the user is done with it for now, so what
    // it still needs shows when they come back, and the mark reflects the check straight away.
    // Only what the caller may save there: a step they may only read has nothing of theirs to check.
    fun checkWholeTask(task: WfTaskView) {
        val traits = wf.checkedTraits(task, isEdit)
        failuresByTrait = failuresByTrait + traits.associate { it.traitId to checkTrait(it).failures }
        wholeChecked = wholeChecked + traits.map { it.traitId }
    }

    // The status a rail entry draws (issue #718): while the task holds unsaved edits, the client's projection
    // from the working values -- what the server will say once they are saved, by the same rule -- so clearing
    // a required field drops the check at once; otherwise the server's verdict from the view (re-read after a save),
    // which stays the authority for anything the kernel check cannot see.
    fun statusFor(task: WfTaskView, unsaved: Boolean): WfTaskStatus? =
        if (unsaved) localTaskStatus(task, valuesByTrait, wf.fieldLayouts, ::givenAtSave) { optsOf(it).workedOut } else task.status

    // An approval task drawn in its own way (issue #832): once approved, who approved it and when; before, the prompt
    // and -- for a reviewer -- the button, which asks first, since an approval cannot be taken back. Anyone else is
    // told the step waits on a reviewer rather than shown a button the endpoint could only refuse. Not tied to Edit:
    // approving is its own act, not an edit of the form. The endpoint decides who may and when; this is presentation.
    // The last approval's refusal or failure for [task] only -- another approval task's never shows here -- and not
    // while a new attempt is in flight. Drawn under the approval, or under a text display standing in for it, so a
    // refusal the reload turned into "already approved" still says the click did not take.
    fun ChildrenBuilder.approvalNotice(task: WfTaskView) {
        val shown = (approveFailure ?: props.approveRefusal)?.takeIf { it.taskId == task.id && approvingTask == null }
        shown?.let { errorText(it.lead, it.error) }
    }

    // An approval act that failed (issues #832, #1787), led by what could not be done. A verdict (a 4xx) means the state
    // may have moved -- approved or reversed by someone else, say -- so the page reloads to show it, keeping the refusal;
    // anything else is shown here, since a reload would only fail too.
    fun settleFailure(taskId: String, e: Throwable, lead: String) {
        val refusal = ApproveRefusal(taskId, userFacingError(e), lead)
        val status = (e as? ApiError)?.status
        val settled = props.onApproveSettled
        if (status != null && status in 400..499 && settled != null) settled(taskId, refusal) else approveFailure = refusal
    }

    // The way an administrator reverses a given step (issue #1787): the danger control, then the question naming the
    // later approvals that go with it, a required reason, and the confirm. Reversing reloads the view as approving does,
    // so it waits while any task holds edits not yet saved, and while another approval or reversal runs ([busy]).
    fun ChildrenBuilder.reverseControl(task: WfTaskView, step: WfApprovalStepView, anyUnsaved: Boolean, busy: Boolean) {
        val gid = gedraId ?: return
        // A step with a label is called by it throughout (issue #2017), as its record is: it may not be an approval in the
        // client's words.
        val named = step.label?.let { "“$it”" }
        if (anyUnsaved) {
            p {
                className = ClassName("subtitle")
                +"Save or undo your changes before reversing ${named ?: "an approval"}."
            }
            return
        }
        val key = "${task.id}.${step.id}"
        DangerConfirm {
            recordKey = "$gid:$key"
            // Named, so beside a display's text, which lists no steps, each says which it reverses.
            actionText = named?.let { "Reverse $it…" } ?: "Reverse approval…"
            question = reversalQuestion(wf, task.id, step.id)
            confirmText = if (named == null) "Reverse approval" else "Reverse it"
            keepText = "Keep it"
            inProgress = reversingKey == key
            blocked = busy && reversingKey != key
            askReason = DangerReason("Reason", GDF.maxReasonLength) { reason ->
                reversingKey = key
                approveFailure = null
                wfFormScope.launch {
                    try {
                        WorkflowApi.reverseApproval(gid, wf.workflowId, task.id, reason, props.client, step.id)
                        props.onApproveSettled?.invoke(task.id, null)
                    } catch (e: Throwable) {
                        settleFailure(task.id, e, "Couldn't reverse ${named ?: "the approval"}.")
                    } finally {
                        reversingKey = null
                    }
                }
            }
        }
    }

    // What stands of an approval's record (issues #1702, #1787): each step given, by its line when [withGiven] -- an
    // approval given at once says it in one line once approved -- with the way to reverse it for an administrator, then
    // each step reversed and not given again, saying who, when, and why. Facts rather than the workflow's copy, so drawn
    // under a display's text too, which says the approval in its own words (and so without the given lines).
    fun ChildrenBuilder.approvalRecord(task: WfTaskView, approval: WfApprovalView, withGiven: Boolean) {
        val anyUnsaved = wf.tasks.any { taskUnsaved(it, valuesByTrait, stored, ::sentOf) } || drafts.anyDirty()
        val busy = approvingTask != null || reversingKey != null
        approval.steps.filter { it.approved }.forEach { step ->
            if (withGiven) {
                (givenStepLine(step) ?: approvedLine(approval).takeIf { approval.approved && step.label == null })
                    ?.let { line -> p { +line } }
            }
            if (step.canReverse) reverseControl(task, step, anyUnsaved, busy)
        }
        approval.steps.mapNotNull(::reversedLine).forEach { line ->
            p {
                className = ClassName("subtitle wf-reversed")
                +line
            }
        }
    }

    // Taking a step from its pool, or giving it back (issue #1937): offered where the take and release endpoints accept it,
    // as the view worked that out. Either reloads the view as an approval does, so a refusal -- someone else took it
    // first -- is shown by the step; and either waits while edits are unsaved, which a reload would drop, or another act runs.
    fun ChildrenBuilder.takeControl(task: WfTaskView) {
        val gid = gedraId ?: return
        if (!task.canTake && !task.canRelease) return
        val release = task.canRelease
        val anyUnsaved = wf.tasks.any { taskUnsaved(it, valuesByTrait, stored, ::sentOf) } || drafts.anyDirty()
        val busy = approvingTask != null || reversingKey != null
        div {
            className = ClassName("row")
            Button {
                type = if (release) "default" else "primary"
                loading = approvingTask == task.id
                disabled = task.isDisabled || busy || anyUnsaved
                onClick = {
                    approvingTask = task.id
                    approveFailure = null
                    wfFormScope.launch {
                        try {
                            WorkflowApi.takeStep(gid, wf.workflowId, task.id, props.client, release)
                            props.onApproveSettled?.invoke(task.id, null)
                        } catch (e: Throwable) {
                            settleFailure(task.id, e, if (release) "Couldn't give the step back." else "Couldn't take the step.")
                        } finally {
                            approvingTask = null
                        }
                    }
                }
                +(if (release) "Give it back" else "Take it")
            }
        }
        if (anyUnsaved) {
            p {
                className = ClassName("subtitle")
                +(if (release) "Save or undo your changes before giving the step back." else "Save or undo your changes before taking the step.")
            }
        }
        approvalNotice(task)
    }

    fun ChildrenBuilder.approvalBlock(task: WfTaskView, approval: WfApprovalView) {
        // Approving reloads the view, which starts every task's working copy afresh -- so while any task holds edits
        // not yet saved, approving waits, rather than silently dropping them (and approving what they would change).
        val anyUnsaved = wf.tasks.any { taskUnsaved(it, valuesByTrait, stored, ::sentOf) } || drafts.anyDirty()
        val busy = approvingTask != null || reversingKey != null
        div {
            className = ClassName("wf-approval")
            approvalRecord(task, approval, withGiven = true)
            if (!approval.approved) {
                if (approval.prompt.isNotBlank()) Markdown { source = approval.prompt; linkResolver = copyLinks }
                val gid = gedraId
                // Offered only where the approve endpoint would take it (issue #1595): the approval's rule and the
                // CTA's filter, as the view worked them out.
                if (!task.canApprove || gid == null) {
                    p {
                        className = ClassName("subtitle")
                        // Nobody is waited on before the form is in the workflow, or once it has closed (issue #2205).
                        // Otherwise who is, when the CTA's filter names someone other than this caller (issue #1595):
                        // copy, so drawn as copy is.
                        val notUnderWay = approvalNotUnderWay(wf)
                        val waitsOn = task.waitingOn ?: approval.waiting
                        when {
                            notUnderWay != null -> +notUnderWay
                            waitsOn != null -> MarkdownInline { source = waitsOn; linkResolver = copyLinks }
                            else -> +"Waiting for a reviewer to approve this."
                        }
                    }
                } else {
                    val blocked = task.isDisabled || busy || anyUnsaved
                    div {
                        className = ClassName("row")
                        Popconfirm {
                            // The approval's own words where it has them (issue #2017): it may commit, or file.
                            title = approveQuestion(approval, form)
                            description = approveConfirmText(approval)
                            okText = approval.button.ifBlank { "Approve" }
                            cancelText = "Cancel"
                            disabled = blocked
                            onConfirm = {
                                approvingTask = task.id
                                approveFailure = null
                                wfFormScope.launch {
                                    try {
                                        WorkflowApi.approve(gid, wf.workflowId, task.id, props.client, approval.currentStep)
                                        props.onApproveSettled?.invoke(task.id, null)
                                    } catch (e: Throwable) {
                                        settleFailure(task.id, e, approveFailedText(approval, form))
                                    } finally {
                                        approvingTask = null
                                    }
                                }
                            }
                            Button {
                                type = "primary"
                                loading = approvingTask == task.id
                                disabled = blocked
                                +approval.button.ifBlank { "Approve" }
                            }
                        }
                    }
                    if (anyUnsaved) {
                        p {
                            className = ClassName("subtitle")
                            +approveUnsavedText(approval)
                        }
                    }
                }
            }
            approvalNotice(task)
        }
    }

    // One task's body -- the "TaskPanel" (issue #700): its label (when something else does not already name the
    // task, issue #719), each trait's form, and its Save while editing. In rail mode one of these shows at a
    // time; in single-panel mode each task's shows in turn.
    // A complete task's way on (issue #1694): the next task, as choosing it in the rail opens it -- the task being left
    // gets its whole check first, and its working values stay. Link-styled, beside the task's Save or alone: it goes
    // somewhere without changing anything, which the form surfaces draw as a link (webapp/CLAUDE.md, "Buttons and links").
    fun ChildrenBuilder.nextButton(task: WfTaskView, next: WfTaskView) {
        Button {
            type = "link"
            onClick = {
                if (editing) checkWholeTask(task)
                props.onSelectTask?.invoke(next.id)
            }
            // Says where it goes: "Next: Accept the talk →".
            +shellFacts.workflowWords.nextStepText(next.label)
        }
    }

    // That the step asks nothing more of anyone (issue #1694), with the rail's own check: never "complete", since it can
    // still be changed.
    fun ChildrenBuilder.satisfiedLine() {
        span {
            className = ClassName("wf-step-satisfied")
            span {
                className = ClassName("wf-mark wf-mark-complete")
                +"✓"
            }
            +shellFacts.workflowWords.stepSatisfied
        }
    }

    /** Whether [trait]'s section has nothing to show until this form is saved and its id is given (issue #1852). */
    fun sectionHidden(task: WfTaskView, trait: WfTraitView): Boolean =
        editing && wf.isEditable(task, isEdit) && wf.writes(trait) &&
            hiddenUntilSaved(trait.type, valuesOf(trait.traitId), optsOf(trait))

    // One trait of a task, as its panel draws it (issue #1695 made it its own, so an approval draws the traits of the
    // task it approves the same way, read-only: an approval task saves nothing, so nothing in it is editable). Drawn for
    // an approval, [shownBy] is it: the traits it names come with their own values (issue #1875), since no task of this
    // workflow holds them, and its own layouts, when it has them, stand in for the workflow's.
    fun ChildrenBuilder.traitSection(task: WfTaskView, trait: WfTraitView, shownBy: WfApprovalView? = null) {
        // A trait whose only field a counter fills at save (issue #1852) has nothing to show until the form holds its id,
        // so it draws no section; its entry is still sent, for the server to fill. Design View still draws it, its
        // field a ghost saying why.
        if (shownBy == null && designSession == null && sectionHidden(task, trait)) return
        // In Design View, a trait an approval shows is that approval's to lay out (issue #1875).
        val approvalTask = shownBy?.let { task.id }
        designFramed(designSession, DesignTarget.Trait(trait, approvalTask), trait.traitId) {
        div {
            className = ClassName("wf-trait")
            // Its name as the section's heading, and its introduction under it as a muted caption (issue #1534):
            // the layout's `label` -- inline Markdown, one line -- else the trait's name by the rule
            // ([traitSectionLabel]), then its `description`. One block, so the caption sits directly under the
            // heading (issue #1327's look).
            val label = traitSectionLabel(trait)
            val intro = trait.fieldLayout?.description?.takeIf { it.isNotBlank() }
            if (label == null && intro == null) {
                h2 { +traitName(trait) }
            } else {
                val heading = label ?: traitName(trait).escapeMarkdown()
                Markdown {
                    source = "## $heading" + (intro?.let { "\n\n$it" } ?: "")
                    inlineUi = true
                    linkResolver = copyLinks
                }
            }
            // Locked for this caller (issue #857): shown as stored, and said why -- but only on a task they
            // could otherwise save. On the locking workflow's own task the lock exempts exactly that task's
            // savers, so the step is already read-only for them and said to be someone else's above.
            // A trait its write rule holds (issue #2065) says what the rule does. One this task only shows (issue #2071) is
            // read-only here for everyone, lock or none, so while the rest is edited it says that instead.
            if (trait.onlyWithValue) {
                if (shownBy == null && editing && wf.isEditable(task, isEdit)) {
                    p {
                        className = ClassName("type-hint")
                        +"This is filled in elsewhere, and only shown here."
                    }
                }
            } else if (task.canSave) {
                for (line in heldLines(wf.lockedTraits[trait.traitId].orEmpty(), form)) {
                    p {
                        className = ClassName("heads-up")
                        +line
                    }
                }
            }
            // An approval a saved change here would reverse (issue #2054), said where the change is made -- on a task this
            // caller may save, and a trait they may write there.
            if (task.canSave && wf.writes(trait)) {
                editReversesHere(wf.editReverses[trait.traitId].orEmpty())?.let { line ->
                    p {
                        className = ClassName("heads-up")
                        +line
                    }
                }
            }
            if (trait.traitId in unmetTraits) {
                p {
                    className = ClassName("error-text")
                    +"This section is required. Please fill it in."
                }
            }
            // Design View marks this trait's fields (issue #972); outside it the provider carries null.
            DesignViewContext.Provider {
                value = designSession?.forTrait(trait, approvalTask)
                // Whose users a user field lists (issue #1937): the form's client, which may not be the caller's own.
                UserFieldClientContext.Provider {
                    value = props.client ?: formClientOf(gedraId)
                    TableDraftsContext.Provider {
                        value = drafts
                        TableDraftsScopeContext.Provider {
                            value = trait.traitId
                            SchemaForm {
                                type = trait.type
                                this.values = shownBy?.takeIf { it.shownTraits != null }?.shownValues?.get(trait.traitId)
                                    ?: if (trait.onlyWithValue) stored[trait.traitId].orEmpty() else valuesOf(trait.traitId)
                                // A step this caller may not save (issue #856) or that has no save of this page's kind (issue
                                // #817), or a trait it does not write ([WorkflowView.writes]), stays read-only while the rest is
                                // edited.
                                val traitEditable = editing && wf.isEditable(task, isEdit) && wf.writes(trait)
                                editable = traitEditable
                                friendly = true
                                // In the read-only "View Info" view, show a trait's derived data values (issue #712) --
                                // an expense report's total, computed by the backend -- rather than hiding them; the flag is
                                // inert while editing, where a derived field has no control to draw. This form's root is
                                // one trait's data type, so every derived-with-value field is content, not envelope.
                                showDerivedValues = true
                                derivedRootIsTraitData = true
                                this.cfacts = wf.cfacts
                                this.countersOnSave = wf.countersOnSave
                                this.fieldLayouts = shownBy?.fieldLayouts ?: wf.fieldLayouts
                                // A read-only trait shows no failures: nothing of it is the caller's to fix here.
                                this.failures = if (!traitEditable) {
                                    emptyList()
                                } else {
                                    val (taken, refused) = serverSaid(trait)
                                    withServerFailures(
                                        shownFailures(
                                            failuresByTrait[trait.traitId].orEmpty(), committedByTrait[trait.traitId].orEmpty(),
                                            trait.traitId in wholeChecked,
                                        ),
                                        taken, refused,
                                    )
                                }
                                this.prefill = prefillFor(trait.traitId)
                                onChange = { valuesByTrait = valuesByTrait + (trait.traitId to it) }
                                onFieldEdit = { field ->
                                    if (trait.traitId in unmetTraits) unmetTraits = unmetTraits - trait.traitId
                                    // First touch of a suggested default makes it the user's (issue #710); a reset can
                                    // bring it back. A nested field's path never matches a root default's name, so only
                                    // the top-level default it belongs to is un-suggested.
                                    val suggested = suggestedByTrait[trait.traitId]
                                    if (suggested != null && field in suggested) {
                                        suggestedByTrait = suggestedByTrait + (trait.traitId to (suggested - field))
                                    }
                                }
                                onFieldCommit = { path -> onFieldCommit(trait, path) }
                            }
                        }
                    }
                }
            }
            // Under the form's type (issue #1904): that a type it can't leave is chosen, or that it is settled.
            if (trait.traitId == GT.ftype && shownBy == null) {
                val editable = editing && wf.isEditable(task, isEdit) && wf.writes(trait)
                ftypeNote(wf, task, valuesByTrait, editable, shellFacts.ftypeWords)?.let { note ->
                    p {
                        className = ClassName("heads-up")
                        +note
                    }
                }
            }
        }
        }
    }

    fun ChildrenBuilder.taskPanel(task: WfTaskView, showLabel: Boolean = true, next: WfTaskView? = null, satisfied: Boolean = false) {
        div {
            // A disabled display (issue #788) greys the whole step; nothing in it acts (see `isEditable`).
            className = ClassName(if (task.isDisabled) "wf-task wf-task-disabled" else "wf-task")
            if (showLabel && wf.showTaskList && task.label.isNotBlank()) {
                designFramed(designSession, DesignTarget.Task(task), task.id) { Markdown { source = task.label; inlineUi = true; linkResolver = copyLinks } }
            }
            // What an approval approves (issue #1695): the traits of the task it follows (or those it names), read-only
            // and above its prompt -- or above a display's text -- so the reviewer approves what is in front of them.
            approvalShownTraits(wf, task).forEach { traitSection(task, it, task.approval) }
            // A text display (issue #788) stands in for the task's whole rendering -- fields, saves, an approval's
            // button -- with its placeholders filled from the task's own data.
            displayTextOf(task)?.let { text ->
                div {
                    className = ClassName("wf-display-text")
                    Markdown { source = text; linkResolver = copyLinks }
                }
                task.approval?.let { approvalRecord(task, it, withGiven = false) }
                approvalNotice(task)
                return@div
            }
            // A step with fields this caller may not change (issue #856) says so.
            if (wf.isSomeoneElses(task)) {
                p {
                    className = ClassName("subtitle")
                    // Who it waits on, when the CTA's filter is what keeps this caller out (issue #1595): copy, so drawn
                    // as copy is.
                    task.waitingOn?.let { MarkdownInline { source = it; linkResolver = copyLinks } }
                        ?: +"Someone else completes this step; you can see it here."
                }
            }
            // A step this caller may take from its pool, or give back (issue #1937): beside whom it waits on, above its fields.
            if (task.canRelease) {
                p {
                    className = ClassName("subtitle")
                    +"This step is assigned to you."
                }
            }
            takeControl(task)
            // An approval task's own rendering (issue #832): its prompt and, for a reviewer, the button.
            task.approval?.let { approval -> approvalBlock(task, approval) }
            // Any other step that collects nothing has no fields to draw; the panel says so rather than showing an
            // empty card.
            if (task.traits.isEmpty() && task.approval == null) {
                p {
                    className = ClassName("subtitle")
                    +"There is nothing to fill in for this step here."
                }
            }
            // Every section of it waits for the save to be given its id (issue #1852): say so, rather than draw an empty panel.
            if (designSession == null && task.traits.isNotEmpty() && task.traits.all { sectionHidden(task, it) }) {
                p {
                    className = ClassName("subtitle")
                    +"There is nothing to fill in here. The $form is given its id when you save it."
                }
            }
            task.traits.forEach { traitSection(task, it) }
            // The save is per task (each task's own entries), shown only while editing. Disabled while there is
            // nothing to save (issue #717) -- the working values match the stored snapshot, the same comparison
            // that drives the rail's unsaved badge, so a prefilled task the user never touched offers no Save
            // and a saved task's Save disables itself once the snapshot refreshes -- and while ANY task's save
            // is in flight: `loading` blocks only the button being saved, and single-panel mode shows
            // every task's. Disabled means "nothing to do", never "you did it wrong": a task with known
            // validation failures keeps its Save, so clicking it shows the errors rather than a dead button.
            // A task that offers no save -- a normal workflow's approval step (issues #787, #791) -- draws none:
            // there is nothing here to save, and asking for its save would find none.
            val save = saveFor(task)
            // Not while it is drawn for a type that is not the form's (issue #1903): the save would be refused its traits.
            val drawnFor = drawnFtypeNote(wf.design)
            val savesHere = editing && wf.isEditable(task, isEdit) && save != null && drawnFor == null
            if (drawnFor != null && editing && save != null) {
                p {
                    className = ClassName("subtitle")
                    +drawnFor
                }
            }
            if (!savesHere && (satisfied || next != null)) {
                div {
                    className = ClassName("row")
                    if (satisfied) satisfiedLine()
                    next?.let { nextButton(task, it) }
                }
            }
            if (savesHere) {
                // When defaults are the only thing left to do, say so above the Save (issue #710): the count is
                // the task's still-pending defaults, and it disappears as they are accepted, edited, or saved.
                val pendingDefaults =
                    pendingDefaultCount(task, presentation, suggestedByTrait, valuesByTrait, resolvedTraits)
                if (pendingDefaults > 0) {
                    p {
                        className = ClassName("form-prefill-summary")
                        +prefillSummaryText(task, pendingDefaults)
                    }
                }
                div {
                    className = ClassName("row")
                    // Design View frames the button (issue #1070); its badge selects it even while the button is disabled.
                    designFramed(designSession, DesignTarget.Save(task, save), save.id) {
                        Button {
                            type = "primary"
                            loading = savingTask == task.id
                            // An id to be given at the save (issue #1852) is something to save, as an id shown is; so are a
                            // task's grids' unsaved rows (issue #1885).
                            disabled = (!taskHasUnsaved(task) && task.traits.all { givenAtSave(it).isEmpty() }) || savingTask != null
                            onClick = { onSaveClicked(task) }
                            +save.label
                        }
                    }
                    if (satisfied) satisfiedLine()
                    next?.let { nextButton(task, it) }
                }
            }
        }
    }

    // One rail entry (issue #700): the task's label, its status mark, and an unsaved badge when its working values
    // differ from the stored ones. A real button, so it is keyboard reachable; `aria-current` names the open
    // task, and the title / aria-label carry what the mark means -- a hover tooltip alone is not enough for
    // touch or a screen reader.
    fun ChildrenBuilder.railItem(task: WfTaskView, active: Boolean) {
        val unsaved = taskHasUnsaved(task)
        val status = statusFor(task, unsaved)
        val mark = railMark(status)
        // Name a missing trait by its name (issue #1520), so the tooltip and the panel's heading agree.
        val explanation = railExplanation(
            status, unsaved, shellFacts.workflowWords.stepSatisfied,
            // A problem the server found is of the stored values, as one found here is of those being edited.
            problemText = { failureText(task, it.failure, if (unsaved) valuesOf(it.traitId) else stored[it.traitId].orEmpty()) },
        ) { id ->
            task.traits.firstOrNull { it.traitId == id }?.let(::traitName) ?: humanizeFieldName(id)
        }
        button {
            className = ClassName(
                listOfNotNull("wf-rail-item", "active".takeIf { active }, "disabled".takeIf { task.isDisabled }).joinToString(" "),
            )
            title = explanation
            asDynamic()["aria-current"] = if (active) "true" else "false"
            asDynamic()["aria-label"] = "${task.label}: $explanation"
            // A disabled display (issue #788): its rail entry is not a way in. `aria-disabled` rather than `disabled`,
            // so it stays focusable and keeps its tooltip -- a disabled button gets no pointer events in some
            // browsers -- and the click below does nothing. The open task stays shown, greyed.
            if (task.isDisabled && !active) asDynamic()["aria-disabled"] = "true"
            onClick = {
                if (!active && !task.isDisabled) {
                    // The task being left gets its whole check before the switch (issue #718).
                    if (editing) wf.tasks.firstOrNull { it.id == props.activeTask }?.let { checkWholeTask(it) }
                    props.onSelectTask?.invoke(task.id)
                }
            }
            span {
                className = ClassName("wf-mark wf-mark-${mark.name}")
                +(if (mark == RailMark.incomplete) "○" else "✓")
            }
            span {
                className = ClassName("wf-rail-label")
                +task.label
            }
            if (unsaved) {
                span {
                    className = ClassName("wf-unsaved")
                    +"●"
                }
            }
        }
    }

    div {
        className = ClassName("card wide")
        // The page's title (issue #719): the workflow's own label when its definition gives one, else the
        // generic title. Inline markdown, the phrase renderer a task label's copy already goes through.
        val title = wf.label.ifBlank { if (isEdit) shellFacts.formWords.editFormText else shellFacts.formWords.newFormText }

        // One header line, shared with the raw editor (issues #719, #726): the back link, the title beside
        // it, and the actions right-aligned. The back link (issue #671 for the create fill-out, #694 for the
        // core details workflow's views, including an arrival straight into edit mode from the status chip) is the shared
        // forms link, so it returns to the same filtered, sorted listing. The core details edit's actions are Edit
        // over the read-only "View Info" (with the raw editor beside it) and Done while editing, with the
        // saved note beside either.
        formsEditorHeader(title = {
            designFramed(designSession, DesignTarget.Workflow, wf.workflowId) { MarkdownInline { source = title; linkResolver = copyLinks } }
        }) {
            if (isEdit) {
                if (editing) {
                    Button {
                        // Done is the one way home from an edit (issue #726): back to the listing, with this
                        // form flashed, carrying the listing's search and sort -- the same return the raw
                        // editor's Done makes. It is a navigation, so the leave guard the page armed on
                        // unsaved edits asks through the router (issue #716); nothing to ask here, and asking
                        // here too would prompt twice. A clean Done just leaves.
                        onClick = { navigate(formsListingReturn(routeParams(), gedraId)) }
                        +"Done"
                    }
                } else {
                    // Only over a step the caller can edit (issue #857 UI pass): on someone else's step, Edit would
                    // swap for Done and leave the step exactly as it was.
                    if (wf.offersEdit(shownTask)) {
                        Button {
                            type = "primary"
                            onClick = { editing = true }
                            +"Edit"
                        }
                    }
                    // A normal workflow the form is not in yet (issue #791): Start first, then its tasks open. "Start" in the
                    // workflow cell's words, as the forms list's link says it (issue #1691); the endpoint still engages.
                    props.onEngage?.takeIf { wf.canEngage }?.let { engage ->
                        Button {
                            type = "primary"
                            onClick = { engage() }
                            +shellFacts.workflowWords.start
                        }
                    }
                    // The raw read-only view (issue #726): every trait, including the ones the core details workflow does
                    // not show, without entering the editor -- the look-before-editing counterpart of the
                    // raw editor beside it.
                    props.onRawView?.let { rawView ->
                        Button {
                            type = "link"
                            onClick = { rawView() }
                            +"View raw"
                        }
                    }
                    // The raw editor, for the traits the core details workflow does not show (issue #694): offered only
                    // when the caller's surface carries the patch endpoint (the page decides; null hides it).
                    props.onRawEdit?.let { rawEdit ->
                        Button {
                            type = "link"
                            onClick = { rawEdit() }
                            +"Raw edit"
                        }
                    }
                }
                if (justSaved) {
                    p {
                        className = ClassName("form-ok")
                        +"✓ Saved."
                    }
                }
            }
            // Design View's switch (issues #972, #1577), last in the row: this header is the one surface the switch
            // changes, so it sits here rather than in the app bar. Offered only to a caller the backend answers.
            props.onDesignToggle?.takeIf { designSwitchOffered(shellFacts) }?.let { designSwitch(it) }
        }

        // Which ftype the page is drawn for, in Design View (issue #1903): a task that collects its form's type's traits
        // draws one type's at a time, so laying out another's needs it said.
        props.onDrawnFtype?.let { onDrawn ->
            val design = designSession?.design?.takeIf { it.ftypes.isNotEmpty() } ?: return@let
            div {
                className = ClassName("row dv-drawn-for")
                span {
                    className = ClassName("field-label")
                    +"Drawn for"
                }
                Select {
                    value = design.drawnFtype ?: ""
                    options = choiceOptions(drawnFtypeChoices(design, isEdit))
                    asDynamic()["aria-label"] = "The $form type this page is drawn for"
                    style = js("({ minWidth: 260 })")
                    onChange = { v -> onDrawn(v?.toString().orEmpty()) }
                }
            }
        }

        // What the core details are (issue #1571): what every form carries, which is not all of its data -- unless the
        // workflow's own help, just below, says it in the client's words.
        coreDetailsNote(wf, shellFacts.formWords)?.let { note ->
            p {
                className = ClassName("subtitle")
                +note
            }
        }
        // Help the workflow's copy gives it (issue #1221), under the title: what this form is for, or where to read
        // more.
        if (wf.help.isNotBlank()) {
            div {
                className = ClassName("wf-help")
                Markdown { source = wf.help; linkResolver = copyLinks }
            }
        }
        // Why a normal workflow's tasks cannot be worked on here (issue #791), when they cannot.
        workflowNote(wf, shellFacts.workflowWords, shellFacts.formWords)?.let { note ->
            p {
                className = ClassName("subtitle")
                +note
            }
        }
        // The reasons, when it is eligibility that stands in the way (issue #791) -- the same explanations the forms
        // list's dialog shows, in place of an Engage that could only be refused.
        if (wf.engaged == false && wf.eligible == false && wf.ineligibleReasons.isNotEmpty()) {
            ul {
                className = ClassName("wf-reasons")
                wf.ineligibleReasons.forEachIndexed { i, r ->
                    li {
                        key = i.toString().unsafeCast<Key>()
                        MarkdownInline { source = r; linkResolver = copyLinks }
                    }
                }
            }
        }

        // Create for another user (issue #727), admin-only and creation-only: the picker chooses whose form
        // it is; the workflow's fields are still this client's. Blank creates it for the caller.
        if (!isEdit && props.allowCreateForUser == true) {
            FormUserPicker {
                onPick = {
                    pickedUser = it
                    // What a save was refused for was said of the user before.
                    runError = null
                    refusedSave = null
                }
            }
        }

        // A multi-task core details workflow shows ONE task at a time, picked from the rail (issue #700) -- so there is one
        // Save in view, and the other tasks' working values stay in state across the switch. A single-task
        // core details workflow and the creation form keep the single panel with their one task.
        val active = props.activeTask
        if (railMode) {
            div {
                className = ClassName("wf-layout")
                div {
                    className = ClassName("wf-rail")
                    // In Design View each entry is framed as its task (issue #1070): a click both opens the task and
                    // selects it.
                    wf.tasks.forEach { task -> designFramed(designSession, DesignTarget.Task(task), task.id) { railItem(task, active = task.id == active) } }
                }
                div {
                    className = ClassName("wf-panel")
                    // The rail entry the user just clicked is the task's label; the panel does not repeat it
                    // (issue #719) and opens on the trait heading.
                    val shown = shownTask ?: wf.tasks.first()
                    // A satisfied task says so and offers the next one (issue #1694), by the mark its rail entry draws.
                    val shownUnsaved = taskHasUnsaved(shown)
                    val shownMark = railMark(statusFor(shown, shownUnsaved))
                    taskPanel(
                        shown, showLabel = false, next = nextTaskAfter(wf.tasks, shown.id, shownMark),
                        satisfied = stepSatisfied(shownMark, shownUnsaved),
                    )
                }
            }
        } else {
            wf.tasks.forEach { taskPanel(it) }
        }

        if (unmetTraits.isNotEmpty()) {
            p {
                className = ClassName("form-stale")
                +"Some required sections are empty — they are marked above."
            }
        }
        counterError?.let { errorText("Couldn't get this $form's id.", it) }
        (runError ?: stoppedError ?: refusedAtField.takeIf { uniqueChecks.refusedShown })
            ?.let { errorText(if (isEdit) "Couldn't save the $form." else "Couldn't create the $form.", it) }
        refreshError?.let { errorText("Saved, but couldn't reload the $form, so what it shows may be out of date.", it) }
        designSession?.let { session ->
            DesignInspector {
                this.session = session
                this.view = wf
                onShowAllIds = { designShowAllIds = it }
                onShowHidden = { designShowHidden = it }
                onClear = { designSelected = null }
            }
        }
    }
}

/** The body class that makes room for Design View's inspector (issue #972); see `body.dv-open` in app.css. */
private const val designOpenClass = "dv-open"

/** [content] framed for Design View as [target] when there is a [session], else drawn as it is (issue #972). */
private fun ChildrenBuilder.designFramed(
    session: DesignSession?,
    target: DesignTarget,
    label: String,
    content: ChildrenBuilder.() -> Unit,
) {
    if (session == null) content() else designTargetFrame(session, target, label, content = content)
}

/**
 * Why a normal workflow's tasks are read-only on this page (issue #791), or null when they are not (or the view is
 * a creation or core details workflow) -- or, for any view, that the form is kept to its owner from this caller (issue #1433). Pure,
 * and covered under `jsNodeTest`.
 */
fun workflowNote(wf: WorkflowView, words: WorkflowCellWords = WorkflowCellWords(), formWords: FormWords = FormWords()): String? = when {
    // Kept to its owner (issue #1433): said once for the whole form, whatever kind of workflow draws it.
    wf.keptToOwner -> TraitLockCopy.keptToOwner
    !wf.isNormal || wf.canWork -> null
    // In the workflow cell's words (issue #1691), beside the page's Start.
    wf.canEngage -> words.notStarted
    wf.engaged == false && wf.eligible == false -> "This ${formWords.form} cannot be put into this workflow yet:"
    wf.phase == WfPhase.lifetimeOnly.name -> "This workflow has closed. What it recorded stands, and it can no longer be changed."
    // Engaged and open, but no step here is this caller's to save (issue #856): each step says so for itself.
    wf.engaged == true -> null
    else -> "This ${formWords.form} is not in this workflow, and it is not taking new ${formWords.forms}."
}

/**
 * What a core details view says under its title (issue #1571), or null for any other view: that the core details are
 * what every form carries, not all of its data, since each workflow a form takes part in keeps traits of its own. Only
 * when the workflow has no help of its own (`workflowHelp` copy, issue #1221): a client that explains its core details
 * in its own words replaces the platform's line. Pure, and covered under `jsNodeTest`.
 */
fun coreDetailsNote(wf: WorkflowView, words: FormWords = FormWords()): String? =
    if (wf.entry == WfEntry.coreDetails.name && wf.help.isBlank()) {
        "Core details: what every ${words.form} has. Each workflow keeps its own."
    } else {
        null
    }

/**
 * A trait's name (issue #1520), by the rule every page names a trait with: its layout `label`, its title, else its id
 * humanized. A section with a layout `label` that says something shows it as the heading instead, Markdown and all
 * ([traitSectionLabel]); this is its fallback.
 */
private fun traitName(trait: WfTraitView): String = traitNameOf(trait.traitId, trait.fieldLayout?.label, trait.type.title)

external interface LoadStateCardProps : Props {
    /** The page heading, shown while it loads or fails ("New form", "Edit form"). */
    var title: String

    /** The load failure to show; null renders the "Loading…" state instead. */
    var loadError: DisplayError?

    /** What the failure is a failure of ("Couldn't load the clients."); the form pages' wording when unset. */
    var errorLead: String?
}

/**
 * The load-state chrome shared by the workflow pages ([CreationPage], [CoreDetailsEditPage]): a `card wide` carrying
 * the page's [LoadStateCardProps.title] and either "Loading…" or the load error. Keeps the two pages from each
 * hand-rolling the same scaffolding that differs only in the heading text.
 */
val LoadStateCard = FC<LoadStateCardProps> { props ->
    val form = useShellFacts().formWords.form
    div {
        className = ClassName("card wide")
        h1 { +props.title }
        val err = props.loadError
        if (err == null) {
            p {
                className = ClassName("subtitle")
                +"Loading…"
            }
        } else {
            errorText(props.errorLead ?: "Couldn't load the $form.", err)
        }
    }
}
