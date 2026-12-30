package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.counter.CounterService
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.DSV
import com.dynamicruntime.common.gedra.DesignView
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.FTypeDef
import com.dynamicruntime.common.gedra.FTypeService
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraTrait
import com.dynamicruntime.common.gedra.formTraitName
import com.dynamicruntime.common.gedra.ftypeOf
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SchOptionsForm
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.collectDefClosure
import com.dynamicruntime.common.schema.providersForForm
import com.dynamicruntime.common.schema.refName
import com.dynamicruntime.common.schema.resolveDeliveredLayouts
import com.dynamicruntime.common.schema.resolveOptionsSources
import com.dynamicruntime.common.schema.toWireMap
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.uiblock.filterByCFacts
import com.dynamicruntime.common.user.UserFieldUsers
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr

/**
 * Resolves a declared workflow into the **view** a workflow page renders (issue #534) -- a creation, a core details
 * workflow, or a normal workflow against its form (issue #794): tasks with their traits in task-layout order, each
 * trait a `$ref` into *this client's* schema with the workflow's required flag beside it, saves with resolved labels,
 * and the target facts about each task -- run through the same content pipeline every other rendered surface uses, so
 * the page renders JSON and never learns what a task is.
 *
 * The resolution is the pipeline the design settled on:
 *  - **Labels** get `MarkdownFragmentService.backendPass`: a `%{...}` block resolves here -- a fragment pull
 *    with this client's overlays, a parameter, a `?:` default -- and a `${...}` block is left for the
 *    frontend, so a label can be part backend copy and part live value.
 *  - **Each task is filtered by its own cfacts** with `filterByCFacts`, the target facts about *that task*
 *    ([WfTaskFacts]) assembled beside the request's -- today what resolves a task's display selector (issue
 *    #788) to its one applicable branch. The seam is per-task, which is what a single-set filter over the
 *    whole view could not be: "this shows when the task is complete" is a fact about one task, and the first
 *    row's answer must not decide the second's.
 *
 * The view is **self-contained**: each trait's `schemaRef` resolves against a `$defs` the view carries, a
 * closure of exactly the types the workflow references and their dependencies ([collectDefClosure]) -- not the
 * client's endpoint catalog. That is what lets a page render a workflow with one call rather than fetching
 * hundreds of unrelated endpoint types to resolve a few fields, and it is what a workflow that **narrows** a
 * trait's schema will need: the reachable body is then the workflow's own, with nowhere else it could live.
 *
 * A workflow with a task that collects its form's type's traits (issue #1903) is handed here already resolved for the
 * form ([WfDeclared.forForm]), so what is drawn, judged, and sent follows the type with nothing here to know it.
 *
 * [entriesByTask] supplies the entries a running workflow already holds, so a task's completeness is real; a
 * creation workflow has none, so it defaults empty. The resolver stays a pure function of the definition,
 * the client's schema, and its fragments -- no gedra is read here.
 *
 * Theme: #TPLPS.
 */
