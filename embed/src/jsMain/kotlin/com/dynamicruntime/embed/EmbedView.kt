package com.dynamicruntime.embed

import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GSRC
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SchLayout
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseDeliveredLayouts
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.schema.refName
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/** One trait a task collects: its id, whether the task needs it, and its data type from the view's own `$defs`. */
class EmbedTrait(val traitId: String, val required: Boolean, val type: SchType)

/** One save a task offers: its id and its kind (`create`, `edit`). */
class EmbedSave(val id: String, val kind: String)

/** One task of a workflow, as a page that draws its own fields needs it: what it collects, and how it saves. */
class EmbedTask(
    val id: String,
    val traits: List<EmbedTrait>,
    val saves: List<EmbedSave>,
    /** Where the task collects its form type's traits: what it collects for each type, by id (`""` for none). */
    val byFtype: Map<String, List<EmbedTrait>> = emptyMap(),
    /**
     * The form's current data for the task's traits, by trait id, when the view was asked against a form (issue #2029):
     * what the page's controls are filled from. Empty for a view with no form.
     */
    val entries: Map<String, Map<String, Any?>> = emptyMap(),
    /** Those of [entries] the form has stored (issue #2140): not a default the view only suggests for a trait it has none of. */
    val stored: Map<String, Map<String, Any?>> = emptyMap(),
)

/**
 * What the embed reads of a workflow's view (`GEP.workflowView`, issue #1977): its tasks, and the field layouts whose
 * requirements a form is held to. The web app reads much more of the same answer (its `WorkflowModel`), for the pages it
 * draws. A site draws its own form, so this reads only what checking and saving one needs, by the same constants.
 *
 * Asked against a form (issue #2029), it also says how the workflow is entered ([entry]) and, for a `normal` workflow,
 * whether the form is in it yet ([engaged]); each task then has the form's current data.
 */
class EmbedView(
    val workflowId: String,
    val tasks: List<EmbedTask>,
    val layouts: Map<String, SchLayout>,
    /** How the workflow is entered: `creation`, `coreDetails`, or `normal` (`WfEntry`). */
    val entry: String = "",
    /** For a `normal` workflow asked against a form: whether the form is engaged with it. Null otherwise. */
    val engaged: Boolean? = null,
)

/**
 * A `/gedra/workflow/view` answer's `results` as an [EmbedView], or null when the caller has no such workflow. A trait's
 * `schemaRef` names a type in the view's own `$defs`; one that does not is a fault of the view.
 */
fun embedViewOf(results: Map<String, Any?>): EmbedView? {
    if (results[WVF.found] != true) return null
    val types = parseSchemaTypes(results[SCH.dDefs].toJsonMapOrEmpty())
    // Not a trait the task only shows (issue #2071), which its save refuses; its data still comes with the task's entries.
    fun traitsOf(raw: Any?): List<EmbedTrait> = raw.toJsonListOfMaps().filter { it[WFD.onlyWithValue] != true }.map { tr ->
        val traitId = tr[WFD.traitId].toOptStr().orEmpty()
        val ref = tr[WVF.schemaRef].toOptStr().orEmpty()
        val type = refName(ref)?.let { types[it] } ?: error("The workflow view's trait '$traitId' names no type it carries ('$ref').")
        EmbedTrait(traitId, tr[WFD.required] == true, type)
    }
    fun dataOf(entries: List<Map<String, Any?>>) =
        entries.associate { it[GE.traitId].toOptStr().orEmpty() to it[GE.data].toJsonMapOrEmpty() }
    val tasks = results[WFD.tasks].toJsonListOfMaps().map { t ->
        val entries = t[WVF.entries].toJsonListOfMaps()
        EmbedTask(
            id = t[WFD.id].toOptStr().orEmpty(),
            traits = traitsOf(t[WFD.traits]),
            saves = t[WFD.saves].toJsonListOfMaps().map { EmbedSave(it[WFD.id].toOptStr().orEmpty(), it[WFD.kind].toOptStr().orEmpty()) },
            byFtype = t[WVF.byFtype].toJsonListOfMaps().associate { it[FTYPE.ftypeId].toOptStr().orEmpty() to traitsOf(it[WFD.traits]) },
            entries = dataOf(entries),
            stored = dataOf(entries.filter { it[GE.source] != GSRC.prefill }),
        )
    }
    return EmbedView(
        results[WFD.workflowId].toOptStr().orEmpty(), tasks, parseDeliveredLayouts(results[WVF.fieldLayouts]),
        entry = results[WFD.entry].toOptStr().orEmpty(),
        engaged = results[WVF.engaged] as? Boolean,
    )
}

