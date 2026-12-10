package com.dynamicruntime.webapp

import com.dynamicruntime.common.context.LiteCxt
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.CIT
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.CPY
import com.dynamicruntime.common.gedra.CWF
import com.dynamicruntime.common.gedra.FTypeDef
import com.dynamicruntime.common.gedra.IMP
import com.dynamicruntime.common.gedra.sandboxParentOf
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WfDef
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.WfTaskSlot
import com.dynamicruntime.common.gedra.workflow.WfTemplateSlots
import com.dynamicruntime.common.gedra.workflow.WfTraitRef
import com.dynamicruntime.common.gedra.workflow.ftypeBrings
import com.dynamicruntime.common.gedra.workflow.parseWfDef
import com.dynamicruntime.common.gedra.workflow.templateSlotProblems
import com.dynamicruntime.common.gedra.workflow.templateSlotsFromInfo
import com.dynamicruntime.common.gedra.workflow.templateSlotsOf
import com.dynamicruntime.common.gedra.workflow.withTemplateSlots
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.gedra.workflow.WfWindows
import com.dynamicruntime.common.gedra.workflow.WfParamsSetting
import com.dynamicruntime.common.gedra.workflow.WfParams
import com.dynamicruntime.common.gedra.workflow.WfParamsFrom
import com.dynamicruntime.common.gedra.workflow.WfParamsLayers
import com.dynamicruntime.common.gedra.workflow.WfVisibility
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.gedra.workflow.WFP

/**
 * A client's workflows made from templates, on its page (issue #1120; `ClientWorkflowsSection`): the catalog read, the
 * slot form's edits and checks, the words that explain what a template fixes, and the save. Reading a workflow's
 * slots, checking edited ones, and building the workflow a template makes are the kernel's (`templateSlotsOf`,
 * `templateSlotProblems`, `withTemplateSlots`), so what the page shows is what the backend writes.
 *
 * Everything here is pure, and covered under `jsNodeTest`.
 */

/** A context for the kernel's definition reader, which needs no service here. */
private val readCxt = LiteCxt()

/** A template a workflow can be made from, and why it cannot be now, when it cannot. */
class WorkflowTemplateView(val def: WfDef, val refusal: String?)

/**
 * A workflow's parameters as the page's client or sandbox runs them (issues #1356, #1384, #1386): the scope's own
 * setting, on a sandbox its client's, the defaults the client's source code declares, and the scope's earlier
 * settings, newest first. What they make together is the kernel's ([layers]), as the backend runs it.
 */
class WorkflowParamsView(
    val own: WfParamsSetting?,
    val parent: WfParamsSetting?,
    val source: WfParams,
    val history: List<WfParamsSetting>,
) {
    val layers: WfParamsLayers = WfParamsLayers(own?.params ?: WfParams.none, parent?.params ?: WfParams.none, source)

    /** The windows in force. */
    val windows: WfWindows get() = layers.inForce.windowsInForce

    /** Where the windows in force come from when the scope does not set them; null when it does, or nothing does. */
    val windowsFrom: WfParamsFrom? get() = layers.from[WFP.windows]

    /** Where the windows would come from if the scope stopped setting its own; null when nothing would set them. */
    val windowsFallbackFrom: WfParamsFrom? get() = layers.fallbackFrom(WFP.windows)

    /** Whether the scope sets windows of its own. */
    val ownWindows: Boolean get() = own?.params?.windows != null

    /** Who sees the workflow (issue #1384): everybody, unless somebody restricted it. */
    val visibility: WfVisibility get() = layers.inForce.visibilityInForce

    /** Where the visibility in force comes from when the scope does not set it; null when it does, or nothing does. */
    val visibilityFrom: WfParamsFrom? get() = layers.from[WFP.visibility]

    /** Where the visibility would come from if the scope stopped setting its own; null when nothing would set it. */
    val visibilityFallbackFrom: WfParamsFrom? get() = layers.fallbackFrom(WFP.visibility)

    /** Whether the scope sets who sees the workflow itself. */
    val ownVisibility: Boolean get() = own?.params?.visibility != null

    /** Whether the workflow is turned on (issue #1635): on, unless somebody turned it off. */
    val enabled: Boolean get() = layers.inForce.enabledInForce

    /** Where the switch in force comes from when the scope does not set it; null when it does, or nothing does. */
    val enabledFrom: WfParamsFrom? get() = layers.from[WFP.enabled]

    /** Where the switch would come from if the scope stopped setting its own; null when nothing would set it. */
    val enabledFallbackFrom: WfParamsFrom? get() = layers.fallbackFrom(WFP.enabled)

    /** Whether the scope turns the workflow on or off itself. */
    val ownEnabled: Boolean get() = own?.params?.enabled != null

    /**
     * The earlier settings that changed parameter [key], newest first: each setting records every parameter the scope
     * set then, so an editor of one parameter leaves out those that changed only another -- the windows editor a
     * visibility change, and the other way round.
     */
    fun historyOf(key: String): List<WfParamsSetting> {
        fun valueOf(setting: WfParamsSetting?): Any? = setting?.params?.toInfo()?.get(key)
        var newer = valueOf(own)
        return history.filter { setting ->
            val value = valueOf(setting)
            (value != newer).also { newer = value }
        }
    }

    companion object {
        val none = WorkflowParamsView(null, null, WfParams.none, emptyList())
    }
}