fun resolveWorkflowView(
    cxt: KdrCxt,
    declared: WfDeclared,
    entriesByTask: Map<String, List<Map<String, Any?>>> = emptyMap(),
    ownerAttributes: Map<String, Any?> = emptyMap(),
    /** The form's approvals of this workflow (issue #787), by [approvalKey] (issue #1702) to entry data; see WorkflowApprovals.forView. */
    approvals: Map<String, Map<String, Any?>> = emptyMap(),
    /** For a normal workflow viewed against a form: where the form stands with it (issue #791); see [WorkflowFormFacts]. */
    formFacts: WorkflowFormFacts? = null,
    /** The form's traits locked for this caller (issue #857), as [TraitLocks.describe] gives them; empty for none. */
    lockedTraits: List<Map<String, Any?>> = emptyList(),
    /** Whether the form is kept to its owner from this caller (issue #1433), so no task of it can be saved; see [OwnerOnly]. */
    keptToOwner: Boolean = false,
    /** All of the form's entries (issue #1595): what the CTA's filter is concluded from. Empty for a creation view. */
    formEntries: List<Map<String, Any?>> = emptyList(),
    /** The caller's relation to the form (issue #1595), as [RowCfacts.of] works it out: `kdr:isOwner` for its owner. */
    rowFacts: Set<String> = emptySet(),
    /**
     * The form's approvals of this workflow reversed in this engagement and not given again (issue #1787), by
     * [approvalKey] to the latest reversal event; see WorkflowApprovals.forView.
     */
    reversals: Map<String, Map<String, Any?>> = emptyMap(),
    /** Whether this caller may reverse the form's approvals (issue #1787), by WorkflowApprovals.mayReverse. */
    mayReverse: Boolean = false,
    /** In Design View, the ftypes and which of them [declared] is resolved for (issue #1903); null for any other view. */
    drawnTypes: DrawnFTypes? = null,
    /** The approvals an edit of each of the form's traits would reverse (issue #2054), as ApprovalEdits.describe gives them. */
    editReverses: List<Map<String, Any?>> = emptyList(),
    /**
     * What reversing each approval given now would do beyond it and the later ones (issue #2067), by [approvalKey], as
     * ApprovalRemovals.describeReversals gives it; empty for a caller who may not reverse.
     */
    reversalsDo: Map<String, Map<String, Any?>> = emptyMap(),
    /** The traits a creation view leaves out (issue #2065), [declared] already without them: those a new form may not hold. */
    leftOut: Set<String> = emptySet(),
    /**
     * The traits the caller may not read (issue #2077), by `TraitReadRules`: drawn in no task and shown by no approval. The
     * tasks are judged on the whole form all the same. Theme: #RDRUL.
     */
    hidden: Set<String> = emptySet(),
    /**
     * The facts the form's stored state holds for [declared]'s tasks (issue #2088), as [storedTaskFacts] reads them: the
     * form's, and the workflow's own. Empty for a creation view, which has no form.
     */
    storedFacts: Set<String> = emptySet(),
): Map<String, Any?> {
    val client: String = cxt.client
    @Suppress("VariableInitializerIsRedundant2")
    val fragments = MarkdownFragmentService.get(cxt)
    val cfacts = SchemaService.get(cxt).cfactsFor(client)
    // Every trait an admitted workflow names is one the client can see (the boot check in #533 guaranteed it),
    // so this map is total over the workflow's traits.
    val traitsById: Map<String, GedraTrait> =
        SchemaService.get(cxt).gedraTraitsFor(client).associateBy { it.traitId }
    // The client's schema store (its variant, so a narrowed type is that client's) -- what the returned closure
    // and its layouts are drawn from. The trait pointers the view hands out are resolved against this store's
    // `$defs` subset, not the catalog. The *served* form (issue #584): each type's `g-layout` already stripped,
    // since a layout is delivered out-of-band (below) and never rides in a served schema.
    val clientStore = SchemaService.get(cxt).storeFor(client)
    // The workflow's own view of those types (issue #984): the client's, with the workflow's type alterations applied --
    // its own wording for the forms it draws. The client's store itself when the workflow alters nothing.
    val store = workflowSchemaStore(clientStore, declared)
    // The fields of each trait the server fills in itself (issue #2071), by trait id: none of them is a value a person gave,
    // so none makes a trait shown only once it has one appear.
    val serverFilled = HashMap<String, Set<String>>()
    fun filledByServer(traitId: String): Set<String> = serverFilled.getOrPut(traitId) {
        traitsById[traitId]?.dataSchema?.get(SCH.dRef).toOptStr()?.let { refName(it) }?.let { clientStore.types[it] }
            ?.let { serverFilledFields(cxt, it) }.orEmpty()
    }
    // The trait data types the workflow references, collected as they are rendered; the seeds of the closure.
    val seedRefs = LinkedHashSet<String>()
    // The request-scoped cfacts, computed once: they are the same for every task, so only each task's own
    // target facts are unioned onto them below (each cfact source can do real work -- e.g., a section check). The
    // caller's relation to the form (issue #1595) is the form's, not the request's, so it is handed to the judge apart.
    val requestFacts = cfacts.assemble(cxt)
    // Each task's status and facts for this caller and this form (issues #700, #785, #786, #856, #1595) -- the one
    // computation the save and approve endpoints judge by too, so the page's buttons and the endpoints' refusals agree.
    val judge = WorkflowTaskJudge(cxt, client, declared, entriesByTask, approvals, requestFacts, rowFacts, formEntries, storedFacts)

    // Whether a normal workflow is under way on the form (issue #2205): the form is engaged with it, and it is being
    // calculated -- what the approve, take, and release endpoints require before they ask who the caller is, so none of the
    // three is offered without it. `canSave` and `waitingOn` are about who a step is for, which holds before it starts too.
    val phase = if (declared.def.entry == WfEntry.normal) WorkflowPhases.of(cxt, client, declared.def) else null
    val underWay = phase?.calculates == true && formFacts?.engaged == true

    fun label(text: String): String = fragments.backendPass(cxt, text)

    fun traitView(ref: WfTraitRef): Map<String, Any?> {
        val trait = traitsById[ref.traitId]
            ?: throw KdrException(
                "Workflow '${declared.ref}' collects trait '${ref.traitId}', which client '$client' cannot see. " +
                    "A boot check should have refused this workflow.",
            )
        // The trait's own *data* pointer -- what a field edits, not its entry envelope: the page fills in the
        // data and the save wraps it into `{traitId, data}`. Read from the trait rather than re-derived: a
        // trait declared with a `dataType` `$ref` has no manufactured `<Name>Data` type, so re-spelling one
        // would dangle. `GedraTrait.dataSchema` is always a `$ref` -- the author's own, or the one generated
        // for inline data -- so it is the pointer in both authoring styles.
        val dataRef = trait.dataSchema[SCH.dRef].toOptStr()
            ?: throw KdrException($$"Trait '$${ref.traitId}' has no data $ref to render against.")
        refName(dataRef)?.let { seedRefs.add(it) }
        return linkedMapOf<String, Any?>(
            WFD.traitId to ref.traitId,
            WFD.required to ref.required,
            WVF.schemaRef to dataRef,
        ).apply { if (ref.onlyWithValue) put(WFD.onlyWithValue, true) }
    }

    // Each task's status (issues #700, #785), from the one computation the stored CTA also uses
    // (`WorkflowTaskStatus`), so the rail, `focusTask`, the `kdr:isCta` fact and the forms list cannot disagree.
    val statusById = judge.statusById
    // The CTA (issue #785): the earliest task not both complete and valid. The rail opens on it when the URL names
    // no task (`focusTask`, issue #700), and its task carries the `kdr:isCta` fact a selector can choose on.
    val ctaTaskId = judge.ctaTaskId

    // The task's status for the task rail: complete/valid in the core details workflow's words, plus each problem as
    // the kernel's own failure wire map with its trait, so the page reads it by the same rule it reads any reported
    // failure (the author's wording first).
    fun taskStatus(status: WfTaskStatus): Map<String, Any?> {
        val problems = status.failures.flatMap { (traitId, fs) -> fs.map { f -> f.toWireMap() + (GE.traitId to traitId) } }
        return status.toStateMap() + (WVF.problems to problems)
    }

    // An approval task's approval, resolved for the page (issue #787): its copy through the backend pass like any
    // label, and -- once approved -- when, and by whom as another person sees the reviewer called (`shownName`, issue
    // #1430): the name on their profile, else their public name, which is their email while they have chosen no
    // username. Not their internal user id: this view reaches the form's owner, who could not read the reviewer's user
    // row. An address is shown only to a reader who may see addresses in the client (issue #1937,
    // `UserFieldUsers.seesAddresses`): a member of a client that hides them gets no name for a reviewer who has only an
    // address. The workflow's own text may still decide (`contains(approvedByName, "@")` finds an email), and the page's
    // default line leaves out a name that is one.
    //
    // And the tasks whose traits it shows above its prompt (issue #1695), resolved: those it names, else the nearest
    // earlier task that collects traits -- so the page draws what is approved without knowing the rule. Or the traits it
    // names instead (issue #1875), with their entries and, when it lays them out its own way, its own layouts.
    //
    // An approval is given in ordered steps (issue #1702), one implicit step when it declares none: `steps` is the record
    // of each, and the top level speaks of the step to give next (`currentStep`) -- its prompt, button, and who it waits
    // on -- or, once every step is given, of the last, with its time and approver as the task's.
    //
    // A step given offers its reversal to whoever may make one (issue #1787, `canReverse`); a step reversed in this
    // engagement and not given again says who reversed it, when, why, and -- reversed along with an earlier approval --
    // which, named as the page names an approval: its task's label, and its step's.
    val approverNames = mutableMapOf<Long, String?>()
    val seesAddresses by lazy { UserFieldUsers.seesAddresses(cxt, client) }
    fun nameOf(userId: Long?): String? = userId?.let {
        // Memo, not getOrPut: a person who cannot be read (null) is asked once, not once per step.
        approverNames.memo(it) {
            UserService.getOrNull(cxt)?.queryByUserId(cxt, it)?.let { u -> UserFieldUsers.shownName(cxt, u, seesAddresses) }
        }
    }
    fun approverName(record: Map<String, Any?>): String? = nameOf(record[WFS.approvedBy].toOptLong())
    fun approvalLabel(key: String): String? = declared.def.tasks.firstNotNullOfOrNull { t ->
        t.approvalSteps.firstOrNull { approvalKey(t.id, it.id) == key }?.let { s ->
            approvalName(t.id, label(t.label), s.id, s.label?.let { label(it) })
        }
    }

    fun approvalView(task: WfTask, approval: WfApproval, shows: List<String>): Map<String, Any?> {
        val steps = task.approvalSteps
        val current = judge.currentStep(task)
        val shown = current ?: steps.last()
        val out = linkedMapOf<String, Any?>(
            WFD.cfact to approval.cfact,
            WFD.prompt to label(shown.prompt),
            WFD.button to label(shown.button),
            WVF.approved to (current == null),
            WFD.showTasks to shows,
        )
        // An edit of what it shows reverses it (issue #2054): the approve's confirmation says so.
        if (approval.reverseOnEdit) out[WFD.reverseOnEdit] = true
        // The traits it names in place of tasks (issue #1875), with the form's entries for them -- whichever workflow
        // collected them -- since no task of this workflow holds those entries for the page to read.
        approval.showTraits?.filterNot { it in hidden }?.let { ids ->
            out[WVF.shownTraits] = ids.map { traitView(WfTraitRef(it, required = false)) }
            out[WVF.entries] = formEntries.filter { it[GE.traitId].toOptStr() in ids }
        }
        // Its own layouts of what it shows (issue #1875), over the workflow's, for the types those traits reach.
        if (approval.typeAlterations.isNotEmpty()) {
            val approvalStore = approvalSchemaStore(clientStore, declared, task)
            val traitIds = declared.def.approvalShownTraits(task)
            val seeds = traitIds.mapNotNull { id -> traitsById[id]?.dataSchema?.get(SCH.dRef).toOptStr()?.let { refName(it) } }
            val closure = collectDefClosure(seeds, approvalStore.servedDefs)
            out[WVF.fieldLayouts] = resolveDeliveredLayouts(cxt, approvalStore.layoutsFor(closure))
        }
        current?.let { step ->
            out[WVF.currentStep] = step.id
            step.waiting?.let { out[WFD.waiting] = label(it) }
            // Its own words around its button (issue #2017); the page says its own where it has none.
            step.words.toJsonMap().forEach { (key, text) -> out[key] = label(text) }
        }
        out[WVF.steps] = steps.map { step ->
            val record = approvals[approvalKey(task.id, step.id)]
            linkedMapOf<String, Any?>(WFD.id to step.id, WVF.approved to (record != null)).apply {
                step.label?.let { put(WFD.label, label(it)) }
                if (record != null) {
                    put(WFS.approvedAt, record[WFS.approvedAt])
                    approverName(record)?.let { put(WVF.approvedByName, it) }
                    if (mayReverse) {
                        put(WVF.canReverse, true)
                        // What it takes from the form, and what that reverses elsewhere (issue #2067), for the confirmation.
                        putAll(reversalsDo[approvalKey(task.id, step.id)].orEmpty())
                    }
                } else {
                    reversals[approvalKey(task.id, step.id)]?.let { event ->
                        put(WVF.reversedAt, event[WFS.at])
                        nameOf(event[WFS.by].toOptLong())?.let { put(WVF.reversedByName, it) }
                        event[WFS.reason].toOptStr()?.let { put(WVF.reversedReason, it) }
                        // Reversed by an edit (issue #2054): the traits it changed, by the names the pages head them with.
                        event[WFS.editedTraits].toJsonListOrEmpty().mapNotNull { it.toOptStr() }.takeIf { it.isNotEmpty() }
                            ?.let { ids -> put(WVF.reversedEdited, ids.map { formTraitName(cxt, client, it) }) }
                        event[WFS.reversedFrom].toOptStr()
                            ?.takeIf { it != approvalKey(task.id, step.id) }
                            ?.let { approvalLabel(it) ?: it }
                            ?.let { put(WVF.reversedWith, it) }
                    }
                }
            }
        }
        task.lastApproval(approvals)?.let { record ->
            out[WFS.approvedAt] = record[WFS.approvedAt]
            approverName(record)?.let { out[WVF.approvedByName] = it }
        }
        return out
    }

    fun taskView(task: WfTask): Map<String, Any?> {
        // As this form shows it (issue #2071): a trait shown only once it has a value is left out while it has none, so the
        // page neither draws nor seeds it. What judges the task below goes by the task itself.
        val drawn = task.withoutTraits(hidden).shownFor(formEntries, ::filledByServer)
        val drawnIds = drawn.traits.map { it.traitId }.toSet()
        val entries = entriesByTask[task.id].orEmpty().filter { it[GE.traitId].toOptStr() in drawnIds }
        // Draw the traits in the page's order, each already a ref+flag; the task layout named the order, and any
        // trait it left out follows in declaration order (`WfTask.displayOrder`). Today that order is all the task
        // layout does, so the layout itself is not sent: nothing on the page would read it (issue #834).
        val byId = drawn.traits.associateBy { it.traitId }
        val orderedTraits = drawn.displayOrder.mapNotNull { byId[it] }.map { traitView(it) }
        // The task's own facts, plus what its viewerCfacts functions conclude about the person looking at it
        // (issue #786) -- a reviewer, say. Temporary by nature: they are about this viewer, so never stored.
        val taskFacts = judge.taskFacts(task)
        val raw = linkedMapOf<String, Any?>(
            WFD.id to task.id,
            WFD.label to label(task.label),
            WFD.traits to orderedTraits,
            WFD.saves to task.saves.map { linkedMapOf(WFD.id to it.id, WFD.label to label(it.label), WFD.kind to it.kind.name) },
            WVF.facts to taskFacts.toList(),
            WVF.status to taskStatus(statusById.getValue(task.id)),
        )
        // Whether this caller is one who may save the task (issue #856), by the rule the save endpoint enforces. Only who:
        // the page offers Save on a workflow under way, and before that tells whoever the step is not for so (issue #2205).
        // A normal workflow's tasks only; the others have no such rule.
        // A form kept to its owner from this caller (issue #1433) can be saved in no task, whichever kind of workflow.
        if (keptToOwner) {
            raw[WVF.canSave] = false
        } else if (declared.def.entry == WfEntry.normal) {
            raw[WVF.canSave] = judge.maySave(task, taskFacts)
        }
        // Who the CTA waits on, when its filter is what keeps this caller from acting (issue #1595) -- said even of a
        // form kept to its owner, since it is who the step is for, not why this caller may not change the form.
        if (phase != null) judge.waitingOn(task)?.let { raw[WVF.waitingOn] = label(it) }
        // Whether this caller may take the step from its pool, or give it back (issue #1937), by the rule the take and
        // release endpoints enforce.
        if (underWay) {
            when (StepTakes.offer(cxt, client, judge, task)) {
                StepTakes.Act.take -> raw[WVF.canTake] = true
                StepTakes.Act.release -> raw[WVF.canRelease] = true
                null -> {}
            }
        }
        // Its rule for when its work is finished (issue #2053), which the page runs over unsaved values by the same code.
        task.doneWhen?.let { raw[WFD.doneWhen] = it.text }
        task.approval?.let {
            raw[WVF.approval] = approvalView(task, it, declared.def.approvalShows(task))
            // Whether this caller may approve it now, by the rules the approve endpoint enforces -- so the page offers the
            // button only where it can succeed.
            raw[WVF.canApprove] = underWay && judge.mayApprove(task, taskFacts)
        }
        // How the task is shown (issue #788): usually a selector, which the filter below resolves against this
        // caller's task facts -- so what arrives is the one branch that applies, never the others or their tests.
        task.display?.let { raw[WFD.display] = it }
        // The entries the page seeds each field from: the task's stored ones (a core details edit; a creation view has
        // none), their computed values already stored by the traits' `g-onWrite` functions (issue #1501), decorated
        // with any prefillData defaults (issue #679). A default enriches only the *presented* set, never the
        // `entries` above that `taskFacts` and `taskStatus` judge completeness and validity from -- a person never
        // entered it, so it must not count toward requiredness. A real value always wins over a default.
        var presented = runPrefillData(cxt, drawn, ownerAttributes, entries)
        // Where the ftype may still be chosen here (issue #1904): what the task draws for each, and the stored entries or
        // defaults of the traits only another ftype brings, so the page draws a switch with no request and seeds what it draws.
        ftypeAlternatives(cxt, declared, task, formEntries, drawnTypes, leftOut + hidden, ::filledByServer)?.let { alternatives ->
            raw[WVF.byFtype] = alternatives.map { alt ->
                val byId = alt.task.traits.associateBy { it.traitId }
                linkedMapOf<String, Any?>().apply {
                    alt.ftypeId?.let { put(FTYPE.ftypeId, it) }
                    alt.type?.let { put(FTYPE.label, it.label) }
                    // Choosing it settles the form's ftype once saved, which the page says as it is chosen.
                    if (alt.type?.mayLeave == false) put(WVF.settles, true)
                    put(WFD.traits, alt.task.displayOrder.mapNotNull { byId[it] }.map { traitView(it) })
                }
            }
            // A trait's entries come whole from the first alternative that has the trait -- all of them, as the drawn task
            // sends its own, so a trait with several entries is drawn from the one the page would draw it from.
            val seen = presented.mapNotNull { it[GE.traitId].toOptStr() }.toMutableSet()
            for (alt in alternatives) {
                val held = formEntries.filter { e -> alt.task.trait(e[GE.traitId].toOptStr().orEmpty()) != null }
                val theirs = runPrefillData(cxt, alt.task, ownerAttributes, held).filter { it[GE.traitId].toOptStr().orEmpty() !in seen }
                presented = presented + theirs
                theirs.mapNotNullTo(seen) { it[GE.traitId].toOptStr() }
            }
        }
        if (presented.isNotEmpty()) raw[WVF.entries] = presented
        // The content pipeline, per task: the request facts (hoisted) plus this task's own, then drop anything
        // gated on a cfact they do not satisfy, and put each selector's chosen branch in its place.
        val shown = filterByCFacts(raw, judge.callerFacts + taskFacts, cfacts::parse)
        // The chosen display branch's text through the backend pass, as a label is -- after the choice, so only the
        // branch that is shown is evaluated. `${'$'}{…}` survives for the frontend, per the layout rule.
        val display = shown[WFD.display] as? Map<*, *> ?: return shown
        val text = display[WDSP.text].toOptStr() ?: return shown
        return shown + (WFD.display to display.entries.associate { it.key.toString() to it.value } + (WDSP.text to label(text)))
    }

    // Tasks first: rendering them collects the trait refs the closure needs.
    val taskViews = declared.def.tasks.map { taskView(it) }
    // The self-contained schema: exactly the types the trait refs reach, and their dependencies.
    val defs = collectDefClosure(seedRefs, store.servedDefs)
    // The earliest task still needing action -- the CTA, computed once above. Absent when every task is done.
    val focusTask = ctaTaskId
    val view = linkedMapOf<String, Any?>(
        WVF.found to true,
        WFD.workflowId to declared.def.workflowId,
        WVF.ref to declared.ref.text,
        WFD.entry to declared.def.entry.name,
        // The workflow's own label (issue #719), resolved like a task's; empty when the definition gives none,
        // and the page then titles itself.
        WFD.label to label(declared.def.label),
        WVF.showTaskList to declared.def.showTaskList,
        WFD.tasks to taskViews,
        SCH.dDefs to defs,
        // The caller's frontend-delivered cfacts (issue #569), so the page evaluates a rendered trait's
        // `g-visibleWhen` -- an admin-only field is hidden from an ordinary caller here as on the endpoint form.
        // The served schema keeps the field for everyone; only the page hides it, against this map. Built from
        // `requestFacts`, already assembled above for the per-task filter, so the cfact sources run once.
        WVF.cfacts to cfacts.deliveredCfacts(requestFacts),
        // The third parallel closure (issue #585): the `g-layout` of each type in `$defs` that has one, joined
        // to a trait's data type by name on the page. From the same store the closure came from, so a client
        // that narrowed a trait's type gets the layout pruned to what it kept. These are field layouts; the task
        // layout is a different thing, already applied to each task's trait order above.
        WVF.fieldLayouts to resolveDeliveredLayouts(cxt, store.layoutsFor(defs)),
    )
    // When each counter the closure's fields name gives its ids (issue #1852), as the catalog says it: a page leaves an
    // `onSave` counter's field to the server. Only where there is one.
    CounterService.getOrNull(cxt)?.deliveredFor(client, defs)?.takeIf { it.isNotEmpty() }?.let { view[CTR.counters] = it }
    focusTask?.let { view[WVF.focusTask] = it }
    // The template it was made from (issue #1870), so whoever reads the view knows which an editor changes it over.
    declared.def.fromTemplate?.let { view[WFD.fromTemplate] = it }
    // Help under the title (issue #1221): copy outside the definition, so whoever explains a workflow need not change
    // it. Through the backend pass like a label, so it may pull other copy; blank is no help.
    fragments.resolveFragment(cxt, WVF.helpFile, client, declared.def.workflowId)
        ?.let { label(it) }?.takeIf { it.isNotBlank() }
        ?.let { view[WVF.help] = it }
    // Design View (issue #972): where the workflow and each type the page draws were declared. Added beside an
    // otherwise identical view, and only for a caller entitled to it, so an ordinary response never carries it.
    if (DesignView.isOn(cxt)) {
        view[DSV.designBlock] = DesignView.workflowBlock(cxt, declared, defs, clientStore, store) + drawnTypes?.toBlock().orEmpty()
    }
    // Every sourced choice list of the traits drawn, as the endpoint catalog resolves them for a form off-workflow (issue
    // #1902), and a list that reads the form being edited handed this one (issue #2169): a form's type offers those the
    // caller may set, and the form's own, so the page offers no choice its save would refuse; the catalog, which knows no
    // form, lists them all.
    val service = SchemaService.get(cxt)
    val sources = providersForForm(service.optionsProviders, service.formOptionsProviders, SchOptionsForm(client, formEntries))
    view[SCH.dDefs] = resolveOptionsSources(cxt, defs, sources)
    if (lockedTraits.isNotEmpty()) view[WVF.lockedTraits] = lockedTraits
    if (editReverses.isNotEmpty()) view[WVF.editReverses] = editReverses
    fixedTraitsOf(cxt, formEntries).takeIf { it.isNotEmpty() }?.let { view[WVF.fixedTraits] = it }
    // The users the form's user fields name (issue #1937), as the caller may be shown them, as a form's read is told.
    UserFieldUsers.namesIn(cxt, client, GedraDataType.formDoc, formEntries).takeIf { it.isNotEmpty() }?.let { view[GDF.users] = it }
    if (keptToOwner) view[WVF.keptToOwner] = true
    phase?.let { view[WVF.phase] = it.name }
    formFacts?.let { f ->
        view[WVF.engaged] = f.engaged
        if (!f.engaged) {
            view[WVF.eligible] = f.eligible
            if (f.reasons.isNotEmpty()) view[WVF.ineligibleReasons] = f.reasons
        }
    }
    return view
}

