package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.workflow.WfDef
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfTemplateSlots
import com.dynamicruntime.common.gedra.workflow.WfVisibility
import com.dynamicruntime.common.gedra.workflow.WfVisibilityMode
import com.dynamicruntime.common.user.UserLabelDetail
import com.dynamicruntime.common.user.nobodyCarriesWarnings
import kotlin.time.Clock
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import react.ChildrenBuilder
import react.FC
import react.Fragment
import react.Key
import react.Props
import react.create
import react.dom.html.ReactHTML.code
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.h4
import react.dom.html.ReactHTML.li
import react.dom.html.ReactHTML.p
import react.dom.html.ReactHTML.span
import react.dom.html.ReactHTML.table
import react.dom.html.ReactHTML.tbody
import react.dom.html.ReactHTML.td
import react.dom.html.ReactHTML.th
import react.dom.html.ReactHTML.thead
import react.dom.html.ReactHTML.tr
import react.dom.html.ReactHTML.ul
import react.useEffect
import react.useRef
import react.useState
import web.cssom.ClassName
import web.dom.ElementId

private val workflowsScope = MainScope()

external interface ClientWorkflowsSectionProps : Props {
    var clientId: String
    /** Whether a save is a draft, as the page last read the client ([savesAsDraft]): said beside Save, and sent with it. */
    var savesDraft: Boolean
    /** Whether the impact report's forms can be opened from this session ([impactFormsOpenable]). */
    var formsOpenable: Boolean
    /**
     * Whether the client's workflows may be made, edited and removed here: its definition is in stored configuration
     * that this page edits. False for a client declared in source code, whose workflows are shown with their parameters
     * alone -- the switch, who sees them, and their time windows: set here whoever declared the workflow (issue #1386).
     */
    var configEditable: Boolean
    /**
     * Whether the caller may change the workflows' parameters -- the switch, who sees them, their time windows. False
     * for a visitor a deployment keeps out of a demo client's configuration (issue #1668), who sees them listed alone.
     */
    var paramsEditable: Boolean
    /**
     * The client copy's note for a new workflow's maker (`clients` file, `workflows.newWorkflowNote`, issue #1384): how a
     * workflow made restricted is opened to people. Empty as shipped; a deployment flavor says it.
     */
    var newWorkflowNote: String?
    /** What a save calls once it has taken effect: the page re-reads. */
    var onChanged: () -> Unit
}

/** What the windows editor is open on: the workflow, after this prefix (issue #1121). */
private const val windowsPrefix = "windows:"

private fun windowsKey(workflowId: String) = windowsPrefix + workflowId

/** What the visibility editor is open on: the workflow, after this prefix (issue #1384). */
private const val visibilityPrefix = "visibility:"

private fun visibilityKey(workflowId: String) = visibilityPrefix + workflowId

/** What the switch editor is open on: the workflow, after this prefix (issue #1635). */
private const val enabledPrefix = "enabled:"

private fun enabledKey(workflowId: String) = enabledPrefix + workflowId

/** What the slot editor is open on: a new workflow from a template, or a workflow made from one. */
private fun openKey(templateId: String?, workflowId: String?) = workflowId?.let { editPrefix + it } ?: (newPrefix + templateId)

/** The open editor's prefix for a workflow's slot editor, opened by its **Edit…**, and for a template's, opened by its **Use…**. */
private const val editPrefix = "edit:"
private const val newPrefix = "new:"

/**
 * A client's workflows, on its page (issue #1120): the client's own -- each made from a template with **Edit…**, or why
 * its slots cannot be changed here -- and the deployment's templates, each with **Use…**, or greyed with why a workflow
 * cannot be made from it now (a client has one creation and one core details workflow; a plan limits workflows and
 * their tasks). Read from `/clientAdmin/client/workflows` on mount and on every refresh generation.
 *
 * The slot editor ([WorkflowSlotEditor]) chooses only what a template leaves to the client -- the workflow's name, and
 * per data-entry task its label and traits -- and explains the rest in words ([workflowFixedParts]). It opens in a row of
 * its own beneath what it was asked for on (issue #1891): the workflow's row for **Edit…**, the template's for **Use…**,
 * so it appears where it was asked for rather than after the templates. A save takes
 * effect as the page's other editors' do; what is stored is the workflow's overlay of the template, which the backend
 * reads over the template, so a fix to the template reaches the workflow.
 *
 * Every workflow has **Visibility…** (issue #1384) -- who sees it -- and each normal one **On/off…** (issue #1635) and
 * **Time windows…**: its parameters, set here whoever declared it, each opening its editor in a row of its own beneath
 * the workflow's. A workflow turned off reads "Off" in the Now column ([workflowNowText]), since turning it off is how a
 * client stops using one without deleting it. For a client whose configuration is not edited here
 * ([ClientWorkflowsSectionProps.configEditable] false) -- one declared in source code -- only the workflows are listed,
 * with their parameters.
 */