/** A workflow's parameters as the catalog and a save answer them (`CWF.params`). Pure, covered under `jsNodeTest`. */
fun parseWorkflowParams(raw: Map<String, Any?>): WorkflowParamsView = WorkflowParamsView(
    (raw[WFP.current] as? Map<*, *>)?.let { WfParamsSetting.fromInfo(raw[WFP.current].toJsonMapOrEmpty()) },
    (raw[WFP.parent] as? Map<*, *>)?.let { WfParamsSetting.fromInfo(raw[WFP.parent].toJsonMapOrEmpty()) },
    WfParams.fromInfo(raw[WFP.source]),
    WfParamsSetting.listFrom(raw[WFP.history]),
)

/** One of the client's workflows as it runs, the configuration holding it, and why its slots cannot be changed here. */
class ClientWorkflowView(
    val def: WfDef,
    val configName: String?,
    val notEditable: String?,
    /** Its parameters here (issues #1356, #1384); null when the catalog sent none. */
    val params: WorkflowParamsView? = null,
    /** Its labels with their fragment pulls resolved for the page's client (`CWF.labels`); empty when none pulls any. */
    val labels: Map<String, Any?> = emptyMap(),
) {
    /** What the page calls it: its label as the client sees it, else its id. */
    val name: String get() = labels[WFD.label].toOptStr()?.ifBlank { null } ?: workflowName(def)

    /** Its tasks' labels as the client sees them, in order. */
    val taskLabels: List<String>
        get() = def.tasks.map { labels[WFD.tasks].toJsonMapOrEmpty()[it.id].toOptStr() ?: it.label }

    /** Whether the page offers its time windows: every normal workflow's, set here whoever declared it (issue #1356). */
    val windowsOffered: Boolean get() = def.entry == WfEntry.normal

    /** Its time windows here: none set means always open. */
    val windows: WfWindows get() = params?.windows ?: WfWindows.none

    /** Who sees it here (issue #1384): nobody restricting it means everybody. */
    val visibility: WfVisibility get() = params?.visibility ?: WfVisibility.everyone

    /** Whether the page offers its switch (issue #1635): every normal workflow's, as for its windows. */
    val enabledOffered: Boolean get() = def.entry == WfEntry.normal

    /** Whether it is turned on here (issue #1635); a workflow that is not normal has no switch, and is always on. */
    val enabled: Boolean get() = !enabledOffered || params?.enabled != false
}

/**
 * [workflow]'s tasks as the Workflows panel lists them (issue #1875): each by its label, and an approval that names what
 * it shows with that after it -- the traits it names, by [traitNames] (a trait id to the name a form gives it), or the
 * tasks it names -- so a review's row says what its approver reads. An approval that names nothing shows the task
 * before it, which the list already says. A task that collects its form's type's traits (issue #1903) says so. Pure,
 * covered under `jsNodeTest`.
 */
fun workflowTaskSummary(workflow: ClientWorkflowView, traitNames: Map<String, String>): List<String> {
    val labels = workflow.def.tasks.zip(workflow.taskLabels).associate { (t, label) -> t.id to label }
    return workflow.def.tasks.map { task ->
        val label = labels[task.id] ?: task.label
        val approval = task.approval ?: return@map if (task.ftypeTraits) "$label (with its form type's traits)" else label
        val shown = approval.showTraits?.map { traitNames[it] ?: it } ?: approval.showTasks?.map { labels[it] ?: it }
        when {
            shown == null -> label
            shown.isEmpty() -> "$label (shows nothing)"
            else -> "$label (shows ${shown.joinToString(", ")})"
        }
    }
}