/** One ftype a page may switch to (issue #1904): its id ([type] when defined), null for none, and what the task collects for it. */
internal class FtypeAlternative(val ftypeId: String?, val type: FTypeDef?, val task: WfTask)

/**
 * What [task] of [declared] collects for each ftype the caller may still choose on this page (issue #1904), with null for
 * no ftype: the task as [WfDeclared.forFtype] resolves it, the one rule the save and the status go by, so the page only
 * picks the list for the ftype chosen. Null where the page does not switch: a task that does not collect its form's
 * ftype's traits, or does not draw the ftype itself (it is then chosen and saved elsewhere, and this task goes by the
 * stored one), a form whose ftype may not be left, a client with no ftypes, and Design View drawing an ftype it was asked
 * for. The choices are those the ftype field offers ([FTypeService.choicesFor]), so the page can draw every one it offers.
 */
internal fun ftypeAlternatives(
    cxt: KdrCxt,
    declared: WfDeclared,
    task: WfTask,
    formEntries: List<Map<String, Any?>>,
    drawnTypes: DrawnFTypes?,
    /** The traits a new form may not hold (issue #2065), which no ftype brings to creation. */
    leftOut: Set<String> = emptySet(),
    /** The fields of a trait the server fills in itself (issue #2071), which do not make a value; see [shownFor]. */
    filledByServer: (traitId: String) -> Set<String> = { emptySet() },
): List<FtypeAlternative>? {
    if (!task.ftypeTraits || GT.ftype !in task.savedTraitIds || drawnTypes?.asked != null) return null
    val service = FTypeService.getOrNull(cxt) ?: return null
    val types = service.forClient(cxt.client).takeIf { it.isNotEmpty() } ?: return null
    val current = ftypeOf(formEntries)
    if (types[current]?.mayLeave == false) return null
    val written = declared.written
    val choices = service.choicesFor(cxt, cxt.client, current).map { it.value }
    return (listOf<String?>(null) + choices).mapNotNull { id ->
        val type = id?.let { types[it] }
        written.forFtype(type).def.task(task.id)
            ?.let { FtypeAlternative(id, type, it.withoutTraits(leftOut).shownFor(formEntries, filledByServer)) }
    }
}

