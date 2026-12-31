package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.schema.LAYSTR
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.clearedAt
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import react.FC
import react.Props
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.h1
import react.dom.html.ReactHTML.p
import react.useEffectOnce
import react.useState
import web.cssom.ClassName

/** Coroutine scope for the new-form page's suspend calls (the endpoint fetch and the create request). */
private val formScope = MainScope()

/**
 * A page for **creating a form document**: it fills the endpoint's client-scoped input schema through the same
 * schema-driven [SchemaForm] the endpoint catalog uses, then posts it (issue #408). The gedra-form helpers it
 * shares with the list page -- endpoint discovery -- live in `GedraForms.kt`.
 *
 * A successful create returns to the My forms listing with the new row flashed (issue #663), the same
 * confirmation the edit form's save gives, rather than a separate in-place screen.
 *
 * Where the catalog is a developer tool over *every* endpoint, this is one endpoint with the scaffolding
 * removed: no method/path heading, no raw-schema views, no request-JSON editor. What stays is the part a person
 * filling in a form needs -- the fields, the validation, and the jump-to-failure.
 */
// The create and edit pages are siblings -- both a card of state, a schema-driven form, and a save -- so their
// state block and SchemaForm setup read alike. That resemblance is inherent to two React components doing the
// same shape of thing; deduping it would need a state holder that reads worse than the likeness, so the
// duplicated-fragment inspection is suppressed rather than chased (issue #671 follow-up).
@Suppress("DuplicatedCode")
val NewFormPage = FC<Props> {
    var endpoint by useState<EndpointInfo?>(null)
    var catalog by useState<Catalog?>(null)
    val valuesState = useState<Map<String, Any?>>(emptyMap())
    var values by valuesState
    val updateValues = valuesState.component2()
    var failures by useState<List<SchFailure>?>(null)
    // Set when a field is edited after a check, so the page can say what is on screen predates the last check --
    // the same three-state honesty the catalog keeps (never / checked-clean / checked-then-edited).
    var revalidate by useState(false)
    // Bumped by a check that found something, to send focus to the first failing field. A counter rather than an
    // effect on `failures`, so clearing a failure by editing does not steal focus out of the field being fixed.
    var focusRequest by useState(0)
    var running by useState(false)
    var runError by useState<DisplayError?>(null)
    // The save the server refused, whose fields the form marks (issue #2111).
    var refusedSave by useState<RefusedSave?>(null)
    var loadError by useState<DisplayError?>(null)
    // Named to avoid colliding with the `Button { loading = running }` prop below: an unqualified `loading`
    // inside that builder resolves to this local and fires its setter on every render — an infinite loop.
    var loadingSchema by useState(true)
    // Whether the caller may create for another user -- an administrator or an editor (issues #727, #1433) -- and
    // who they picked. The form is still built in the caller's own client, so the picker only chooses whose form it
    // is; absent is the ordinary self-create. Defaults off, so an ordinary caller (and any failure to read the home
    // config) gets no picker.
    var createsForOthers by useState(false)
    var pickedUser by useState<AdminUser?>(null)
    // The page's data grids (issue #1885), saved before the create.
    val drafts = useTableDrafts()

    useEffectOnce {
        // Whether to offer the create-for-user picker (issue #727): its own coroutine, never awaited before the
        // form loads (issue #727 review) -- it only decides whether a picker is drawn, so neither its latency nor
        // a stall may hold the create on "Loading…". The picker appears when the answer lands; a failure hides it.
        formScope.launch { createsForOthers = apiResult { createsFormsForOthers(HomeApi.fetchConfig()) }.valueOr(false) }
        formScope.launch {
            try {
                // Just this one endpoint's closure, resolved to the caller's own client-scoped copy of the bare
                // create path (issue #552) -- the schema is already narrowed to what this client supports (a
                // control cannot offer a trait the client removed), and the page fetches only what it renders
                // rather than the whole catalog to discover its path. The finder still validates the one result.
                val fetched = SchemaCatalogApi.fetchEndpoint(HttpMethod.POST.name, GEP.formDocCreate, resolveClient = true)
                catalog = fetched
                endpoint = findFormCreateEndpoint(fetched.endpoints)
                loadError = null
            } catch (e: Throwable) {
                loadError = userFacingError(e)
            } finally {
                loadingSchema = false
            }
        }
    }

    useFocusOnFailure(focusRequest, failures)

    val entryLabel = useShellFacts().entryLabel
    /** How the form is drawn when it holds [held], its computed values worked out from them (issue #2126). */
    fun optsFor(held: Map<String, Any?>): FormOpts {
        val cat = catalog ?: return FormOpts()
        val opts = cat.formOpts(entryLabel)
        return endpoint?.let { opts.workingOn(cat.inputType(it), held, FormTables(drafts)) } ?: opts
    }

    // A unique field (issue #1851): asked about as it is left, for whoever the form is being made for.
    val uniqueChecks = useUniqueChecks(
        userRef = pickedUser?.ref,
        pathOf = { traitId, field ->
            val type = catalog?.let { cat -> endpoint?.let { cat.inputType(it) } }
            drawnEntryField(type, values, GDF.entries, traitId, field, optsFor(values))
        },
    ) { path ->
        uniqueAskInEntries(values, path) { entryDataType(catalog?.let { cat -> endpoint?.let { cat.inputType(it) } }, GDF.entries, it) }
    }

    // A counter's field (issue #1849): given its id once the form draws it -- as its section is added, or as an answer asks
    // for it (issue #2112) -- unless its counter gives ids when the form is saved (issue #1852), when the field is left to
    // the server and not drawn.
    val counterIds = useCounterIds(
        catalog?.let { cat -> endpoint?.let { cat.inputType(it) } }, values, updateValues, ::optsFor,
    )

    div {
        className = ClassName("card wide")
        h1 { +"New form" }

        val cat = catalog
        val ep = endpoint
        when {
            loadingSchema -> p {
                className = ClassName("subtitle")
                +"Loading…"
            }
            loadError != null -> errorText("Couldn't load the form.", loadError!!)
            cat == null || ep == null -> {
                formsBackToListing()
                p {
                    className = ClassName("subtitle")
                    +("This account's surface has no form to create. A client defines the traits its forms are " +
                        "built from; yours declares none yet.")
                }
            }
            else -> {
                formsBackToListing()
                val inputType = cat.inputType(ep)
                p {
                    className = ClassName("subtitle")
                    +("Add a section for each trait this form should have, fill it in, and create the form." +
                        if (createsForOthers) " Leave the user blank to create it for yourself." else "")
                }

                // Create for another user (issue #727), an administrator's or an editor's (issue #1433): the picker
                // chooses whose form it is; the form itself is still built in this client's rules. Blank creates it
                // for the caller.
                if (createsForOthers) {
                    FormUserPicker {
                        onPick = {
                            pickedUser = it
                            // What a save was refused for was said of the user before.
                            runError = null
                            refusedSave = null
                        }
                    }
                }

                TableDraftsContext.Provider {
                    value = drafts
                    SchemaForm {
                        type = inputType
                        this.values = values
                        editable = true
                        // Friendly data-entry presentation: fields labeled by title/humanized key, and the derived
                        // system fields (entryId, source, the audit stamps) hidden rather than shown read-only.
                        friendly = true
                        // The caller's delivered cfacts (issue #564), so a g-visibleWhen field this caller should
                        // not see is hidden here. The backend enforces the condition regardless of what is drawn.
                        cfacts = cat.cfacts
                        countersOnSave = cat.countersOnSave
                        // No section of a trait a new form may not hold (issue #2065).
                        traitsNotOffered = cat.notAtCreation
                        // The per-type layouts (issue #586): a field's label/description come from the layout for
                        // its type, cascading over the schema's title/description. Joined by type name inside the form.
                        fieldLayouts = cat.fieldLayouts
                        // The fields the page answers itself, not the form (issues #727, #762): the one list both
                        // create pages use; each defaults absent.
                        omit = formCreateOmittedFields
                        this.failures = withServerFailures(
                            failures, uniqueChecks.failures, refusedInEntries(refusedSave, inputType, values, GDF.entries),
                        )
                        onChange = { values = it }
                        // Clearing on edit rather than re-checking: a field being corrected must not keep showing the
                        // complaint about what it used to hold, and dropping the last failure returns to null (not an
                        // empty list), because empty draws the ✓ that an unchecked edit has not earned.
                        onFieldCommit = { path -> uniqueChecks.left(path) }
                        onFieldEdit = { path ->
                            failures?.let { current ->
                                failures = current.clearedAt(path).ifEmpty { null }
                                revalidate = true
                            }
                        }
                    }
                }

                // The create itself, from [sending]: the form's values with any grid's new file in its field.
                fun createWith(sending: Map<String, Any?>) {
                    val check = checkInput(inputType, sending, workedOut = optsFor(sending).workedOut)
                    failures = check.failures
                    revalidate = false
                    val payload = check.payload
                    if (payload == null) {
                        // Something failed: show it, and send focus to the first problem rather than
                        // making it be hunted for.
                        focusRequest += 1
                        running = false
                    } else {
                        running = true
                        runError = null
                        uniqueChecks.saving()
                        refusedSave = null
                        // The address this create was launched under (#758 review): the return carries *this*
                        // listing context home, and only while the user is still here.
                        val launched = routeParams()
                        formScope.launch {
                            try {
                                // Create for the picked user when an admin chose one (issue #727); absent
                                // is the ordinary self-create.
                                // With the tokens of the ids the page asked for (issue #1849).
                                val sent = withCounterTokens(payload, counterIds.tokens)
                                val body = pickedUser?.let { formForUserBody(it.ref, sent) } ?: sent
                                val response = SchemaCatalogApi.invoke(ep, body)
                                // Back to the listing (issue #663), flashing the new row -- the same
                                // confirmation the edit form's save gives (issue #592) -- rather than an
                                // in-place screen, and to the *same* listing the create was launched from
                                // (issue #669): the originating search and sort ride in the address. The one
                                // shared return (issue #758), flagged as a create so a row the active
                                // filter excludes is announced rather than silently absent. No
                                // running=false here: this navigation unmounts the page.
                                val item = response[EP.item].toJsonMapOrEmpty()
                                val newId = item[GDF.gedraId] as? String
                                // The ids counters gave it at save (issue #1852), for the listing to name.
                                val givenIds = givenIdsOf(cat, ep, item)
                                formsCreateReturn(launched, routeParams(), newId, givenIds = givenIds)?.let { navigate(it) }
                            } catch (e: Throwable) {
                                // Only the failure path stays on the page, so re-enable the button here
                                // rather than in a finally that would run after a create has navigated away.
                                runError = if (uniqueChecks.refused(e)) {
                                    null
                                } else {
                                    refusedSave = RefusedSave(sending, refusedFailures(e))
                                    saveError(e) { entryFailureText(inputType, sending, GDF.entries, it, cat.formOpts(entryLabel)) }
                                }
                                running = false
                            }
                        }
                    }
                }

                div {
                    className = ClassName("row")
                    Button {
                        type = "primary"
                        loading = running
                        onClick = {
                            // A grid's unsaved rows first (issue #1885): each saved as its new file, set in its field.
                            // Busy from the click, through the grids' uploads, so a second click cannot create twice.
                            if (!running && drafts.beginSave()) {
                                running = true
                                runError = null
                                formScope.launch {
                                    val flushed = try {
                                        drafts.flushAll()
                                    } catch (e: Throwable) {
                                        runError = userFacingError(e)
                                        running = false
                                        return@launch
                                    } finally {
                                        drafts.endSave()
                                    }
                                    val refusal = flushed.refusal
                                    if (refusal != null) {
                                        runError = DisplayError.expected(refusal)
                                        running = false
                                    } else {
                                        val current = applyTableUpdates(values, flushed.updates)
                                        if (flushed.updates.isNotEmpty()) values = current
                                        createWith(current)
                                    }
                                }
                            }
                        }
                        +"Create form"
                    }
                }

                // The one state the form cannot vouch for: edited since the last check, so neither the ✓ nor the
                // failures on screen are current. Announced, because a blank result reads as "nothing wrong".
                if (revalidate) {
                    p {
                        className = ClassName("form-stale")
                        +"Edited since the last check — choose Create form to check it again."
                    }
                }

                // The failure summary (issue #641): off debug, a single prompt -- the fields are already marked
                // inline -- and the internal list only when the frontend is in debug. Both strings default here
                // and are overridable through the created type's layout.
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