/** A trait a workflow may collect: its id, its [name] as a form names it (issue #1438), and its description. */
class WorkflowTraitView(val traitId: String, val name: String, val description: String?)

/** The workflows catalog: the templates, the client's workflows, the traits they may collect, and the client's ftypes. */
class WorkflowCatalogView(
    val clientId: String,
    val templates: List<WorkflowTemplateView>,
    val workflows: List<ClientWorkflowView>,
    val traits: List<WorkflowTraitView>,
    /** The client's time zone, which a workflow's time windows are entered and shown in; null for the deployment's. */
    val timeZone: String? = null,
    /** The user labels the client suggests, which a workflow's visibility may name (issue #1384). */
    val userLabels: List<String> = emptyList(),
    /** The client's ftypes (issue #1903), whose traits a task may collect. */
    val ftypes: List<FTypeDef> = emptyList(),
) {
    fun template(templateId: String): WorkflowTemplateView? = templates.firstOrNull { it.def.workflowId == templateId }
}

fun parseWorkflowCatalog(raw: Map<String, Any?>): WorkflowCatalogView = WorkflowCatalogView(
    clientId = raw[CLD.client].toOptStr().orEmpty(),
    templates = raw[CWF.templates].toJsonListOfMaps().map {
        WorkflowTemplateView(parseWfDef(readCxt, it[CWF.definition].toJsonMapOrEmpty()), it[CWF.refusal].toOptStr())
    },
    workflows = raw[CWF.workflows].toJsonListOfMaps().map {
        ClientWorkflowView(
            parseWfDef(readCxt, it[CWF.definition].toJsonMapOrEmpty()),
            it[CWF.configName].toOptStr(),
            it[CWF.notEditable].toOptStr(),
            (it[CWF.params] as? Map<*, *>)?.let { _ -> parseWorkflowParams(it[CWF.params].toJsonMapOrEmpty()) },
            it[CWF.labels].toJsonMapOrEmpty(),
        )
    },
    traits = raw[CWF.traits].toJsonListOfMaps().map { t ->
        val id = t[CCT.traitId].toOptStr().orEmpty()
        WorkflowTraitView(id, t[CWF.name].toOptStr() ?: id, t[CWF.description].toOptStr())
    },
    timeZone = raw[CWF.timeZone].toOptStr(),
    userLabels = raw[CWF.userLabels].toJsonListOfStrings(),
    ftypes = raw[CWF.ftypes].toJsonListOfMaps().map { FTypeDef.fromEntry(it, configName = null, stored = true) },
)

/** What a kind of workflow is, in a word: its [WfEntry.words], as a label (issue #1571), so a kind has one name. */
fun workflowEntryText(entry: WfEntry): String = entry.words.replaceFirstChar { it.uppercase() }

/** What a kind of workflow does, in a sentence: what the template fixes about when it runs. */
fun workflowEntryExplained(entry: WfEntry): String = when (entry) {
    WfEntry.creation -> "Runs once, when somebody makes a form: its save creates the form. A client can have only one."
    WfEntry.coreDetails -> "The core details every form needs, which its owner fills in and saves. A client can have only one."
    WfEntry.normal -> "A step taken on a form, which whoever may see the form fills in and saves. A client may have many."
}

/** The workflow's name for a listing: its label, else its id. */
fun workflowName(def: WfDef): String = def.label.ifBlank { def.workflowId }

/**
 * What [def] fixes that its slots do not choose, in words, one line each (issue #1120): how each save works, a review,
 * and the rules a form is held to. The page explains them; it does not edit them.
 */