/**
 * The fields of a trait's data [type] the server fills in itself (issue #2071): derived ones, those a counter gives an id,
 * and those its `g-onWrite` functions write. What a form holds in them is no value a person gave.
 */
internal fun serverFilledFields(cxt: KdrCxt, type: SchType): Set<String> =
    type.properties.values.filter { it.valueType.derived || it.valueType.counter != null }.mapTo(HashSet()) { it.name } +
        SchemaService.get(cxt).writeFunctionsFor(cxt, type).flatMap { it.writes }

/** The traits a view of a form holding [formEntries] draws read-only (issue #1904): its ftype, when it may not be left. */
internal fun fixedTraitsOf(cxt: KdrCxt, formEntries: List<Map<String, Any?>>): List<String> {
    val current = ftypeOf(formEntries) ?: return emptyList()
    val type = FTypeService.getOrNull(cxt)?.forClient(cxt.client)?.get(current) ?: return emptyList()
    return if (type.mayLeave) emptyList() else listOf(GT.ftype)
}

/**
 * The ftypes a Design View of a workflow may be drawn for (issue #1903), and which it was: [types], the client's;
 * [own], the form's type, null for none or a new form; and [asked], when the request asked for another than the form's
 * own -- a type's id, or [DSV.noFtype].
 */
