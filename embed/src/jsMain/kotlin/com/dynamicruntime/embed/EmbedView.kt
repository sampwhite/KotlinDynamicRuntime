package com.dynamicruntime.embed

import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WVF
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
)

/**
 * What the embed reads of a workflow's view (`GEP.workflowView`, issue #1977): its tasks, and the field layouts whose
 * requirements a form is held to. The web app reads much more of the same answer (its `WorkflowModel`), for the pages it
 * draws. A site draws its own form, so this reads only what checking and saving one needs, by the same constants.
 */
class EmbedView(val workflowId: String, val tasks: List<EmbedTask>, val layouts: Map<String, SchLayout>)

/**
 * A `/gedra/workflow/view` answer's `results` as an [EmbedView], or null when the caller has no such workflow. A trait's
 * `schemaRef` names a type in the view's own `$defs`; one that does not is a fault of the view.
 */
fun embedViewOf(results: Map<String, Any?>): EmbedView? {
    if (results[WVF.found] != true) return null
    val types = parseSchemaTypes(results[SCH.dDefs].toJsonMapOrEmpty())
    fun traitsOf(raw: Any?): List<EmbedTrait> = raw.toJsonListOfMaps().map { tr ->
        val traitId = tr[WFD.traitId].toOptStr().orEmpty()
        val ref = tr[WVF.schemaRef].toOptStr().orEmpty()
        val type = refName(ref)?.let { types[it] } ?: error("The workflow view's trait '$traitId' names no type it carries ('$ref').")
        EmbedTrait(traitId, tr[WFD.required] == true, type)
    }
    val tasks = results[WFD.tasks].toJsonListOfMaps().map { t ->
        EmbedTask(
            id = t[WFD.id].toOptStr().orEmpty(),
            traits = traitsOf(t[WFD.traits]),
            saves = t[WFD.saves].toJsonListOfMaps().map { EmbedSave(it[WFD.id].toOptStr().orEmpty(), it[WFD.kind].toOptStr().orEmpty()) },
            byFtype = t[WVF.byFtype].toJsonListOfMaps().associate { it[FTYPE.ftypeId].toOptStr().orEmpty() to traitsOf(it[WFD.traits]) },
        )
    }
    return EmbedView(results[WFD.workflowId].toOptStr().orEmpty(), tasks, parseDeliveredLayouts(results[WVF.fieldLayouts]))
}

/**
 * What a site's form submits through (issue #1977): the workflow, the task and the save that create the form, the traits
 * that task collects ([traits], and [byFtype] for a task that collects by the form's type), the layouts they are held to,
 * and the type the page fixes ([ftype]), if any.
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
) {
    /** Every trait the task may collect: [traits], then those only some form type brings. */
    val allTraits: List<EmbedTrait> get() = (traits + byFtype.values.flatten()).distinctBy { it.traitId }

    /**
     * The traits the task collects while the form's type is the one [ftype] fixes, else the one [data] holds (its
     * `kdr:ftype` trait, a control of the page's): that type's, as the web app draws them, or [traits] when the task
     * offers no such type.
     */
    fun traitsFor(data: Map<String, Map<String, Any?>>): List<EmbedTrait> {
        if (byFtype.isEmpty()) return traits
        val chosen = ftype ?: data[GT.ftype]?.get(GT.ftypeField).toOptStr().orEmpty()
        return byFtype[chosen] ?: traits
    }

    /** The trait [traitId] of those the task may collect, for any form type, or null when it collects no such trait. */
    fun traitOf(traitId: String): EmbedTrait? = allTraits.firstOrNull { it.traitId == traitId }
}

/**
 * The plan for a form of [view]: the task named [taskId], else the first that offers a `create` save, and the save named
 * [saveId], else that task's first `create` save. With [ftype] fixed by the page, a task that collects by form type
 * collects that type's traits. Throws, with what the page should say, when nothing in the view creates a form, or when
 * the task collects by form type and offers no type [ftype].
 */
fun planOf(view: EmbedView, taskId: String?, saveId: String?, ftype: String?): EmbedPlan {
    val creates = WfSaveKind.create.name
    val task = if (taskId != null) {
        view.tasks.firstOrNull { it.id == taskId } ?: error("Workflow '${view.workflowId}' has no task '$taskId'.")
    } else {
        view.tasks.firstOrNull { t -> t.saves.any { it.kind == creates } }
            ?: error("Workflow '${view.workflowId}' has no task that creates a form.")
    }
    val save = if (saveId != null) {
        task.saves.firstOrNull { it.id == saveId } ?: error("Task '${task.id}' of workflow '${view.workflowId}' has no save '$saveId'.")
    } else {
        task.saves.firstOrNull { it.kind == creates }
            ?: error("Task '${task.id}' of workflow '${view.workflowId}' has no save that creates a form.")
    }
    if (ftype != null && task.byFtype.isNotEmpty() && ftype !in task.byFtype) {
        error("Task '${task.id}' of workflow '${view.workflowId}' offers no form type '$ftype'.")
    }
    return EmbedPlan(view.workflowId, task.id, save.id, task.traits, view.layouts, ftype, task.byFtype)
}

/** The data of the form-type trait for [ftype], which a page fixing the type sends as one of the form's traits. */
fun ftypeData(ftype: String): Map<String, Any?> = mapOf(GT.ftypeField to ftype)