fun workflowFixedParts(def: WfDef): List<String> = buildList {
    add(workflowEntryExplained(def.entry))
    for (task in def.tasks) {
        val approval = task.approval
        if (approval != null) {
            if (approval.steps.isEmpty()) {
                add("${task.label}: a reviewer approves it with “${approval.button}”.")
            } else {
                // Given in order, a step at a time (issue #1702).
                val steps = approval.steps.joinToString(", then ") { "“${it.button}”" }
                add("${task.label}: approved in ${approval.steps.size} steps, in order: $steps.")
            }
            continue
        }
        task.saves.forEach { save ->
            val what = if (save.kind == WfSaveKind.create) "creates the form" else "saves what was filled in"
            add("${task.label}: “${save.label}” $what.")
        }
        if (task.saves.isEmpty()) add("${task.label}: has no save of its own.")
    }
    if (def.eligibility.isNotEmpty()) add("A form may take it only while ${def.eligibility.size} rule(s) hold.")
    if (def.singletons.isNotEmpty()) add("While a form is engaged, it marks the form ${def.singletons.joinToString(", ") { it.cfact }}.")
    if (def.locks.isNotEmpty()) add("While a form is engaged, some of its answers are locked.")
}

/** The slots a new workflow made from [template] starts from: the template's own, with no id. */
fun newWorkflowSlots(template: WfDef): WfTemplateSlots = templateSlotsOf(template)

/** The slots of [workflow], made from a template, as they stand. */
fun workflowSlots(workflow: WfDef): WfTemplateSlots = templateSlotsOf(workflow)

/** These slots with the workflow named [label]. */
fun WfTemplateSlots.withLabel(label: String) = WfTemplateSlots(workflowId, templateId, label, tasks, ftypes)

/** These slots with the workflow for the form types [ids] (issue #1905), none for every form. */
fun WfTemplateSlots.withFtypes(ids: List<String>) = WfTemplateSlots(workflowId, templateId, label, tasks, ids.distinct())

/** These slots with task [taskId] relabeled [label]. */
fun WfTemplateSlots.withTaskLabel(taskId: String, label: String) =
    withTask(taskId) { WfTaskSlot(it.taskId, label, it.traits, it.ftypeTraits) }

/** These slots with task [taskId] as [edit] makes it. */
private fun WfTemplateSlots.withTask(taskId: String, edit: (WfTaskSlot) -> WfTaskSlot) =
    WfTemplateSlots(workflowId, templateId, label, tasks.map { if (it.taskId == taskId) edit(it) else it }, ftypes)

/** These slots with task [taskId] also collecting the traits of its form's type (issue #1903), or not. */
fun WfTemplateSlots.withFtypeTraits(taskId: String, on: Boolean) =
    withTask(taskId) { WfTaskSlot(it.taskId, it.label, it.traits, on) }

/**
 * These slots with task [taskId] collecting [traitIds], in that order: a trait it already collects keeps how it lists it,
 * and one added is required, as a workflow naming a trait wants it.
 */
fun WfTemplateSlots.withTaskTraits(taskId: String, traitIds: List<String>) = withTask(taskId) { t ->
    val traits = traitIds.distinct().map { id -> t.traits.firstOrNull { it.traitId == id } ?: WfTraitRef(id) }
    WfTaskSlot(t.taskId, t.label, traits, t.ftypeTraits)
}

/**
 * These slots with trait [traitId] of task [taskId] moved [by] places -- -1 up, 1 down -- in the order the task collects
 * its traits (issue #1891), which a form draws them in where its layout names no order. Unchanged past either end.
 */
fun WfTemplateSlots.withTraitMoved(taskId: String, traitId: String, by: Int) = withTask(taskId) { t ->
    val from = t.traits.indexOfFirst { it.traitId == traitId }
    val to = from + by
    if (from < 0 || to !in t.traits.indices) {
        t
    } else {
        val traits = t.traits.toMutableList()
        traits.add(to, traits.removeAt(from))
        WfTaskSlot(t.taskId, t.label, traits, t.ftypeTraits)
    }
}

/** These slots with trait [traitId] of task [taskId] required, or not: collected by the task either way. */
fun WfTemplateSlots.withTraitRequired(taskId: String, traitId: String, required: Boolean) =
    withTraitRef(taskId, WfTraitRef(traitId, required))

/**
 * These slots with trait [traitId] of task [taskId] shown only once it has a value (issue #2071), or collected by the task
 * again, required as [requiredWhenOff] says ([requiredWhenShownOff]).
 */
fun WfTemplateSlots.withTraitOnlyWithValue(taskId: String, traitId: String, on: Boolean, requiredWhenOff: Boolean = false) =
    withTraitRef(taskId, WfTraitRef(traitId, required = !on && requiredWhenOff, onlyWithValue = on))