class DrawnFTypes(val types: Collection<FTypeDef>, val own: String?, val asked: String?) {
    fun toBlock(): Map<String, Any?> = buildMap {
        put(DSV.ftypes, types.map { linkedMapOf(FTYPE.ftypeId to it.ftypeId, FTYPE.label to it.label) })
        own?.let { put(DSV.ownFtype, it) }
        asked?.let { put(DSV.drawnFtype, it) }
    }
}

/** The "no workflow" answer -- what the view returns when a client has no such (or no creation) workflow. */
fun noWorkflowView(): Map<String, Any?> = linkedMapOf(WVF.found to false)

/**
 * Where a form stands with a normal workflow its view is resolved against (issue #791): [engaged] with it, and when
 * not, whether it is [eligible] and the resolved [reasons] it is not -- what lets the page offer Engage only when
 * engaging can succeed, and say why not otherwise.
 */
class WorkflowFormFacts(val engaged: Boolean, val eligible: Boolean, val reasons: List<String>) {
    companion object {
        /**
         * From the form's stored [states]: engagement off the asserted entry, eligibility off the workflow's derived
         * entry -- the same entry the engage endpoint gates on, so the page and the refusal agree. A form with no
         * entry for the workflow yet counts as not eligible, which is what the engage call would then find.
         */
        fun of(cxt: KdrCxt, def: WfDef, states: List<Map<String, Any?>>): WorkflowFormFacts {
            val engaged = def.workflowId in engagedWorkflowIds(states)
            val entry = states.firstOrNull {
                it[GE.traitId].toOptStr() == WFS.workflowState && it[GE.data].toJsonMapOrEmpty()[WFD.workflowId].toOptStr() == def.workflowId
            }?.get(GE.data)?.toJsonMapOrEmpty()
            val eligible = entry?.get(WFS.eligible) == true
            val failures = entry?.get(WFS.eligibilityFailures).toJsonListOfMaps().mapNotNull { it[WFD.id].toOptStr() }
            val reasons = if (engaged || eligible) emptyList() else WorkflowEligibility.explain(cxt, def, failures)
            return WorkflowFormFacts(engaged, eligible, reasons)
        }
    }
}

