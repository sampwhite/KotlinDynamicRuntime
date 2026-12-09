package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.gedra.GEP
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.promise
import react.FC
import react.Key
import react.Props
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.h1
import react.dom.html.ReactHTML.p
import react.useEffect
import react.useEffectOnce
import react.useState
import web.cssom.ClassName

/**
 * The core details workflow Edit Form's route id (issue #659). Frontend-only, like `pageEditForm` -- it is reached from
 * the forms list's "View Info" action and its status chip, carrying a `g=<gedraId>`, not from the top nav, so it has no
 * `HMENU` entry.
 */
const val pageCoreDetailsEdit = "coreDetailsEdit"

private val coreDetailsEditScope = MainScope()

/**
 * The Edit Form the core details workflow drives (issue #659) -- the **on-boarding** view: the caller's client's core
 * details workflow resolved against a form, seeded from its current entries, showing the core details workflow's
 * *subset* of traits. Reached at
 * `/wa/forms/<gedraId>` as the read-only "View Info" view with an Edit toggle, or at `/wa/forms/<gedraId>/edit`
 * (issue #694, the forms-list status chip) already in edit mode. Its read-only view offers the **raw** editor
 * -- every trait, including ones set by API or by other workflows -- when the caller's surface carries the
 * patch endpoint. When the client has no core details workflow (`found=false`) it says so rather than showing an empty form.
 *
 * With `wf=<workflowId>` (issue #791) it opens that **normal workflow** against the form instead -- where the forms
 * list's workflow column links. The same form component draws it; the view says whether the form is engaged and
 * where the workflow stands in its windows, so a form not yet in it is offered Engage, and a closed one is shown
 * read-only.
 */