/**
 * Whether trait [traitId] of task [taskId] is required once "Only once it has a value" is unchecked (issue #2071), so that
 * checking the box and unchecking it again changes nothing: as it was when the box was checked ([before], which the editor
 * recorded then), else as the workflow being edited lists it ([baseline]), else not.
 */
fun requiredWhenShownOff(baseline: WfTemplateSlots?, taskId: String, traitId: String, before: Boolean?): Boolean =
    before ?: baseline?.tasks?.firstOrNull { it.taskId == taskId }?.traits?.firstOrNull { it.traitId == traitId }
        ?.takeUnless { it.onlyWithValue }?.required ?: false

/** What the slot editor's "Only once it has a value" means, on hover (issue #2071). */
const val onlyWithValueHint =
    "Not shown until the form has a value for it, and then read-only. For a trait another workflow collects first."

private fun WfTemplateSlots.withTraitRef(taskId: String, ref: WfTraitRef) = withTask(taskId) { t ->
    WfTaskSlot(t.taskId, t.label, t.traits.map { if (it.traitId == ref.traitId) ref else it }, t.ftypeTraits)
}

/**
 * Whether the editor offers to bind a normal workflow to form types (issue #1905): the client has some, or the workflow is
 * bound already, so a binding left from a type since removed can still be taken off.
 */
fun ftypesOffered(catalog: WorkflowCatalogView, template: WfDef, slots: WfTemplateSlots): Boolean =
    template.entry == WfEntry.normal && (catalog.ftypes.isNotEmpty() || !slots.ftypes.isNullOrEmpty())

/** The choices of the form types a workflow is for (issue #1905): the client's, and any the slots name it no longer has. */
fun ftypeChoices(catalog: WorkflowCatalogView, slots: WfTemplateSlots): List<Pair<String, String>> {
    val known = catalog.ftypes.map { it.label.ifBlank { it.ftypeId } to it.ftypeId }
    return known + slots.ftypes.orEmpty().filter { id -> catalog.ftypes.none { it.ftypeId == id } }.map { it to it }
}

/** What the choice of form types means, under it (issue #1905). */
fun ftypesHint(slots: WfTemplateSlots): String =
    if (slots.ftypes.isNullOrEmpty()) {
        "None chosen: every form has this workflow."
    } else {
        "A form of another type, or of none, does not have this workflow at all."
    }

/** Whether the editor offers a step the traits of its form's type (issue #1903): [ftypeTraitsHint] says what it then does. */
fun ftypeTraitsOffered(catalog: WorkflowCatalogView, template: WfDef, task: WfTaskSlot): Boolean =
    template.entry != WfEntry.normal && (catalog.ftypes.isNotEmpty() || task.ftypeTraits == true)

/** What the choice means, under it (issue #1903). */
fun ftypeTraitsHint(catalog: WorkflowCatalogView): String =
    if (catalog.ftypes.isEmpty()) {
        "This client has no form types now, so this adds nothing."
    } else {
        "After the traits above, the step collects those of its form's type, except any another step lists:"
    }

/**
 * Each ftype's name with the traits it brings to [task] of [slots] (issue #1903), in a workflow whose [entry] is the
 * template's, named as the catalog names them and marked when required or only shown: the kernel's rule ([ftypeBrings]),
 * so it is what a form of the type shows there -- at creation, none the type only shows (issue #2071).
 */
fun ftypeTraitLines(catalog: WorkflowCatalogView, slots: WfTemplateSlots, task: WfTaskSlot, entry: WfEntry): List<Pair<String, String>> {
    val elsewhere = slots.tasks.filter { it.taskId != task.taskId }.flatMap { t -> t.traits.map { it.traitId } }.toSet()
    return catalog.ftypes.map { type ->
        val brought = ftypeBrings(entry, task.traits, elsewhere, type)
            .map {
                val how = when {
                    it.onlyWithValue -> " (only once it has a value)"
                    it.required -> " (required)"
                    else -> ""
                }
                catalogTraitName(catalog, it.traitId) + how
            }
        type.label.ifBlank { type.ftypeId } to brought.joinToString(", ").ifEmpty { "nothing more" }
    }
}