/**
 * What each task of [declared] is judged on for one caller and one form (issues #700, #785, #786, #856, #1595): the
 * tasks' statuses and the CTA among them, each task's facts -- its own, and what its `viewerCfacts` functions conclude
 * about the caller -- and whether the caller may save or approve it. Shared by the view, which shows the answers, and
 * the save and approve endpoints, which enforce them, so a page and an endpoint cannot disagree.
 *
 * ### The CTA's filter rule, step by step
 *
 * A CTA filter is a **rule** (a cfact expression), not a status, and the indirection is kept in plain sight here:
 *
 *  1. **The rule is worked out** from the form's data as it stands ([cta], by [ctaAssignment] -- what the state's
 *     deriver stores as `WFS.ctaFilterRule`, so the two agree whenever the state is current).
 *  2. **It is evaluated once per task for this caller** (`passesFilter`, by [passesCtaFilterRule]), and the answer is
 *     a fact of its own, [WFC.passesCtaFilter], in [taskFacts]. No other fact changes: `kdr:reviewer` still means only
 *     what the task's functions say.
 *  3. **Each permission asks that fact**: [maySave] for a task that offers a save, [mayApprove] for an approval, and
 *     [waitingOn] for the reason a page gives. The filter only narrows the task's own rule, never widens it.
 *
 * Every task also sees the facts the form's state holds (issue #2088): the form's own and the workflow's, so a step can wait
 * on a fact another workflow gave the form -- an assessment on an inspection. They are read as stored, as eligibility reads
 * them, so a page, an endpoint, and Waiting on you ([WaitingSteps]) judge a task on the same ones.
 *
 * `requestFacts` are the request's alone, the same for every form; `rowFacts` the caller's relation to **this** form
 * ([RowCfacts]); [callerFacts] both, which every rule here is judged over. Kept apart so a set built once for a page
 * can never carry one row's `kdr:isOwner` to the next.
 */