@Suppress("DuplicatedCode")
val ClientWorkflowsSection = FC<ClientWorkflowsSectionProps> { props ->
    val generation = useRefreshGeneration()
    var workflowCatalog by useState<WorkflowCatalogView?>(null)
    var loadError by useState<DisplayError?>(null)
    var open by useState<String?>(null)
    var note by useState<String?>(null)
    // A removal (issue #1346): the workflow whose confirmation is open, the one being removed, and a refusal's report.
    var confirming by useState<String?>(null)
    var removing by useState<String?>(null)
    // What a refused removal was of, with its report, so Remove anyway removes that workflow.
    var removeImpact by useState<Pair<String, ImpactReportView>?>(null)
    var removeError by useState<DisplayError?>(null)
    // Which client a read was started for: an answer for a client the page has moved on from lands nowhere.
    val latest = useRef(0)
    // What the client's labels do and who carries them (issues #1658, #1661), for the notice when label-gated work has
    // nobody to do it. Only an administrator may read them; for anyone else there is simply no notice.
    var labelDetails by useState<List<UserLabelDetail>>(emptyList())

    useEffect(props.clientId) {
        latest.current = (latest.current ?: 0) + 1
        workflowCatalog = null
        labelDetails = emptyList()
        open = null
        note = null
    }
    useEffect(props.clientId, generation) {
        val token = latest.current
        workflowsScope.launch {
            try {
                val read = ClientsApi.workflowCatalog(props.clientId)
                if (latest.current == token) {
                    workflowCatalog = read
                    loadError = null
                }
                val labels = apiResult { AdminApi.labelSuggestions(props.clientId) }.valueOrNull()
                if (latest.current == token) labelDetails = labels?.details.orEmpty()
            } catch (e: Throwable) {
                if (latest.current == token) loadError = userFacingError(e)
            }
        }
    }

    p {
        className = ClassName("subtitle")
        +(if (props.configEditable) {
            "The workflows this client's people use, made from the deployment's templates. A template fixes a workflow's " +
                "steps and rules; the client chooses its name, and for each step that asks for information, what it is " +
                "called and which traits it collects."
        } else {
            "The workflows this client's people use. They are not changed here, but whether each one is on, who sees it, " +
                "and its time windows are: they are its parameters, not its definition."
        })
    }
    val shown = workflowCatalog
    if (shown == null) {
        loadError?.let { errorText("Couldn't load the workflows.", it) }
            ?: p {
                className = ClassName("subtitle")
                +"Loading…"
            }
        return@FC
    }
    loadError?.let { errorText("Couldn't refresh the workflows; showing what was loaded.", it) }
    nobodyCarriesWarnings(labelDetails).takeIf { it.isNotEmpty() }?.let {
        labelWarnings(it, "Give a user of this client the label on the Users page.")
    }

    fun remove(workflowId: String, acknowledge: Boolean) {
        val token = latest.current
        removing = workflowId
        removeError = null
        note = null
        workflowsScope.launch {
            try {
                val result = ClientsApi.removeWorkflow(workflowRemoveRequest(props.clientId, workflowId, expectedMode(props.savesDraft), acknowledge))
                if (latest.current != token) return@launch
                removeImpact = null
                val said = savedNote("Removed workflow ${result.workflowId} from ${result.configName}.", result.mode, result.forms)
                note = listOfNotNull(said, draftImpactText(result.draftImpact)).joinToString(" ")
                props.onChanged()
            } catch (e: Throwable) {
                if (latest.current != token) return@launch
                val report = impactOf(e)
                if (report != null) removeImpact = workflowId to report else removeError = saveFailure(e, props.onChanged)
            } finally {
                if (latest.current == token) removing = null
            }
        }
    }
    removeError?.let { errorText("Couldn't remove the workflow.", it) }
    removeImpact?.let { (workflowId, report) ->
        Modal {
            this.open = true
            title = "Some stored forms take part in this workflow"
            onCancel = { removeImpact = null }
            footer = Fragment.create {
                Button {
                    onClick = { removeImpact = null }
                    +"Cancel"
                }
                Button {
                    type = "primary"
                    danger = true
                    this.loading = removing != null
                    onClick = { remove(workflowId, acknowledge = true) }
                    +"Remove anyway"
                }
            }
            impactReportBody(report, props.formsOpenable, doing = "Removing this workflow")
        }
    }
    // The client's zone, which its workflows' windows are shown and entered in; and the moment they are judged at.
    val zone = entryZone(shown.timeZone ?: DisplayZone.current)
    val now = Clock.System.now()
    note?.let {
        p {
            className = ClassName("type-hint")
            +it
        }
    }

    // The workflow whose time windows are open: drawn in a row of its own beneath that workflow's (issue #1386), so
    // the editor appears where it was asked for.
    val windowsOf = open?.takeIf { it.startsWith(windowsPrefix) }?.removePrefix(windowsPrefix)
    val visibilityOf = open?.takeIf { it.startsWith(visibilityPrefix) }?.removePrefix(visibilityPrefix)
    val enabledOf = open?.takeIf { it.startsWith(enabledPrefix) }?.removePrefix(enabledPrefix)
    // The workflow whose slots are open (its Edit…), and the template a workflow is being made from (its Use…), each
    // drawn beneath its row too (issue #1891).
    val editOf = open?.takeIf { it.startsWith(editPrefix) }?.removePrefix(editPrefix)
    val newOf = open?.takeIf { it.startsWith(newPrefix) }?.removePrefix(newPrefix)
    val rowEditorOpen = windowsOf != null || visibilityOf != null || enabledOf != null || editOf != null

    // The slot editor, on [template] -- for [workflow], or a new one made from it -- opened as [key].
    fun ChildrenBuilder.slotEditor(key: String, template: WfDef, workflow: WfDef?) {
        WorkflowSlotEditor {
            // Keyed by what it opened on, so a draft for one never carries into another.
            this.key = key.unsafeCast<Key>()
            this.clientId = props.clientId
            this.workflowCatalog = shown
            this.template = template
            this.workflow = workflow
            this.savesDraft = props.savesDraft
            formsOpenable = props.formsOpenable
            newWorkflowNote = props.newWorkflowNote
            onSaved = { said ->
                open = null
                note = said
                props.onChanged()
            }
            onCancel = { open = null }
            onChanged = props.onChanged
        }
    }

    // What an editor opened on, now gone from the catalog, says in its place, with a way to close it.
    fun ChildrenBuilder.goneNote(text: String) {
        p {
            className = ClassName("type-hint")
            +text
            Button {
                type = "link"
                size = "small"
                onClick = { open = null }
                +"Close"
            }
        }
    }

    if (shown.workflows.isEmpty()) {
        p {
            className = ClassName("subtitle")
            +"This client has no workflows of its own yet."
        }
    } else {
        div {
            className = ClassName(if (rowEditorOpen) "op-table-scroll detail-open" else "op-table-scroll")
            table {
                className = ClassName("op-table")
                thead {
                    tr {
                        th { +"Workflow" }
                        th { +"Kind" }
                        th { +"Made from" }
                        th { +"Steps" }
                        th { +"Now" }
                        th { +"Seen by" }
                        th { +"" }
                    }
                }
                tbody {
                    val traitNames = shown.traits.associate { it.traitId to it.name }
                    shown.workflows.forEach { w ->
                        tr {
                            key = w.def.workflowId.unsafeCast<Key>()
                            td {
                                +w.name
                                div {
                                    className = ClassName("type-hint")
                                    code { +w.def.workflowId }
                                }
                            }
                            td { +workflowEntryText(w.def.entry) }
                            td { +(w.def.fromTemplate?.let { shown.template(it)?.let { t -> workflowName(t.def) } ?: it } ?: "—") }
                            // An approval says what it shows (issue #1875).
                            td { +workflowTaskSummary(w, traitNames).joinToString(", ") }
                            // Where a normal workflow stands now: turned off (issue #1635), else in its time windows (issue
                            // #1121); the others have neither.
                            td {
                                if (!w.enabled) className = ClassName("wf-restricted")
                                +workflowNowText(w, now, zone)
                            }
                            // Who sees it (issue #1384): a restricted one stands out, since its people may not.
                            td {
                                if (w.visibility.restricted) className = ClassName("wf-restricted")
                                +visibilityText(w.visibility)
                            }
                            td {
                                span {
                                    className = ClassName("row-actions")
                                    if (!props.configEditable) {
                                        // Only the windows below: the workflow itself is changed where it is declared.
                                    } else if (w.notEditable == null) {
                                        Button {
                                            type = "link"
                                            size = "small"
                                            disabled = open != null
                                            onClick = { open = openKey(w.def.fromTemplate, w.def.workflowId); note = null }
                                            +"Edit…"
                                        }
                                    } else {
                                        span {
                                            className = ClassName("type-hint")
                                            title = w.notEditable
                                            +"Not from a template"
                                        }
                                    }
                                    if (props.configEditable && workflowRemovable(w)) {
                                        Popconfirm {
                                            title = workflowRemoveQuestion(w.def, props.clientId, props.savesDraft)
                                            description = workflowRemoveConsequence(props.savesDraft)
                                            okText = "Remove"
                                            cancelText = "Cancel"
                                            placement = "bottomLeft"
                                            this.open = confirming == w.def.workflowId
                                            onOpenChange = { opened -> confirming = if (opened) w.def.workflowId else null }
                                            onConfirm = {
                                                confirming = null
                                                remove(w.def.workflowId, acknowledge = false)
                                            }
                                            Button {
                                                type = "link"
                                                size = "small"
                                                danger = true
                                                this.loading = removing == w.def.workflowId
                                                disabled = open != null || removing != null
                                                +"Remove"
                                            }
                                        }
                                    }
                                    if (w.enabledOffered && props.paramsEditable) {
                                        Button {
                                            type = "link"
                                            size = "small"
                                            disabled = open != null
                                            onClick = { open = enabledKey(w.def.workflowId); note = null }
                                            +"On/off…"
                                        }
                                    }
                                    if (props.paramsEditable) {
                                        Button {
                                            type = "link"
                                            size = "small"
                                            disabled = open != null
                                            onClick = { open = visibilityKey(w.def.workflowId); note = null }
                                            +"Visibility…"
                                        }
                                    }
                                    if (w.windowsOffered && props.paramsEditable) {
                                        Button {
                                            type = "link"
                                            size = "small"
                                            disabled = open != null
                                            onClick = { open = windowsKey(w.def.workflowId); note = null }
                                            +"Time windows…"
                                        }
                                    }
                                }
                            }
                        }
                        if (editOf == w.def.workflowId) {
                            tr {
                                key = "${w.def.workflowId}-edit".unsafeCast<Key>()
                                td {
                                    asDynamic()["colSpan"] = 7
                                    val templateId = w.def.fromTemplate
                                    val template = templateId?.let { shown.template(it)?.def }
                                    if (template != null) {
                                        slotEditor(open.orEmpty(), template, w.def)
                                    } else {
                                        goneNote("Its template, '${templateId.orEmpty()}', is not offered by this deployment now.")
                                    }
                                }
                            }
                        }
                        if (windowsOf == w.def.workflowId && w.windowsOffered) {
                            tr {
                                key = "${w.def.workflowId}-windows".unsafeCast<Key>()
                                td {
                                    asDynamic()["colSpan"] = 7
                                    WorkflowWindowsEditor {
                                        this.key = "windows-$windowsOf".unsafeCast<Key>()
                                        this.clientId = props.clientId
                                        this.workflow = w.def
                                        this.params = w.params ?: WorkflowParamsView.none
                                        this.zone = zone
                                        formsOpenable = props.formsOpenable
                                        onSaved = { said ->
                                            open = null
                                            note = said
                                            props.onChanged()
                                        }
                                        onCancel = { open = null }
                                        onChanged = props.onChanged
                                    }
                                }
                            }
                        }
                        if (enabledOf == w.def.workflowId && w.enabledOffered) {
                            tr {
                                key = "${w.def.workflowId}-enabled".unsafeCast<Key>()
                                td {
                                    asDynamic()["colSpan"] = 7
                                    WorkflowEnabledEditor {
                                        this.key = "enabled-$enabledOf".unsafeCast<Key>()
                                        this.clientId = props.clientId
                                        this.workflow = w.def
                                        this.params = w.params ?: WorkflowParamsView.none
                                        this.zone = zone
                                        formsOpenable = props.formsOpenable
                                        onSaved = { said ->
                                            open = null
                                            note = said
                                            props.onChanged()
                                        }
                                        onCancel = { open = null }
                                        onChanged = props.onChanged
                                    }
                                }
                            }
                        }
                        if (visibilityOf == w.def.workflowId) {
                            tr {
                                key = "${w.def.workflowId}-visibility".unsafeCast<Key>()
                                td {
                                    asDynamic()["colSpan"] = 7
                                    WorkflowVisibilityEditor {
                                        this.key = "visibility-$visibilityOf".unsafeCast<Key>()
                                        this.clientId = props.clientId
                                        this.workflow = w.def
                                        this.params = w.params ?: WorkflowParamsView.none
                                        labelSuggestions = shown.userLabels
                                        this.zone = zone
                                        formsOpenable = props.formsOpenable
                                        onSaved = { said ->
                                            open = null
                                            note = said
                                            props.onChanged()
                                        }
                                        onCancel = { open = null }
                                        onChanged = props.onChanged
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Making a workflow from a template is mostly a setup task, so the templates wait closed under a disclosure (issue
    // #1891) -- open to start for a client with no workflows yet, and opened by a Use… editor being open.
    if (props.configEditable) Disclosure {
        key = "templates-${props.clientId}".unsafeCast<Key>()
        summaryText = templatesSummary(shown.templates.size, shown.templates.count { it.refusal == null })
        // A heading, as it was before it folded, so the page's outline keeps the section.
        summaryLevel = 4
        initiallyOpen = shown.workflows.isEmpty()
        openWhen = newOf != null
        div {
            className = ClassName(if (newOf != null) "op-table-scroll detail-open" else "op-table-scroll")
            table {
                className = ClassName("op-table")
                thead {
                    tr {
                        th { +"Template" }
                        th { +"Kind" }
                        th { +"Steps" }
                        th { +"" }
                    }
                }
                tbody {
                    shown.templates.forEach { t ->
                        tr {
                            key = t.def.workflowId.unsafeCast<Key>()
                            td {
                                +workflowName(t.def)
                                t.def.comment?.let {
                                    div {
                                        className = ClassName("type-hint")
                                        +it
                                    }
                                }
                            }
                            td { +workflowEntryText(t.def.entry) }
                            td { +t.def.tasks.joinToString(", ") { it.label } }
                            td {
                                val refusal = t.refusal
                                if (refusal == null) {
                                    Button {
                                        size = "small"
                                        disabled = open != null
                                        onClick = { open = openKey(t.def.workflowId, null); note = null }
                                        +"Use…"
                                    }
                                } else {
                                    span {
                                        className = ClassName("type-hint")
                                        +refusal
                                    }
                                }
                            }
                        }
                        if (newOf == t.def.workflowId) {
                            tr {
                                key = "${t.def.workflowId}-new".unsafeCast<Key>()
                                td {
                                    asDynamic()["colSpan"] = 4
                                    slotEditor(open.orEmpty(), t.def, null)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Every editor is drawn in its row above; a workflow gone from under it -- removed by another page -- or a template
    // no longer offered is said here, with a way to close it.
    val rowGone = (windowsOf != null && shown.workflows.none { it.def.workflowId == windowsOf && it.windowsOffered }) ||
        (visibilityOf != null && shown.workflows.none { it.def.workflowId == visibilityOf }) ||
        (enabledOf != null && shown.workflows.none { it.def.workflowId == enabledOf && it.enabledOffered }) ||
        (editOf != null && shown.workflows.none { it.def.workflowId == editOf })
    if (rowGone) goneNote("That workflow is gone.")
    if (newOf != null) {
        when {
            // The templates are offered only where the client's configuration is edited, which it no longer is here.
            !props.configEditable -> goneNote("This client's configuration is not edited here now, so no workflow is made from a template.")
            shown.templates.none { it.def.workflowId == newOf } ->
                goneNote("Its template, '$newOf', is not offered by this deployment now.")
        }
    }
}

/**
 * What the closed templates say of themselves (issue #1891): the section's name, how many there are, and -- when some
 * are refused now (a second creation workflow, a plan's limit) -- how many of them can be used.
 */
fun templatesSummary(count: Int, usable: Int): String {
    val templates = if (count == 1) "1 template" else "$count templates"
    val now = when (usable) {
        count -> ""
        0 -> ", none usable now"
        else -> ", $usable usable now"
    }
    return "Make a workflow from a template · $templates$now"
}

external interface WorkflowSlotEditorProps : Props {
    var clientId: String
    var workflowCatalog: WorkflowCatalogView
    /** The template the workflow is, or will be, made from. */
    var template: WfDef
    /** The workflow whose slots are changed, as it runs; null for a new one. */
    var workflow: WfDef?
    var savesDraft: Boolean
    var formsOpenable: Boolean
    /** The client copy's note for a new workflow's maker; see [ClientWorkflowsSectionProps.newWorkflowNote]. */
    var newWorkflowNote: String?
    var onSaved: (String) -> Unit
    var onCancel: () -> Unit
    var onChanged: () -> Unit
}

/**
 * The slots of one workflow made from a template (issue #1120): its name, and per data-entry task its label and the
 * traits it collects -- each required or not. What the template fixes is said beneath, in words, from the workflow the
 * slots make ([workflowPreview], the kernel's). A task of a creation or core details workflow may also collect the traits
 * of its form's type (issue #1903), with what each type brings listed ([ftypeTraitLines]). Save waits until the slots
 * are whole ([workflowSlotProblems]); a live change that affects stored forms is refused with the impact report, whose
 * **Save anyway** acknowledges it.
 *
 * A new workflow is made with **who sees it** (issue #1384), administrators only to start, so nobody meets it before
 * its maker chose; the backend writes that before the workflow exists. Changing it later is the row's **Visibility…**.
 */
val WorkflowSlotEditor = FC<WorkflowSlotEditorProps> { props ->
    val base = props.workflow ?: props.template
    val baseline = props.workflow?.let { workflowSlots(it) }
    var draft by useState(baseline ?: newWorkflowSlots(props.template))
    // Whether each trait was required when its "Only once it has a value" was checked (issue #2071), by task and trait, so
    // unchecking it puts back what checking it took away.
    var requiredBefore by useState<Map<Pair<String, String>, Boolean>>(emptyMap())
    // A Collects control to focus once the draft is drawn (issue #1891): a move or a removal redraws the rows, and the
    // button pressed is moved, disabled, or gone, which would drop a keyboard user's focus to the page's start.
    var focusAfter by useState<String?>(null)
    useEffect(focusAfter) {
        focusAfter?.let { id ->
            document.getElementById(id)?.asDynamic()?.focus()
            focusAfter = null
        }
    }
    var visibility by useState(WfVisibility.adminsOnly)
    var busy by useState(false)
    var saveError by useState<DisplayError?>(null)
    var impact by useState<ImpactReportView?>(null)
    // What a save refused over its impact was sending, so Save anyway resends that and not the draft.
    var pending by useState<WfTemplateSlots?>(null)
    val problems = workflowSlotProblems(props.template, draft)
    val changed = workflowSlotsChanged(draft, baseline)
    // An unsaved change is the page's to show and guard (issue #1922).
    val anchor = usePendingEdit(
        if (props.workflow == null) "New workflow from ${props.template.workflowId}" else "Workflow ${base.workflowId}", changed,
    )
    val preview = workflowPreview(base, draft)

    fun save(slots: WfTemplateSlots, acknowledge: Boolean) {
        pending = slots
        busy = true
        saveError = null
        workflowsScope.launch {
            try {
                val request = workflowSaveRequest(props.clientId, slots, expectedMode(props.savesDraft), acknowledge, visibility)
                val result = ClientsApi.saveWorkflow(request)
                impact = null
                val said = savedNote("Saved workflow ${result.slots.workflowId} to ${result.configName}.", result.mode, result.forms)
                props.onSaved(listOfNotNull(said, draftImpactText(result.draftImpact)).joinToString(" "))
            } catch (e: Throwable) {
                val report = impactOf(e)
                if (report != null) impact = report else saveError = saveFailure(e, props.onChanged)
            } finally {
                busy = false
            }
        }
    }

    div {
        className = ClassName("trait-designer")
        id = ElementId(anchor)
        h4 {
            if (props.workflow == null) {
                +"New workflow from "
                code { +props.template.workflowId }
            } else {
                +"Workflow "
                code { +base.workflowId }
                +", made from "
                code { +props.template.workflowId }
            }
        }
        choiceRow("Name") {
            Input {
                value = draft.label
                placeholder = "What the workflow is called"
                disabled = busy
                style = js("({ maxWidth: 360 })")
                onChange = { e -> draft = draft.withLabel(e.target.value as String) }
            }
        }
        // The form types a normal workflow is for (issue #1905): a form of another type does not have it at all.
        if (ftypesOffered(props.workflowCatalog, props.template, draft)) {
            choiceRow("For form types") {
                Select {
                    mode = "multiple"
                    value = draft.ftypes.orEmpty().toTypedArray()
                    placeholder = "Every form"
                    disabled = busy
                    virtual = false
                    asDynamic()["aria-label"] = "For form types"
                    options = choiceOptions(ftypeChoices(props.workflowCatalog, draft))
                    style = js("({ width: '100%', maxWidth: 420 })")
                    onChange = { v -> draft = draft.withFtypes((v as Array<String>).toList()) }
                }
                div {
                    className = ClassName("type-hint")
                    +ftypesHint(draft)
                }
            }
        }
        draft.tasks.forEach { task ->
            div {
                key = task.taskId.unsafeCast<Key>()
                className = ClassName("trait-field")
                choiceRow("Step") {
                    Input {
                        value = task.label
                        placeholder = "What the step is called"
                        disabled = busy
                        style = js("({ maxWidth: 320 })")
                        onChange = { e -> draft = draft.withTaskLabel(task.taskId, e.target.value as String) }
                    }
                }
                // What the step collects (issue #1891): a row per trait -- its name and description, whether it is
                // required, its place in the order, and Remove -- then "Add a trait", which offers only the rest. A
                // multiple choice read as a single one with a trait chosen, and grew unreadable past a few.
                choiceRow("Collects") {
                    div {
                        className = ClassName("collects-list")
                        val order = task.traits.map { it.traitId }
                        fun controlId(traitId: String?, control: String) = collectsControlId(task.taskId, CollectsFocus(traitId, control))
                        fun move(traitId: String, by: Int) {
                            draft = draft.withTraitMoved(task.taskId, traitId, by)
                            collectsFocusAfterMove(order, traitId, by).let { focusAfter = collectsControlId(task.taskId, it) }
                        }
                        task.traits.forEachIndexed { i, trait ->
                            val name = catalogTraitName(props.workflowCatalog, trait.traitId)
                            div {
                                key = trait.traitId.unsafeCast<Key>()
                                className = ClassName("collects-row")
                                // A group named for its trait, so its Required checkbox is heard as this trait's.
                                asDynamic()["role"] = "group"
                                asDynamic()["aria-label"] = name
                                span {
                                    className = ClassName("collects-trait")
                                    span {
                                        className = ClassName("collects-name")
                                        +name
                                    }
                                    catalogTraitDescription(props.workflowCatalog, trait.traitId)?.let {
                                        span {
                                            className = ClassName("type-hint")
                                            +it
                                        }
                                    }
                                }
                                span {
                                    className = ClassName("collects-actions")
                                    Checkbox {
                                        checked = trait.required
                                        disabled = busy
                                        onChange = { e ->
                                            draft = draft.withTraitRequired(task.taskId, trait.traitId, e.target.checked == true)
                                        }
                                        +"Required"
                                    }
                                    // For a trait another workflow collects first (issue #2071). A new form has no values, so
                                    // a creation workflow has no use for it.
                                    if (props.template.entry != WfEntry.creation) {
                                        Checkbox {
                                            checked = trait.onlyWithValue
                                            disabled = busy
                                            asDynamic()["title"] = onlyWithValueHint
                                            onChange = { e ->
                                                val on = e.target.checked == true
                                                val key = task.taskId to trait.traitId
                                                if (on) requiredBefore = requiredBefore + (key to trait.required)
                                                val restore =
                                                    requiredWhenShownOff(baseline, task.taskId, trait.traitId, requiredBefore[key])
                                                draft = draft.withTraitOnlyWithValue(task.taskId, trait.traitId, on, restore)
                                            }
                                            +"Only once it has a value"
                                        }
                                    }
                                    Button {
                                        type = "link"
                                        size = "small"
                                        disabled = busy || i == 0
                                        asDynamic()["id"] = controlId(trait.traitId, COLF.up)
                                        asDynamic()["title"] = "Move up"
                                        asDynamic()["aria-label"] = "Move $name up"
                                        onClick = { move(trait.traitId, -1) }
                                        +"↑"
                                    }
                                    Button {
                                        type = "link"
                                        size = "small"
                                        disabled = busy || i == task.traits.lastIndex
                                        asDynamic()["id"] = controlId(trait.traitId, COLF.down)
                                        asDynamic()["title"] = "Move down"
                                        asDynamic()["aria-label"] = "Move $name down"
                                        onClick = { move(trait.traitId, 1) }
                                        +"↓"
                                    }
                                    Button {
                                        type = "link"
                                        size = "small"
                                        disabled = busy
                                        asDynamic()["id"] = controlId(trait.traitId, COLF.remove)
                                        asDynamic()["aria-label"] = "Remove $name"
                                        onClick = {
                                            draft = draft.withTaskTraits(task.taskId, order - trait.traitId)
                                            focusAfter = collectsControlId(task.taskId, collectsFocusAfterRemove(order, trait.traitId))
                                        }
                                        +"Remove"
                                    }
                                }
                            }
                        }
                        val toAdd = traitsToAdd(props.workflowCatalog, task)
                        if (toAdd.isNotEmpty()) {
                            Select {
                                // Always empty: a trait picked is added to the rows above, and the picker is ready for the next.
                                value = null
                                // Its id goes to the inner input, which a removal of the last trait focuses.
                                asDynamic()["id"] = controlId(null, COLF.add)
                                placeholder = "Add a trait…"
                                options = choiceOptions(toAdd)
                                disabled = busy
                                virtual = false
                                asDynamic()["showSearch"] = js("({ optionFilterProp: 'label' })")
                                style = js("({ width: '100%', maxWidth: 420 })")
                                onChange = { v ->
                                    v?.toString()?.let { id ->
                                        draft = draft.withTaskTraits(task.taskId, order + id)
                                    }
                                }
                            }
                        }
                        div {
                            className = ClassName("type-hint")
                            +collectsHint(props.workflowCatalog, task)
                        }
                        // The traits of the form's type (issue #1903), and what each type then brings here: the step's
                        // definition no longer says by itself what it collects, so the page does.
                        if (ftypeTraitsOffered(props.workflowCatalog, props.template, task)) {
                            Checkbox {
                                checked = task.ftypeTraits == true
                                disabled = busy
                                onChange = { e -> draft = draft.withFtypeTraits(task.taskId, e.target.checked == true) }
                                +"Also collect the traits of the form's type"
                            }
                            if (task.ftypeTraits == true) {
                                div {
                                    className = ClassName("type-hint")
                                    +ftypeTraitsHint(props.workflowCatalog)
                                    ul {
                                        className = ClassName("collects-by-type")
                                        val lines = ftypeTraitLines(props.workflowCatalog, draft, task, props.template.entry)
                                        lines.forEachIndexed { i, (type, brought) ->
                                            li {
                                                key = i.toString().unsafeCast<Key>()
                                                +"$type: $brought"
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (props.workflow == null) {
            choiceRow("Seen by") {
                Select {
                    value = visibility.mode.name
                    options = choiceOptions(WfVisibilityMode.entries.map { visibilityModeLabel(it) to it.name })
                    disabled = busy
                    style = js("({ minWidth: 320 })")
                    onChange = { v -> WfVisibilityMode.entries.firstOrNull { it.name == v.toString() }?.let { visibility = visibility.withMode(it) } }
                }
            }
            visibilityLabelsRow(visibility, props.workflowCatalog.userLabels, busy) { visibility = it }
            p {
                className = ClassName("type-hint")
                +"${visibilityExplained(visibility)} ${newWorkflowVisibilityNote(props.savesDraft)}"
            }
            props.newWorkflowNote?.takeIf { it.isNotBlank() }?.let { text ->
                div {
                    className = ClassName("type-hint")
                    Markdown { source = text }
                }
            }
        }
        fixedParts(preview ?: base)
        if (problems.isNotEmpty()) {
            ul {
                className = ClassName("wf-reasons")
                problems.forEachIndexed { i, text ->
                    li {
                        key = i.toString().unsafeCast<Key>()
                        +text
                    }
                }
            }
        }
        p {
            className = ClassName("subtitle")
            +saveEffectText(props.savesDraft)
        }
        p {
            Button {
                type = "primary"
                this.loading = busy
                disabled = !changed || problems.isNotEmpty()
                onClick = { save(draft, acknowledge = false) }
                +(if (props.workflow == null) "Make the workflow" else "Save")
            }
            Button {
                type = "link"
                disabled = busy
                onClick = { props.onCancel() }
                +"Cancel"
            }
        }
        saveError?.let { errorText("Couldn't save the workflow.", it) }
    }
    Modal {
        open = impact != null
        title = "Some stored forms hold data this change affects"
        onCancel = { impact = null }
        footer = Fragment.create {
            Button {
                onClick = { impact = null }
                +"Cancel"
            }
            Button {
                type = "primary"
                danger = true
                this.loading = busy
                onClick = { save(pending ?: draft, acknowledge = true) }
                +"Save anyway"
            }
        }
        impact?.let { impactReportBody(it, props.formsOpenable, doing = "Changing this workflow") }
    }
}

/** What the template fixes, in words, under the slots it leaves to the client. */
private fun ChildrenBuilder.fixedParts(def: WfDef) {
    h4 { +"What the template fixes" }
    ul {
        className = ClassName("wf-reasons")
        workflowFixedParts(def).forEachIndexed { i, text ->
            li {
                key = i.toString().unsafeCast<Key>()
                +text
            }
        }
    }
}