/** What is wrong with [slots] for [template], in the kernel's words. */
fun workflowSlotProblems(template: WfDef, slots: WfTemplateSlots): List<String> = templateSlotProblems(template, slots)

/** Whether [slots] differ from the [baseline] they were opened from; a new workflow always does. */
fun workflowSlotsChanged(slots: WfTemplateSlots, baseline: WfTemplateSlots?): Boolean = baseline == null || slots.toInfo() != baseline.toInfo()

/**
 * The workflow [slots] would make of [base] -- the template, or the workflow they change -- for the preview: the
 * kernel's, so it is the one the backend will write. Null when the slots do not make a workflow yet.
 */
fun workflowPreview(base: WfDef, slots: WfTemplateSlots): WfDef? =
    try {
        withTemplateSlots(readCxt, base, slots, slots.workflowId ?: "preview")
    } catch (_: Exception) {
        null
    }

/**
 * The hint under a step's Collects (issue #1891): a list with one trait chosen reads as a single choice, so it says a
 * step may collect several -- or, when [traitChoices] offers nothing the step does not collect already, where another
 * comes from, since a trait is offered only once the client includes it.
 */
fun collectsHint(catalog: WorkflowCatalogView, task: WfTaskSlot): String =
    if (traitsToAdd(catalog, task).isNotEmpty()) {
        "A step may collect several traits: pick another to add it beside these."
    } else {
        "A step may collect several traits. This client includes no other yet: include one under Traits above to collect it here."
    }

/** What a step's "Add a trait" offers (issue #1891): [traitChoices] but those the step collects already, `label to id`. */
fun traitsToAdd(catalog: WorkflowCatalogView, task: WfTaskSlot): List<Pair<String, String>> {
    val chosen = task.traits.map { it.traitId }.toSet()
    return traitChoices(catalog, task).filter { it.second !in chosen }
}

/** A Collects row's controls (issue #1891), which focus is put back on after a move or a removal; [add] is the picker. */
@Suppress("ConstPropertyName")
object COLF {
    const val up = "up"
    const val down = "down"
    const val remove = "remove"
    const val add = "add"
}

/** Where focus goes after a Collects row's action (issue #1891): [control] of trait [traitId]'s row, or the picker. */
data class CollectsFocus(val traitId: String?, val control: String)

/**
 * Focus after trait [traitId] moves [by] places in [order] (as it was before): the same arrow on its row, so a keyboard
 * user can press it again -- or the other one, once the row reaches the end where that arrow is disabled.
 */
fun collectsFocusAfterMove(order: List<String>, traitId: String, by: Int): CollectsFocus {
    val at = order.indexOf(traitId) + by
    val control = when {
        by < 0 -> if (at <= 0) COLF.down else COLF.up
        else -> if (at >= order.lastIndex) COLF.up else COLF.down
    }
    return CollectsFocus(traitId, control)
}

/**
 * Focus after trait [traitId] is removed from [order] (as it was before): the Remove of the row that takes its place,
 * else of the row above it, else -- the last one gone -- the picker, which offers it again.
 */
fun collectsFocusAfterRemove(order: List<String>, traitId: String): CollectsFocus {
    val at = order.indexOf(traitId)
    val rest = order - traitId
    return when {
        rest.isEmpty() -> CollectsFocus(null, COLF.add)
        at in rest.indices -> CollectsFocus(rest[at], COLF.remove)
        else -> CollectsFocus(rest.last(), COLF.remove)
    }
}

/** The element id of a Collects control ([CollectsFocus]) in task [taskId]'s list, which focus is put back on by. */
fun collectsControlId(taskId: String, focus: CollectsFocus): String =
    listOfNotNull("collects", taskId, focus.traitId, focus.control).joinToString("-")

/** A trait's description as the workflow editor shows it beside the trait's name: the catalog's, or none. */
fun catalogTraitDescription(catalog: WorkflowCatalogView, traitId: String): String? =
    catalog.traits.firstOrNull { it.traitId == traitId }?.description

/** The traits a task's choice offers: those the client's workflows may collect, and any the task collects already. */
fun traitChoices(catalog: WorkflowCatalogView, task: WfTaskSlot): List<Pair<String, String>> =
    (catalog.traits.map { it.traitId } + task.traits.map { it.traitId }).distinct().map { id ->
        val trait = catalog.traits.firstOrNull { it.traitId == id }
        val name = trait?.name ?: id
        (trait?.description?.let { "$name — $it" } ?: name) to id
    }