class WorkflowTaskJudge(
    private val cxt: KdrCxt,
    private val client: String,
    val declared: WfDeclared,
    /** The form's entries each task collects ([taskEntriesOf]): what a task's completeness is judged on. */
    private val entriesByTask: Map<String, List<Map<String, Any?>>>,
    /** The form's approvals of this workflow, by [approvalKey] (issue #1702): the task id, or `task.step` for a step. */
    private val approvals: Map<String, Map<String, Any?>>,
    /** The request's cfacts alone, assembled once by whoever already holds them: the same for every form. */
    requestFacts: Set<String>,
    /** The caller's relation to this form ([RowCfacts.of]): `kdr:isOwner` for its owner. Per form, never shared. */
    rowFacts: Set<String>,
    /** All of the form's entries: what the CTA's filter rule is worked out from. Empty for a creation view. */
    formEntries: List<Map<String, Any?>>,
    /**
     * The facts the form's stored state holds for this workflow's tasks (issue #2088), as [storedTaskFacts] reads them: the
     * form's -- what the core details workflow concluded, and what the form's workflows give it -- and the workflow's own.
     * On every task, so a step can wait on what another workflow established. Empty for a creation view.
     */
    private val storedFacts: Set<String>,
    /** The caller's viewer facts -- one shared by a caller judging many forms, so each is worked out once. */
    private val viewer: ViewerCfacts = ViewerCfacts(cxt, client),
) {
    private val cfacts = SchemaService.get(cxt).cfactsFor(client)

    /** The request's facts and the caller's relation to this form: what every rule here is judged over. */
    val callerFacts: Set<String> = requestFacts + rowFacts

    val statuses: List<Pair<WfTask, WfTaskStatus>> = declared.def.tasks.map {
        it to WorkflowTaskStatus.of(
            cxt, client, it, entriesByTask[it.id] ?: emptyList(), approved = it.isApproved(approvals.keys), declared = declared,
        )
    }
    val statusById: Map<String, WfTaskStatus> = statuses.associate { (task, status) -> task.id to status }

    /** The CTA: the earliest task not both complete and valid, or null when every task is done. */
    private val ctaTask: WfTask? = WorkflowTaskStatus.cta(statuses)?.first
    val ctaTaskId: String? = ctaTask?.id

    /**
     * Step 1: what the CTA carries (issue #1595) -- its keyword, and its filter **rule** -- worked out from the form's
     * data now. Lazy, since most judgments (a task with no filter function, a check of a task that is not the CTA)
     * never ask.
     */
    val cta: CtaAssignment? by lazy {
        ctaTask?.let {
            ctaAssignment(cxt, cfacts, client, declared.def.workflowId, it, formEntries, it.declaredCurrentStep(approvals.keys))
        }
    }

    /** [task]'s approval step to give next (issue #1702), or null when it is no approval task or every step is given. */
    fun currentStep(task: WfTask): WfApprovalStep? = task.currentStep(approvals.keys)

    /**
     * Step 2: whether the caller passes [task]'s CTA filter rule (issue #1595). True for every task but the CTA, and for
     * a CTA carrying no rule.
     */
    private fun passesFilter(task: WfTask): Boolean =
        task.id != ctaTaskId || passesCta(cxt, cfacts, client, cta, callerFacts + viewer.forTask(task))

    /**
     * The workflow's fact for its CTA's search keyword (issue #1596): `kdr:ctaReview` while the CTA carries `review`, on
     * every task, since it is about the workflow -- what the state's deriver stores in its own cfacts.
     */
    private val keywordFacts: Set<String> by lazy { setOfNotNull(CTAK.of(cta?.keyword)?.workflowCfact) }

    /**
     * The cfacts of the workflow's approvals given so far, whole and by step ([WorkflowApprovals.cfacts]), on every task
     * (issue #2056), since an approval is about the workflow -- what the state's deriver stores in its own cfacts. So a later task can
     * wait on an earlier approval: a `saveWhen`, a display branch, and so a lock's `writableVia`, can name its cfact.
     */
    private val approvalFacts: Set<String> by lazy { WorkflowApprovals.cfacts(declared.def, approvals) }

    /**
     * [task]'s own facts, the caller's viewer facts for it, the workflow's CTA keyword fact and approval cfacts, the form's
     * and the workflow's stored facts (issue #2088), and [WFC.passesCtaFilter] when the caller passes its CTA filter rule.
     */
    fun taskFacts(task: WfTask): Set<String> {
        val own = WfTaskFacts.of(
            task, entriesByTask[task.id] ?: emptyList(), isCta = task.id == ctaTaskId,
            approved = task.isApproved(approvals.keys), stepCfacts = task.givenStepCfacts(approvals.keys),
        )
        return buildSet {
            addAll(own)
            addAll(viewer.forTask(task))
            addAll(keywordFacts)
            addAll(approvalFacts)
            // The stored facts, less the workflow's approvals: those are [approvalFacts]', from the approvals as given now,
            // so one reversed since the state was last worked out never counts.
            storedFacts.filterNotTo(this) { it in declared.def.approvalCfacts }
            // On the CTA, the facts it holds for the caller in particular (issue #1937): one who assessed the claim.
            if (task.id == ctaTaskId) cta?.let { addAll(it.namedFactsFor(cxt.userProfile.userId)) }
            if (passesFilter(task)) add(WFC.passesCtaFilter)
        }
    }

    /**
     * Step 3, a save (issues #856, #1595): [task]'s rule over [callerFacts] and [facts] -- no rule admits anyone --
     * **and**, on a task that offers a save, [WFC.passesCtaFilter]. An approval task offers none; its filter is
     * [mayApprove]'s to apply.
     */
    fun maySave(task: WfTask, facts: Set<String> = taskFacts(task)): Boolean =
        (task.saveWhen?.let { cfacts.parse(it).matches(callerFacts + facts) } ?: true) &&
            (task.saves.isEmpty() || WFC.passesCtaFilter in facts)

    /**
     * Step 3, an approval (issue #1595): [task] is an approval task whose current step's rule
     * ([WfApprovalStep.effectiveApproveWhen], by default a reviewer who does not own the form; the last step's once every
     * one is given, issue #1702) passes over [callerFacts] and [facts], **and** the caller has [WFC.passesCtaFilter].
     * Whether the task is current and not yet approved is the approve endpoint's to refuse and the display's to show.
     */
    fun mayApprove(task: WfTask, facts: Set<String> = taskFacts(task)): Boolean {
        val step = currentStep(task) ?: task.approvalSteps.lastOrNull() ?: return false
        return cfacts.parse(step.effectiveApproveWhen).matches(callerFacts + facts) && WFC.passesCtaFilter in facts
    }

    /**
     * Step 3, the reason (issue #1595): why the caller may not act on [task] for its CTA filter rule, or null when the
     * rule is no obstacle. The rule's label (a template, for the caller's backend pass) or, when it has none, a plain
     * sentence: what a page gives as the reason, and what the endpoints refuse with.
     */
    fun waitingOn(task: WfTask): String? =
        if (passesFilter(task)) null else cta?.filterLabel ?: "This step is waiting on someone else."
}

