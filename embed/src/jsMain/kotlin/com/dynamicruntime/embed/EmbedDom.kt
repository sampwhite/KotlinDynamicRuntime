package com.dynamicruntime.embed

import com.dynamicruntime.common.context.UPF
import com.dynamicruntime.common.context.UserProfile
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.util.toOptStr
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.launch
import org.w3c.dom.CustomEvent
import org.w3c.dom.CustomEventInit
import org.w3c.dom.Element
import org.w3c.dom.HTMLFormElement
import org.w3c.dom.HTMLOptionElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.MutationObserver
import org.w3c.dom.MutationObserverInit
import org.w3c.dom.MutationRecord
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

    /**
     * On the form (issue #2029): the id of a form that exists, which this one edits through the task's `edit` save, its
     * controls filled from the form's data. Set by the page, from its address, before `kdr.loadForm(form)`.
     */
    const val id = "data-kdr-id"

    /** On the form: report on the console what the page's markup lacks or names wrong ([FormMismatch]). */
    const val dev = "data-kdr-dev"

    /**
     * On a select, or a text or number box, in the form (issue #2198): draws the choices the server gives for its field, as
     * the select's options or the box's suggestions, and draws them again as the field they follow changes.
     */
    const val choices = "data-kdr-choices"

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
    /** The form was saved: `detail.item` is the form created, or for an edit names the form saved, its id `detail.item.gedraId`. */
    const val saved = "kdr:saved"

    /**
     * A form that edits one that exists has its data (issue #2029), and its controls are filled from it once every
     * listener has run: `detail.data` is each trait's data, by id, so a page adds the rows its lists need first.
     */
    const val loaded = "kdr:loaded"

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

/**
 * Where a picked-up form submits: the client, and the plan of what its workflow saves; [key] is its place in the cache.
 * [source] is whose data a form that edits one is filled with: the visitor, and the form and task the data is of.
 */
private class FormTarget(val client: String, val plan: EmbedPlan, val key: String, val source: String)

/** The calls a page's form makes: the server's. */
private object ServerCalls : FormCalls {
    override suspend fun engage(client: String, workflowId: String, gedraId: String) = EmbedApi.engage(client, workflowId, gedraId)