/**
 * A trait as the workflow editor names it (issue #1438): by its name, as a form names it, from the catalog -- or by its
 * id, for one the catalog does not list (a trait the client no longer supports, still named by a stored workflow).
 */
fun catalogTraitName(catalog: WorkflowCatalogView, traitId: String): String =
    catalog.traits.firstOrNull { it.traitId == traitId }?.name ?: traitId

/**
 * The save's request: the slots, how the page expects it to take effect, and whether an impact is acknowledged -- and
 * for a new workflow, who sees it from the start ([visibility], issue #1384); a change of slots sends none.
 */
fun workflowSaveRequest(
    clientId: String,
    slots: WfTemplateSlots,
    expected: String,
    acknowledge: Boolean,
    visibility: WfVisibility? = null,
): Map<String, Any?> = buildMap {
    put(CLD.client, clientId)
    put(CWF.slots, slots.toInfo())
    if (slots.workflowId == null) visibility?.let { put(CWF.visibility, it.toInfo()) }
    put(CPY.mode, expected)
    if (acknowledge) put(IMP.acknowledgeImpact, true)
}

/** What a save did: the configuration the workflow is in, its slots now, how it took effect, and a draft's impact. */
class WorkflowSaveResult(
    val configName: String,
    val slots: WfTemplateSlots,
    val mode: String,
    val draftImpact: ImpactReportView?,
    val forms: FormStatesAuto? = null,
)

fun parseWorkflowSaveResult(raw: Map<String, Any?>): WorkflowSaveResult = WorkflowSaveResult(
    configName = raw[CWF.configName].toOptStr().orEmpty(),
    slots = templateSlotsFromInfo(raw[CWF.slots].toJsonMapOrEmpty()),
    mode = raw[CPY.mode].toOptStr().orEmpty(),
    draftImpact = raw[CIT.draftImpact]?.toJsonMapOrEmpty()?.let(::parseImpactReport),
    forms = formStatesAutoOf(raw),
)

/**
 * Whether the page offers to remove [workflow] (issue #1346): one made from a template that the client stores as its
 * own -- what the slot editor may change -- the starters a new client is given among them.
 */
fun workflowRemovable(workflow: ClientWorkflowView): Boolean = workflow.notEditable == null && workflow.def.fromTemplate != null

/** The question a removal asks first, naming where it acts (issue #1049's rule): the live client, or the draft of it. */
fun workflowRemoveQuestion(def: WfDef, clientId: String, draft: Boolean): String =
    if (draft) "Remove the workflow '${workflowName(def)}' from the draft of ${sandboxParentOf(clientId) ?: clientId}?"
    else "Remove the workflow '${workflowName(def)}' of ${deleteTargetText(clientId)}?"

/** What removing a workflow does, under [workflowRemoveQuestion]. */
fun workflowRemoveConsequence(draft: Boolean): String =
    if (draft) "Its people keep it until the draft is published; the template can make it again."
    else "Its people no longer see it, at once. The template can make it again."

/** The removal's request: the workflow, how the page expects it to take effect, and whether an impact is acknowledged. */
fun workflowRemoveRequest(clientId: String, workflowId: String, expected: String, acknowledge: Boolean): Map<String, Any?> = buildMap {
    put(CLD.client, clientId)
    put(WFD.workflowId, workflowId)
    put(CPY.mode, expected)
    if (acknowledge) put(IMP.acknowledgeImpact, true)
}

/** What a removal did: the configuration the workflow was in, how it took effect, and a draft's impact. */
class WorkflowRemoveResult(
    val configName: String,
    val workflowId: String,
    val mode: String,
    val draftImpact: ImpactReportView?,
    val forms: FormStatesAuto? = null,
)

fun parseWorkflowRemoveResult(raw: Map<String, Any?>): WorkflowRemoveResult = WorkflowRemoveResult(
    configName = raw[CWF.configName].toOptStr().orEmpty(),
    workflowId = raw[WFD.workflowId].toOptStr().orEmpty(),
    mode = raw[CPY.mode].toOptStr().orEmpty(),
    draftImpact = raw[CIT.draftImpact]?.toJsonMapOrEmpty()?.let(::parseImpactReport),
    forms = formStatesAutoOf(raw),
)
