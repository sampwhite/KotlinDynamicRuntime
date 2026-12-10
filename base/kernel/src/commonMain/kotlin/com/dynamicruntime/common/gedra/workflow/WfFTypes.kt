package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.gedra.FTypeDef

/*
 * What a task that collects the traits of its form's type ([WfTask.ftypeTraits], issue #1903) collects, said once: the
 * view, the save, and the status go by [forFtype], the checks that ask without a form by [traitIdsOverFtypes], and the
 * workflow editor by [ftypeBrings].
 */

/**
 * Whether this workflow is for a form whose ftype is [ftype], null for none (issue #1905): a workflow bound to ftypes
 * ([WfDef.ftypes]) is for a form of one of them only, and any other is for every form. A form it is not for does not have
 * it at all; see [WFD.ftypes].
 */
fun WfDef.appliesTo(ftype: String?): Boolean = ftypes?.let { ftype != null && ftype in it } ?: true

/** Whether a task of this workflow collects the traits of its form's type, so what it collects depends on the form. */
val WfDef.collectsFtype: Boolean get() = tasks.any { it.ftypeTraits }

/**
 * What a form [type] brings to a task that collects its form's type's traits (issue #1903), in the type's order: each
 * trait it lists that neither the task ([own]) nor another task of the workflow ([elsewhere]) does -- and each the task
 * lists as optional that the type requires, now required.
 *
 * An explicit list takes its traits for its own task, so one another task lists is left to that task, required there or
 * not as it says.
 *
 * A trait the task only shows ([WfTraitRef.onlyWithValue], issue #2071) counts as one it lists as optional: a type that
 * requires it has the task collect it. One the type only shows changes nothing of a task that lists it, and is not brought
 * to a task of a workflow whose [entry] is creation at all, since a new form has no values.
 */
fun ftypeBrings(entry: WfEntry, own: List<WfTraitRef>, elsewhere: Set<String>, type: FTypeDef): List<WfTraitRef> {
    val listed = own.associateBy { it.traitId }
    return type.traits.filter { ref ->
        when (val mine = listed[ref.traitId]) {
            null -> ref.traitId !in elsewhere && !(entry == WfEntry.creation && ref.onlyWithValue)
            else -> ref.required && !mine.required
        }
    }
}

/** The traits the tasks of this workflow other than [task] list: those an ftype does not bring to [task]. */
private fun WfDef.listedElsewhere(task: WfTask): Set<String> =
    tasks.filter { it.id != task.id }.flatMap { t -> t.traits.map { it.traitId } }.toSet()

/**
 * This workflow as it is for a form of [type] (issue #1903), null for a form with no type or one no longer defined: the
 * task that collects the form's type's traits lists them, after its own, as though it had been written so. This
 * definition itself when nothing changes.
 *
 * What results is for drawing, saving, and judging one form. What an editor changes, and what a stamp is made of, is the
 * definition as written.
 */
fun WfDef.forFtype(type: FTypeDef?): WfDef {
    if (type == null || !collectsFtype) return this
    val resolved = tasks.map { task ->
        if (!task.ftypeTraits) return@map task
        val brought = ftypeBrings(entry, task.traits, listedElsewhere(task), type).associateBy { it.traitId }
        val own = task.traits.map { brought[it.traitId] ?: it }
        val added = brought.values.filter { task.trait(it.traitId) == null }
        task.collecting(own + added)
    }
    return withTasks(resolved)
}

/**
 * This task without the traits [left] (issue #2065): what a creation workflow's task is while a new form may not hold
 * them, by their write rules -- neither drawn, nor saved, nor required. This task itself when it lists none of them.
 */
fun WfTask.withoutTraits(left: Set<String>): WfTask =
    if (traits.none { it.traitId in left }) this else collecting(traits.filter { it.traitId !in left })

/** This workflow with each task [withoutTraits]; this definition itself when nothing changes. */
fun WfDef.withoutTraits(left: Set<String>): WfDef =
    if (tasks.none { t -> t.traits.any { it.traitId in left } }) this else withTasks(tasks.map { it.withoutTraits(left) })

/**
 * This task as a form holding [entries] shows it (issue #2071): without the traits it shows only once they have a value
 * ([WfTraitRef.onlyWithValue]) and the form has none for -- a field the server fills in itself ([filledByServer]) is not
 * one ([WfEngine.traitsWithValue]). This task itself when it leaves none out. For drawing only: its save and its status
 * leave every such trait out, value or not ([WfTask.savedTraitIds]).
 */
fun WfTask.shownFor(
    entries: List<Map<String, Any?>>,
    filledByServer: (traitId: String) -> Set<String> = { emptySet() },
): WfTask {
    if (traits.none { it.onlyWithValue }) return this
    val held = WfEngine.traitsWithValue(entries, filledByServer)
    return withoutTraits(traits.filter { it.onlyWithValue && it.traitId !in held }.map { it.traitId }.toSet())
}

/**
 * The traits [task] of this workflow may collect from some form, over every type of [types] (issue #1903): its own, then
 * what each type brings to it. What is asked without a form: a check that they exist, a function's, where a type is used.
 * With [savedOnly], only those it may save on some form, and none it only shows ([WfTraitRef.onlyWithValue], issue #2071).
 */
fun WfDef.traitIdsOverFtypes(task: WfTask, types: Collection<FTypeDef>, savedOnly: Boolean = false): List<String> {
    val own = if (savedOnly) task.savedTraitIds else task.traits.map { it.traitId }
    if (!task.ftypeTraits) return own
    val elsewhere = listedElsewhere(task)
    val brought = types.flatMap { type -> ftypeBrings(entry, task.traits, elsewhere, type).filterNot { savedOnly && it.onlyWithValue } }
    return (own + brought.map { it.traitId }).distinct()
}

/** [traitIdsOverFtypes] of every task of this workflow, in task order. */
fun WfDef.traitIdsOverFtypes(types: Collection<FTypeDef>): List<String> = tasks.flatMap { traitIdsOverFtypes(it, types) }.distinct()
