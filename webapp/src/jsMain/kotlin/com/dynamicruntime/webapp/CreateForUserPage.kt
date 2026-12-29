package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.schema.LAYSTR
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.clearedAt
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import react.FC
import react.Props
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.h1
import react.dom.html.ReactHTML.p
import react.useEffect
import react.useRef
import react.useState
import web.cssom.ClassName

/** Route id for the create-a-form-for-a-user page (issue #672 Slice 3). Frontend-only, reached from the forms
 *  listing's "Create for a user" action for an `allClients` admin; no top-nav entry. */
const val pageCreateForUser = "createForUser"

private val createForUserScope = MainScope()

/**
 * Create a form document **for another user** (issue #672 Slice 3), for an `allClients` admin. Two steps on one
 * page: pick the user (a type-ahead over the users the caller administers), then fill in the form **in that
 * user's client's rules** -- its schema, fetched by the user's client, through the same [SchemaForm] the ordinary
 * create page uses. Submitting posts to the admin on-behalf endpoint, which owns the form by the chosen user in
 * their client while the admin stays the actor. A success returns to the forms listing the page was launched
 * from, as it was, flashing the new row.
 *
 * The ordinary [NewFormPage] is untouched: that one always creates in the caller's own client (#672), and this
 * one is the separate surface for creating on someone else's behalf.
 */