    override suspend fun save(client: String, plan: EmbedPlan, check: FormCheck): Map<String, Any?> =
        EmbedApi.saveForm(client, plan.workflowId, plan.taskId, plan.saveId, plan.gedraId, check.entries, check.fields)
}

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
     * nothing new and a visitor signing in on the same page gets their own view. One for a form that edits another has that
     * form's data in it, so it is asked for afresh on each load, and after any save of an edit (issue #2140).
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
            (e.target as? Element)?.getAttribute("name")?.let { name ->
                clearAt(form, name)
                // Answered now, so what the control could not show is no longer its field's value.
                for (control in namedControls(form, name)) control.kdrUnshown = null
                e.target.asDynamic().kdrAnswered = true
            }
            for (control in namedControls(form, null)) control.setCustomValidity("")
            redraw(form)
        }
        form.addEventListener("input", clear)
        form.addEventListener("change", clear)
        // A reset empties the controls once its listeners have run.
        form.addEventListener("reset", { window.setTimeout({ afterReset(form) }, 0) })
        // A row the page adds later has its choices as it appears, and so has a control it puts back.
        MutationObserver { changes, _ -> if (changes.any(::addsAsking)) drawAdded(form) }
            .observe(form, MutationObserverInit(childList = true, subtree = true))
        // A form whose markup names the form it edits is filled at once; one whose page names it later, on kdr.loadForm.
        if (attr(form, KDRA.id) != null) {
            embedScope.launch {
                try {
                    load(form)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    failed(form, e, "The form could not be loaded.")
                }
            }
        } else if (askingControls(form).isNotEmpty()) {
            drawSoon(form)
        }
    }

    /** Draws the choices of the page's forms for the visitor who has just signed in; what the embed's own sign-in calls do. */
    fun drawForVisitor() {
        document.querySelectorAll(KDRA.selector).asList().filterIsInstance<HTMLFormElement>()
            // A form that edits one is filled by its page's own loadForm, which draws them.
            .filter { it.asDynamic().kdrAttached == true && attr(it, KDRA.id) == null && askingControls(it).isNotEmpty() }
            .forEach(::drawSoon)
    }

    /**
     * Asks the server for the choices of [form]'s fields afresh, and draws them (issue #2198): what `kdr.loadChoices(form)`
     * does, for a page that changes what the server would offer, or that waits for them to set a control itself.
     */
    suspend fun loadChoices(form: HTMLFormElement) {
        draw(form, targetOf(form, fresh = true).plan)
    }

    /**
     * Draws [form]'s choices when the server has given them, while nobody waits. Nobody being signed in yet is no failure:
     * they are drawn once somebody is. Any other is the next submit's to say, so here only a form marked [KDRA.dev] does.
     */
    private fun drawSoon(form: HTMLFormElement) {
        val id = attr(form, KDRA.id)
        form.asDynamic().kdrDrawing = drawingOf(form) + 1
        embedScope.launch {
            try {
                val me = EmbedApi.me()
                if (isAnonymous(me)) return@launch
                val plan = targetOf(form, who = me, reports = false).plan
                // The page may have named the form to edit meanwhile, whose loading draws its own.
                if (attr(form, KDRA.id) == id) draw(form, plan)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (form.hasAttribute(KDRA.dev)) console.warn("[kdr] form '${attr(form, KDRA.form)}' has no choices drawn: ${e.message}")
            } finally {
                form.asDynamic().kdrDrawing = drawingOf(form) - 1
            }
        }
    }

    /** How many [drawSoon]s of [form] are under way. */
    private fun drawingOf(form: HTMLFormElement): Int = form.asDynamic().kdrDrawing.unsafeCast<Int?>() ?: 0

    /**
     * Draws the choices of the controls the page has just added to [form]; those of a form still to be filled come with that,
     * and those of one being drawn with the draw under way, which draws every control there is by then.
     */
    private fun drawAdded(form: HTMLFormElement) {
        if (planDrawn(form) != null) redraw(form) else if (attr(form, KDRA.id) == null && drawingOf(form) == 0) drawSoon(form)
    }

    /** Whether [change] put a control that asks for choices on the page, by itself or within what was added. */
    private fun addsAsking(change: MutationRecord): Boolean = change.addedNodes.asList().any {
        it is Element && (it.hasAttribute(KDRA.choices) || it.querySelector("[${KDRA.choices}]") != null)
    }

    /**
     * Has nothing chosen in [form]'s drawn selects, just reset, and draws the choices again. A browser's own reset picks the
     * first option of a select that has no blank one, which would be an answer nobody gave.
     */
    private fun afterReset(form: HTMLFormElement) {
        for (el in askingControls(form)) {
            el.kdrAnswered = null
            if (el.kdrDrawn == true && el is HTMLSelectElement && !(el as HTMLSelectElement).multiple) el.value = ""
        }
        redraw(form)
    }

    /** The plan [form]'s choices were last drawn from, or null when they have not been. */
    private fun planDrawn(form: HTMLFormElement): EmbedPlan? = form.asDynamic().kdrPlan.unsafeCast<EmbedPlan?>()

    /** Draws [form]'s choices for what its controls hold now, if they have been drawn. */
    private fun redraw(form: HTMLFormElement) {
        planDrawn(form)?.let { draw(form, it) }
    }

    /**
     * Draws on [form] the choices of each control that asks for them ([drawnChoices]), as [plan] has them, before its controls
     * are filled with [filling]. A control whose choices are as they were is left alone.
     */
    private fun draw(form: HTMLFormElement, plan: EmbedPlan, filling: Map<String, Any?> = emptyMap()) {
        form.asDynamic().kdrPlan = plan
        val asking = askingControls(form)
        if (asking.isEmpty()) return
        // `Pair` rather than `to`, which on a dynamic element would be a call of its own `to`.
        val pairs = namedControls(form, null).mapNotNull { el -> controlOf(el)?.let { Pair(el, it) } }
        val drawn = drawnChoices(plan, pairs.map { it.second }, filling)
        for ((i, choices) in drawn) {
            val el = pairs[i].first
            val options = choices.options
            if (el.kdrDrawn != true || el.kdrOptions.unsafeCast<List<SchOption>>() != options) {
                if (el is HTMLSelectElement) drawOptions(el, choices) else drawSuggestions(form, el, options)
            }
            el.kdrDrawn = true
            el.kdrOptions = options
        }
        // The suggestions of a box the page has removed go with it, and are drawn again if it is put back.
        for (list in elementsIn(form, "datalist")) {
            val box = list.asDynamic().kdrBox
            if (box != null && box.form != form) {
                list.remove()
                box.kdrList = null
                box.kdrDrawn = false
            }
        }
    }

    /** Puts [choices] in [select], after the blank option the page wrote first, if it did. */
    private fun drawOptions(select: HTMLSelectElement, choices: DrawnChoices) {
        val blank = (select.options.item(0) as? HTMLOptionElement)?.takeIf { it.value.isEmpty() }
        select.textContent = ""
        blank?.let(select::appendChild)
        for (choice in choices.options) select.appendChild(optionOf(choice))
        if (select.multiple) {
            select.options.asList().forEach { (it as HTMLOptionElement).selected = it.value in choices.selected }
        } else {
            // With nothing chosen and no blank option, nothing is selected: a first choice would be an answer nobody gave.
            select.value = choices.selected.firstOrNull().orEmpty()
        }
    }

    /** Gives the text box [box] of [form] [choices] as its suggestions: a `datalist` of its own, at the form's end. */
    private fun drawSuggestions(form: HTMLFormElement, box: dynamic, choices: List<SchOption>) {
        val list = box.kdrList.unsafeCast<Element?>() ?: document.createElement("datalist").also {
            it.id = "kdrChoices${++lists}"
            it.asDynamic().kdrBox = box
            box.kdrList = it
            form.appendChild(it)
            box.setAttribute("list", it.id)
        }
        list.textContent = ""
        for (choice in choices) list.appendChild(optionOf(choice))
    }

    /** How many `datalist`s have been made, which numbers the next. */
    private var lists = 0

    private fun optionOf(choice: SchOption): Element = document.createElement("option").also {
        it.setAttribute("value", choice.value)
        it.textContent = choice.label
    }

    /** [form]'s controls that ask for their fields' choices. */
    private fun askingControls(form: HTMLFormElement): List<dynamic> = namedControls(form, null).filter { asks(it) }

    private fun asks(el: dynamic): Boolean = (el as Element).hasAttribute(KDRA.choices)

    /**
     * Fills [form], which names the form it edits ([KDRA.id]), from that form's data (issue #2029): dispatches
     * [KDRE.loaded], then sets each control the data has a value for. Resolves with the data, each trait's by id: what
     * `kdr.loadForm(form)` does.
     */
    suspend fun load(form: HTMLFormElement): Map<String, Any?> {
        attr(form, KDRA.id) ?: error("The form names no form to edit: give it ${KDRA.id}.")
        val target = targetOf(form, fresh = true)
        val data = target.plan.current
        dispatch(form, KDRE.loaded, mapOf("data" to data))
        val values = controlValuesOf(data)
        // Drawn first, so a stored choice has its option to be shown by.
        draw(form, target.plan, values)
        fill(form, values)
        markUnshown(form, target.plan)
        // What the page has now is what it speaks for, though a row of it be removed before it is sent (issue #2140).
        form.asDynamic().kdrNames = PageNames.of(enabledOf(form))
        form.asDynamic().kdrFilled = target.source
        return data
    }

    /** Whether [form] was filled from the form [target] edits, for this visitor. */
    private fun isFilled(form: HTMLFormElement, target: FormTarget): Boolean = form.asDynamic().kdrFilled == target.source

    /** Marks each of [form]'s controls, just filled, whose field has a stored value it could not show ([unshownOf]). */
    private fun markUnshown(form: HTMLFormElement, plan: EmbedPlan) {
        for (control in namedControls(form, null)) control.kdrUnshown = null
        val unshown = unshownOf(controlsOf(form), controlValuesOf(plan.stored)) { isListField(plan, it) }
        for ((name, value) in unshown) {
            for (control in namedControls(form, name)) control.kdrUnshown = value
        }
        if (unshown.isNotEmpty() && form.hasAttribute(KDRA.dev)) {
            val names = unshown.keys.joinToString(", ")
            console.warn("[kdr] form '${plan.workflowId}' has control(s) that cannot show the stored value: $names")
        }
    }

    /** Sets each of [form]'s controls that [values] (by control name) has a value for, as [filledControl] says. */
    private fun fill(form: HTMLFormElement, values: Map<String, Any?>) {
        val elements = form.elements
        for (i in 0 until elements.length) {
            val el: dynamic = elements.item(i) ?: continue
            val control = controlOf(el) ?: continue
            if (!values.containsKey(control.name)) continue
            val filled = filledControl(control, values[control.name])
            if (control.kind == "checkbox" || control.kind == "radio") {
                el.checked = filled.checked
            } else if (control.kind == "select-multiple") {
                (el as HTMLSelectElement).options.asList().forEach {
                    (it as HTMLOptionElement).selected = it.value in filled.selected
                }
            } else if (filled.value != control.value) {
                el.value = filled.value
            }
        }
    }

    /**
     * Checks [form] without submitting it, showing its problems as a submit would: what `kdr.checkForm(form)` resolves
     * with, the problems and the development report together.
     */
    suspend fun check(form: HTMLFormElement): Map<String, Any?> {
        val target = targetOf(form)
        // Checked before it was filled, a form that edits one would be judged on controls that are blank for want of that.
        if (target.plan.gedraId != null && !isFilled(form, target)) load(form)
        val plan = targetOf(form).plan
        draw(form, plan)
        val page = read(form, plan)
        val problems = checkPage(plan, page.values, page.names).problems
        show(form, problems)
        val mismatch = mismatchOf(plan, enabledOf(form).map { it.name }, RowIndexes.of(page.values).dataOf(page.values))
        return mapOf(
            "valid" to problems.isEmpty(),
            "problems" to problems.map { mapOf("name" to it.name, "message" to it.message) },
            "missing" to mismatch.missing,
            "unknown" to mismatch.unknown,
            "unshown" to unshownNames(controlsOf(form)) { isListField(plan, it) },
            "undrawn" to undrawnNames(plan, controlsOf(form)),
        )
    }

    /**
     * Reads [form]'s controls for [plan] ([readPage]), with the names it had when it was loaded or last read. Those it has now
     * are remembered on the form, for the next time.
     */
    private fun read(form: HTMLFormElement, plan: EmbedPlan): PageRead {
        val before = form.asDynamic().kdrNames.unsafeCast<Set<String>?>().orEmpty()
        return readPage(plan, controlsOf(form), before).also { form.asDynamic().kdrNames = it.names.all }
    }

    /**
     * Submits [form], which its submit listener has marked submitting: checks it, and saves it when nothing is wrong
     * ([sendForm]), engaging a form it edits with its workflow first when it is not in it yet.
     */
    private suspend fun submit(form: HTMLFormElement) {
        try {
            val target = targetOf(form)
            draw(form, target.plan)
            val page = read(form, target.plan)
            when (val sent = sendForm(ServerCalls, target.client, target.plan, page.values, page.names, isFilled(form, target))) {
                is FormSent.Invalid -> {
                    show(form, sent.problems)
                    invalid(form, sent.problems)
                }
                is FormSent.Saved -> {
                    show(form, emptyList())
                    // A form edited has new data, for any other form on the page that edits it too.
                    if (target.plan.gedraId != null) targets.entries.removeAll { it.value.plan.gedraId != null }
                    setState(form, FormState.saved)
                    dispatch(form, KDRE.saved, mapOf("item" to sent.item))
                    // Choices may be read from the form as stored, which has changed.
                    if (target.plan.gedraId != null && askingControls(form).isNotEmpty()) drawSoon(form)
                }
                is FormSent.Unfilled -> {
                    load(form)
                    show(form, emptyList())
                    failed(form, IllegalStateException(notFilled), notFilled)
                }
                is FormSent.Unsaved -> {
                    show(form, emptyList())
                    showFormError(form, "This form could not be saved: it still needs ${sent.unmetTraits.joinToString(", ")}.")
                    setState(form, FormState.unsaved)
                    dispatch(form, KDRE.unsaved, mapOf("unmetTraits" to sent.unmetTraits))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            show(form, emptyList())
            failed(form, e, "The form could not be sent.")
        }
    }

    /** What a submit of an edit says when the form was not filled first; it is by the time this is read. */
    private const val notFilled =
        "This form did not have its saved answers yet, so nothing was sent. It has them now: check them, and save again."

    /** Says on [form] that [e] stopped it, in [fallback]'s words when it has none, and dispatches [KDRE.failed]. */
    private fun failed(form: HTMLFormElement, e: Throwable, fallback: String) {
        showFormError(form, e.message ?: fallback)
        setState(form, FormState.failed)
        dispatch(form, KDRE.failed, mapOf("error" to EmbedJs.errorOf(e)))
    }

    private fun invalid(form: HTMLFormElement, problems: List<FormProblem>) {
        setState(form, FormState.invalid)
        dispatch(form, KDRE.invalid, mapOf("problems" to problems.map { mapOf("name" to it.name, "message" to it.message) }))
    }

    /**
     * Where [form] submits: its client (the signed-in visitor's own, when the form names none) and the plan of its
     * workflow, asked of the server once for each visitor and every form naming the same, and, for a form that edits
     * one ([KDRA.id]), until it is saved. The first time for each form marked [KDRA.dev], it reports what the form's
     * markup lacks or names wrong, unless [reports] is false. A [fresh] one is asked for whatever was asked before. [who] is
     * the visitor, as [EmbedApi.me] says, when the caller has asked already.
     */
    private suspend fun targetOf(
        form: HTMLFormElement, fresh: Boolean = false, who: Map<String, Any?>? = null, reports: Boolean = true,
    ): FormTarget {
        val workflow = attr(form, KDRA.form) ?: error("The form's ${KDRA.form} names no workflow.")
        val me = who ?: EmbedApi.me()
        val client = attr(form, KDRA.client) ?: signedInClient(me)
        val ftype = attr(form, KDRA.ftype)
        val id = attr(form, KDRA.id)
        val source = listOf(me[UPF.authId].toOptStr(), client, workflow, attr(form, KDRA.task), attr(form, KDRA.save), id).joinToString("|")
        val key = "$source|$ftype"
        val target = targets[key].takeIf { !fresh } ?: run {
            val view = EmbedApi.formView(client, workflow, id) ?: error("Workflow '$workflow' is not offered to this visitor.")
            FormTarget(client, planOf(view, attr(form, KDRA.task), attr(form, KDRA.save), ftype, id), key, source)
                .also { targets[key] = it }
        }
        if (reports && form.hasAttribute(KDRA.dev) && form.asDynamic().kdrReported != true) {
            form.asDynamic().kdrReported = true
            report(form, target.plan)
        }
        return target
    }

    /** The client of the visitor [me] describes, or a refusal when nobody is signed in. */
    private fun signedInClient(me: Map<String, Any?>): String {
        // Nobody signed in is the anonymous profile, which names the `public` client: not a client to save into.
        return me[UPF.client].toOptStr()?.takeIf { !isAnonymous(me) }
            ?: error("Nobody is signed in: a visitor registers or signs in before this form can be sent.")
    }

    private fun isAnonymous(me: Map<String, Any?>): Boolean = me[UPF.authId].toOptStr() == UserProfile.anonymousAuthId

    private fun attr(form: HTMLFormElement, name: String): String? = form.getAttribute(name)?.trim()?.ifEmpty { null }

    /** The development report ([FormMismatch]) for [form], on the console, when it finds anything. */
    private fun report(form: HTMLFormElement, plan: EmbedPlan) {
        val controls = enabledOf(form)
        val values = valuesOf(controls) { isListField(plan, it) }
        val mismatch = mismatchOf(plan, controls.map { it.name }, RowIndexes.of(values).dataOf(values))
        val where = "[kdr] form '${plan.workflowId}'"
        val undrawn = undrawnNames(plan, controls)
        if (undrawn.isNotEmpty()) {
            console.warn("$where has control(s) that ask for choices it cannot draw: ${undrawn.joinToString(", ")}")
        }
        if (mismatch.isEmpty && undrawn.isEmpty()) {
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

    /** [form]'s enabled controls. */
    private fun enabledOf(form: HTMLFormElement): List<FormControl> = controlsOf(form).filter { !it.disabled }

    /** [form]'s controls as [FormControl]s: those with a name and a type (not an `object`, which has none), disabled or not. */
    private fun controlsOf(form: HTMLFormElement): List<FormControl> {
        val elements = form.elements
        return (0 until elements.length).mapNotNull { i -> elements.item(i)?.let { controlOf(it) } }
    }

    /** The element [el] as a [FormControl], or null when it is not a control with a name and a type. */
    private fun controlOf(el: dynamic): FormControl? {
        val name = el.name as? String
        val kind = el.type as? String
        if (name.isNullOrEmpty() || kind == null) return null
        val selected = if (el is HTMLSelectElement && (el as HTMLSelectElement).multiple) {
            (el as HTMLSelectElement).selectedOptions.asList().map { it.asDynamic().value as String }
        } else {
            emptyList()
        }
        return FormControl(
            name, kind, el.value as? String ?: "", el.checked == true, selected,
            disabled = el.disabled == true, unshown = el.kdrUnshown.unsafeCast<Unshown?>(),
            asks = asks(el), answered = el.kdrDrawn == true || el.kdrAnswered == true, byDefault = isByDefault(el),
        )
    }

    /**
     * Whether the select [el] holds its first option that can be chosen, and no option is marked `selected`: where a browser
     * starts one, so not a choice of the page's.
     */
    private fun isByDefault(el: dynamic): Boolean {
        val select = el as? HTMLSelectElement ?: return false
        if (select.multiple || select.selectedIndex < 0) return false
        val options = select.options.asList().map { it as HTMLOptionElement }
        return options.none { it.defaultSelected } && options.indexOfFirst { !it.matches(":disabled") } == select.selectedIndex
    }

    /** Every name a problem may be shown at: the controls', and the [KDRA.errorFor] elements'. */
    private fun placesOf(form: HTMLFormElement): Set<String> =
        enabledOf(form).map { it.name }.toSet() + errorSpots(form).mapNotNull { it.getAttribute(KDRA.errorFor) }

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