@Suppress("DuplicatedCode")
val CoreDetailsEditPage = FC<Props> {
    // What the client calls a form (issue #1940), in the page's own words about it.
    val words = useShellFacts().formWords
    var gedraId by useState(routeParams()[HP.gedra].orEmpty())
    // The task the URL names (issue #700), or null to open on the earliest task needing action.
    var requestedTask by useState(routeParams()[HP.task])
    // The normal workflow the URL names (issue #791), or null for the form's core details workflow.
    var workflowId by useState(routeParams()[HP.workflow])
    // Bumped to reload the view in place -- after engaging, which changes what the view says.
    var reloads by useState(0)
    var engageError by useState<DisplayError?>(null)
    // The refusal the last approval came back with (issue #832), kept across the reload that followed it.
    var approveRefusal by useState<ApproveRefusal?>(null)
    var view by useState<WorkflowView?>(null)
    var noCoreDetails by useState(false)
    var loading by useState(true)
    var loadError by useState<DisplayError?>(null)
    // Whether the caller's surface carries the patch endpoint, so the raw-editor link can work (issue #694).
    var rawEditAvailable by useState(false)
    // The client whose copy of the workflow endpoints the view came from (issue #714), handed to the form so its
    // save posts to the same copy; null when the shared endpoint answered.
    var workflowClient by useState<String?>(null)
    // The ftype Design View draws the page for (issue #1903); empty for the form's own.
    var drawnFtype by useState("")
    // Whether the form holds edits not yet saved (issue #700), as WorkflowForm reports it.
    var dirty by useState(false)

    // The leave guard (issue #700): armed while there are unsaved edits, so leaving the page -- in-app (the
    // router asks before switching) or by reload / closed tab (the browser's own prompt) -- warns first.
    // Switching tasks never warns: the working copy survives a switch, and only a leave drops it. Disarmed the
    // moment the edits are saved or reverted, so a clean page never nags.
    useEffect(dirty) {
        if (dirty) {
            // "Still here" is this page AND this form: a task switch stays; another form's core details workflow -- the same
            // page, but a keyed remount that would drop the edits -- is a leave.
            val form = gedraId
            val wf = workflowId
            LeaveGuard.arm({ h -> h[HP.page] == pageCoreDetailsEdit && h[HP.gedra] == form && h[HP.workflow] == wf }) {
                LeaveGuard.confirmLeave("You have unsaved changes on this ${words.form}. Leave the page and lose them?")
            }
        } else {
            LeaveGuard.disarm()
        }
    }

    // Keep the open id in step with the address: App is the router, and a coreDetailsEdit->coreDetailsEdit move
    // does not remount this page, so without this the first form would stay loaded under the new URL (mirrors
    // EditFormPage, issue #417).
    useEffectOnce {
        onRouteChange {
            val h = routeParams()
            // Only an address that still names THIS page drives its state (the lesson FormsPage learned in #694, and
            // what the leave guard depends on): a vetoed leave shows this listener the other page's address for a
            // moment before the router puts the address back, and reading `g=` off it here would blank the form.
            if (h[HP.page] != pageCoreDetailsEdit) return@onRouteChange
            gedraId = h[HP.gedra].orEmpty()
            workflowId = h[HP.workflow]
            // Back/forward between tasks (issue #700): the rail's own pushes tell no route listener, so this only
            // runs for history moves and hand-typed URLs, and the state simply follows the address.
            requestedTask = h[HP.task]
        }
    }

    // A highlighted Start's link (issue #1662): `engage=1` puts the form into the workflow on arrival, as Engage does, then
    // reopens it in edit mode on the task the link named. The flag leaves the address either way, so a reload or Back does
    // not engage again; one the form can no longer take -- already in, or not eligible now -- is dropped, the refusal shown.
    useEffect(view) {
        val v = view ?: return@useEffect
        val wfId = workflowId ?: return@useEffect
        val form = gedraId
        val h = routeParams()
        if (h[HP.engage] != "1" || h[HP.page] != pageCoreDetailsEdit || h[HP.gedra] != form || h[HP.workflow] != wfId) {
            return@useEffect
        }
        fun withoutFlag() = routeParams().filterKeys { it != HP.engage }
        if (!v.canEngage) {
            replaceRoute(withoutFlag().toList())
            return@useEffect
        }
        val client = workflowClient
        coreDetailsEditScope.launch {
            try {
                WorkflowApi.engage(form, wfId, client)
                // Only while the page still shows this form and workflow (the #758 rule).
                val now = routeParams()
                if (now[HP.page] == pageCoreDetailsEdit && now[HP.gedra] == form && now[HP.workflow] == wfId) {
                    replaceRoute(engagedRoute(withoutFlag()))
                }
                reloads += 1
            } catch (e: Throwable) {
                replaceRoute(withoutFlag().toList())
                engageError = userFacingError(e)
            }
        }
    }

    // Resolve the core details workflow against the named form, re-running whenever the id changes; drop the previous load's
    // result first so none of it bleeds across.
    useEffect(gedraId, workflowId, reloads) {
        view = null
        engageError = null
        noCoreDetails = false
        loadError = null
        workflowClient = null
        drawnFtype = ""
        loading = true
        val id = gedraId
        val wfId = workflowId
        coreDetailsEditScope.launch {
            try {
                // The form's own client (from its id, issue #714): the core details view, its save and the raw-edit
                // link's patch endpoint are all resolved on *that* client's surface, so an `allClients` admin opening
                // another client's form gets that client's core details workflow -- resolved on their own it reads "no
                // core details workflow", since the core details workflow is the form's client's. Null for an
                // unparseable id, which resolves on the caller's own surface (an ordinary caller, whose client is the
                // form's).
                val formClient = formClientOf(id)
                // The patch-endpoint check and the view lookup are independent, so they run together (one round
                // trip). The check only gates a link, so its own failure just hides the link rather than failing
                // the page.
                val patchFetch = async {
                    apiResult {
                        findFormPatchEndpoint(fetchFormEndpoint(HttpMethod.POST.name, GEP.patch, formClient).endpoints) != null
                    }.valueOr(false)
                }
                // Which copy of the workflow endpoints to call, decided by the backend's resolution rather than
                // by forming the client path here: a client that varies nothing has only the shared endpoint
                // (bound to the caller's own client -- the same client, for an ordinary caller), and asking for
                // its copy by exact path would find nothing (the #714 review's regression).
                val viewPath = if (id.isBlank()) null else
                    fetchFormEndpoint(HttpMethod.GET.name, GEP.workflowView, formClient).endpoints.firstOrNull()?.path
                val surfaceClient = clientOfResolvedPath(viewPath, GEP.workflowView, formClient)
                val v = if (id.isBlank()) null else fetchFormView(id, wfId, surfaceClient)
                rawEditAvailable = patchFetch.await()
                workflowClient = surfaceClient
                if (v == null) noCoreDetails = true else view = v
            } catch (e: Throwable) {
                loadError = userFacingError(e)
            } finally {
                loading = false
            }
        }
    }

    // Design View switched while the form is open (issue #972): the view is read again in place -- the way a save's
    // re-read is, not through the loading card -- so unsaved edits survive, and applied only while the page still
    // shows this form.
    // The same in-place read after a Design View edit has saved (issue #984), so the new copy shows.
    suspend fun reread(type: String = drawnFtype) {
        if (view == null) return
        val form = gedraId
        val wf = workflowId
        val fresh = apiResult { fetchFormView(form, wf, workflowClient, type) }.designRereadValue()
        val h = routeParams()
        if (fresh != null && h[HP.page] == pageCoreDetailsEdit && h[HP.gedra] == form && h[HP.workflow] == wf) view = fresh
    }
    val toggleDesign = useDesignViewSwitch { reread() }

    when {
        loading -> LoadStateCard { title = words.editFormText }
        loadError != null -> LoadStateCard {
            title = words.editFormText
            this.loadError = loadError
        }
        noCoreDetails -> div {
            className = ClassName("card wide")
            h1 { +words.editFormText }
            p {
                className = ClassName("subtitle")
                +(if (workflowId != null) "There is no such workflow for this ${words.form}."
                else "There is no core details workflow for this ${words.form}.")
            }
            // The shared way back (issue #714 review): carries the listing's chosen client, filter and sort home,
            // as the core details workflow's own header and the raw editor do -- a bare `page=forms` dropped them all.
            formsBackToListing()
        }
        view != null -> {
            // The raw editor (issue #694): forward the whole current address -- the listing's `from`, filter and
            // sort -- minus this page's own keys, so the raw edit's back link returns to the same list.
            val rawEdit: (() -> Unit)? = if (!rawEditAvailable) null else {
                {
                    val carried = routeParams().filterKeys { it != HP.page && it != HP.edit }.toList()
                    navigate(listOf(HP.page to pageEditForm) + carried)
                }
            }
            // The raw read-only view (issue #726): the listing with this form open in place, carrying the
            // listing's search and sort. Needs only the get the listing surface already has, so it is always
            // offered where the raw editor may not be.
            val rawView: () -> Unit = { navigate(formsRawViewRoute(routeParams(), gedraId)) }
            engageError?.let { errorText("Couldn't put the ${words.form} into this workflow.", it) }
            WorkflowForm {
                // Keyed on the form (and the workflow), so a move to another form remounts with fresh edit
                // state and honors that URL's own edit flag, rather than carrying the previous form's mode across.
                key = "$gedraId|${workflowId.orEmpty()}|$reloads".unsafeCast<Key>()
                this.view = view!!
                this.gedraId = gedraId
                // The client whose copy of the save to post to -- where the view came from (issue #714).
                this.client = workflowClient
                // `edit=1` opens straight in edit mode (the forms-list chip); otherwise the read-only "View Info".
                initialEditing = routeParams()[HP.edit] == "1"
                onRawEdit = rawEdit
                onRawView = rawView
                // The rail's task (issue #700): the URL's when it names one of the view's, else the view's earliest
                // task needing action, else the first. Choosing a task is a move between destinations, so it
                // pushes a history entry -- Back returns to the previous task -- without telling the route listeners.
                activeTask = initialTaskFor(view!!, requestedTask)
                val selectTask: (String) -> Unit = { id ->
                    requestedTask = id
                    pushRoute(routeParams().filterKeys { it != HP.task }.toList() + (HP.task to id))
                }
                onSelectTask = { id ->
                    approveRefusal = null
                    selectTask(id)
                }
                onDirtyChange = { dirty = it }
                onDesignEdited = { coreDetailsEditScope.launch { reread() } }
                onDesignToggle = toggleDesign
                onDrawnFtype = { type ->
                    drawnFtype = type
                    coreDetailsEditScope.launch { reread(type) }
                }
                // An approval settled (issue #832): given or reversed (issue #1787), or refused by the endpoint. Either
                // way the form's state may have moved -- the step now reads approved, someone else approved it first --
                // so the view is read again, as after an engage, keeping the refusal to show by its step. It stays on
                // that step: with every step done the view names no call to action, and the page would open on the
                // first.
                onApproveSettled = { taskId, refusal ->
                    approveRefusal = refusal
                    selectTask(taskId)
                    reloads += 1
                }
                this.approveRefusal = approveRefusal
                // A task saved (issue #827): the save says only that the form's state may have moved, so the view is
                // read again -- in place, without the loading card or a remount, so the other tasks' unsaved edits
                // survive. When the URL names no task, the page was showing the view's task needing action -- the one
                // just saved -- and the fresh view may name another, so the saved task is pinned, in the URL too (a
                // refinement, so replaced, not pushed) so a reload does not jump either. A URL naming a task already
                // holds the page still, and may be one the user moved to while the save was in flight, so it is left
                // alone. Applied only while the page still shows this form -- a re-read landing after a move to another
                // form would otherwise put this one's view under that one's address (the #758 rule).
                val refreshClient = workflowClient
                val refreshForm = gedraId
                val refreshWorkflow = workflowId
                refreshView = { taskId ->
                    coreDetailsEditScope.promise {
                        val fresh = fetchFormView(refreshForm, refreshWorkflow, refreshClient)
                        val h = routeParams()
                        if (h[HP.page] == pageCoreDetailsEdit && h[HP.gedra] == refreshForm && h[HP.workflow] == refreshWorkflow) {
                            if (h[HP.task] == null) {
                                requestedTask = taskId
                                replaceRoute(h.toList() + (HP.task to taskId))
                            }
                            fresh?.let { view = it }
                        }
                        fresh
                    }
                }
                // Engage (issue #791): put the form into the workflow, then reload the view, which now says it is
                // engaged and opens the tasks -- ready to edit (issue #1496), since engaging says the user means to
                // work on the form now. A refusal -- not eligible after all -- is shown with its reasons.
                val engageClient = workflowClient
                onEngage = workflowId?.let { wfId ->
                    {
                        coreDetailsEditScope.launch {
                            try {
                                WorkflowApi.engage(gedraId, wfId, engageClient)
                                // Only while the page still shows this form and workflow (the #758 rule), so an engage
                                // landing after a move elsewhere does not rewrite that address.
                                val h = routeParams()
                                if (h[HP.page] == pageCoreDetailsEdit && h[HP.gedra] == gedraId && h[HP.workflow] == wfId) {
                                    replaceRoute(engagedRoute(h))
                                }
                                reloads += 1
                            } catch (e: Throwable) {
                                engageError = userFacingError(e)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The address after a successful engage (issue #1496): [params] in edit mode, as the forms list's link to an engaged
 * workflow opens it (`workflowPageRoute`). Replaced rather than pushed, since engaging refines where the user is, and
 * held in the address so a reload stays in editing. The remount still asks the view whether the task shown is the
 * caller's to edit, so a workflow whose open step is someone else's lands read-only. Pure, and covered under
 * `jsNodeTest`.
 */
fun engagedRoute(params: Map<String, String>): List<Pair<String, String>> =
    params.filterKeys { it != HP.edit }.toList() + (HP.edit to "1")

/**
 * The view the core details page shows (issue #827): normal workflow [workflowId] against form [gedraId] when one is
 * named, else the form's core details workflow, from [client]'s copy of the endpoint. Null when there is no such
 * workflow or core details workflow. [drawnFtype] is the ftype Design View asks the core details to be drawn for
 * (issue #1903). The one read behind both the page's load and its re-read after a save, so the two
 * cannot ask differently.
 */
suspend fun fetchFormView(gedraId: String, workflowId: String?, client: String?, drawnFtype: String? = null): WorkflowView? =
    if (workflowId != null) {
        WorkflowApi.fetchWorkflowView(workflowId, gedraId, client)
    } else {
        WorkflowApi.fetchCoreDetailsView(gedraId, client, drawnFtype)
    }
