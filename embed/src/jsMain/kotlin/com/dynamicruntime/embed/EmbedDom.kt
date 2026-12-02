package com.dynamicruntime.embed

import com.dynamicruntime.common.context.UPF
import com.dynamicruntime.common.context.UserProfile
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.webapp.ApiError
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.launch
import org.w3c.dom.CustomEvent
import org.w3c.dom.CustomEventInit
import org.w3c.dom.Element
import org.w3c.dom.HTMLFormElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.asList
import org.w3c.dom.events.Event
import kotlin.coroutines.cancellation.CancellationException

/** The attributes a site's markup gives a form `embed.js` picks up (issue #1977). */
@Suppress("ConstPropertyName")
object KDRA {
    /** On a `<form>`: the workflow that creates the form, by id. A form without it is the site's own business. */
    const val form = "data-kdr-form"

    /** On the form: the client whose workflow it is; the signed-in visitor's own when absent. */
    const val client = "data-kdr-client"

    /** On the form: the task that creates the form; the workflow's first that offers a create save when absent. */
    const val task = "data-kdr-task"

    /** On the form: the save that creates the form; the task's first create save when absent. */
    const val save = "data-kdr-save"

    /** On the form: the form type the page fixes, sent as the form's type without a control of its own. */
    const val ftype = "data-kdr-ftype"

    /** On the form: report on the console what the page's markup lacks or names wrong ([FormMismatch]). */
    const val dev = "data-kdr-dev"

    /** On any element in the form: shows the problem with the field the value names, `inquiry.useCase`. */
    const val errorFor = "data-kdr-error-for"

    /** On any element in the form: shows what is wrong with the form as a whole, or with a field the page lacks. */
    const val error = "data-kdr-error"

    /** Set on the form, for the site's CSS: `submitting`, `saved`, `invalid`, `unsaved`, or `failed`. */
    const val state = "data-kdr-state"

    /** The forms `embed.js` picks up. */
    const val selector = "form[$form]"
}

/** The events a picked-up form dispatches (issue #1977); each bubbles, with its `detail` in plain JavaScript. */
@Suppress("ConstPropertyName")
object KDRE {
    /** The form was created: `detail.item` is it, its id `detail.item.gedraId`. */
    const val saved = "kdr:saved"

    /** Something the visitor entered is wrong, now shown on the page: `detail.problems`, each a `name` and a `message`. */
    const val invalid = "kdr:invalid"

    /** The workflow still needs traits the page sent nothing for: `detail.unmetTraits`. */
    const val unsaved = "kdr:unsaved"

    /** The submit failed for another reason, such as nobody being signed in: `detail.error`, as a call's rejection is. */
    const val failed = "kdr:failed"
}

/** A form's state for [KDRA.state]. */
@Suppress("EnumEntryName")
private enum class FormState { submitting, saved, invalid, unsaved, failed }

/** Where a picked-up form submits: the client, and the plan of what its workflow creates. */
private class FormTarget(val client: String, val plan: EmbedPlan)

/**
 * The DOM half of picking up a form from a site's own markup (issue #1977): reading its controls, showing problems on
 * them, and submitting it. Everything it decides is in `EmbedForm`'s pure steps; this reads the page into them and
 * writes their answers back, so it stays thin.
 *
 * **Errors are shown the browser's way**, so the site's CSS styles them: a control with a problem gets
 * `aria-invalid="true"` and the message as its custom validity, which `:invalid` matches, and the site's
 * `[data-kdr-error-for]` element for it shows the message. Editing the control clears them, and editing any control
 * clears every control's custom validity, so the browser's own check never stops a submit over a problem the visitor
 * fixed elsewhere (unticking the box that made a field required); the submit then checks the form afresh.
 */
object EmbedDom {
    /**
     * Each form target already worked out, by who is signed in and what names it, so a second submit asks the server
     * nothing new and a visitor signing in on the same page gets their own view.
     */
    private val targets = HashMap<String, FormTarget>()

    /** Picks up every form on the page with [KDRA.form] not already picked up; what `kdr.attachForms()` runs. */
    fun attachAll() {
        document.querySelectorAll(KDRA.selector).asList().forEach { (it as? HTMLFormElement)?.let(::attach) }
    }

    private fun attach(form: HTMLFormElement) {
        if (form.asDynamic().kdrAttached == true) return
        form.asDynamic().kdrAttached = true
        form.addEventListener("submit", { e ->
            e.preventDefault()
            // Marked before the launch, which runs later, so a second submit meanwhile finds the form submitting.
            if (form.getAttribute(KDRA.state) != FormState.submitting.name) {
                setState(form, FormState.submitting)
                embedScope.launch { submit(form) }
            }
        })
        val clear = { e: Event ->
            (e.target as? Element)?.getAttribute("name")?.let { clearAt(form, it) }
            for (control in namedControls(form, null)) control.setCustomValidity("")
            Unit
        }
        form.addEventListener("input", clear)
        form.addEventListener("change", clear)
    }

