package com.dynamicruntime.webapp

import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import react.FC
import react.Key
import react.Props
import react.useEffectOnce
import react.useState

private val creationScope = MainScope()

/**
 * The entry point for creating a form (issue #536): it asks the backend for the caller's client's **creation
 * workflow** and renders that when there is one, or falls back to today's trait picker ([NewFormPage]) when
 * there is not — one route, two sources, no client left without a way to create a form. The workflow is the
 * client-configured, guided path; the picker is the generic developer one.
 */
@Suppress("DuplicatedCode")
val CreationPage = FC<Props> {
    // What the client calls a form (issue #1940), for the title the page has while it loads.
    val words = useShellFacts().formWords
    var workflow by useState<WorkflowView?>(null)
    var noWorkflow by useState(false)
    var loading by useState(true)
    var loadError by useState<DisplayError?>(null)
    // Whether the caller may create for another user (issue #727), handed to the workflow form so its create can
    // offer the picker. Defaults off; a failure to read the home config just leaves the picker out.
    var createsForOthers by useState(false)

    useEffectOnce {
        // The picker flag (issue #727) in its own coroutine, never awaited before the workflow loads (issue #727
        // review): it only decides whether the create offers the picker, so it must not gate the page's load.
        creationScope.launch { createsForOthers = apiResult { createsFormsForOthers(HomeApi.fetchConfig()) }.valueOr(false) }
        creationScope.launch {
            try {
                val wf = WorkflowApi.fetchCreationView()
                if (wf == null) noWorkflow = true else workflow = wf
            } catch (e: Throwable) {
                loadError = userFacingError(e)
            } finally {
                loading = false
            }
        }
    }

    // Design View switched while the form is open (issue #972): the view is read again in place, so the form keeps
    // what has been typed and gains (or loses) the explanation.
    // The same in-place read after a Design View edit has saved (issue #984), so the new copy shows.
    // The ftype Design View draws the page for (issue #1903); empty for the form's own.
    var drawnFtype by useState("")
    suspend fun reread(type: String = drawnFtype) {
        if (workflow != null) apiResult { WorkflowApi.fetchCreationView(type) }.designRereadValue()?.let { workflow = it }
    }
    val toggleDesign = useDesignViewSwitch { reread() }

    when {
        loading -> LoadStateCard { title = words.newFormText }
        loadError != null -> LoadStateCard {
            title = words.newFormText
            this.loadError = loadError
        }
        // No creation workflow: the generic trait picker, unchanged.
        noWorkflow -> NewFormPage {}
        // A creation workflow: the guided form (no gedraId -> the create save makes a new form).
        workflow != null -> WorkflowForm {
            // Opened with an ftype in its address (issue #1904): the form starts with it chosen. Keyed on it, so a link to
            // another while this page is open starts the form afresh with that one, as opening the page would.
            val given = routeParams()[HP.ftype]
            key = "ftype:${given.orEmpty()}".unsafeCast<Key>()
            givenFtype = given
            view = workflow!!
            gedraId = null
            allowCreateForUser = createsForOthers
            onDesignEdited = { creationScope.launch { reread() } }
            onDesignToggle = toggleDesign
            onDrawnFtype = { type ->
                drawnFtype = type
                creationScope.launch { reread(type) }
            }
        }
    }
}