/**
 * What a site's form submits through (issue #1977): the workflow, the task and the save that create the form, the traits
 * that task collects ([traits], and [byFtype] for a task that collects by the form's type), the layouts they are held to,
 * and the type the page fixes ([ftype]), if any. For a form that edits one that exists (issue #2029), that form's id
 * ([gedraId]), its current data ([current], and [stored]), and whether it must be engaged with the workflow before the save
 * ([engage]).
 */
class EmbedPlan(
    val workflowId: String,
    val taskId: String,
    val saveId: String,
    val traits: List<EmbedTrait>,
    val layouts: Map<String, SchLayout>,
    val ftype: String?,
    /** What the task collects for each form type, by id (`""` for none), as [EmbedTask.byFtype]; empty when it does not vary. */
    val byFtype: Map<String, List<EmbedTrait>> = emptyMap(),
    /** The form the save edits, or null for a save that creates one. */
    val gedraId: String? = null,
    /** The form's current data for the task's traits, by trait id ([EmbedTask.entries]); empty for a create. */
    val current: Map<String, Map<String, Any?>> = emptyMap(),
    /** What the form has stored for them ([EmbedTask.stored]), which an edit keeps of the fields the page has no control for. */
    val stored: Map<String, Map<String, Any?>> = emptyMap(),
    /**
     * Whether the form is still to be engaged with the workflow before it saves: a `normal` workflow it is not in yet.
     * Cleared once it is, so a form is engaged once however often it is saved.
     */
    var engage: Boolean = false,
) {
    /** Every trait the task may collect: [traits], then those only some form type brings. */
    val allTraits: List<EmbedTrait> get() = (traits + byFtype.values.flatten()).distinctBy { it.traitId }

    /**
     * The traits the task collects while the form's type is the one [ftype] fixes, else the one [data] holds (its
     * `kdr:ftype` trait, a control of the page's), else the one the form it edits has: that type's, as the web app draws
     * them, or [traits] when the task offers no such type.
     */
    fun traitsFor(data: Map<String, Map<String, Any?>>): List<EmbedTrait> {
        if (byFtype.isEmpty()) return traits
        val chosen = ftype ?: (data[GT.ftype] ?: stored[GT.ftype])?.get(GT.ftypeField).toOptStr().orEmpty()
        return byFtype[chosen] ?: traits
    }

    /** The trait [traitId] of those the task may collect, for any form type, or null when it collects no such trait. */
    fun traitOf(traitId: String): EmbedTrait? = allTraits.firstOrNull { it.traitId == traitId }
}

/**
 * The plan for a form of [view]: the task named [taskId], else the first that offers a `create` save, and the save named
 * [saveId], else that task's first `create` save. With [gedraId], the form the page edits (issue #2029), it is an `edit`
 * save instead, sent with that id, and a `normal` workflow the form is not in yet is engaged first. With [ftype] fixed by
 * the page, a task that collects by form type collects that type's traits. Throws, with what the page should say, when
 * nothing in the view saves the form that way, or when the task collects by form type and offers no type [ftype].
 */
fun planOf(view: EmbedView, taskId: String?, saveId: String?, ftype: String?, gedraId: String? = null): EmbedPlan {
    val kind = if (gedraId == null) WfSaveKind.create.name else WfSaveKind.edit.name
    val does = if (gedraId == null) "creates a form" else "edits a form"
    val task = if (taskId != null) {
        view.tasks.firstOrNull { it.id == taskId } ?: error("Workflow '${view.workflowId}' has no task '$taskId'.")
    } else {
        view.tasks.firstOrNull { t -> t.saves.any { it.kind == kind } }
            ?: error("Workflow '${view.workflowId}' has no task that $does.")
    }
    val save = if (saveId != null) {
        task.saves.firstOrNull { it.id == saveId } ?: error("Task '${task.id}' of workflow '${view.workflowId}' has no save '$saveId'.")
    } else {
        task.saves.firstOrNull { it.kind == kind }
            ?: error("Task '${task.id}' of workflow '${view.workflowId}' has no save that $does.")
    }
    if (ftype != null && task.byFtype.isNotEmpty() && ftype !in task.byFtype) {
        error("Task '${task.id}' of workflow '${view.workflowId}' offers no form type '$ftype'.")
    }
    return EmbedPlan(
        view.workflowId, task.id, save.id, task.traits, view.layouts, ftype, task.byFtype,
        gedraId = gedraId,
        current = if (gedraId == null) emptyMap() else task.entries,
        stored = if (gedraId == null) emptyMap() else task.stored,
        engage = gedraId != null && view.entry == WfEntry.normal.name && view.engaged != true,
    )
}

/** The data of the form-type trait for [ftype], which a page fixing the type sends as one of the form's traits. */
fun ftypeData(ftype: String): Map<String, Any?> = mapOf(GT.ftypeField to ftype)