/**
 * A form's [entries] split by the task of [declared] that collects each one (issues #700, #857) -- what a task's
 * completeness and facts are judged on. A trait two tasks collect is in both. [declared] is resolved for the form's type
 * ([WfDeclared.forForm], issue #1903) where what its tasks collect depends on it.
 */
fun taskEntriesOf(declared: WfDeclared, entries: List<Map<String, Any?>>): Map<String, List<Map<String, Any?>>> =
    declared.def.tasks.associate { task ->
        val traitIds = task.traits.map { it.traitId }.toSet()
        task.id to entries.filter { it[GE.traitId].toOptStr() in traitIds }
    }

/**
 * The facts a form's stored [states] hold for the tasks of workflow [workflowId] (issue #2088): the form's ([GT.cfacts] --
 * what its core details workflow concluded, and what its workflows give it) and the workflow's own ([WFS.cfacts] -- what
 * its functions concluded, and its approvals). What every rule of a task sees beside the caller's and the task's facts.
 */
fun storedTaskFacts(states: List<Map<String, Any?>>, workflowId: String): Set<String> =
    storedTaskFacts(WorkflowEligibility.formFacts(states), previousEntry(states, workflowId))

/**
 * [storedTaskFacts] for a surface that has the form's facts already ([formFacts]) and the workflow's stored [state]
 * entry: a listing works the form's out once for all of its workflows.
 */
fun storedTaskFacts(formFacts: Set<String>, state: Map<String, Any?>): Set<String> = buildSet {
    addAll(formFacts)
    state[WFS.cfacts].toJsonListOrEmpty().mapNotNullTo(this) { it.toOptStr() }
}
