package com.dynamicruntime.embed

import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.schema.fieldChoices
import com.dynamicruntime.common.schema.followedBy
import com.dynamicruntime.common.schema.siblingValues

/*
 * The server's choices on a site's own controls (issue #2198): which choices each control that asks for its field's is to
 * offer, from the workflow's view, which has them resolved for this visitor and this form, and by the kernel's rules the
 * web app draws a form's choices by ([fieldChoices]). Pure, as `EmbedForm` is; `EmbedDom` writes them on the page.
 */

/** Control kinds that show no list of choices: a group's boxes are each the page's to write, as their labels are. */
private val listless = notRead + setOf("checkbox", "radio", "hidden", "password", "textarea")

/** What a control that asks is to show: the choices it offers ([options]), and those of them it has [selected]. */
class DrawnChoices(val options: List<SchOption>, val selected: List<String>)

/**
 * What each of a page's [controls] that asks for its field's choices is to show, by its place in the list. Left out is one
 * that cannot show a list, or whose field has no choices ([undrawnNames]); the page's own markup stands there.
 *
 * **Choices that follow another field** (`g-optionsBy`) are those for what that field's control holds now, a row's own for
 * a row; for a field the page has no control for, what is [EmbedPlan.stored] for it, which the save keeps.
 *
 * **A choice already made is kept**, as the web app keeps it, though its field no longer offers it: a select then has it as
 * an option of its own, named by its value alone. What a control holds before it is first drawn is the page's writing, not
 * a choice, unless the visitor changed it ([FormControl.answered]), so that stays only if the field offers it, and not when
 * the browser alone put it there ([FormControl.byDefault]).
 *
 * [filling] are the stored values the controls are about to be filled with, by name, so that each is among the choices.
 */
fun drawnChoices(plan: EmbedPlan, controls: List<FormControl>, filling: Map<String, Any?> = emptyMap()): Map<Int, DrawnChoices> {
    var held = controls.map { if (it.name in filling) filledControl(it, filling[it.name]) else it }
    // What a control holds is an answer too when it is about to be filled with what is stored.
    val answered = held.mapIndexed { i, control -> control.answered || control !== controls[i] }
    while (true) {
        val drawn = drawnFor(plan, held, answered)
        // A select that is to lose what the page wrote in it no longer decides the choices of a field that follows it.
        val next = held.mapIndexed { i, control ->
            val selected = drawn[i]?.selected
            when {
                selected == null || !isSelect(control) || selected == heldBy(control) -> control
                control.kind == "select-multiple" -> filledControl(control, selected)
                else -> filledControl(control, selected.firstOrNull())
            }
        }
        // Each round only takes values away, so this ends.
        if (next.indices.all { next[it] === held[it] }) return drawn
        held = next
    }
}

/** [drawnChoices] while the controls hold what [controls] say, [answered] being which of them hold an answer. */
private fun drawnFor(plan: EmbedPlan, controls: List<FormControl>, answered: List<Boolean>): Map<Int, DrawnChoices> {
    val source = ChoiceSource(plan, controls)
    val out = LinkedHashMap<Int, DrawnChoices>()
    for ((i, control) in controls.withIndex()) {
        if (!control.asks || control.kind in listless) continue
        val held = heldBy(control)
        // A box shows whatever it holds; only a select needs an option for it.
        val offered = source.choicesOf(control.name, held.singleOrNull().takeIf { isSelect(control) && answered[i] }) ?: continue
        val values = offered.mapTo(HashSet()) { it.value }
        out[i] = when {
            !isSelect(control) -> DrawnChoices(offered, emptyList())
            answered[i] -> DrawnChoices(offered + held.filter { it !in values }.map { SchOption(it, it) }, held)
            control.byDefault -> DrawnChoices(offered, emptyList())
            else -> DrawnChoices(offered, held.filter { it in values })
        }
    }
    return out
}

private fun isSelect(control: FormControl): Boolean = control.kind == "select-one" || control.kind == "select-multiple"

/** What [control], a select or a box, holds: nothing for a blank one. */
private fun heldBy(control: FormControl): List<String> =
    (if (control.kind == "select-multiple") control.selected else listOf(control.value)).filter { it.isNotEmpty() }

/** The names of the [controls] that ask for choices they are not given: they show no list, or their field has no choices. */
fun undrawnNames(plan: EmbedPlan, controls: List<FormControl>): List<String> {
    val drawn = drawnChoices(plan, controls)
    return controls.filterIndexed { i, control -> control.asks && i !in drawn }.map { it.name }.distinct()
}

/** Where a page's fields find their choices: [plan]'s types, and what the page's [controls] hold. */
private class ChoiceSource(private val plan: EmbedPlan, controls: List<FormControl>) {
    private val names = PageNames.of(controls)

    /** What the controls hold, by name: a disabled one too, since the visitor sees what it shows. */
    private val values = controls.partition { it.disabled }.let { (off, on) -> valuesOf(off) + valuesOf(on) }
    private val stored by lazy { controlValuesOf(plan.stored) }
    // Its lists closed up, since a page may number a row as high as it likes.
    private val traits by lazy { plan.traitsFor(RowIndexes.of(values).dataOf(values)).associateBy { it.traitId } }

    /** The choices of the field the control [name] is for, which holds [held]; null when it has none. */
    fun choicesOf(name: String, held: String?): List<SchOption>? {
        val (traitId, path) = splitName(name) ?: return null
        val trait = traits[traitId] ?: plan.traitOf(traitId) ?: return null
        // An element of a list, `topics[1]`, is given the list's choices.
        val segments = pathSegments(path)!!.dropLastWhile { it is Int }
        val parent = segments.dropLast(1)
        val holder = typeAt(trait.type, parent)?.takeIf { it.variants == null } ?: return null
        val field = segments.last() as String
        val type = holder.properties[field]?.valueType ?: return null
        val siblings = followedBy(type)?.let { by -> siblingValues(holder, mapOf(by to valueAt(traitId, parent, by))) }
        val entry = holder.name?.let { plan.layouts[it] }?.fieldFor(field)
        return fieldChoices(type, entry, siblings.orEmpty(), held) ?: type.options ?: type.itemType?.options
    }

    /** What the field [field] of the object at [parent] holds: a row is the page's whole, so nothing stored stands in there. */
    private fun valueAt(traitId: String, parent: List<Any>, field: String): Any? {
        val name = nameOf(traitId, pathOf(parent + field))
        return if (name in names || parent.any { it is Int }) values[name] else stored[name]
    }
}