@Suppress("DuplicatedCode")
val CreateForUserPage = FC<Props> {
    // Step one: choosing the user. The type-ahead itself is the shared [FormUserPicker]; this page keeps only
    // the chosen user, which drives the second step's schema load.
    var picked by useState<AdminUser?>(null)
    // The user id whose schema fetch is current, so a slower earlier fetch's result is dropped rather than
    // overwriting a newer pick's (issue #715 review).
    val latestPick = useRef<Long>(null)

    // Step two: the form, in the picked user's client's rules.
    var catalog by useState<Catalog?>(null)
    var endpoint by useState<EndpointInfo?>(null)
    val valuesState = useState<Map<String, Any?>>(emptyMap())
    var values by valuesState
    val updateValues = valuesState.component2()
    var failures by useState<List<SchFailure>?>(null)
    var revalidate by useState(false)
    var focusRequest by useState(0)
    var loadingSchema by useState(false)
    var loadError by useState<DisplayError?>(null)
    var running by useState(false)
    var runError by useState<DisplayError?>(null)
    // The save the server refused, whose fields the form marks (issue #2111).
    var refusedSave by useState<RefusedSave?>(null)

    // Load the chosen user's client's create schema when a user is picked (issue #714 mechanism: resolve the
    // endpoint on that client's surface). Re-runs when the picked user changes -- including to null (the box was
    // cleared or edited), which resets the form so a stale one is never left under a changed pick.
    val entryLabel = useShellFacts().entryLabel
    /** How the form is drawn when it holds [held], its computed values worked out from them (issue #2126). */
    fun optsFor(held: Map<String, Any?>): FormOpts {
        val cat = catalog ?: return FormOpts()
        val opts = cat.formOpts(entryLabel)
        return endpoint?.let { opts.workingOn(cat.inputType(it), held) } ?: opts
    }

    // A unique field (issue #1851): asked about as it is left, of the picked user's forms.
    val uniqueChecks = useUniqueChecks(
        client = picked?.client, userRef = picked?.ref,
        pathOf = { traitId, field ->
            val type = catalog?.let { cat -> endpoint?.let { cat.inputType(it) } }
            drawnEntryField(type, values, GDF.entries, traitId, field, optsFor(values))
        },
    ) { path ->
        uniqueAskInEntries(values, path) { s -> entryDataType(catalog?.let { cat -> endpoint?.let { cat.inputType(it) } }, GDF.entries, s) }
    }

    // A counter's field (issue #1849): given its id, from the picked user's client, once the form draws it -- as its section
    // is added, or as an answer asks for it (issue #2112) -- unless its counter gives ids when the form is saved (issue
    // #1852), when the field is left to the server and not drawn.
    val counterIds = useCounterIds(
        catalog?.let { cat -> endpoint?.let { cat.inputType(it) } }, values, updateValues,
        ::optsFor, picked?.client,
    )

    useEffect(picked?.userId) {
        val user = picked
        catalog = null
        endpoint = null
        values = emptyMap()
        failures = null
        revalidate = false
        runError = null
        refusedSave = null
        loadError = null
        if (user == null) {
            loadingSchema = false
            return@useEffect
        }
        latestPick.current = user.userId
        loadingSchema = true
        createForUserScope.launch {
            try {
                val fetched = fetchFormEndpoint(HttpMethod.POST.name, GEP.formDocCreate, user.client)
                // Drop a result a newer pick has superseded, so a slow fetch cannot leave one client's form under
                // another user's name (issue #715 review). The current pick owns `loadingSchema`.
                if (latestPick.current == user.userId) {
                    catalog = fetched
                    endpoint = findFormCreateEndpoint(fetched.endpoints)
                    loadError = null
                    loadingSchema = false
                }
            } catch (e: Throwable) {
                if (latestPick.current == user.userId) {
                    loadError = userFacingError(e)
                    loadingSchema = false
                }
            }
        }
    }

    useFocusOnFailure(focusRequest, failures)

    div {
        className = ClassName("card wide")
        h1 { +"Create a form for a user" }
        // Back to the listing the page was opened from, carrying its filter and sort (the shared helper).
        formsBackToListing()

        // Step one: the user picker (the shared [FormUserPicker], issue #727). Kept visible after a pick so the
        // admin can change who the form is for; a pick drives the schema load above, and clearing it (onPick
        // null) resets the form.
        FormUserPicker { onPick = { picked = it } }

        val user = picked
        val cat = catalog
        val ep = endpoint
        when {
            user == null -> p {
                className = ClassName("subtitle")
                +"Choose the user this form is for. The form is built with — and owned in — that user's client."
            }
            loadingSchema -> p {
                className = ClassName("subtitle")
                +"Loading…"
            }
            loadError != null -> errorText("Couldn't load the form for this user's client.", loadError!!)
            cat == null || ep == null -> p {
                className = ClassName("subtitle")
                +("${user.client} defines no form to create — a client declares the traits its " +
                    "forms are built from, and this one declares none yet.")
            }
            else -> {
                val inputType = cat.inputType(ep)
                p {
                    className = ClassName("subtitle")
                    +("Creating a form for ${userPickLabel(user.name, user.username, user.shownAddress)} in " +
                        "${user.client}. Add a section for each trait it should have, then create it.")
                }

                SchemaForm {
                    type = inputType
                    this.values = values
                    editable = true
                    friendly = true
                    cfacts = cat.cfacts
                    countersOnSave = cat.countersOnSave
                    // No section of a trait a new form may not hold (issue #2065).
                    traitsNotOffered = cat.notAtCreation
                    fieldLayouts = cat.fieldLayouts
                    // The fields the page answers itself, not the form (issue #762): the one list both create pages use.
                    omit = formCreateOmittedFields
                    this.failures = withServerFailures(
                        failures, uniqueChecks.failures, refusedInEntries(refusedSave, inputType, values, GDF.entries),
                    )
                    onChange = { values = it }
                    onFieldCommit = { path -> uniqueChecks.left(path) }
                    onFieldEdit = { path ->
                        failures?.let { current ->
                            failures = current.clearedAt(path).ifEmpty { null }
                            revalidate = true
                        }
                    }
                }

                div {
                    className = ClassName("row")
                    Button {
                        type = "primary"
                        loading = running
                        onClick = {
                            val check = checkInput(inputType, values, workedOut = optsFor(values).workedOut)
                            failures = check.failures
                            revalidate = false
                            val payload = check.payload
                            if (payload == null) {
                                focusRequest += 1
                            } else {
                                running = true
                                runError = null
                                uniqueChecks.saving()
                                refusedSave = null
                                val launched = routeParams()
                                createForUserScope.launch {
                                    try {
                                        // With the tokens of the ids the page asked for (issue #1849).
                                        val made = AdminApi.createFormForUser(user.ref, withCounterTokens(payload, counterIds.tokens))
                                        val newId = made[GDF.gedraId] as? String
                                        // The ids counters gave it at save (issue #1852), for the listing to name.
                                        val givenIds = givenIdsOf(cat, ep, made)
                                        // Back to the listing this page was launched from -- its search, sort and
                                        // chosen client as they were -- flashing the new row (issue #663), through the
                                        // one shared create return (issue #758: only while the user is still here).
                                        // Not to the user's client's listing (#762 review): that silently switched the
                                        // admin's Client selector to a client they never chose, and the cross-client
                                        // view shows the row anyway, with its Client column saying whose it is; a
                                        // listing that cannot show it says the form was created. No running=false:
                                        // this navigation unmounts the page.
                                        formsCreateReturn(launched, routeParams(), newId, givenIds = givenIds)?.let { navigate(it) }
                                    } catch (e: Throwable) {
                                        runError = if (uniqueChecks.refused(e)) {
                                            null
                                        } else {
                                            refusedSave = RefusedSave(values, refusedFailures(e))
                                            saveError(e) { entryFailureText(inputType, values, GDF.entries, it, cat.formOpts(entryLabel)) }
                                        }
                                        running = false
                                    }
                                }
                            }
                        }
                        +"Create form"
                    }
                }

                if (revalidate) {
                    p {
                        className = ClassName("form-stale")
                        +"Edited since the last check — choose Create form to check it again."
                    }
                }

                failures?.let { fs ->
                    formFailureSummary(
                        fs, appConfig().envAuthDebug, formTraitLayouts(inputType, cat.fieldLayouts),
                        defaultSummary = LAYSTR.defaultCreateSummary,
                        defaultHint = LAYSTR.defaultCreateHint,
                    )
                }

                counterIds.error?.let { errorText("Couldn't get this form's id.", it) }
                (runError ?: refusedAtField.takeIf { uniqueChecks.refusedShown })?.let { errorText("Couldn't create the form.", it) }
            }
        }
    }
}