    /**
     * Checks [form] without submitting it, showing its problems as a submit would: what `kdr.checkForm(form)` resolves
     * with, the problems and the development report together.
     */
    suspend fun check(form: HTMLFormElement): Map<String, Any?> {
        val plan = targetOf(form).plan
        val controls = controlsOf(form)
        val data = dataOf(plan, controls)
        val problems = checkForm(plan, data).problems
        show(form, problems)
        val mismatch = mismatchOf(plan, controls.map { it.name }.filter { it.isNotEmpty() }, data)
        return mapOf(
            "valid" to problems.isEmpty(),
            "problems" to problems.map { mapOf("name" to it.name, "message" to it.message) },
            "missing" to mismatch.missing,
            "unknown" to mismatch.unknown,
        )
    }

    /** [controls] as each trait's data, a lone checkbox read as [plan]'s field under it holds (a list, or yes or no). */
    private fun dataOf(plan: EmbedPlan, controls: List<FormControl>): Map<String, Map<String, Any?>> =
        dataByTrait(valuesOf(controls) { isListField(plan, it) })

    /** Submits [form], which its submit listener has marked submitting: checks it, and creates the form when nothing is wrong. */
    private suspend fun submit(form: HTMLFormElement) {
        try {
            val target = targetOf(form)
            val check = checkForm(target.plan, dataOf(target.plan, controlsOf(form)))
            show(form, check.problems)
            if (check.problems.isNotEmpty()) {
                return invalid(form, check.problems)
            }
            val plan = target.plan
            val answer = EmbedApi.createForm(target.client, plan.workflowId, plan.taskId, plan.saveId, check.entries)
            if (answer[WSF.saved] == true) {
                setState(form, FormState.saved)
                dispatch(form, KDRE.saved, mapOf("item" to answer[WSF.item]))
            } else {
                val unmet = answer[WSF.unmetTraits].toJsonListOfStrings()
                showFormError(form, "This form could not be saved: it still needs ${unmet.joinToString(", ")}.")
                setState(form, FormState.unsaved)
                dispatch(form, KDRE.unsaved, mapOf("unmetTraits" to unmet))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // A save the server refused over particular fields is shown on them, as the page's own check is.
            val refused = refusedProblems((e as? ApiError)?.extraData?.get(EP.failures).toJsonListOfMaps())
            if (refused.isNotEmpty()) {
                show(form, refused)
                return invalid(form, refused)
            }
            show(form, emptyList())
            showFormError(form, e.message ?: "The form could not be sent.")
            setState(form, FormState.failed)
            dispatch(form, KDRE.failed, mapOf("error" to EmbedJs.errorOf(e)))
        }
    }

    private fun invalid(form: HTMLFormElement, problems: List<FormProblem>) {
        setState(form, FormState.invalid)
        dispatch(form, KDRE.invalid, mapOf("problems" to problems.map { mapOf("name" to it.name, "message" to it.message) }))
    }

    /**
     * Where [form] submits: its client (the signed-in visitor's own, when the form names none) and the plan of its
     * workflow, asked of the server once for each visitor and every form naming the same. The first time for each form
     * marked [KDRA.dev], it reports what the form's markup lacks or names wrong.
     */
    private suspend fun targetOf(form: HTMLFormElement): FormTarget {
        val workflow = attr(form, KDRA.form) ?: error("The form's ${KDRA.form} names no workflow.")
        val me = EmbedApi.me()
        val client = attr(form, KDRA.client) ?: signedInClient(me)
        val ftype = attr(form, KDRA.ftype)
        val key = listOf(me[UPF.authId].toOptStr(), client, workflow, attr(form, KDRA.task), attr(form, KDRA.save), ftype).joinToString("|")
        val target = targets[key] ?: run {
            val view = EmbedApi.formView(client, workflow) ?: error("Workflow '$workflow' is not offered to this visitor.")
            FormTarget(client, planOf(view, attr(form, KDRA.task), attr(form, KDRA.save), ftype))
                .also { targets[key] = it }
        }
        if (form.hasAttribute(KDRA.dev) && form.asDynamic().kdrReported != true) {
            form.asDynamic().kdrReported = true
            report(form, target.plan)
        }
        return target
    }

    /** The client of the visitor [me] describes, or a refusal when nobody is signed in. */
    private fun signedInClient(me: Map<String, Any?>): String {
        // Nobody signed in is the anonymous profile, which names the `public` client: not a client to save into.
        return me[UPF.client].toOptStr()?.takeIf { me[UPF.authId].toOptStr() != UserProfile.anonymousAuthId }
            ?: error("Nobody is signed in: a visitor registers or signs in before this form can be sent.")
    }

    private fun attr(form: HTMLFormElement, name: String): String? = form.getAttribute(name)?.trim()?.ifEmpty { null }

    /** The development report ([FormMismatch]) for [form], on the console, when it finds anything. */
    private fun report(form: HTMLFormElement, plan: EmbedPlan) {
        val controls = controlsOf(form)
        val mismatch = mismatchOf(plan, controls.map { it.name }.filter { it.isNotEmpty() }, dataOf(plan, controls))
        val where = "[kdr] form '${plan.workflowId}'"
        if (mismatch.isEmpty) {
            console.info("$where: its controls match the workflow.")
            return
        }
        if (mismatch.missing.isNotEmpty()) {
            console.warn("$where has no control for required field(s): ${mismatch.missing.joinToString(", ")}")
        }
        if (mismatch.unknown.isNotEmpty()) {
            console.warn("$where has control(s) the workflow does not know: ${mismatch.unknown.joinToString(", ")}")
        }
    }

    /** [form]'s controls as [FormControl]s: the enabled ones with a name and a type (not an `object`, which has none). */
    private fun controlsOf(form: HTMLFormElement): List<FormControl> {
        val elements = form.elements
        return (0 until elements.length).mapNotNull { i ->
            val el: dynamic = elements.item(i) ?: return@mapNotNull null
            val name = el.name as? String
            val kind = el.type as? String
            if (name.isNullOrEmpty() || kind == null || el.disabled == true) return@mapNotNull null
            val selected = if (el is HTMLSelectElement && (el as HTMLSelectElement).multiple) {
                (el as HTMLSelectElement).selectedOptions.asList().map { it.asDynamic().value as String }
            } else {
                emptyList()
            }
            FormControl(name, kind, el.value as? String ?: "", el.checked == true, selected)
        }
    }

    /** Every name a problem may be shown at: the controls', and the [KDRA.errorFor] elements'. */
    private fun placesOf(form: HTMLFormElement): Set<String> =
        controlsOf(form).map { it.name }.toSet() + errorSpots(form).mapNotNull { it.getAttribute(KDRA.errorFor) }

    private fun errorSpots(form: HTMLFormElement): List<Element> = elementsIn(form, "[${KDRA.errorFor}]")

    private fun formErrorSpots(form: HTMLFormElement): List<Element> = elementsIn(form, "[${KDRA.error}]")

    private fun elementsIn(form: HTMLFormElement, selector: String): List<Element> =
        form.querySelectorAll(selector).asList().filterIsInstance<Element>()

    /** [form]'s controls named [name], or every one with a name when [name] is null. */
    private fun namedControls(form: HTMLFormElement, name: String?): List<dynamic> {
        val elements = form.elements
        return (0 until elements.length).mapNotNull { i ->
            val el: dynamic = elements.item(i)
            val elName = el?.name as? String
            if (!elName.isNullOrEmpty() && (name == null || elName == name)) el else null
        }
    }

    /** Shows [problems] on [form], after clearing what it showed before; focuses the first control with one. */
    private fun show(form: HTMLFormElement, problems: List<FormProblem>) {
        clearAll(form)
        var first: dynamic = null
        for ((place, message) in problemsByPlace(problems, placesOf(form))) {
            if (place == null) {
                showFormError(form, message)
                continue
            }
            for (control in namedControls(form, place)) {
                control.setAttribute("aria-invalid", "true")
                control.setCustomValidity(message)
                if (first == null) first = control
            }
            errorSpots(form).filter { it.getAttribute(KDRA.errorFor) == place }.forEach { it.textContent = message }
        }
        first?.focus()
    }

    private fun showFormError(form: HTMLFormElement, message: String) {
        formErrorSpots(form).forEach { spot ->
            spot.textContent = listOfNotNull(spot.textContent?.ifEmpty { null }, message).joinToString(" ")
        }
    }

    private fun clearAll(form: HTMLFormElement) {
        controlsOf(form).map { it.name }.distinct().forEach { clearAt(form, it) }
        formErrorSpots(form).forEach { it.textContent = "" }
    }

    /** Clears what [form] shows for the field [name]: what editing its control does. */
    private fun clearAt(form: HTMLFormElement, name: String) {
        for (control in namedControls(form, name)) {
            if (control.getAttribute("aria-invalid") == "true") control.removeAttribute("aria-invalid")
            control.setCustomValidity("")
        }
        errorSpots(form).filter { it.getAttribute(KDRA.errorFor) == name }.forEach { it.textContent = "" }
    }

    private fun setState(form: HTMLFormElement, state: FormState) {
        form.setAttribute(KDRA.state, state.name)
        if (state == FormState.submitting) form.setAttribute("aria-busy", "true") else form.removeAttribute("aria-busy")
    }

    private fun dispatch(form: HTMLFormElement, type: String, detail: Map<String, Any?>) {
        form.dispatchEvent(CustomEvent(type, CustomEventInit(detail = EmbedJs.toPlain(detail), bubbles = true)))
    }

    /** Picks up the page's forms once it has been read: at once for a deferred script, else when the document is. */
    fun attachWhenReady() {
        if (document.asDynamic().readyState == "loading") {
            window.addEventListener("DOMContentLoaded", { attachAll() })
        } else {
            attachAll()
        }
    }
}
