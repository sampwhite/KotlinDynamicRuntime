package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.context.timed
import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.counter.CounterService
import com.dynamicruntime.common.counter.CounterTokens
import com.dynamicruntime.common.counter.counterTokensShape
import com.dynamicruntime.common.datafile.DataFileLinks
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.ListPage
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.defaultListLimit
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.workflow.ApprovalEdits
import com.dynamicruntime.common.gedra.workflow.ApprovalRemovals
import com.dynamicruntime.common.gedra.workflow.CTAK
import com.dynamicruntime.common.gedra.workflow.CTKF
import com.dynamicruntime.common.gedra.workflow.CTKQ
import com.dynamicruntime.common.gedra.workflow.DrawnFTypes
import com.dynamicruntime.common.gedra.workflow.FSV
import com.dynamicruntime.common.gedra.workflow.FormWorkflowSummary
import com.dynamicruntime.common.gedra.workflow.OwnerOnly
import com.dynamicruntime.common.gedra.workflow.PFO
import com.dynamicruntime.common.gedra.workflow.RCF
import com.dynamicruntime.common.gedra.workflow.RowCfacts
import com.dynamicruntime.common.gedra.workflow.SWF
import com.dynamicruntime.common.gedra.workflow.SingletonWorkflows
import com.dynamicruntime.common.gedra.workflow.TraitLocks
import com.dynamicruntime.common.gedra.workflow.TraitReadRules
import com.dynamicruntime.common.gedra.workflow.TraitWriteRules
import com.dynamicruntime.common.gedra.workflow.WAGG
import com.dynamicruntime.common.gedra.workflow.WCOL
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WaitingSteps
import com.dynamicruntime.common.gedra.workflow.withoutAssignees
import com.dynamicruntime.common.gedra.workflow.WfColumnCategory
import com.dynamicruntime.common.gedra.workflow.WfDeclared
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfEventType
import com.dynamicruntime.common.gedra.workflow.WfPhase
import com.dynamicruntime.common.gedra.workflow.WfTask
import com.dynamicruntime.common.gedra.workflow.WorkflowAggregate
import com.dynamicruntime.common.gedra.workflow.WorkflowApprovals
import com.dynamicruntime.common.gedra.workflow.WorkflowAudience
import com.dynamicruntime.common.gedra.workflow.WorkflowEngagement
import com.dynamicruntime.common.gedra.workflow.WorkflowFormFacts
import com.dynamicruntime.common.gedra.workflow.WorkflowPhases
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.gedra.workflow.WorkflowTaskJudge
import com.dynamicruntime.common.gedra.workflow.collectsFtype
import com.dynamicruntime.common.gedra.workflow.ctaKeywordWords
import com.dynamicruntime.common.gedra.workflow.engagedWorkflowIds
import com.dynamicruntime.common.gedra.workflow.formStatusOf
import com.dynamicruntime.common.gedra.workflow.formWorkflowsOf
import com.dynamicruntime.common.gedra.workflow.matchesKeywordSearch
import com.dynamicruntime.common.gedra.workflow.matchesWorkflowKeyword
import com.dynamicruntime.common.gedra.workflow.noWorkflowView
import com.dynamicruntime.common.gedra.workflow.resolveWorkflowView
import com.dynamicruntime.common.gedra.workflow.saveWorkflow
import com.dynamicruntime.common.gedra.workflow.stepTakeEndpoints
import com.dynamicruntime.common.gedra.workflow.storedTaskFacts
import com.dynamicruntime.common.gedra.workflow.taskEntriesOf
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SchTypeBuilder
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.AdminRules
import com.dynamicruntime.common.user.AuthUserRow
import com.dynamicruntime.common.user.ReadScopeRules
import com.dynamicruntime.common.user.UserFieldUsers
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.refreshActingRoles
import com.dynamicruntime.common.util.fmt
import com.dynamicruntime.common.util.getOptBool
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.jsonMapOrNull
import com.dynamicruntime.common.util.toOptStr

// `GEP` (the endpoint paths and response type-names) now lives in `base/kernel` (GedraConstants.kt) so the
// front end can name them too (issue #393); this file's references resolve unchanged, same package.

/**
 * The endpoints over stored gedra data -- create a form document, read one, list them (issue #310), delete
 * one (#326), and patch several at once (#337).
 *
 * They sit in the **`gedra`** section, which is login-gated (`SectionAccess.userSections`). That is the whole
 * of the level check, and it is deliberately not more: how far a caller reaches is a *scope* question rather
 * than a privilege one, and `ReadScopeRules.forCaller` answers it -- an ordinary user reaches their own
 * documents, an administrator their client's (narrowed to their organization if they have one), and an
 * administrator holding `allClients` reaches everything. One surface serves all of them, which is why there is
 * no second listing endpoint behind an admin section.
 *
 * This is the endpoint `ReadScopeRules` has been waiting for. Its own note says the own-user width had no
 * surface reaching it and would arrive with "the first ordinary endpoint over an owned table". This is that
 * endpoint, and the width is now exercised by a caller rather than only by a test.
 *
 * ### These are the **shared** copies, and they publish global schema
 *
 * Every endpoint here also exists per client, at a path naming one -- `/gedra/acme/formDoc/create` beside
 * `/gedra/formDoc/create` (issue #387). The difference is not cosmetic and matters most to whoever builds a
 * form:
 *
 *  - **Here**, the published input type is **global**, because one path serves every client and
 *    `RequestService` caches resolved types by path. A client's narrowing is enforced only where the entry is
 *    *stored*, so a form built from this schema offers choices a client has removed and finds out on save.
 *  - **On a client's own path**, the published type is that client's, so what is advertised is what is
 *    enforced, and a control cannot offer what the client removed.
 *
 * **So a UI must reach the *client's* path, not the bare shared one.** `GET /schema/endpoints` already answers
 * with the caller's own client's paths -- an `acme` user is shown `/gedra/acme/...` and *not* the shared one --
 * so a form built from a catalog entry and posted to the `path` it carries is client-scoped by construction.
 * `GEP` now lives in `base/kernel` (issue #393), so a frontend *can* name these paths; the safe way to use one
 * is `clientPath(GEP.formDoc, client)`, which builds that client's surface. Posting the bare `GEP.formDoc` is
 * the mistake this warns about -- it silently selects the global schema, and the symptom looks like a backend
 * fault rather than a wrong path.
 *
 * An `allClients` holder can ask for one client's surface with the catalog's `client` filter.
 */
/**
 * One stored row's wire map with the client's computed display values (issue #537) and its trait names (issue #1543)
 * attached. The list path inlines the same thing over a page; this is the single-read counterpart, so a form opened
 * directly presents the same columns, and names its traits the same way, as a listing does.
 */
private fun withDisplayValues(cxt: KdrCxt, row: GedraDataRow): Map<String, Any?> {
    val out = row.toJsonMap() +
        (GDF.displayValues to computeDisplayValues(
            cxt, row, SchemaService.get(cxt).listingColumnsFor(cxt, cxt.client), cxt.client,
        )) +
        (GDF.traitNames to rowTraitNames(row, traitNamesByClient(cxt, listOf(row))))
    // The files its fields name (issue #1838), and the users (issue #1937), when it names any.
    val files = DataFileLinks.filesOf(cxt, row)
    val users = UserFieldUsers.namesOf(cxt, row)
    return out + (if (files.isEmpty()) emptyMap() else mapOf(GDF.files to files)) +
        (if (users.isEmpty()) emptyMap() else mapOf(GDF.users to users))
}

/**
 * How many of the caller's most-recent documents a field-value suggestion list scans (issue #581). A suggestion
 * list is a convenience, not a report: scanning the most recent this many surfaces the values a person is
 * likely reaching for, and bounds the work so the endpoint stays cheap enough to answer a keystroke.
 */
private const val fieldValueScanCap = 2000

// Theme: #CLCPY.
fun gedraSchema(cxt: KdrCxt): SchModule = schemaModule(cxt, GEP.gedraNamespace) {
    val formDoc = GedraDataType.formDoc
    val docType = GU.gedraName(formDoc)
    GedraDataRow.defineType(this, formDoc)

    // Creation takes the same type it returns. Everything but `entries` is `g-derived`, so the input
    // projection leaves a caller supplying exactly the part that is theirs -- and a client that echoes a whole
    // document back (which is how every form works) has its derived fields dropped rather than refused.
    itemEndpoint(
        GEP.formDocCreate,
        "Creates a form document carrying the supplied entries, and answers with it as stored. A field a counter fills " +
            "that an entry leaves out is given the counter's next id.",
        HttpMethod.POST,
        outputRef = docType,
        // The sent shape, not the stored one: they differ by `allowAdditionalTraits` and the on-behalf `user`,
        // which are instructions about this write and have no place in what a document *is* (issues #379, #727).
        inputRef = GU.inputName(formDoc),
        // The form surface a client's own application calls, so it is part of the published API (issue #489);
        // the per-client copies inherit this. Marks are on the five here at once, so the set reads as one
        // decision. `needsClientConfig` is the sync opt-in (issue #618): a form document is validated against
        // the client's configured schema, so the node runs current config before serving one -- the whole form
        // surface carries it, for the same reason the publicApi marks do.
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val entries = request[GDF.entries].toJsonListOfMaps()
        // Before the owner's context is made from `c`, so it has them (issue #1849).
        CounterTokens.bind(c, request[CTR.counterTokens])
        // On-behalf create (issue #727): when `user` names someone else, an admin creates the form for them,
        // owned in their scope, the caller left as the actor; absent or self, this is `c` unchanged.
        val ownerCxt = createForUserCxt(c, request)
        val row = GedraDataService.get(ownerCxt)
            .createGedra(ownerCxt, formDoc, entries, request.getOptBool(GDF.allowAdditionalTraits) == true)
        // What the caller may read of it (issue #2077): a trait filled in on creation may be one they may not.
        TraitReadRules.shown(c, row).toJsonMap()
    }

    itemEndpoint(
        GEP.formDoc,
        "Fetches one form document by its gedra id.",
        HttpMethod.GET,
        outputRef = docType,
        inputFields = {
            field(GDF.gedraId, "Id of the form document to fetch.", required = true)
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val fullId = request[GDF.gedraId].toOptStr()
            ?: throw KdrException.mkInput("A ${GDF.gedraId} is required.")
        val row = GedraDataService.get(c).queryGedra(c, fullId, formDoc, ReadScopeRules.forCaller(c))
        // Absent, disabled, the wrong kind and out of scope all arrive here as null, and all leave as 404 --
        // see `GedraDataService.queryGedra` for why the last of those must not be distinguishable.
            ?: throw KdrException("No form document '$fullId'.", code = EXC.notFound)
        // Without the traits the caller may not read (issue #2077), before anything is worked out from it.
        withDisplayValues(c, TraitReadRules.shown(c, row))
    }

    // What a delete answers with. Not the document: a caller who has just deleted something does not want it
    // handed back looking exactly like a live one, since the type carries no `enabled` to tell them apart.
    type(GEP.deletedGedra) {
        type = SCT.kObject
        description = "Confirmation that a gedra was deleted."
        property(GDF.gedraId, "Id of the gedra that was deleted.", required = true)
    }

    // Shares a URL with `GET /gedra/formDoc` and differs only by verb, which is what the method is for
    // (issue #335). `KdrEndpoint.collationKey` is already `path:method`, so two endpoints on one path is
    // routine. The input travels as query params rather than a body, like the GET's -- see [HttpMethod.DELETE]
    // for why nothing here sends a DELETE body.
    generalEndpoint(
        GEP.formDoc,
        "Deletes a form document, so that it is no longer readable or listed.",
        HttpMethod.DELETE,
        outputRef = GEP.deletedGedra,
        inputFields = {
            field(GDF.gedraId, "Id of the form document to delete.", required = true)
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val fullId = request[GDF.gedraId].toOptStr()
            ?: throw KdrException.mkInput("A ${GDF.gedraId} is required.")
        // Absent, already deleted, the wrong kind and out of scope all answer false and all leave as 404 --
        // the same four-into-one the read makes, so trying to delete something reveals no more than trying to
        // read it. A second delete is therefore a 404 rather than a quiet success, which says plainly that
        // there was nothing there rather than implying this call is what removed it.
        if (!GedraDataService.get(c).deleteGedra(c, fullId, formDoc, ReadScopeRules.forCaller(c))) {
            throw KdrException("No form document '$fullId'.", code = EXC.notFound)
        }
        mapOf(GDF.gedraId to fullId)
    }

    // The listing's stable input, as a named type so a per-client copy can carry that client's search fields
    // (issue #538). Only the fields authored here are stable; the search fields for each scope are generated
    // from its usage rules and merged onto this type at boot (see `augmentFormDocsQuery`).
    type(GEP.formDocsQuery) {
        type = SCT.kObject
        description = "The forms-listing query: paging, an optional user filter, and a client's search fields."
        property(EP.offset, "How many documents to skip before this page; 0 for the first page.") {
            type = SCT.integer
            // Empty means the default rather than a 400, and a page never starts before the beginning.
            // (A query param arrives as text; an integer coerces from one by default.)
            emptyIsAbsent = true
            minimum = 0
            default = 0
        }
        // Confine the search to one user -- a userId or an email (issue #545). Shown only to a caller who
        // ranks at admin (`g-visibleWhen`), since an ordinary user reaches only their own rows and the
        // param would name nobody else; the handler enforces the same, resolving the ref within the
        // caller's read scope, so an ordinary caller who sends it can still only ever name themselves.
        property(EI.user, "Confine the search to one user -- a userId or an email. Defaults to you.") {
            emptyIsAbsent = true
            visibleWhen = CFACTS.hasAdminLevel
        }
        // Confine the listing to one client (issue #668) -- the cross-client counterpart of the `user` filter.
        // Honored only for an `allClients` caller, whose scope spans clients; for anyone else the handler ignores
        // it, since their scope cannot widen to a client they are not in. So it is shown only to such a caller
        // (`g-visibleWhen` on `isDeploymentAdmin`, issue #1000), as a choice of the clients they may name -- before
        // that cfact existed it was shown to any admin. The forms page draws its own control on the same fact.
        property(EI.client, "Confine the listing to one client. Honored only for a caller who sees across clients.") {
            emptyIsAbsent = true
            clientAttribute()
            visibleWhen = CFACTS.isDeploymentAdmin
        }
        // The free-text term (issue #562): one box that searches every text field at once, so a caller need
        // not know which column holds the value they remember. ANDed with any per-field filters also sent.
        property(EI.q, "Free text matched against every text search field (any field, case-insensitive substring).") {
            emptyIsAbsent = true
        }
        // Whether to attach the per-row owner block (issue #591): off unless asked, so the owner lookup and the
        // extra payload happen only where a caller draws the User column. Admin-only like the `user` filter --
        // an ordinary caller's rows are all their own, so there is nobody else to name -- and gated by scope on
        // top of this in the handler, so setting it can never widen what a caller may see.
        property(EI.includeUsers, "Attach the owner (user) of each document. Defaults to false; a caller who may not see other users' documents gets nothing regardless.") {
            type = SCT.boolean
            emptyIsAbsent = true
            visibleWhen = CFACTS.hasAdminLevel
        }
        // Attach each form's state entries (issue #600): off unless asked, so the states read happens only where
        // a caller wants them. Not admin-gated -- a caller sees the state of the forms they can already see,
        // read with the same scope that admitted the row. A boolean on a GET, so it coerces from query text.
        property(GDF.withStates, "Attach each document's state entries (issue #600). Defaults to false.") {
            type = SCT.boolean
            emptyIsAbsent = true
            allowCoerce = true
        }
        property(GDF.withWorkflowSummary, "With withStates, also answer the workflow column's summary over every form the caller may see (issue #791). Defaults to false.") {
            type = SCT.boolean
            emptyIsAbsent = true
            allowCoerce = true
        }
        // Filter by the form's status (issues #695, #789): a closed choice over the statuses the column's chip
        // shows, read by the same rule (`formStatusOf`) so the two cannot disagree -- "Valid" means what a Valid
        // chip means, nothing pending or finished. Not a trait search field -- it reads the form's state, not a
        // display value -- so it is applied over the states cache before paging, and `numAvailable` counts what
        // matched. A form with no computed state matches none. Not admin-gated: a caller filters the forms they
        // can already see.
        property(
            GDF.formStatus,
            "Only forms whose status chip is this: ${FSV.valid} / ${FSV.needsInfo} / ${FSV.invalid} / " +
                "${FSV.needsReview} / ${FSV.finished}. Absent means any.",
        ) {
            emptyIsAbsent = true
            option(FSV.valid, "Valid")
            option(FSV.needsInfo, "Needs Info")
            option(FSV.invalid, "Invalid")
            option(FSV.needsReview, "Needs Review")
            option(FSV.finished, "Finished")
        }
        // Only forms with a step waiting on the caller (issue #1637): an engaged workflow whose current task is theirs
        // to take, by the rule the save and approve gates apply, judged from each form's stored state before paging.
        // Not admin-gated: a caller narrows the forms they can already see.
        property(GDF.needsMe, "Only forms with a step waiting on you: a current workflow task that is yours to take. Defaults to false.") {
            type = SCT.boolean
            emptyIsAbsent = true
            allowCoerce = true
        }
        // The workflow pages' drill-down (issue #792): only forms whose workflow cell has this workflow -- of the
        // listing's client (the chosen one, else the caller's) -- in the given state. The same kernel rule the
        // aggregate counts by, so a count and the rows it opens cannot disagree.
        property(WAGG.workflowId, "Only forms showing this normal workflow of the listing's client in their workflow column.") {
            emptyIsAbsent = true
        }
        property(WAGG.workflowState, "With workflowId: only forms in this state for it. Absent means any shown.") {
            emptyIsAbsent = true
            WAGG.drillStates.forEach { option(it.name) }
        }
        // And onto a keyword count (issue #1600): the workflow's own call to action carries the keyword. Its own pair,
        // not the keyword's search parameter, which asks of every workflow and is only on a client's own listing.
        property(WAGG.keyword, "With workflowId: only forms whose call to action in that workflow carries this search keyword.") {
            emptyIsAbsent = true
            CTAK.all.forEach { option(it) }
        }
        property(WAGG.keywordWhose, "With workflowKeyword: `mine`, one you may act on now, or `any`, whoever may. Defaults to any.") {
            emptyIsAbsent = true
            option(CTKQ.mine)
            option(CTKQ.any)
        }
        // The sort (issue #666): a column to order by -- a display column, or a fixed one -- and a
        // direction. Absent means the default (most recently written first). Not admin-gated: any caller may
        // order the rows they can already see (`${GSORT.owner}` and `${GSORT.client}` are admin/allClients-only,
        // as their columns are, and are ignored otherwise). Open text, since a display column is a client's own name;
        // an unknown column falls back to the default order rather than faulting a stale bookmark.
        property(
            GSORT.sort,
            "Order by this column: a display column, `${GSORT.displayColumnPrefix}<column>`, or `${GSORT.updated}` / " +
                "`${GSORT.created}` / `${GSORT.contains}` / `${GSORT.owner}` (admin-only) / `${GSORT.client}` (allClients-only) / " +
                "`${GSORT.yourTurn}` (how many of a form's steps wait on the caller). Defaults to most recently written.",
        ) {
            emptyIsAbsent = true
        }
        property(GSORT.sortDir, "Sort direction. Defaults to ascending when a column is named.") {
            emptyIsAbsent = true
            option(GSORT.asc, "Ascending")
            option(GSORT.desc, "Descending")
            openOptions()
        }
    }

    // The workflow column's summary (issue #791): the workflows to offer, with what each row needs to draw them.
    type(WCOL.summaryWorkflowType) {
        type = SCT.kObject
        description = "One workflow the forms listing's workflow column may show."
        listedWorkflowFields()
        property(WCOL.explanations, "Each eligibility test's id and its explanation, resolved.", required = true) {
            type = SCT.kObject
            additionalProperties = true
        }
        property(WCOL.lastTask, "The workflow's last task, where a finished workflow's link lands.", required = true)
        // A highlighted Start (issue #1690), for the page's classification.
        property(WCOL.highlightStart, "Whether the workflow highlights its Start; present only when it does.") { type = SCT.boolean }
        // Why an engaged form's link to a frozen workflow waits (issue #1598).
        property(WCOL.opensAt, "When a workflow frozen before its relevancy window opens does.") { format = SFMT.dateTime }
        property(WCOL.closedAt, "When a workflow frozen after its relevancy window closed did.") { format = SFMT.dateTime }
    }
    // Which user a listing is confined to (issue #1095), as the listing's summary says them.
    type(GEP.scopeUserType) {
        type = SCT.kObject
        description = "The user a listing is confined to: who the request's `user` was resolved to."
        identifiedUserBlockProperties()
    }
    // One of the listing's columns (issue #1323), with the presentation its cells read through.
    type(GEP.listingColumnType) {
        type = SCT.kObject
        description =
            "One column of the forms listing: its name, the trait it reads, its header, its kind, its presentation, and its choices."
        property(
            UF.columnId,
            "The column's name: its own (issue #1490), else the trait id. Each row's display value for it carries the same " +
                "name, and its search parameters and sort are named from it.",
            required = true,
        )
        property(UF.traitId, "The trait the column reads.", required = true)
        property(UF.label, "The column header.", required = true)
        property(UF.kind, "What the column's value is, and so how it sorts and searches.", required = true) { options(UsageKind.entries) }
        property(UF.presentation, "A string script over the trait's data, with the column's value as `value`, that the cell reads through. Absent shows the value -- relative to now for a date.")
        property(UF.width, "How much room the column wants (issue #1855): `narrow` or `wide`. Absent is `normal`.") { options(ColumnWidth.entries) }
        property(
            UF.choices,
            "What the column's value can be (issue #1500), in order, when it is a single field that offers choices or is a " +
                "boolean: what its filter suggests, and, with no presentation, the label its cells show. Its search matches a " +
                "value or its label, and it sorts in this order. Absent when there are none.",
        ) {
            type = SCT.array
            items {
                type = SCT.kObject
                property(UF.value, "The stored value.", required = true)
                property(UF.label, "What the column shows for it.", required = true)
            }
        }
        property(
            UF.user,
            "True when the column reads a user field (issue #1937): its value is a user id, which the listing shows as the " +
                "user's name and sorts by. No search looks in it. Absent when it does not.",
        ) { type = SCT.boolean }
    }
    // A search keyword's words for the caller (issue #1596), as the listing's summary says them.
    type(CTKF.wordsType) {
        type = SCT.kObject
        description = "A search keyword's words, as the caller's client says them."
        property(CTKF.keyword, "The keyword.", required = true)
        property(CTKF.verb, "The verb on a link to a call to action carrying it.", required = true)
        property(CTKF.filterLabel, "The label of the listing's filter for it.", required = true)
        property(CTKF.columnHeader, "A listing column's header for it.", required = true)
        property(CTKF.reportLabel, "A report's label for it.", required = true)
        property(CTKF.statusText, "The text of the form status it sets, as the Status column shows it.", required = true)
    }
    type(GEP.formDocsSummary) {
        type = SCT.kObject
        description = "What is true of everything the forms listing could return, rather than of one page."
        // Only when asked for (`withWorkflowSummary`): it is a pass over every form the caller may see.
        property(WCOL.workflows, "The workflows the listing's workflow column may show, by client then declaration order; empty means no column. Present when asked for.") {
            type = SCT.array
            items { ref(WCOL.summaryWorkflowType) }
        }
        property(GDF.scopeUser, "The user the listing is confined to, when the request named one (issue #1095).") {
            ref(GEP.scopeUserType)
        }
        property(GDF.columns, "The listing's columns, in order: one per trait-usage rule of the client (issue #1323).") {
            type = SCT.array
            items { ref(GEP.listingColumnType) }
        }
        property(GDF.ctaKeywords, "Each search keyword's words, in the caller's client's wording (issue #1596).") {
            type = SCT.array
            items { ref(CTKF.wordsType) }
        }
        property(
            GDF.ctaKeywordsByClient,
            "The same words in each other client's wording, by client id, for the rows of those clients on the page.",
        ) {
            mapOfValues {
                type = SCT.array
                items { ref(CTKF.wordsType) }
            }
        }
        property(GDF.workflowLayout, "How the client draws each row's workflows: its listing setting (issue #1599).", required = true) {
            options(WorkflowLayout.entries)
        }
        property(
            GDF.yourTurnCount,
            "How many forms of the listing's scope have a step waiting on the caller, whatever the search (issue #1599). " +
                "Present when the workflows are.",
        ) { type = SCT.integer }
    }

    listEndpoint(
        GEP.formDocs,
        "Lists the form documents the caller may see, most recently written first, a page at a time.",
        outputRef = docType,
        // Paging (issue #408): the answer carries whether more remain and the total the scope admits, so a UI
        // can page past the default limit rather than silently seeing only the first page.
        hasMore = true,
        hasNumAvailable = true,
        inputRef = GEP.formDocsQuery,
        publicApi = true,
        needsClientConfig = true,
        // The workflow column's summary (issue #791), beside the items when states are asked for.
        summaryRef = GEP.formDocsSummary,
    ) { c, request ->
        val limit = (request[EP.limit] as? Number)?.toInt() ?: defaultListLimit
        val offset = (request[EP.offset] as? Number)?.toInt() ?: 0
        val callerScope = ReadScopeRules.forCaller(c)
        // A client filter narrows an `allClients` caller's (unrestricted) scope to one client (issue #668); it is
        // ignored for anyone else, whose scope cannot widen to a client they are not in. Naming a client that is
        // not present just yields no rows, the same as a search matching nothing. On a client's own copy the path
        // has already chosen the client (issue #1575), so a filter naming another contradicts it, and is refused as
        // a gedra id naming another client is there.
        val clientFilter = (request[EI.client] as? String)?.trim()?.ifEmpty { null }?.takeIf { AdminRules.canSeeAllClients(c) }
        c.clientFromPath?.let { confined ->
            if (clientFilter != null && clientFilter != confined) {
                throw KdrException.mkInput(
                    "This endpoint is the one for the client '$confined', so it cannot list '$clientFilter'. " +
                        "Use that client's own endpoint, or the shared one.",
                )
            }
        }
        val baseScope = if (clientFilter != null) ReadScope.ofClient(clientFilter) else callerScope
        // A named user narrows further to that user -- but only within what the caller may already see (see
        // [resolveTargetUser], resolved within the client-narrowed scope); no name is the client/caller scope.
        val target = resolveTargetUser(c, request, baseScope)
        val scope = if (target == null) baseScope else ReadScope.ofUser(target.userId)
        // The client's columns, read once: they drive both the display columns (issue #537) and the search
        // parameters (issue #538). A search parameter the caller filled becomes an in-memory predicate applied
        // before paging, so the page and its `numAvailable` are both over the matched set (see `listGedras`). Each is
        // its usage rule resolved against the client's schema (issue #1508), as its query parameters were generated:
        // a column over a choice field matches a choice's label too and sorts in their order (issue #1500).
        val columns = SchemaService.get(c).listingColumnsFor(c, c.client)
        val filter = searchFilter(c, request, columns)
        // What waits on the caller in each form (issues #1637, #1597, #1599), worked out once for the listing: its sort
        // by the caller's turn, `needsMe`, a keyword search, and the page's rows all read it.
        val waiting = WaitingSteps(c)
        val svc = GedraDataService.get(c)
        val sort = gedraSortFor(c, request, columns, scope, waiting, svc)
        // The status filter (issue #695): a predicate over a row's state entries, through the same rule
        // the status column reads them by, applied by `listGedras` over the states cache before paging. The
        // schema has already settled the value: a blank is absent (`emptyIsAbsent`), anything but the three
        // options was refused, so what arrives is one of them or nothing.
        val statusWanted = request[GDF.formStatus] as? String
        val statusFilter = statusWanted?.let { wanted -> GedraStateFilter { _, states -> formStatusOf(states) == wanted } }
        // `needsMe` keeps the forms with a step waiting on the caller, a keyword search those whose waiting step carries
        // the keyword, and the page's rows say which steps those are (issues #1637, #1597).
        val needsMe = request.getOptBool(GDF.needsMe) == true
        val stateFilter = allOfStateFilters(
            listOfNotNull(
                statusFilter, workflowDrillFilter(c, request, waiting), needsMeFilter(needsMe, waiting), keywordFilter(request, waiting),
            ),
        )
        // Each row as the caller may be shown it (issue #2078): without a trait whose read rule keeps them out, before the
        // search, the sort, or the page reads it, so its columns are empty for them and its value finds nothing. Theme: #RDRUL.
        val reader = TraitReadRules.Reader(c, scope)
        val page = svc.listGedras(c, formDoc, scope, limit, offset, filter, sort, stateFilter, shownAs = reader::shownAll)
        // Attach each form's state (issue #600) only when asked. One batch read over the page's ids -- cache-
        // first off the resident states cache, the misses (a form with no state, or a cache-absent node) sharing
        // one session -- read with the same `scope` that admitted the rows, so the state a caller sees is
        // exactly the state of the forms they can already see.
        val withStates = request.getOptBool(GDF.withStates) == true
        // As a caller is shown them (issue #1354): no deleted or past-lifetime workflow's entries.
        val statesByGedra = if (withStates) svc.readShownStates(c, page.rows, scope) else emptyMap()
        // Whose turn each row's workflows are (issue #1597), with the page's owners read in one batch -- none again for
        // the owners a keyword search already read.
        if (withStates) waiting.readOwners(page.rows.map { it.userId })
        // Who owns each row, for a caller who asked for it and may see other users' documents (issues #562,
        // #591): the name and email the User column shows. Attached only when `includeUsers` is set AND the
        // caller may see past their own rows -- an ordinary caller's rows are all their own, so there is nobody
        // else to name, and a caller that will not draw the column pays for no lookup. Resolved in one scoped
        // bulk read over the page's distinct owners, confined to the caller's scope exactly as `resolveTargetUser`
        // confines the `user` parameter above: a row's stamped org can outlive its owner's move to another, and
        // the owner is then not this caller's to see even though the row is.
        val includeUsers = request.getOptBool(EI.includeUsers) == true
        val owners = if (includeUsers && AdminRules.seesOthersRows(c)) ownersOf(c, page.rows, callerScope) else emptyMap()
        // Each row's traits named as its own client names them (issue #1543), worked out once per client on the page.
        val traitNames = traitNamesByClient(c, page.rows)
        // Why each other step of a row waits (issue #1598), which the workflow cell's muted links say.
        // The workflows whose step was assigned from a trait the caller may not read (issue #2078): the person it names is
        // that trait's value, so neither the reasons nor the states the row is sent name them. Theme: #RDRUL.
        val assignedHidden = page.rows.map { row ->
            if (!withStates) emptySet()
            else waiting.assignedThroughHidden(row.gedraId, row.userId, statesByGedra[row.gedraId.fullId].orEmpty(), reader.hidden(row))
        }
        val reasons = if (withStates) {
            page.rows.mapIndexed { i, row ->
                waiting.reasons(row.gedraId, row.userId, statesByGedra[row.gedraId.fullId].orEmpty(), assignedHidden[i])
            }
        } else {
            null
        }
        // The users the rows' user fields name (issue #1937), read once for the page -- and each step's assignee the
        // cell names, who is usually one of them, but need not be: a list's other user, a field changed since.
        val userNames = UserFieldUsers.namesOfRows(c, page.rows).let { named ->
            reasons?.let { UserFieldUsers.withAssignees(c, page.rows, named, it) } ?: named
        }
        ListPage(
            page.rows.mapIndexed { i, row ->
                val display = computeDisplayValues(c, row, columns, c.client)
                val states = statesByGedra[row.gedraId.fullId].orEmpty()
                // What waits on the caller in each form (issues #1637, #1597): with `needsMe`, what the filter found, which
                // every row on the page passed through; with the states, the classification's half that state cannot
                // give, the page's owners having been read in one batch above.
                val waitingSteps = if (needsMe || withStates) waiting.of(row.gedraId, row.userId, states) else null
                row.toJsonMap() + (GDF.displayValues to display) + (GDF.traitNames to rowTraitNames(row, traitNames)) +
                    ownerFields(c, owners[row.userId]) +
                    // And why each other step waits, worked out above.
                    (
                        reasons?.let { mapOf(GDF.states to withoutAssignees(states, assignedHidden[i]), GDF.waitingReasons to it[i]) }
                            ?: emptyMap()
                    ) +
                    (waitingSteps?.let { mapOf(GDF.waitingSteps to it) } ?: emptyMap()) +
                    // The users its user fields and its steps' assignees name (issue #1937), as a single read is told
                    // the first: the page shows a form from its row when the row is on the page.
                    userNames[i].let { if (it.isEmpty()) emptyMap() else mapOf(GDF.users to it) }
            },
            page.numAvailable,
            hasMore = offset + page.rows.size < page.numAvailable,
            // The workflows the column should offer (issue #791), over everything the caller may see -- the
            // caller's own scope, not the search, the user filter or the page -- so the column does not come and
            // go as a search narrows. Only with states, which the rows are drawn from against it, and only when asked:
            // it is a pass over everything the caller may see, which a page turn, search or sort does not change.
            //
            // And whose forms these are, when the request named a user (issue #1095): the user it was resolved to
            // above, so the caller is told which of a person's users an address meant -- on every page, since it
            // is the row already in hand.
            //
            // And the columns (issue #1323), with the presentation each cell reads through: once here, not on every
            // row, and always, so a listing that matched nothing still says what its columns are -- as are the search
            // keywords' words (issue #1596), which never change with the page.
            summary = buildMap {
                if (columns.isNotEmpty()) put(GDF.columns, columns.map { ListingColumn.of(it).toMap() })
                // Each search keyword's words (issue #1596), in the caller's client's wording: the Status column's
                // Needs Review is the `review` keyword's status text.
                put(GDF.ctaKeywords, ctaKeywordWords(c))
                // And as each other client on the page says them, for its rows in the cross-client view.
                page.rows.map { it.client }.distinct().filter { it != c.client }.takeIf { it.isNotEmpty() }?.let { others ->
                    put(GDF.ctaKeywordsByClient, others.associateWith { ctaKeywordWords(c, it) })
                }
                // How the client draws each row's workflows (issue #1599): its listing setting, which the page reads.
                put(GDF.workflowLayout, SchemaService.get(c).listingDefFor(c.client).workflowLayout.name)
                if (withStates && request.getOptBool(GDF.withWorkflowSummary) == true) {
                    putAll(FormWorkflowSummary.of(c, svc.statesInScope(c, formDoc, callerScope)))
                    // And how many of the listing's forms are the caller's turn (issue #1599), whatever the search: what
                    // `needsMe` would list, for the Your turn column's header. The client's scope, not one user's.
                    put(GDF.yourTurnCount, svc.listGedras(c, formDoc, baseScope, 0, 0, stateFilter = needsMeFilter(true, waiting)).numAvailable)
                }
                target?.let { put(GDF.scopeUser, scopeUserBlock(c, it)) }
            }.ifEmpty { null },
        )
    }

    // --- field-value suggestions (issue #581) --------------------------------------------------------------

    // One suggested value for a text filter box: a `{value}` wrapper, so the listing envelope can report how
    // many distinct values matched (numAvailable) beside the capped page the box shows.
    type(GEP.fieldValueType) {
        type = SCT.kObject
        description = "One distinct value a text column takes across the caller's documents (issue #581)."
        property(UF.value, "The distinct display value.", required = true)
    }

    type(GEP.formDocUserCandidatesType) {
        type = SCT.kObject
        description = "A user a user field may name: their id and the name the caller is shown, never more."
        property(GDF.userId, "The user's id: what the field stores.", required = true)
        property(GDF.shownName, "The user's name, as the caller may be shown it.", required = true)
    }

    // Who a user field may name (issue #1937): for an editor or an administrator, who may set one, and by id and name
    // only, so the picker hands nobody the client's user list.
    listEndpoint(
        GEP.formDocUserCandidates,
        "Lists the users a user field of a form of the caller's client may name -- its active users holding every label " +
            "the field requires -- by id and name, matching a typed fragment. For an editor or an administrator, who may " +
            "set such a field and sees the client's users anyway; an administrator of every client may name the form's.",
        outputRef = GEP.formDocUserCandidatesType,
        hasNumAvailable = true,
        hasMore = true,
        inputFields = {
            field(GDF.labels, "The labels the field requires (its `g-userLabels`), separated by commas; absent for none.") {
                emptyIsAbsent = true
            }
            field(EI.q, "Only users whose name contains this fragment (ignoring case). Absent lists the first.") {
                emptyIsAbsent = true
            }
            field(EI.client, "The form's client, when it is not the caller's own: for an administrator of every client.") {
                emptyIsAbsent = true
            }
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val limit = ((request[EP.limit] as? Number)?.toInt() ?: defaultListLimit).coerceAtLeast(0)
        val labels = request[GDF.labels].toOptStr().orEmpty().split(',').mapNotNull { it.trim().ifEmpty { null } }
        val client = request[EI.client].toOptStr() ?: c.client
        val (items, available) = UserFieldUsers.candidates(c, client, labels, request[EI.q].toOptStr(), limit)
        ListPage(items, numAvailable = available, hasMore = available > limit)
    }

    listEndpoint(
        GEP.formDocValues,
        "Distinct values a text column takes across the caller's own form documents, for a filter box's " +
            "type-ahead. Case-insensitive, capped, and confined to what the caller may see.",
        outputRef = GEP.fieldValueType,
        hasNumAvailable = true,
        hasMore = true,
        inputFields = {
            field(UF.columnId, "The text column whose values to suggest -- a search field the client declared.", required = true) {
                emptyIsAbsent = true
            }
            field(EI.q, "Only values containing this fragment (case-insensitive). Absent lists the first values.") {
                emptyIsAbsent = true
            }
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        // Floored at 0 like the user search: the auto-appended `limit` is deliberately unbounded, so a
        // negative one would otherwise reach `List.take` and throw a 500 rather than the harmless empty page
        // a nonsensical `?limit=-1` should get.
        val limit = ((request[EP.limit] as? Number)?.toInt() ?: defaultListLimit).coerceAtLeast(0)
        val column = (request[UF.columnId] as? String)?.trim()?.ifEmpty { null }
            ?: throw KdrException.mkInput("A ${UF.columnId} is required.")
        val term = (request[EI.q] as? String)?.trim()?.ifEmpty { null }
        // The column must be one of the client's *text* columns -- the same set the search boxes are built from. A
        // number or date, or an unknown column, has no value list to suggest and is a 400 rather than an empty page,
        // so a caller learns the parameter was wrong rather than that nothing matched.
        val textColumn = SchemaService.get(c).listingColumnsFor(c, c.client)
            .firstOrNull { it.columnKey == column && it.kind == UsageKind.string }
            ?: throw KdrException.mkInput("'$column' is not a text search field of this client.")
        // Scan the caller's scope up to a cap, compute this one column's display value per row, and keep the
        // distinct non-blank ones. The cap bounds the work: a suggestion list is a convenience, not a report,
        // so scanning the most-recent [fieldValueScanCap] documents is enough to surface the common values.
        val scope = ReadScopeRules.forCaller(c)
        // Each as the caller may be shown it (issue #2078), so no value is offered from a trait whose read rule keeps
        // them out on the form it comes from. Theme: #RDRUL.
        val reader = TraitReadRules.Reader(c, scope)
        val rows = GedraDataService.get(c).listGedras(c, formDoc, scope, fieldValueScanCap, shownAs = reader::shownAll).rows
        val distinct = LinkedHashMap<String, String>()
        for (row in rows) {
            val value = computeDisplayValues(c, row, listOf(textColumn), c.client)
                .first()[UF.value].toOptStr()?.trim().orEmpty()
            if (value.isEmpty()) continue
            if (term != null && !value.contains(term, ignoreCase = true)) continue
            distinct.putIfAbsent(value.lowercase(), value)
        }
        val sorted = distinct.values.sortedBy { it.lowercase() }
        ListPage(
            sorted.take(limit).map { mapOf(UF.value to it) },
            numAvailable = sorted.size,
            hasMore = sorted.size > limit,
        )
    }

    // --- the import (issue #545) --------------------------------------------------------------------------

    // What an import did: the documents it created and, per (category, trait), what it threw away.
    type(GEP.importResultType) {
        type = SCT.kObject
        description = "The outcome of an import: the documents created and the entries thrown away."
        property(GIF.imported, "The documents created, each with its assigned id and excluded traits.", required = true) {
            type = SCT.array
            items {
                type = SCT.kObject
                property(GDF.gedraId, "The gedra id assigned to the created document.", required = true)
                property(GIF.excludedTraits, "Trait ids excluded from this document.", required = true) {
                    type = SCT.array
                    items { type = SCT.string }
                }
            }
        }
        property(GIF.discarded, "What was thrown away, one row per category and trait, with a count.", required = true) {
            type = SCT.array
            items {
                type = SCT.kObject
                property(GIF.category, "The discard category ('${GIF.unknownTrait}', '${GIF.invalidEntry}', or '${GIF.dataFile}', an entry whose file fields were dropped).", required = true)
                property(GE.traitId, "The trait the discarded entries named (blank when they named none).", required = true)
                property(GIF.count, "How many entries were thrown away for this category and trait.", required = true) {
                    type = SCT.integer
                }
            }
        }
    }

    generalEndpoint(
        GEP.formDocImport,
        "Imports form documents (as a search returns them) for a user, forgiving faults per the flags (issue #545).",
        HttpMethod.POST,
        outputRef = GEP.importResultType,
        inputFields = {
            // The target user -- a userId or an email. Shown only to a caller who can act for others; an
            // ordinary caller imports for themselves, and the handler confines a supplied ref to their scope.
            field(EI.user, "The user to import for -- a userId or an email. Defaults to you.") {
                emptyIsAbsent = true
                visibleWhen = CFACTS.hasAdminLevel
            }
            // The copied data, schema-less on purpose: a single form document, or a `{items: [...]}` wrapper.
            field(GIF.data, "The copied data to import: one form document, or an object with an 'items' array.", required = true) {
                type = SCT.kObject
            }
            field(GIF.forgiveUnknownTraits, "Throw away an entry whose trait the target client does not support.") {
                type = SCT.boolean
                emptyIsAbsent = true
                default = true
            }
            field(GIF.forgiveInvalidEntries, "Throw away an entry that fails validation instead of rejecting the import.") {
                type = SCT.boolean
                emptyIsAbsent = true
                default = false
            }
            // Preserving entry ids risks cross-user id collision, so it is offered and allowed only from an
            // env-authed channel -- gated in the schema and enforced by the handler regardless.
            field(GIF.preserveEntryIds, "Keep the incoming entry ids instead of minting fresh ones (env auth only).") {
                type = SCT.boolean
                emptyIsAbsent = true
                default = false
                visibleWhen = CFACTS.hasEnvAuth
            }
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val callerScope = ReadScopeRules.forCaller(c)
        // The target owner: the named user (resolved within the caller's scope, so an ordinary caller reaches
        // only themselves -- see [resolveTargetUser]), or the caller when no user is named. The target's client
        // is the one whose traits the import validates against.
        val targetRow = resolveTargetUser(c, request, callerScope)
        // Importing makes forms, so importing for somebody else is creating forms for them: held to whom
        // `createForUserCxt` holds the create to -- an administrator, or an editor (issue #1433). Reach alone does not
        // grant it; the target was resolved in the caller's scope, which is what confines an editor to its client.
        if (targetRow != null && targetRow.userId != c.userProfile.userId && !AdminRules.createsFormsForOthers(c)) {
            throw KdrException("Importing forms for another user takes an administrator or an editor.", code = EXC.notAuthorized)
        }
        val target = if (targetRow == null) {
            Triple(c.userProfile.client, c.userProfile.userId, c.userProfile.org)
        } else {
            Triple(targetRow.client, targetRow.userId, targetRow.org)
        }
        val preserve = request.getOptBool(GIF.preserveEntryIds) == true
        // The schema hides the toggle from a non-env-authed caller; the gate is not a defense, so enforce it.
        if (preserve && !c.isEnvAuthEffective) {
            throw KdrException.mkInput("Preserving entry ids requires env auth.")
        }
        // Bind a sub context to the target as the owner (client/userId/org), keeping the caller as the actor
        // stamped into createdBy.
        val sub = c.mkSubContext("formDocImport", target.first)
        sub.userId = target.second
        sub.org = target.third
        // Normalize the loose data: a `{items: [...]}` wrapper, else the map itself as one document.
        val data = request[GIF.data].toJsonMapOrEmpty()
        val docs = (data[EP.items] as? List<*>)?.toJsonListOfMaps() ?: listOf(data)
        val opts = GedraImportOptions(
            forgiveUnknownTraits = request.getOptBool(GIF.forgiveUnknownTraits) != false,
            forgiveInvalidEntries = request.getOptBool(GIF.forgiveInvalidEntries) == true,
            preserveEntryIds = preserve,
        )
        GedraDataService.get(c).importGedras(sub, formDoc, docs, opts).toJsonMap()
    }
    // --- the patch (issue #337) ---------------------------------------------------------------------------

    // One target: a gedra, and the edits asked of it. Its `edits` are the manufactured edit union for this
    // kind, so a trait that cannot be carried by a form document is refused at the path where it was written
    // rather than by service code that has to remember.
    type(GEP.patchTarget) {
        type = SCT.kObject
        description = "One gedra a patch touches, and everything it asks of that gedra."
        property(GDF.gedraId, "Id of the gedra to change.", required = true)
        property(GPF.edits, "What to do with this gedra's entries.", required = true) {
            type = SCT.array
            items { ref("${GCFG.globalNamespace}.${GU.editUnionName(formDoc)}") }
        }
    }

    // Targets are grouped by kind, and the kind is therefore stated twice -- once here and once inside every
    // id. That redundancy is the price of typing: a schema cannot read a prefix out of an id string to choose
    // a branch, so for `edits` to be typed per kind at all the kind has to be a token the schema can see. The
    // service refuses a row whose id disagrees with its group.
    //
    // Only `formDoc` is offered: it is the only kind anything creates (every create, import and workflow save makes
    // a `formDoc`). `wfData` still has an edit union (`GU.entryKinds`) and the handler takes any kind it is given,
    // so offering it here is one property -- worth adding only once something can create a `wfData` gedra.
    type(GEP.patchTargets) {
        type = SCT.kObject
        description = "The gedras a patch touches, grouped by kind."
        property(formDoc.name, "Form documents to change.") {
            type = SCT.array
            items { ref(GEP.patchTarget) }
        }
    }

    type(GEP.patchedGedra) {
        type = SCT.kObject
        description = "What a patch did to one gedra."
        property(GDF.gedraId, "Id of the gedra that was patched.", required = true)
        property(GPF.outcomes, "What became of each edit, named by the trait it addressed.", required = true) {
            type = SCT.array
            items {
                type = SCT.kObject
                property(GE.traitId, "The trait the edit addressed.", required = true)
                property(GPF.applied, "Whether the edit changed anything.", required = true) {
                    type = SCT.boolean
                }
            }
        }
    }

    // A list endpoint because the answer is one result per target, and a POST because a patch is neither a
    // read nor an HTTP PATCH -- it targets an arbitrary set of rows rather than the resource at the URI, and
    // the PATCH method advertises body formats (RFC 6902's op arrays, RFC 7386's merge-patch where `null`
    // deletes) that this design specifically does not use. See "Changing a gedra: the patch" in
    // `docs/design/gedra/entry.md`.
    listEndpoint(
        GEP.patch,
        "Changes entries on one or more gedras, and answers with what became of each edit. Each gedra is changed in " +
            "a transaction of its own, in order; a refusal for one of several says, under its extraData, which were " +
            "'${GPF.committed}' before it, which it is for ('${GPF.refused}'), and which were '${GPF.notAttempted}'. An edit " +
            "is refused for a problem it causes, not for one the gedra already had that it leaves as it was.",
        outputRef = GEP.patchedGedra,
        method = HttpMethod.POST,
        // Nothing to truncate: the answer is one result per target supplied.
        noLimit = true,
        inputFields = {
            field(GPF.targets, "The gedras to change, grouped by kind.", required = true) {
                ref(GEP.patchTargets)
            }
            field(GDF.allowAdditionalTraits, GedraDataRow.additionalTraitsHint) { type = SCT.boolean }
            field(
                GPF.overrideReason,
                "Override the workflow trait locks these edits touch, for this reason (recorded). Only for a caller " +
                    "each lock allows to override; absent means no override is asked.",
            )
            field(CTR.counterTokens, CounterTokens.hint) { counterTokensShape() }
        },
        publicApi = true,
        needsClientConfig = true,
        failuresToRefuse = { c, input, failures ->
            val service = GedraDataService.get(c)
            input[GPF.targets].toJsonMapOrEmpty().entries.fold(failures) { left, (kindName, targets) ->
                val kind = GedraDataType.entries.firstOrNull { it.name == kindName } ?: return@fold left
                targets.toJsonListOfMaps().foldIndexed(left) { i, rest, target ->
                    val edits = target[GPF.edits].toJsonListOfMaps()
                        .mapIndexed { j, edit -> "${GPF.targets}.$kindName[$i].${GPF.edits}[$j]" to edit }.toMap()
                    service.failuresOfEdits(c, kind, target[GDF.gedraId].toOptStr(), edits, rest)
                }
            }
        },
    ) { c, request ->
        val gedraService = GedraService.get(c)
        CounterTokens.bind(c, request[CTR.counterTokens])
        // An override (issue #857) is asked of every target in the patch: the lock guard applies it per gedra.
        val overrideReason = request[GPF.overrideReason].toOptStr()
        val byKind = LinkedHashMap<GedraDataType, List<GedraPatchTarget>>()
        for ((kindName, raw) in request[GPF.targets].toJsonMapOrEmpty()) {
            // A property the schema does not declare cannot arrive, so an unknown name here would mean the
            // type and this loop had drifted -- worth a fault rather than a silent skip.
            val kind = GedraDataType.entries.firstOrNull { it.name == kindName }
                ?: throw KdrException.mkInput("'$kindName' is not a kind of gedra a patch can target.")
            byKind[kind] = raw.toJsonListOfMaps().map { GedraPatchTarget.extract(gedraService, it, overrideReason) }
        }
        if (byKind.values.all { it.isEmpty() }) {
            throw KdrException.mkInput("A patch has to name at least one gedra to change.")
        }
        GedraDataService.get(c)
            .patchGedras(
                c, byKind, ReadScopeRules.forCaller(c),
                request.getOptBool(GDF.allowAdditionalTraits) == true,
            )
            .map { it.toJsonMap() }
    }

    // --- the resolved workflow view (issue #534) ----------------------------------------------------------

    // Open by design: a resolved view is a render blob like a UiBlock, not a fixed contract, so the type
    // vouches only for `found` and lets the rest through. `validateResponseSchema` (on in tests) then checks
    // the one field that is a promise rather than rejecting the render shape.
    type(GEP.workflowViewType) {
        type = SCT.kObject
        description = "A resolved workflow, shaped for a page to render; open like a UiBlock."
        property(WVF.found, "Whether a workflow was resolved for this caller.", required = true) { type = SCT.boolean }
        additionalProperties = true
    }

    // Answers with the caller's client's workflow resolved for rendering. With no `workflowId`, the client's
    // **creation** workflow -- which is how a create page asks "does this client have one, and what does it
    // collect?" in a single call. `cxt.client` is the caller's own on the shared path and the path's on a
    // per-client copy, so the gedra-section copy machinery gives each client `/gedra/<client>/workflow/view`
    // without this naming one.
    generalEndpoint(
        GEP.workflowView,
        "Resolves a workflow for rendering: its tasks, each trait's schema ref, and resolved labels. With no " +
            "workflowId, the caller's client's creation workflow.",
        HttpMethod.GET,
        outputRef = GEP.workflowViewType,
        inputFields = {
            field(GDF.workflowId, "The workflow to resolve; omit for the caller's creation workflow, or with a gedraId its core " +
                "details workflow.")
            field(GDF.gedraId, "An existing form to resolve against, seeding each field with its data; with no workflowId this " +
                "resolves the client's core details workflow.")
            field(
                DSV.drawnFtype,
                "For an administrator in Design View, where a task collects its form's type's traits: the form type to draw " +
                    "the page for, by id, or '${DSV.noFtype}'; the form's own when absent. It stores nothing.",
            )
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val registry = WorkflowService.get(c).forClient(c.client)
        val requested = request[GDF.workflowId].toOptStr()
        val gedraId = request[GDF.gedraId].toOptStr()
        // A workflowId names one directly; otherwise the singleton kind is deduced from whether a form was named -- a
        // form means "edit its core details workflow", none means "create". Both singletons resolve by kind, so a
        // caller never needs to know the id up front (issue #658). A workflow the caller does not see (issue #1384) is
        // as good as not configured for them: one named is refused as an unknown one is, and a creation or core details
        // workflow falls back as for a client with none -- the trait picker, the raw editor.
        val found = when {
            requested != null -> WorkflowPhases.liveFor(c, registry, requested)
                ?: throw KdrException("No workflow '$requested' for this caller.", code = EXC.notFound)
            gedraId != null -> WorkflowPhases.seenOrNull(c, registry, registry.coreDetails)
            else -> WorkflowPhases.seenOrNull(c, registry, registry.creation)
        }
        // A creation workflow makes new forms (issue #817): asked against an existing one it would draw that form under a
        // "new form" heading, with a save the save endpoint refuses -- so it is refused here, before anything is read.
        if (found != null && gedraId != null && found.def.entry == WfEntry.creation) {
            throw KdrException.mkInput(
                "Workflow '${found.def.workflowId}' creates new forms, so it cannot be opened against an existing one.",
            )
        }
        if (found == null) {
            noWorkflowView()
        } else {
            // A named form seeds each task from its current entries -- which also makes completeness real.
            val row = if (gedraId == null) null else coreDetailsFormRow(c, gedraId)
            // A workflow bound to form types the form is not of (issue #1905) is not the form's: refused as an unknown one is.
            row?.let { WorkflowPhases.requireForForm(found, it.entries, EXC.notFound) }
            // As it is for a form of this one's type (issue #1903), or the type a Design View asks to be drawn for.
            val drawn = drawnFtypes(c, found, row, request[DSV.drawnFtype].toOptStr())
            val ofType = when (drawn?.asked) {
                null -> found.forForm(c, c.client, row?.entries.orEmpty())
                else -> found.forFtype(drawn.types.firstOrNull { it.ftypeId == drawn.asked })
            }
            // Creation leaves out the traits a new form may not hold, by their write rules (issue #2065), whichever ftype
            // brings them, and those its maker may not read (issue #2077), as its save does: neither is asked of them.
            val leftOut = if (found.def.entry == WfEntry.creation) {
                TraitWriteRules.unmetAtCreation(c, c.client).map { it.traitId }.toSet() + TraitReadRules.hiddenAtCreation(c, c.client)
            } else {
                emptySet()
            }
            val declared = ofType.withoutTraits(leftOut)
            // A normal workflow is shown only while it exists, and -- outside its engagement window -- only to a form
            // already engaged with it (issue #790). Refused as an unknown one is, since that is what it is meant to be.
            // The form's state, read once: where it stands with a normal workflow, and its locked traits (issue #857).
            val states = row?.let { GedraDataService.get(c).readState(c, it.gedraId, ReadScopeRules.forCaller(c)) }
            // The traits the caller may not read on the form (issue #2077), or on one they are making: drawn in no task,
            // shown by no approval, and named by no lock or reversal. What judges the tasks still has the whole form.
            val hidden = when (row) {
                null -> leftOut + TraitReadRules.hiddenAtCreation(c, c.client)
                else -> TraitReadRules.hidden(c, row.client, row.userId) { states.orEmpty() }
            }
            val formFacts = if (declared.def.entry == WfEntry.normal && states != null) {
                WorkflowFormFacts.of(c, declared.def, states)
            } else {
                null
            }
            val lockedTraits = if (row != null && states != null) {
                lockedTraitsOf(c, row, states).filterNot { it[WFD.traitId].toOptStr() in hidden }
            } else {
                emptyList()
            }
            // Kept to its owner (issue #1433): the whole form read-only for this caller, as the guard would refuse a save.
            val keptToOwner = row != null && states != null && OwnerOnly.keepsOut(c, row, states)
            // The approvals an edit would reverse (issue #2054), of every workflow the form is in, as the locks are.
            val editReverses =
                if (row != null && states != null) editReversesOf(c, row, states, lockedTraits, keptToOwner, hidden) else emptyList()
            if (declared.def.entry == WfEntry.normal && !WorkflowPhases.of(c, registry.client, declared.def).isShown(formFacts?.engaged == true)) {
                throw KdrException("No workflow '$requested' for this caller.", code = EXC.notFound)
            }
            val entriesByTask = row?.let { entriesByTaskOf(declared, it) } ?: emptyMap()
            // The owner a prefillData function defaults from: the form's user for a core details workflow, the caller
            // for a creation view. Read only when the workflow actually declares a prefill (issue #679).
            val ownerAttributes = prefillOwnerAttributes(c, declared, row?.userId ?: c.userId)
            // A form's approvals (issue #787) -- only read when the workflow has an approval task.
            val approvals = WorkflowApprovals.forView(c, declared.def, row?.gedraId?.fullId)
            // Whether this caller may reverse the form's approvals (issue #1787), by the reverse endpoint's rule.
            // Asked only of a workflow with an approval task, which is all it is read for.
            val mayReverse = row != null && declared.def.entry == WfEntry.normal &&
                declared.def.tasks.any { it.approval != null } && WorkflowApprovals.mayReverse(c, row.client, declared.def)
            // What each reversal would remove (issue #2067), for its confirmation.
            val reversalsDo = if (mayReverse && states != null) {
                ApprovalRemovals.describeReversals(c, row.client, declared.def, states, row.entries, hidden)
            } else {
                emptyMap()
            }
            resolveWorkflowView(
                c, declared, entriesByTask, ownerAttributes, approvals.current, formFacts, lockedTraits, keptToOwner,
                formEntries = row?.entries.orEmpty(), rowFacts = RowCfacts.of(c, row?.userId),
                reversals = approvals.reversals, mayReverse = mayReverse, drawnTypes = drawn, editReverses = editReverses,
                reversalsDo = reversalsDo, leftOut = leftOut, hidden = hidden,
                storedFacts = states?.let { storedTaskFacts(it, declared.def.workflowId) }.orEmpty(),
            )
        }
    }

    // --- the workflow pages' aggregate (issue #792) --------------------------------------------------------

    type(WAGG.entryType) {
        type = SCT.kObject
        description = "One workflow on the workflow pages, with how many of the caller's visible forms are in each state."
        listedWorkflowFields()
        property(WAGG.eligible, "Forms eligible for it and not in it, while it takes new forms.", required = true) { type = SCT.integer }
        property(WAGG.engaged, "Forms engaged with it, with work under way.", required = true) { type = SCT.integer }
        property(WAGG.finished, "Forms engaged with it and finished.", required = true) { type = SCT.integer }
        property(
            WAGG.keywords,
            "Each search keyword its calls to action may carry (issue #1600), with how many forms' carry it now; empty for none.",
            required = true,
        ) {
            type = SCT.array
            items { ref(WAGG.keywordCountType) }
        }
    }
    type(WAGG.keywordCountType) {
        type = SCT.kObject
        description = "A search keyword the workflow's calls to action may carry, with how many forms' carry it now."
        property(CTKF.keyword, "The keyword.", required = true) { CTAK.all.forEach { option(it) } }
        property(CTKQ.any, "Forms whose call to action in the workflow carries it, whoever may act.", required = true) {
            type = SCT.integer
        }
        property(CTKQ.mine, "Those of them whose call to action you may act on now.", required = true) { type = SCT.integer }
    }
    type(WAGG.summaryType) {
        type = SCT.kObject
        description = "What is true of the workflow pages' whole answer."
        property(GDF.ctaKeywords, "Each search keyword's words, in the caller's client's wording (issue #1600).", required = true) {
            type = SCT.array
            items { ref(CTKF.wordsType) }
        }
        property(
            GDF.ctaKeywordsByClient,
            "The same words in each other client's wording, by client id, for that client's workflows in the answer.",
        ) {
            mapOfValues {
                type = SCT.array
                items { ref(CTKF.wordsType) }
            }
        }
    }

    // Every normal workflow the caller should see on the workflow pages, over every form they may see -- the
    // caller's own scope, as the listing's workflow summary is. Not paged: a client declares a handful of workflows.
    listEndpoint(
        GEP.workflowAggregate,
        "Lists the normal workflows the caller may work with -- those being calculated, and any appearing on a form " +
            "they may see -- each with how many of those forms are eligible, engaged and finished, and how many forms' " +
            "calls to action carry each search keyword it uses, for anyone and for the caller.",
        outputRef = WAGG.entryType,
        noLimit = true,
        publicApi = true,
        needsClientConfig = true,
        // The keywords' words (issue #1600), which head the keyword counts.
        summaryRef = WAGG.summaryType,
    ) { c, _ ->
        val rows = c.timed("workflow.stateRows") { GedraDataService.get(c).stateRowsInScope(c, formDoc, ReadScopeRules.forCaller(c)) }
        val items = c.timed("workflow.aggregate") { WorkflowAggregate.of(c, rows) }
        val summary = buildMap {
            put(GDF.ctaKeywords, ctaKeywordWords(c))
            // And as each other client says them, for its workflows' counts in the cross-client view.
            items.mapNotNull { it[WCOL.client].toOptStr() }.distinct().filter { it != c.client }.takeIf { it.isNotEmpty() }
                ?.let { others -> put(GDF.ctaKeywordsByClient, others.associateWith { ctaKeywordWords(c, it) }) }
        }
        ListPage(items, items.size, hasMore = false, summary = summary)
    }

    // --- per-workflow state: engage, and recompute (issue #794) -------------------------------------------

    type(GEP.workflowStatesType) {
        type = SCT.kObject
        description = "A form and its state entries, as they stand after an engagement change or a recompute."
        property(GDF.gedraId, "The form these states belong to.", required = true)
        property(GDF.states, "The form's state entries, per-workflow ones included.", required = true) {
            type = SCT.array
            items { ref("${GCFG.globalNamespace}.${GU.stateUnionName}") }
        }
        property(
            GDF.retiredWorkflows,
            "Only from a read asking for retired workflows: those, sorted, whose entries are answered although they " +
                "are not live -- deleted from the configuration, or past their lifetime.",
        ) {
            type = SCT.array
            items { type = SCT.string }
        }
    }

    // Puts a form into a normal workflow, or takes it back out. Engagement is an *asserted* fact -- a person
    // chose this -- so it survives every recompute; the derived per-workflow entries are refreshed here so the
    // answer already reflects the change.
    generalEndpoint(
        GEP.workflowEngage,
        "Puts a form into a normal workflow, or takes it back out, and answers with the form's state as it " +
            "then stands. Engaging a form that fails the workflow's eligibility tests is refused with the reasons.",
        HttpMethod.POST,
        outputRef = GEP.workflowStatesType,
        inputFields = {
            field(GDF.gedraId, "The form to engage or disengage.", required = true)
            field(GDF.workflowId, "The normal workflow to engage with.", required = true)
            field(WFS.engaged, "Whether the form is engaged with the workflow; true when absent.") {
                type = SCT.boolean
                emptyIsAbsent = true
            }
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val workflowId = request[GDF.workflowId].toOptStr()
            ?: throw KdrException.mkInput("A ${GDF.workflowId} is required.")
        val row = stateTargetRow(c, request)
        val engaged = request.getOptBool(WFS.engaged) != false
        // A typo must not create an engagement with nothing. The deriver tolerates an engaged workflow whose
        // definition has since gone (configuration changed underneath a form); it does not invite one. So
        // *engaging* needs a declared normal workflow, while *disengaging* also accepts one the form already has
        // an engagement with -- otherwise a retired workflow's entry could never be taken back out.
        // Outside its lifetime (issue #790) a workflow is as good as not configured, so it is not offered either.
        val registry = WorkflowService.get(c).forClient(row.client)
        val declared = WorkflowPhases.liveFor(c, registry, workflowId)
        // One the caller does not see (issue #1384) they cannot act on at all -- not even to withdraw a form from it,
        // which whoever sees it may still want to find engaged.
        if (declared == null && WorkflowPhases.live(c, registry, workflowId) != null) {
            throw KdrException("No workflow '$workflowId' for this caller.", code = EXC.notFound)
        }
        val isNormal = declared != null && declared.def.entry == WfEntry.normal
        // Not one bound to form types the form is not of (issue #1905): the form is not offered it, so neither engages nor
        // withdraws, and an engagement it has from another type is kept for when the type comes back.
        declared?.takeIf { isNormal }?.let { WorkflowPhases.requireForForm(it, row.entries) }
        val canDisengage = !engaged &&
            WorkflowEngagement.hasEngagement(GedraDataService.get(c).readState(c, row.gedraId, ReadScopeRules.forCaller(c)), workflowId)
        if (!isNormal && !canDisengage) {
            throw KdrException.mkInput(
                "'$workflowId' is not a normal workflow of client '${row.client}'. A form engages with the " +
                    "workflows it is offered, not with an arbitrary id.",
            )
        }
        // Engaging needs the engagement window open (issue #790) and, below, the eligibility tests (issue #783);
        // disengaging needs neither.
        if (engaged && declared != null) WorkflowPhases.requireEngageable(c, row.client, declared.def)
        // Engaging a declared workflow is gated on its eligibility tests (issue #783); disengaging is not.
        val states = WorkflowEngagement.setEngaged(c, row, workflowId, engaged, declared?.def?.takeIf { isNormal })
        // Shown as every answer is (issue #1354) -- but the workflow acted on always, so withdrawing a form from one since
        // deleted answers with the withdrawal it made.
        mapOf(
            GDF.gedraId to row.gedraId.fullId,
            GDF.states to WorkflowPhases.shownStates(c, row.client, states, row.entries, alsoShow = workflowId),
        )
    }

    // A reviewer approves an approval task (issue #787), one step at a time (issue #1702). When is settled under the
    // lock by WorkflowApprovals.approve: engaged, the current task, not already approved, the step the form waits on.
    // Who may is settled there too, by the step's rule -- by default a reviewer of the task who does not own the form
    // (issue #1595) -- and the CTA's filter rule. The button a page draws is presentation; this is the permission.
    generalEndpoint(
        GEP.workflowApprove,
        "Approves an approval task of a normal workflow for a form, as a reviewer of that task, and answers with " +
            "the form's state as it then stands.",
        HttpMethod.POST,
        outputRef = GEP.workflowStatesType,
        inputFields = {
            field(GDF.gedraId, "The form to approve.", required = true)
            field(GDF.workflowId, "The normal workflow the approval task belongs to.", required = true)
            field(GDF.taskId, "The approval task to approve.", required = true)
            field(
                GDF.stepId,
                "The step to give: the one the form waits on, or the request is refused. Required for a task approved in " +
                    "steps; absent, the task's one step.",
            )
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val workflowId = request[GDF.workflowId].toOptStr()
            ?: throw KdrException.mkInput("A ${GDF.workflowId} is required.")
        val taskId = request[GDF.taskId].toOptStr() ?: throw KdrException.mkInput("A ${GDF.taskId} is required.")
        val row = stateTargetRow(c, request)
        val declared = WorkflowPhases.liveFor(c, WorkflowService.get(c).forClient(row.client), workflowId)
            ?.takeIf { it.def.entry == WfEntry.normal }
            ?: throw KdrException.mkInput("'$workflowId' is not a normal workflow of client '${row.client}'.")
        // A frozen workflow (past its relevancy, issue #790) takes no approvals: nothing would recalculate after it. Nor
        // does one that is not for a form of this type (issue #1905).
        WorkflowPhases.requireCalculated(c, row.client, declared.def, "approved")
        WorkflowPhases.requireForForm(declared, row.entries)
        val task = declared.def.task(taskId)?.takeIf { it.approval != null }
            ?: throw KdrException.mkInput("'$taskId' is not an approval task of workflow '$workflowId'.")
        val stepId = request[GDF.stepId].toOptStr()
        // Who may approve (issues #787, #1595) is the judge's answer, asked here rather than trusted from the page: the
        // approval's rule -- by default a reviewer who does not own the form, the second-person rule, which keeps a label
        // an administrator put on themselves (#786) from becoming self-approval -- and the CTA's filter rule. The same
        // computation gives the page its `canApprove`, so the button and this refusal agree. Asked under the form's lock,
        // once the approval knows the task is the current one, with the approvals as they then stand.
        val requestFacts = SchemaService.get(c).cfactsFor(row.client).assemble(c)
        val rowFacts = RowCfacts.of(c, row.userId)
        val states = WorkflowApprovals.approve(c, row, declared, task, stepId) { current ->
            val judge = WorkflowTaskJudge(
                c, row.client, declared, entriesByTaskOf(declared, row), WorkflowApprovals.of(current, workflowId),
                requestFacts, rowFacts, row.entries, storedTaskFacts(current, workflowId),
            )
            if (!judge.mayApprove(task)) {
                throw KdrException(approveRefusal(c, judge, task, row), code = EXC.notAuthorized)
            }
        }
        mapOf(GDF.gedraId to row.gedraId.fullId, GDF.states to WorkflowPhases.shownStates(c, row.client, states, row.entries))
    }

    // An administrator of the form's client reverses an approval (issue #1787): the step named, and every later step and
    // approval of the workflow with it, for a reason recorded on the trail and shown on the task. Who may is the one
    // workflow act decided by role -- the section admits anyone signed in, so it is asked here, by the rule the view
    // offers the control by (WorkflowApprovals.mayReverse). When -- engaged, the step approved now -- is settled under
    // the lock by WorkflowApprovals.reverse.
    generalEndpoint(
        GEP.workflowReverseApproval,
        "Reverses an approval of a normal workflow for a form, as an administrator of the form's client: the step named, " +
            "and every later step and approval of the workflow with it, which have to be given again. The reason is " +
            "recorded on the workflow's trail and shown on the task. Answers with the form's state as it then stands.",
        HttpMethod.POST,
        outputRef = GEP.workflowStatesType,
        inputFields = {
            field(GDF.gedraId, "The form whose approval to reverse.", required = true)
            field(GDF.workflowId, "The normal workflow the approval task belongs to.", required = true)
            field(GDF.taskId, "The approval task whose approval to reverse.", required = true)
            field(
                GDF.stepId,
                "The step to reverse, with every one after it. Required for a task approved in steps; absent, the task's " +
                    "one step.",
            )
            field(
                GDF.reason,
                "Why the approval is reversed, at most ${GDF.maxReasonLength} characters: shown on the task " +
                    "until it is approved again.",
                required = true,
            )
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val workflowId = request[GDF.workflowId].toOptStr()
            ?: throw KdrException.mkInput("A ${GDF.workflowId} is required.")
        val taskId = request[GDF.taskId].toOptStr() ?: throw KdrException.mkInput("A ${GDF.taskId} is required.")
        // Who may comes first: a caller who never may is told so, not asked for a better reason.
        val row = stateTargetRow(c, request)
        if (!AdminRules.oversees(c, row.client)) {
            throw KdrException(
                "Reversing an approval takes an administrator of client '${row.client}'.",
                code = EXC.notAuthorized,
            )
        }
        val reason = request[GDF.reason].toOptStr()?.trim().orEmpty()
        if (reason.isEmpty()) throw KdrException.mkInput("Say why the approval is reversed: a ${GDF.reason} is required.")
        if (reason.length > GDF.maxReasonLength) {
            throw KdrException.mkInput("A ${GDF.reason} is at most ${GDF.maxReasonLength} characters.")
        }
        val declared = WorkflowPhases.liveFor(c, WorkflowService.get(c).forClient(row.client), workflowId)
            ?.takeIf { it.def.entry == WfEntry.normal }
            ?: throw KdrException.mkInput("'$workflowId' is not a normal workflow of client '${row.client}'.")
        // A frozen workflow (past its relevancy, issue #790) keeps what it recorded: no approval is given or taken back.
        // Nor does one that is not for a form of this type (issue #1905).
        WorkflowPhases.requireCalculated(c, row.client, declared.def, "reversed")
        WorkflowPhases.requireForForm(declared, row.entries)
        val task = declared.def.task(taskId)?.takeIf { it.approval != null }
            ?: throw KdrException.mkInput("'$taskId' is not an approval task of workflow '$workflowId'.")
        val states = WorkflowApprovals.reverse(c, row, declared, task, request[GDF.stepId].toOptStr(), reason)
        mapOf(GDF.gedraId to row.gedraId.fullId, GDF.states to WorkflowPhases.shownStates(c, row.client, states, row.entries))
    }

    // A person in a step's pool takes it, or its assignee gives it back (issue #1937). Who may is the pool's rule, judged
    // under the form's lock by StepTakes, the rule the view offers the buttons by.
    stepTakeEndpoints(::stateTargetRow)

    // What stands behind a form's Needs Review / Finished chip (issue #789): the engaged workflows emitting that
    // singleton, each with its name and its current action as *this caller* would see it -- worked out from the
    // form's stored state and the caller, never the form's data. See SingletonWorkflows.
    type(GEP.singletonWorkflowsType) {
        type = SCT.kObject
        description = "The engaged workflows behind a form's Needs Review or Finished chip."
        property(GDF.gedraId, "The form.", required = true)
        property(WFD.cfact, "The singleton cfact asked about.", required = true)
        property(SWF.workflows, "The workflows emitting it, each with its name and current action.", required = true) {
            type = SCT.array
            items {
                type = SCT.kObject
                property(WFD.workflowId, "The workflow.", required = true)
                property(WFD.label, "Its name, resolved; its id when it has none.", required = true)
                property(WFS.ctaTask, "Its current task, when it has one that can be acted on (not while the workflow is frozen).")
                property(SWF.actionText, "What its current task asks of this caller, in words.")
                property(SWF.isReviewer, "Whether this caller is a reviewer of its current task.") { type = SCT.boolean }
            }
        }
    }

    generalEndpoint(
        GEP.formDocSingletonWorkflows,
        "Lists the engaged workflows behind a form's Needs Review or Finished chip, with each one's name and what " +
            "its current task asks of the caller.",
        HttpMethod.GET,
        outputRef = GEP.singletonWorkflowsType,
        inputFields = {
            field(GDF.gedraId, "The form whose chip was clicked.", required = true)
            field(WFD.cfact, "Which chip: the singleton cfact to list the workflows of.", required = true) {
                option(WSC.needsReview, "Needs Review")
                option(WSC.finished, "Finished")
            }
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val cfact = request[WFD.cfact].toOptStr() ?: throw KdrException.mkInput("A ${WFD.cfact} is required.")
        val row = stateTargetRow(c, request)
        val states = GedraDataService.get(c).readState(c, row.gedraId, ReadScopeRules.forCaller(c))
        mapOf(
            GDF.gedraId to row.gedraId.fullId,
            WFD.cfact to cfact,
            SWF.workflows to SingletonWorkflows.of(c, row.client, states, cfact, RowCfacts.of(c, row.userId)),
        )
    }

    // The trait locks holding for the caller on one form (issue #857): what the raw editor draws read-only, and whether
    // it may offer an override. Worked out from the form's stored state and the caller on each call -- nothing about a
    // lock is stored -- by the rule the lock guard enforces on the write.
    type(GEP.formDocLocksType) {
        type = SCT.kObject
        description = "The traits of a form the caller may not write now: locked by a workflow, or held by the trait's write rule."
        property(GDF.gedraId, "The form.", required = true)
        property(
            WVF.lockedTraits,
            "Each trait the caller may not write now: locked, with the workflow locking it and whether the caller may override, " +
                "or with what its write rule says. A trait held both ways is listed for each.",
            required = true,
        ) {
            type = SCT.array
            items {
                type = SCT.kObject
                property(WFD.traitId, "The locked trait.", required = true)
                property(WVF.traitName, "The locked trait's name, as the pages head it.", required = true)
                property(WFD.workflowId, "The workflow locking it; absent for a write rule.")
                property(WFD.label, "That workflow's name, resolved; absent for a write rule.")
                property(
                    WVF.writeMessage,
                    "What the trait's write rule (`${CCT.writeWhen}`) says, resolved, when that is what holds it; nobody may " +
                        "override one.",
                )
                property(WVF.canOverride, "Whether this caller may override the lock, with a reason.", required = true) { type = SCT.boolean }
            }
        }
        property(WVF.keptToOwner, "True when the whole form is read-only for the caller: kept to its owner and its reviewers.") {
            type = SCT.boolean
        }
        property(
            WVF.editReverses,
            "The approvals given now that a save changing each trait the caller may write would reverse; absent for none.",
        ) {
            type = SCT.array
            items {
                type = SCT.kObject
                property(WFD.traitId, "The trait a change to reverses the approval.", required = true)
                property(WVF.traitName, "The trait's name, as the pages head it.", required = true)
                property(WFD.workflowId, "The approval's workflow.", required = true)
                property(WFD.label, "That workflow's name, resolved.", required = true)
                property(WVF.approvalName, "The approval's name: its own label, or its task's, resolved.", required = true)
                property(WVF.removes, "The names of the traits the form holds that go with the approval; absent for none.") {
                    type = SCT.array
                    items { type = SCT.string }
                }
            }
        }
    }

    generalEndpoint(
        GEP.formDocLocks,
        "Lists the traits of a form locked for the caller by the workflows it is engaged with, and whether the " +
            "caller may override each lock, with the traits whose write rule does not hold on the form now -- and, as " +
            "keptToOwner, whether the whole form is read-only for the caller, and, as " +
            "editReverses, which approvals a save changing each trait the caller may write would reverse.",
        HttpMethod.GET,
        outputRef = GEP.formDocLocksType,
        inputFields = { field(GDF.gedraId, "The form.", required = true) },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val row = stateTargetRow(c, request)
        val states = GedraDataService.get(c).readState(c, row.gedraId, ReadScopeRules.forCaller(c))
        // Naming no trait the caller may not read (issue #2077).
        val hidden = TraitReadRules.hidden(c, row.client, row.userId) { states }
        val locked = lockedTraitsOf(c, row, states).filterNot { it[WFD.traitId].toOptStr() in hidden }
        // The whole form, read-only for this caller (issue #1433), by the computation the write's guard refuses by.
        val keptToOwner = OwnerOnly.keepsOut(c, row, states)
        buildMap {
            put(GDF.gedraId, row.gedraId.fullId)
            put(WVF.lockedTraits, locked)
            if (keptToOwner) put(WVF.keptToOwner, true)
            editReversesOf(c, row, states, locked, keptToOwner, hidden).takeIf { it.isNotEmpty() }?.let { put(WVF.editReverses, it) }
        }
    }

    // Recomputes one form's derived state on demand (issue #794). The batch job (issue #793, `stateRecomputeJob`)
    // does this in bulk; this endpoint came first, and is what a test uses to force a recompute of one form.
    generalEndpoint(
        GEP.formDocRecomputeState,
        "Recomputes one form's derived state, its per-workflow entries included, and answers with the result.",
        HttpMethod.POST,
        outputRef = GEP.workflowStatesType,
        inputFields = {
            field(GDF.gedraId, "The form whose state to recompute.", required = true)
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val row = stateTargetRow(c, request)
        val scope = ReadScopeRules.forCaller(c)
        val svc = GedraDataService.get(c)
        svc.recomputeDerivedState(c, row)
        mapOf(GDF.gedraId to row.gedraId.fullId, GDF.states to svc.readShownState(c, row, scope))
    }

    // Reads one form's state as it stands, with no recompute (issue #1366) -- the read the listing's `withStates`
    // does, for one form. Read with the scope that admits the form, so asking for retired workflows' entries reveals
    // nothing beyond the form's own stored state, and needs no access beyond reading it.
    generalEndpoint(
        GEP.formDocStates,
        "Answers one form's state entries as stored, with no recompute. The entries of a workflow that is not live " +
            "-- deleted from the configuration, or past its lifetime -- are left out unless includeRetired asks for " +
            "them, when retiredWorkflows names those workflows. Those of a workflow the caller does not see are left " +
            "out either way.",
        HttpMethod.GET,
        outputRef = GEP.workflowStatesType,
        inputFields = {
            field(GDF.gedraId, "The form whose state to read.", required = true)
            field(GDF.includeRetired, "Also answer the entries of workflows that are not live, and name them. Defaults to false.") {
                type = SCT.boolean
                emptyIsAbsent = true
                allowCoerce = true
            }
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val row = stateTargetRow(c, request)
        val includeRetired = request.getOptBool(GDF.includeRetired) == true
        val states = GedraDataService.get(c).readShownState(c, row, ReadScopeRules.forCaller(c), includeRetired)
        val answer = mapOf(GDF.gedraId to row.gedraId.fullId, GDF.states to states)
        if (includeRetired) answer + (GDF.retiredWorkflows to WorkflowPhases.retiredWorkflows(c, row.client, states)) else answer
    }

    // --- the workflow save (issue #535) -------------------------------------------------------------------

    type(GEP.workflowSaveType) {
        type = SCT.kObject
        description = "The outcome of a workflow save: a refusal naming what is missing, the created gedra, or the " +
            "id of the form an edit updated."
        property(WSF.saved, "Whether the save happened; false means a required trait was missing.", required = true) {
            type = SCT.boolean
        }
        property(WSF.unmetTraits, "When not saved: the required trait ids no entry satisfied.") {
            type = SCT.array
            items { type = SCT.string }
        }
        property(WSF.item, "When saved by a create: the created form document.") { ref(docType) }
        // An edit answers with the id alone (issue #827), as a patch does: it says the form's state may have moved, and
        // the workflow view is where a page reads the new state from.
        property(GDF.gedraId, "When saved by an edit: the form it updated. Its new state is read from the workflow view.")
    }

    type(GEP.counterIdType) {
        type = SCT.kObject
        description = "An id a counter issued, and the token a write sends back with it."
        property(CTR.value, "The id, as the field holds it: the counter's prefix, then its count padded with zeroes.", required = true)
        property(CTR.token, "The sealed proof the id was issued to you, sent back in '${CTR.counterTokens}' with the write that stores it.", required = true) {
            sensitive = true
        }
    }

    // A counter's next id (issue #1849), asked for by a page as it opens a form that has a counter's field, so the
    // person sees the id before the form is saved. Each call uses up an id; one never stored is a gap.
    generalEndpoint(
        GEP.counterIssue,
        "Issues the next id of one of the client's counters, with the token a write sends back to store it. Each call " +
            "uses up an id, so one that is never stored is a gap. A daily counter's count starts again at 1 on each of " +
            "the client's days.",
        HttpMethod.POST,
        outputRef = GEP.counterIdType,
        inputFields = {
            field(CTR.counter, "The counter to issue the next id of, by its id.", required = true)
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        val counterId = request[CTR.counter].toOptStr() ?: throw KdrException.mkInput("A '${CTR.counter}' is required.")
        val issued = CounterService.get(c).issue(c, c.client, counterId)
        mapOf(CTR.value to issued.value, CTR.token to issued.token)
    }

    val heldShown = "Absent when you may not read the trait on that form."
    type(GEP.uniqueCheckType) {
        type = SCT.kObject
        description = "Whether another of an owner's forms holds a unique field's value."
        property(UNQ.taken, "Whether another of the owner's forms holds the value.", required = true) { type = SCT.boolean }
        property(UNQ.message, "When taken: that it is, in words for the person who typed it.")
        property(UNQ.heldAs, "When taken: the value as the other form holds it, which may differ in case or punctuation. $heldShown")
        property(GDF.gedraId, "When taken: the form that holds it. $heldShown")
    }

    // Whether a unique field's value is taken (issue #1851), asked by a form as the field is left, so the person learns
    // before saving. The save's own check is what holds the value.
    generalEndpoint(
        GEP.uniqueCheck,
        "Says whether another form of the same owner already holds a value of a field whose values must be unique " +
            "(`${SCH.unique}`), compared without regard to case or punctuation -- or, given `${UNQ.values}`, the values of " +
            "a key over several fields (`${SCH.uniqueTogether}`) the field is one of. The owner is the named form's, or you " +
            "-- or, for an administrator or editor making a form for someone, the user named. A field that need not be " +
            "unique is never taken, nor is one of a trait you may not read.",
        HttpMethod.GET,
        outputRef = GEP.uniqueCheckType,
        inputFields = {
            field(UNQ.traitId, "The trait whose field it is.", required = true)
            field(UNQ.field, "The field of the trait's data.", required = true)
            field(UNQ.value, "The value, as it was typed.", required = true)
            field(
                UNQ.values,
                "For a key over several fields (issue #2128): the trait's data as typed, a JSON object, whose values of the " +
                    "key's fields are asked about together.",
            )
            field(GDF.gedraId, "The form being edited, whose own value is not counted; omit for a new form.")
            field(EI.user, GedraDataRow.createForUserHint)
        },
        publicApi = true,
        needsClientConfig = true,
    ) { c, request ->
        fun asked(name: String) = request[name].toOptStr() ?: throw KdrException.mkInput("A '$name' is required.")
        val gedraId = request[GDF.gedraId].toOptStr()
        // A named form is read in the caller's own scope, so one out of reach answers 404; its owner is whose forms count.
        val row = gedraId?.let { coreDetailsFormRow(c, it) }
        val owner = row?.userId ?: createForUserCxt(c, request).userId
        val values = request[UNQ.values].toOptStr()?.let {
            it.jsonMapOrNull() ?: throw KdrException.mkInput("'${UNQ.values}' must be a JSON object of the trait's data.")
        }
        val slot = if (values != null) {
            UniqueClaims.keySlotFor(c, c.client, formDoc, asked(UNQ.traitId), asked(UNQ.field), values)
        } else {
            UniqueClaims.slotFor(c, c.client, formDoc, asked(UNQ.traitId), asked(UNQ.field), asked(UNQ.value))
        }?.takeIf { s ->
            // A trait the caller may not read, or a field a gate hides from them, says nothing of what another form holds
            // (issue #2159). Theme: #RDRUL.
            s.traitId !in (row?.let { TraitReadRules.hiddenOn(c, it) } ?: TraitReadRules.hiddenAtCreation(c, c.client)) &&
                s.fields.all { GedraDataService.get(c).offersField(c, formDoc, s.traitId, it) }
        }
        val held = slot?.let { UniqueClaims.heldElsewhere(c, c.client, owner, it, gedraId) }
        buildMap {
            put(UNQ.taken, held != null)
            if (slot != null && held != null) {
                put(UNQ.message, UniqueClaims.takenText(c, owner, slot, held.value))
                held.value?.let { put(UNQ.heldAs, it) }
                held.gedraId?.let { put(GDF.gedraId, it) }
            }
        }
    }

    // Saves the entries a workflow task collected, with the workflow's gate (issue #535). A refused save is a
    // **result** -- `saved` false, the unmet required traits named -- not an error, so a page can point at the
    // fields to finish; a mistake (unknown task/save, a trait the task does not collect) is a loud 400.
    generalEndpoint(
        GEP.workflowSave,
        "Saves a workflow task's entries. A `create` save creates the form (or, if incomplete, answers with the " +
            "unmet required traits -- not an error), giving a field a counter fills that an entry leaves out the " +
            "counter's next id; an `edit` save updates the form named by gedraId, recomputes its state and answers with " +
            "its id, the new state being the workflow view's to show. An `edit` is refused for a problem it causes, not for one " +
            "the form already had that it leaves as it was.",
        HttpMethod.POST,
        outputRef = GEP.workflowSaveType,
        inputFields = {
            field(GDF.workflowId, "The workflow being saved.", required = true)
            field(GDF.taskId, "The task whose entries these are.", required = true)
            field(GDF.saveId, "The save option chosen within the task.", required = true)
            field(GDF.gedraId, "The form an edit save updates; omit for a create save, which makes a new form.")
            field(GDF.entries, "The entries the task collected, each an instance of a trait the task declares.", required = true) {
                type = SCT.array
                items { ref("${GCFG.globalNamespace}.${GU.unionName(formDoc)}") }
            }
            field(
                GDF.pageFields,
                "For an `edit` save from a page that does not show every field (issue #2140): by trait id, the fields it has " +
                    "controls for. The save writes those of the entry, clears one the entry leaves out, and leaves every other " +
                    "field as stored, unless the answers written no longer allow it, when it is cleared too. A part of an " +
                    "object is named by its path, `address.city`; a list is named whole. Each entry is still sent whole, as the page " +
                    "believes it will be. Left out for a trait, its entry is replaced. Not read by a `create` save, " +
                    "which has nothing stored to keep.",
            ) {
                mapOfValues {
                    type = SCT.array
                    items { type = SCT.string }
                }
            }
            // The on-behalf create (issue #727): applies to a `create` save only -- an admin makes the new form
            // for the named user; ignored on an edit save, which acts on the form named by gedraId.
            field(EI.user, GedraDataRow.createForUserHint)
            field(CTR.counterTokens, CounterTokens.hint) { counterTokensShape() }
        },
        publicApi = true,
        needsClientConfig = true,
        // A create has no form to have had a problem, and names none.
        failuresToRefuse = { c, input, failures ->
            val entries = input[GDF.entries].toJsonListOfMaps().mapIndexed { i, entry -> "${GDF.entries}[$i]" to entry }.toMap()
            GedraDataService.get(c).failuresOfEdits(c, formDoc, input[GDF.gedraId].toOptStr(), entries, failures)
        },
    ) { c, request ->
        CounterTokens.bind(c, request[CTR.counterTokens])
        val workflowId = request[GDF.workflowId].toOptStr()
            ?: throw KdrException.mkInput("A ${GDF.workflowId} is required.")
        val declared = c.timed("workflow.lookup") { WorkflowPhases.liveFor(c, WorkflowService.get(c).forClient(c.client), workflowId) }
            ?: throw KdrException("No workflow '$workflowId' for this caller.", code = EXC.notFound)
        // A normal workflow saves only while it is calculated (issue #790): frozen past its relevancy, its state
        // would no longer follow the data a save changes.
        if (declared.def.entry == WfEntry.normal) {
            WorkflowPhases.requireCalculated(c, c.client, declared.def, "saved")
        }
        val taskId = request[GDF.taskId].toOptStr() ?: throw KdrException.mkInput("A ${GDF.taskId} is required.")
        val saveId = request[GDF.saveId].toOptStr() ?: throw KdrException.mkInput("A ${GDF.saveId} is required.")
        val gedraId = request[GDF.gedraId].toOptStr()
        // A normal workflow's task (issue #856): saved only on a form engaged with the workflow, and only by a caller
        // its rule for who may save admits -- judged under the form's lock on the same facts the view shows, so a
        // Save the page offered is one this accepts, and nothing can change the verdict before the write.
        val underLock = if (declared.def.entry == WfEntry.normal) normalTaskSaveCheck(c, declared, taskId) else null
        // A `create` save (no gedraId) may be for another user (issue #727); an `edit` acts on the named form as
        // the caller, so `user` does not apply there and the caller's own context is used.
        val saveCxt = if (gedraId == null) createForUserCxt(c, request) else c
        val pageFields = request[GDF.pageFields].toJsonMapOrEmpty().mapValues { (_, fields) -> fields.toJsonListOfStrings().toSet() }
        saveWorkflow(
            saveCxt, declared, taskId, saveId, request[GDF.entries].toJsonListOfMaps(), gedraId, underLock, pageFields,
        )
    }
}

/**
 * The forms listing's workflow drill-down (issue #792), or null when the request names no workflow: a predicate over
 * a form's state entries that holds when its workflow cell -- by the kernel's [formWorkflowsOf], against the
 * **form's own client's** workflow and its current phase -- shows the named workflow, in the named state when one is
 * given. Resolved per row, so a cross-client listing drills into every client that has the workflow, and a form
 * whose client does not have it (or has it outside its lifetime, or the caller does not see it, issue #1384) simply
 * does not match, as an unknown value does.
 * Each client's phase is taken once, at one moment, for the whole listing.
 *
 * With a keyword ([WAGG.keyword], issue #1600), also only forms whose call to action in that workflow carries it, asked
 * [WAGG.keywordWhose] -- [matchesWorkflowKeyword] over the classification [waiting] gives each row, as the workflow
 * pages' keyword counts are made; handed every row first, so their owners are read in one batch.
 */
private fun workflowDrillFilter(c: KdrCxt, request: Map<String, Any?>, waiting: WaitingSteps): GedraStateFilter? {
    val workflowId = request[WAGG.workflowId].toOptStr() ?: return null
    val wanted = request[WAGG.workflowState].toOptStr()?.let { name -> WfColumnCategory.entries.firstOrNull { it.name == name } }
    val keyword = request[WAGG.keyword].toOptStr()
    val whose = request[WAGG.keywordWhose].toOptStr() ?: CTKQ.any
    val now = c.instanceNow()
    val phases = HashMap<String, WfPhase?>()
    fun phaseIn(client: String): WfPhase? = phases.getOrPut(client) {
        WorkflowService.get(c).forClient(client).workflow(workflowId)?.def
            ?.takeIf { it.entry == WfEntry.normal && WorkflowAudience.of(c).sees(client, workflowId) }
            ?.let { WorkflowPhases.phaseAt(c, client, it, now) }?.takeIf { it.exists }
    }
    fun shows(row: GedraStateRow, states: List<Map<String, Any?>>): Boolean {
        val phase = phaseIn(row.gedraId.client)
        return phase != null && formWorkflowsOf(states) { id -> if (id == workflowId) phase else null }
            .any { wanted == null || it.category == wanted }
    }
    if (keyword == null) {
        return GedraStateFilter(::shows)
    }
    return object : GedraStateFilter {
        override fun prepare(rows: List<GedraStateRow>) = waiting.readOwners(rows.map { it.ownerUserId })

        override fun keeps(row: GedraStateRow, states: List<Map<String, Any?>>): Boolean =
            shows(row, states) && matchesWorkflowKeyword(waiting.weights(row.gedraId, row.ownerUserId, states), workflowId, keyword, whose)
    }
}

/**
 * Only forms with a step waiting on the caller (issue #1637), when [needsMe] asks: [waiting] judges each from its state
 * and owner, and is handed every row first, so their owners are read in one batch.
 */
private fun needsMeFilter(needsMe: Boolean, waiting: WaitingSteps): GedraStateFilter? {
    if (!needsMe) {
        return null
    }
    return object : GedraStateFilter {
        override fun prepare(rows: List<GedraStateRow>) = waiting.readOwners(rows.map { it.ownerUserId })

        // The rows whose every step is assigned to someone else (issue #1937) are settled by comparing ids, before any rule.
        override fun keeps(row: GedraStateRow, states: List<Map<String, Any?>>): Boolean =
            !waiting.settled(row.assignees) && waiting.of(row.gedraId, row.ownerUserId, states).isNotEmpty()
    }
}

/**
 * The keyword search (issue #1597): only forms with a workflow whose call to action carries a keyword the request names
 * a parameter for, asking `mine` (one the caller may act on now) or `any` (whoever may act) -- [matchesKeywordSearch]
 * over the classification [waiting] gives each row, so a row found is one the page draws as the caller's turn. Several
 * keywords asked must all match. A client's own endpoint offers a parameter only for the keywords its workflows use;
 * the shared endpoint offers none. Applied over the states cache before paging, as the status filter is, so
 * `numAvailable` counts what matched; and handed every row first, so their owners are read in one batch.
 */
private fun keywordFilter(request: Map<String, Any?>, waiting: WaitingSteps): GedraStateFilter? {
    val asked = CTAK.all.mapNotNull { keyword -> request[keyword].toOptStr()?.let { keyword to it } }
    if (asked.isEmpty()) {
        return null
    }
    return object : GedraStateFilter {
        override fun prepare(rows: List<GedraStateRow>) = waiting.readOwners(rows.map { it.ownerUserId })

        override fun keeps(row: GedraStateRow, states: List<Map<String, Any?>>): Boolean {
            // Asking only `mine`, a row whose steps are all assigned to others (issue #1937) is settled, as `needsMe` settles it.
            if (asked.all { it.second == CTKQ.mine } && waiting.settled(row.assignees)) return false
            val weights = waiting.weights(row.gedraId, row.ownerUserId, states)
            return asked.all { (keyword, question) -> matchesKeywordSearch(weights, keyword, question) }
        }
    }
}

/**
 * The context a create runs under when it may be **for another user** (issue #727): the caller's own [c] when
 * the request names no `user`, or names the caller themselves; otherwise a sub-context bound to the named user
 * as owner (client / user / org), with [c]'s actor left in place so `createdBy` stays the caller -- the same
 * owner/actor split (#325) `adminFormDocForUser` makes.
 *
 * Creating for someone else is an **administrator's or an editor's** power (issue #1433), and confined to the caller's
 * own scope: the user is resolved through [ReadScopeRules.forCaller], so a client administrator or an editor reaches
 * only their own client (narrowed to their organization if they have one) and a cross-client or out-of-org id simply is
 * not found. An ordinary user's scope resolves only themselves, so they cannot name another. A disabled or deleted
 * target is refused, as it is on the `allClients` on-behalf endpoint -- such an account cannot log in to see or finish
 * the form.
 *
 * Shared by the plain create and the workflow create so the two enforce it identically; the section gate
 * (login) is unchanged, since this is a scope-and-privilege check within an endpoint an ordinary user may call
 * for their own forms.
 */
private fun createForUserCxt(c: KdrCxt, request: Map<String, Any?>): KdrCxt {
    val ref = request[EI.user].toOptStr()?.trim()?.ifEmpty { null } ?: return c
    // Fresh roles before an escalation check, as the home config's admin flags are read (a grant or revoke
    // bites immediately rather than at cookie expiry).
    refreshActingRoles(c)
    val scope = ReadScopeRules.forCaller(c)
    val target = UserService.get(c).resolveUserRef(c, ref, scope)
        ?: throw KdrException("No user matching '$ref'.", code = EXC.notFound)
    // Naming yourself is the ordinary self-create -- no escalation, no rebind.
    if (target.userId == c.userProfile.userId) return c
    // Creating for another user is an administrator's or an editor's power (client-scoped is enough; the scope above
    // already confined *which* user). Checked after resolving so naming yourself never trips it.
    if (!AdminRules.createsFormsForOthers(c)) {
        throw KdrException("Creating a form for another user requires an administrator or an editor.", code = EXC.notAuthorized)
    }
    // Same client only (issue #727 review): these are the ordinary, client-scoped create surfaces -- the form is
    // built in and owned by `c.client`, so a target in another client would create it cross-client, stamped with
    // this client's workflow lineage and gated on its traits. A client admin's scope already excludes another
    // client's user (resolved above -> 404); this also stops an `allClients` admin, whose scope is unrestricted,
    // from reaching cross-client here. Cross-client creation has its own surface (`/admin/formDocForUser`).
    if (target.client != c.client) {
        throw KdrException.mkInput(
            "The user '$ref' is in client '${target.client}', not '${c.client}'. Use the cross-client admin " +
                "surface to create a form for a user in another client.",
        )
    }
    if (target.isDeleted || !target.enabled) {
        throw KdrException.mkInput(
            "The user '$ref' is ${if (target.isDeleted) "deleted" else "disabled"}; a form cannot be created for them.",
        )
    }
    return c.mkSubContext("createForUser", target.client).also {
        it.userId = target.userId
        it.org = target.org
    }
}

/**
 * The core details workflow's form, read in the caller's own scope so a form out of reach answers 404 (issue #658), and
 * confined to the client whose core details are resolved (`cxt.client`): `registry.coreDetails` is that client's, and
 * an `allClients` caller could otherwise name a form in another client that scope alone would admit -- seeding one
 * client's core details workflow with another's data. The edit save is already guarded this way (checkPathClient). The
 * resolver itself reads no gedra, so the one read a core details view needs lives here in the handler layer.
 */
private fun coreDetailsFormRow(cxt: KdrCxt, fullId: String): GedraDataRow {
    val row = GedraDataService.get(cxt).queryGedra(cxt, fullId, GedraDataType.formDoc, ReadScopeRules.forCaller(cxt))
        ?: throw KdrException("No form '$fullId' for this caller.", code = EXC.notFound)
    if (row.client != cxt.client) {
        throw KdrException.mkInput(
            "Form '$fullId' belongs to client '${row.client}', and this core details view is for '${cxt.client}'. " +
                "Use that client's own core details view.",
        )
    }
    return row
}

/**
 * The traits of [row] the caller may not write now, as the pages read them: those a workflow locks (issue #857), then those
 * whose write rule does not hold (issue #2065). [states] is the form's stored state.
 */
private fun lockedTraitsOf(cxt: KdrCxt, row: GedraDataRow, states: List<Map<String, Any?>>): List<Map<String, Any?>> {
    val held = row.entries.mapNotNull { it[GE.traitId].toOptStr() }.toSet()
    return TraitLocks.describe(cxt, row.client, TraitLocks.heldFor(cxt, row, states)) +
        TraitWriteRules.describe(cxt, row.client, TraitWriteRules.unmet(cxt, row.client) { states }, held)
}

/**
 * The approvals a save by this caller would reverse (issue #2054), for the traits they may write now (issue #2073): none on
 * a form [keptToOwner], none for a trait with an entry in [locked] (as `lockedTraitsOf` lists them) that they may not
 * override, none for a trait whose write rule does not hold, and none for one [hidden] from them by its read rule (issue
 * #2077). The rules are asked again rather than read from [locked],
 * which names an unmet rule's trait only where the form holds it or the client supports it. So each surface reads what
 * the caller can act on, without filtering it again.
 */
private fun editReversesOf(
    cxt: KdrCxt,
    row: GedraDataRow,
    states: List<Map<String, Any?>>,
    locked: List<Map<String, Any?>>,
    keptToOwner: Boolean,
    hidden: Set<String>,
): List<Map<String, Any?>> {
    if (keptToOwner) return emptyList()
    val heldAgainst = locked.filter { it[WVF.canOverride] != true }.mapNotNull { it[WFD.traitId].toOptStr() }
    val ruledOut = TraitWriteRules.unmet(cxt, row.client) { states }.map { it.traitId }
    return ApprovalEdits.describe(cxt, row.client, states, row.entries, (heldAgainst + ruledOut).toSet() + hidden)
}

/**
 * The form a per-workflow state endpoint acts on (issue #794): read in the caller's own scope, so one out of
 * reach answers 404, and confined to the client the path named -- the same two guards [coreDetailsFormRow] applies,
 * for the same reasons.
 */
private fun stateTargetRow(cxt: KdrCxt, request: Map<String, Any?>): GedraDataRow {
    val fullId = request[GDF.gedraId].toOptStr()
        ?: throw KdrException.mkInput("A ${GDF.gedraId} is required.")
    val row = GedraDataService.get(cxt).queryGedra(cxt, fullId, GedraDataType.formDoc, ReadScopeRules.forCaller(cxt))
        ?: throw KdrException("No form '$fullId' for this caller.", code = EXC.notFound)
    if (row.client != cxt.client) {
        throw KdrException.mkInput(
            "Form '$fullId' belongs to client '${row.client}', and this endpoint is for " +
                "'${cxt.client}'. Use that client's own endpoint.",
        )
    }
    return row
}

/** The form's current entries split per task (issue #658): each task's are the entries whose trait it collects. */
private fun entriesByTaskOf(declared: WfDeclared, row: GedraDataRow): Map<String, List<Map<String, Any?>>> =
    entriesByTaskOf(declared, row.entries)

/**
 * The check a save of normal workflow [declared]'s task [taskId] runs **under the form's lock** (issue #856): the
 * form has to be engaged with the workflow (a 400 -- put it in first), and the caller has to pass the task's rule for
 * who may save it (a 403), judged on the form's entries and approvals as they stand at the write. Run there rather
 * than before the patch because an engagement change takes the same lock: a check made earlier could be overtaken.
 * A task the workflow does not have is left to the save's own refusal.
 */
private fun normalTaskSaveCheck(c: KdrCxt, declared: WfDeclared, taskId: String): (GedraDataRow, List<Map<String, Any?>>) -> Unit {
    val workflowId = declared.def.workflowId
    return { row, states ->
        // Not one bound to form types the form is not of (issue #1905), judged on the form as stored.
        WorkflowPhases.requireForForm(declared, row.entries)
        if (workflowId !in engagedWorkflowIds(states)) {
            throw KdrException.mkInput("This form is not in workflow '$workflowId'. Put it into the workflow before working on its tasks.")
        }
        declared.def.task(taskId)?.let { task ->
            val judge = WorkflowTaskJudge(
                c, row.client, declared, entriesByTaskOf(declared, row), WorkflowApprovals.of(states, workflowId),
                SchemaService.get(c).cfactsFor(row.client).assemble(c), RowCfacts.of(c, row.userId), row.entries,
                storedTaskFacts(states, workflowId),
            )
            if (!judge.maySave(task)) {
                // When the CTA's filter is what refuses (issue #1595), say who the task waits on.
                throw KdrException(
                    judge.waitingOn(task)?.let { MarkdownFragmentService.get(c).backendPass(c, it) }
                        ?: "You may not save task '$taskId' of workflow '$workflowId'.",
                    code = EXC.notAuthorized,
                )
            }
        }
    }
}

/**
 * Why [judge] refuses the caller approval task [task] of form [row] (issues #787, #1595), judged on the step to give
 * next (issue #1702), in the order a person can act on: whom the CTA waits on, when its filter rule is what stands in
 * the way; that the caller owns the form, when the step's rule would pass but for that (the second-person rule's own
 * words); that they are no reviewer, when that is what is missing; and otherwise that they may not.
 */
private fun approveRefusal(c: KdrCxt, judge: WorkflowTaskJudge, task: WfTask, row: GedraDataRow): String {
    judge.waitingOn(task)?.let { return MarkdownFragmentService.get(c).backendPass(c, it) }
    // The rule of the step to give next (issue #1702).
    val step = judge.currentStep(task) ?: task.approvalSteps.last()
    val rule = SchemaService.get(c).cfactsFor(row.client).parse(step.effectiveApproveWhen)
    val facts = judge.callerFacts + judge.taskFacts(task)
    val workflowId = judge.declared.def.workflowId
    return when {
        RCF.isOwner in facts && rule.matches(facts - RCF.isOwner) ->
            if (row.userId == c.userProfile.userId) {
                "You cannot approve your own form; approval needs a reviewer other than its owner."
            } else {
                "You cannot approve a form owned by another of your own users; approval needs a different person as reviewer."
            }
        WFC.reviewer !in facts && rule.matches(facts + WFC.reviewer) ->
            "You are not a reviewer of task '${task.id}' of workflow '$workflowId'."
        else -> "You may not approve task '${task.id}' of workflow '$workflowId'."
    }
}

/**
 * In Design View, the ftypes [found]'s page may be drawn for, and the one [asked] for when that is not the form's own
 * (issue #1903): null outside Design View, on a node that keeps no ftypes, and for a workflow no task of which collects
 * its form's type's traits. [row] is the form, or null for a new one, which has no type. Refused (400) when the client has
 * no type [asked].
 */
private fun drawnFtypes(c: KdrCxt, found: WfDeclared, row: GedraDataRow?, asked: String?): DrawnFTypes? {
    if (!found.def.collectsFtype || !DesignView.isOn(c)) return null
    val types = FTypeService.getOrNull(c)?.forClient(c.client) ?: return null
    val own = ftypeOf(row?.entries.orEmpty())
    if (asked != null && asked != DSV.noFtype && asked !in types) {
        throw KdrException.mkInput("The client '${c.client}' has no form type '$asked'.")
    }
    return DrawnFTypes(types.values, own, asked?.takeIf { it != (own ?: DSV.noFtype) })
}

/** The same split over entries already in hand as wire maps -- a save's returned item (issue #700). */
private fun entriesByTaskOf(declared: WfDeclared, entries: List<Map<String, Any?>>): Map<String, List<Map<String, Any?>>> =
    taskEntriesOf(declared, entries)

/**
 * The form owner's attributes a `prefillData` function may default a field from (issue #679) -- empty when the
 * workflow declares no prefill (so an ordinary view pays no user read) or the owner cannot be read here. The
 * owner is the form's user for a core details workflow, the caller for a creation view; the attribute keys are [PFO]'s, the
 * same ones `prefillFromOwner` names.
 */
private fun prefillOwnerAttributes(cxt: KdrCxt, declared: WfDeclared, ownerUserId: Long): Map<String, Any?> {
    val wantsPrefill = declared.def.tasks.any { t -> t.resolvedFunctions.any { it.event == WfEventType.prefillData } }
    if (!wantsPrefill || ownerUserId <= 0L) {
        return emptyMap()
    }
    val owner = UserService.get(cxt)
        .queryUsersByIds(cxt, listOf(ownerUserId), ReadScopeRules.forCaller(cxt))[ownerUserId]
        ?: return emptyMap()
    // A visitor of a shared demo prefills no other person's address into a form (issue #2039, #VPRIV).
    return mapOf(
        PFO.publicName to VisitorPrivacy.shownPublicName(cxt, owner),
        PFO.name to VisitorPrivacy.shownProfileName(cxt, owner),
        PFO.email to VisitorPrivacy.shownAddress(cxt, owner),
    )
}

/**
 * Resolves the `user` parameter (issue #545) that the search and import handlers share: the caller-supplied
 * userId-or-email confined to [callerScope], or null when none was named. A ref that resolves to nobody *within
 * that scope* is a 400 whose wording does not say whether the user is absent or merely out of reach -- the one
 * place the confinement rule and its message live, so the two surfaces cannot drift. An ordinary caller's scope
 * is their own user, so they can only ever name themselves; an administrator reaches their client (or all).
 */
private fun resolveTargetUser(c: KdrCxt, request: Map<String, Any?>, callerScope: ReadScope): AuthUserRow? {
    val userRef = (request[EI.user] as? String)?.trim()?.ifEmpty { null } ?: return null
    return UserService.get(c).resolveUserRef(c, userRef, callerScope)
        ?: throw KdrException.mkInput("No user matching '$userRef' is within your access.")
}

/**
 * The forms-list search predicate (issue #538), or null when the caller filled no search field. Built from the
 * client's [columns]: each contributes parameters ([gedraSearchParams]), and a filled one becomes a condition on
 * the row's **display value** for that column -- the same value the listing shows in it, so a person searches what
 * they see. A row satisfies the filter only when it satisfies every filled parameter. A column with choices (issue
 * #1500) matches a value's label as well, since that is what it shows.
 *
 * A number/date parameter arrives coerced (a `Number`); it is compared as text against the row's display value,
 * so both sides read through the same parse. Applied by [GedraDataService.listGedras] before paging, over the
 * cache's client+kind index (the SQL fallback filters its query's rows), with the stated in-memory ceiling.
 */
private fun searchFilter(
    c: KdrCxt,
    request: Map<String, Any?>,
    columns: List<UsageColumn>,
): ((GedraDataRow) -> Boolean)? {
    val active = gedraSearchParams(columns).mapNotNull { param ->
        request[param.name]?.let { it.fmt().ifBlank { null } }?.let { param to it }
    }
    // The free-text term (issue #562), searched across every text field; blank is no term.
    val term = request[EI.q]?.fmt()?.ifBlank { null }
    if (active.isEmpty() && term == null) {
        return null
    }
    val textColumns = textSearchColumns(columns)
    return { row ->
        val byColumn = computeDisplayValues(c, row, columns, c.client).associate { display ->
            (display[UF.columnId].toOptStr() ?: "") to (display[UF.value].toOptStr() ?: "")
        }
        matchesSearch(byColumn, active, c.clientTimeZone) && (term == null || matchesAnyText(byColumn, textColumns, term))
    }
}

/**
 * The owning users of [rows] that [scope] admits, keyed by user id, for the User column a scope-wide caller sees
 * (issue #562). One bulk read ([UserService.queryUsersByIds]): the cache answers the owners it holds, the rest
 * share a single session, and every row is checked against [scope]. An owner outside the scope, or one the
 * store no longer has, is simply absent -- their rows show no owner rather than faulting the page or naming
 * somebody the caller may not see.
 */
private fun ownersOf(c: KdrCxt, rows: List<GedraDataRow>, scope: ReadScope): Map<Long, AuthUserRow> =
    UserService.get(c).queryUsersByIds(c, rows.map { it.userId }, scope)

/**
 * The traits of [rows] named as each row's own client names them (issue #1543), by client and then trait id: the rule
 * every page names a trait by ([formTraitNames]), in that client's schema and resolved with its copy, worked out once
 * per client for the page. A listing spans clients for a caller who sees them all, and the page's catalog is one
 * client's, so the page could name neither another client's own traits nor a global trait that client renamed.
 */
private fun traitNamesByClient(c: KdrCxt, rows: List<GedraDataRow>): Map<String, Map<String, String>> =
    rows.groupBy { it.client }.mapValues { (client, clientRows) ->
        formTraitNames(c, client, clientRows.flatMap { it.traitIds() }.distinct())
    }

/** [row]'s own traits' names out of [byClient], as [traitNamesByClient] worked them out: what a row's `traitNames` holds. */
private fun rowTraitNames(row: GedraDataRow, byClient: Map<String, Map<String, String>>): Map<String, String> {
    val names = byClient[row.client].orEmpty()
    return row.traitIds().mapNotNull { id -> names[id]?.let { id to it } }.toMap()
}

/** The trait ids of [GedraDataRow]'s entries, in entry order. */
private fun GedraDataRow.traitIds(): List<String> = entries.mapNotNull { it[GE.traitId] as? String }

/**
 * The name the User column shows for [owner] (issue #666): the account's own name, else its public name -- and null when
 * that is an address the caller may not see ([VisitorPrivacy]), so the order of a sorted listing tells nothing of it.
 */
private fun ownerSortName(cxt: KdrCxt, owner: AuthUserRow): String? = VisitorPrivacy.shownName(cxt, owner)

/**
 * The sort a listing request asks for (issue #666), or null for the default order. `updated` / `created` order
 * by the row's protocol dates; a display column arrives namespaced (`display_<column>`, [GSORT.displayColumnKey])
 * and orders by that column's value under its declared [UsageKind] -- the namespacing is what keeps a column
 * named like a fixed one from being read as one. An unknown column returns null (the default order) rather
 * than faulting a stale bookmark. The direction is `desc` when [GSORT.sortDir] says so, ascending otherwise; the
 * column's value is read the way the column shows it ([computeDisplayValues] for just that column), by its search
 * shape's kind (issue #1508) and in the order of its choices when it has some (issue #1500).
 */
private fun gedraSortFor(
    cxt: KdrCxt,
    request: Map<String, Any?>,
    columns: List<UsageColumn>,
    scope: ReadScope,
    waiting: WaitingSteps,
    svc: GedraDataService,
): GedraDataService.GedraSort? {
    val column = request[GSORT.sort].toOptStr()?.ifBlank { null } ?: return null
    val descending = request[GSORT.sortDir].toOptStr()?.equals(GSORT.desc, ignoreCase = true) == true
    return when (column) {
        GSORT.updated -> GedraDataService.GedraSort(UsageKind.date, descending) { it.updatedAt?.toString() ?: "" }
        GSORT.created -> GedraDataService.GedraSort(UsageKind.date, descending) { it.createdAt?.toString() ?: "" }
        // The "Contains" summary orders by the row's traits as text (issue #666). Its display shows friendly
        // labels, but those are computed on the frontend (from each trait's title or humanized id); the trait ids
        // sort in the same relative order for the ordinary case where a label is just the humanized id.
        GSORT.contains -> GedraDataService.GedraSort(UsageKind.string, descending) { row ->
            row.entries.mapNotNull { it[GE.traitId].toOptStr() }.joinToString(", ")
        }
        // The owner (the User column, issue #666): for an administrator or an editor (issue #1432), as the column is --
        // an ordinary caller's rows are all their own. Ordered by the name the column shows (the name, else the email). Resolved in the `prepare`
        // hook by one batch read over the whole matched set ([ownersOf]) -- the cache answers what it holds and the
        // misses share a single session, where a per-row lookup would open one session each on a cache-absent
        // node. A user beyond the caller's scope is absent from the map, so `keyOf` reads blank, which sorts last.
        GSORT.owner -> {
            if (!AdminRules.seesOthersRows(cxt)) {
                null
            } else {
                val names = HashMap<Long, String>()
                GedraDataService.GedraSort(
                    UsageKind.string,
                    descending,
                    prepare = { rows ->
                        ownersOf(cxt, rows, scope).forEach { (id, owner) -> ownerSortName(cxt, owner)?.let { names[id] = it } }
                    },
                ) { row -> names[row.userId] ?: "" }
            }
        }
        // The client (the Client column, issue #668): `allClients`-only, as the column is -- a caller who does not
        // see across clients has only their own client's rows, so there is nothing to order by (null = default
        // order). The client is a protocol column on the row, so it needs no per-row resolution.
        GSORT.client ->
            if (!AdminRules.canSeeAllClients(cxt)) null
            else GedraDataService.GedraSort(UsageKind.string, descending) { it.client }
        // The caller's turn (the Your turn column, issue #1599): how many of a form's steps wait on them, by the rule
        // `needsMe` applies. The matched set's states and owners are read in one batch each in the `prepare` hook, so
        // ordering costs what `needsMe` does; a form whose steps wait on no one is 0.
        GSORT.yourTurn -> {
            val turns = HashMap<String, Int>()
            GedraDataService.GedraSort(
                UsageKind.number,
                descending,
                prepare = { rows ->
                    val states = svc.readShownStates(cxt, rows, scope)
                    waiting.readOwners(rows.map { it.userId })
                    for (row in rows) {
                        val id = row.gedraId.fullId
                        turns[id] = waiting.of(row.gedraId, row.userId, states[id].orEmpty()).size
                    }
                },
            ) { row -> (turns[row.gedraId.fullId] ?: 0).toString() }
        }
        else -> {
            val key = GSORT.displayColumnKey(column) ?: return null
            val sortColumn = columns.firstOrNull { it.columnKey == key } ?: return null
            fun valueOf(row: GedraDataRow) =
                computeDisplayValues(cxt, row, listOf(sortColumn), cxt.client).firstOrNull()?.get(UF.value).toOptStr() ?: ""
            if (sortColumn.shape.user) {
                // A user's column (issue #1937) orders by the name it shows, read once per client for the matched set; a
                // user the caller is shown no name for reads blank, which sorts last.
                val names = HashMap<String, String>()
                GedraDataService.GedraSort(
                    UsageKind.string,
                    descending,
                    prepare = { rows ->
                        for ((client, clientRows) in rows.groupBy { it.client }) {
                            val ids = clientRows.associate { it.gedraId.fullId to valueOf(it).toLongOrNull() }
                            val shown = UserFieldUsers.shownNamesOf(cxt, client, ids.values.filterNotNull().toSet())
                            ids.forEach { (row, id) -> shown[id]?.let { names[row] = it } }
                        }
                    },
                ) { row -> names[row.gedraId.fullId] ?: "" }
            } else {
                GedraDataService.GedraSort(sortColumn.kind, descending, choices = sortColumn.choices) { valueOf(it) }
            }
        }
    }
}

/**
 * The owner block attached to a listed row (issue #580, flat keys in #562): a `{name?, email?, persona,
 * personaSuffix?}` map under [GDF.owner]. The persona always and the personaSuffix when the user has one (issue
 * #1097), so a person's admin and member users -- or a batch's `Member A` and `Member B` -- can be told apart. The
 * email whenever the caller may see it, and a display name only when the account has one that is not the email --
 * `name`, else a chosen username (the `UserProfile.displayName` rule). A provisioned account with neither would
 * otherwise repeat its address as its name, and the column's rule is "the email, or the name with the email
 * beneath": sending the name only when it adds something lets the frontend render exactly that without comparing
 * the two strings. Empty for no [owner], so the map addition is a no-op rather than an empty block.
 */
private fun ownerFields(cxt: KdrCxt, owner: AuthUserRow?): Map<String, Any?> =
    if (owner == null) emptyMap() else mapOf(GDF.owner to userBlockFields(cxt, owner))

/**
 * The fields of a user block ([DUF]): the email, the name only when the account has one that is not its email, the
 * persona, and its suffix when the user has one. The one statement of that, for every block that says who a user is --
 * the owner of a row, and the user a listing is confined to. A visitor of a shared demo is told no other person's email
 * (issue #2039, [VisitorPrivacy]), nor a name that is one, so a block may have neither, and a page says the user's id.
 *
 * Theme: #VPRIV.
 */
private fun userBlockFields(cxt: KdrCxt, user: AuthUserRow): Map<String, Any?> {
    val block = linkedMapOf<String, Any?>()
    VisitorPrivacy.nameBesideAddress(cxt, user)?.let { block[DUF.name] = it }
    VisitorPrivacy.shownAddress(cxt, user)?.let { block[DUF.email] = it }
    block[DUF.persona] = user.persona
    if (user.personaSuffix.isNotEmpty()) block[DUF.personaSuffix] = user.personaSuffix
    return block
}

/**
 * [user] as a listing's summary says who it is confined to ([GDF.scopeUser], issue #1095): what the owner block
 * gives ([userBlockFields]), and what makes this one of the person's users and no other.
 */
private fun scopeUserBlock(cxt: KdrCxt, user: AuthUserRow): Map<String, Any?> =
    userBlockFields(cxt, user) + mapOf(DUF.userId to user.userId, DUF.client to user.client)

/**
 * The global admin state surface (issue #600): read one gedra's state, and replace it wholesale. On `/admin/…`
 * rather than `/gedra/…` on purpose -- state is global, so the section gate wanted is the deployment-wide one
 * (`admin` + `allClients`), not the client-scoped `gedra` gate. A separate module, registered once (not
 * per-client-copied, which the `gedra` section is), and never `publicApi`: this is an internal admin tool, not
 * part of the client-facing API.
 *
 * The edit is a **full replace** (issue #600): `writeState` is a whole-set upsert, so a caller reads the state,
 * edits it, and posts the complete set back. A finer per-entry state patch (the state counterpart of
 * `patchGedras`) is left for when a workflow or console needs it.
 */
/**
 * Resolves the gedra an admin state request names (issue #600): its `gedraId` param to the stored row, faulting
 * a malformed id (400), a non-data (config) id (400), and a gedra that does not exist (404) -- so a state read
 * or write acts on a real gedra, an empty state read means "no state" rather than "no gedra", and a write finds
 * the owner its state row must scope to. The section gate confines the caller to `allClients`, so the scope is
 * unrestricted and a 404 means genuinely absent rather than out of reach.
 */
private fun adminStateGedra(c: KdrCxt, request: Map<String, Any?>): GedraDataRow {
    val fullId = request[GDF.gedraId].toOptStr() ?: throw KdrException.mkInput("A ${GDF.gedraId} is required.")
    val kind = GedraService.get(c).readId(fullId).dataType
        ?: throw KdrException.mkInput("'$fullId' is not a data gedra, so it carries no state.")
    return GedraDataService.get(c).queryGedra(c, fullId, kind, ReadScopeRules.forCaller(c))
        ?: throw KdrException("No gedra '$fullId'.", code = EXC.notFound)
}

fun gedraStateAdminSchema(cxt: KdrCxt): SchModule = schemaModule(cxt, "kdr.adminGedra") {
    val stateRef = "${GCFG.globalNamespace}.${GU.stateUnionName}"
    type(GEP.gedraStateDoc) {
        type = SCT.kObject
        description = "One gedra's state: its id and its state entries."
        property(GDF.gedraId, "The gedra whose state this is.", required = true) { derived = true }
        property(GDF.states, "The gedra's state entries.", required = true) {
            type = SCT.array
            items { ref(stateRef) }
            derived = true
        }
    }

    itemEndpoint(
        GEP.adminGedraState,
        "Reads one gedra's state entries (issue #600).",
        HttpMethod.GET,
        outputRef = GEP.gedraStateDoc,
        inputFields = { field(GDF.gedraId, "Id of the gedra whose state to read.", required = true) },
    ) { c, request ->
        // Resolve (and 404) the gedra first, so an empty result means "no state" and a missing gedra is a real
        // 404 -- an item response could not carry the not-found otherwise. Then read its state (admin scope is
        // unrestricted, so it reads whoever owns the gedra).
        val row = adminStateGedra(c, request)
        mapOf(GDF.gedraId to row.gedraId.fullId, GDF.states to GedraDataService.get(c).readState(c, row.gedraId, ReadScopeRules.forCaller(c)))
    }

    itemEndpoint(
        GEP.adminGedraState,
        "Replaces one gedra's state entries with the supplied set (issue #600); a whole-set upsert.",
        HttpMethod.POST,
        outputRef = GEP.gedraStateDoc,
        inputFields = {
            field(GDF.gedraId, "Id of the gedra whose state to replace.", required = true)
            field(GDF.states, "The complete set of state entries to store; it replaces what is there.", required = true) {
                type = SCT.array
                items { type = SCT.kObject }
            }
        },
    ) { c, request ->
        val row = adminStateGedra(c, request)
        val entries = request[GDF.states].toJsonListOfMaps()
        // A state row scopes to the gedra's owner, not the admin, so writeState runs on a context bound to that
        // owner -- exactly as create and import bind one; the caller stays the actor stamped into the audit.
        val ownerCxt = c.mkSubContext("adminState", row.client)
        ownerCxt.userId = row.userId
        ownerCxt.org = row.org
        mapOf(GDF.gedraId to row.gedraId.fullId, GDF.states to GedraDataService.get(c).writeState(ownerCxt, row.gedraId, entries))
    }

    // Create a form document on behalf of another user (issue #672 Slice 3). On `/admin/…`, so the section gate
    // is the deployment-wide one (`admin` + `allClients`) -- an ordinary or client-scoped admin has no business
    // creating another user's documents. The document is owned by the named user in *their* client, and the
    // caller is the actor: the same owner/actor split (issue #325) `createGedra` already makes, bound here the way
    // the admin-state write above binds it. `needsClientConfig` because the entries validate against the target
    // user's client's schema, which must be current on this node (issue #618); the sync is node-global, so the
    // target client's config is brought current even though it is not the caller's own.
    val onBehalfKind = GedraDataType.formDoc
    // The gedra-namespace form-document type, qualified because this module's namespace is `adminGedra` (the
    // state doc above qualifies its cross-namespace ref the same way).
    val onBehalfDocType = "${GEP.gedraNamespace}.${GU.gedraName(onBehalfKind)}"
    itemEndpoint(
        GEP.adminFormDocForUser,
        "Creates a form document owned by another user, in that user's client (issue #672), giving a field a counter " +
            "fills that an entry leaves out the counter's next id. For an `allClients` admin; the shared " +
            "`${GEP.formDocCreate}` is unchanged.",
        HttpMethod.POST,
        outputRef = onBehalfDocType,
        inputFields = {
            field(EI.user, "The user to create the form for -- their numeric id or email. Their client is taken " +
                "from them, and the form is validated against and owned in that client.", required = true)
            // Loose entries, as the admin-state write declares its states (open objects passed through): the
            // real per-trait check is `createGedra`'s, run against the target user's client below, since this
            // one endpoint serves every client and its published union could not be one client's.
            field(GDF.entries, "The entries the form carries, each an instance of a trait the user's client " +
                "supports.", required = true) {
                type = SCT.array
                items { type = SCT.kObject }
            }
            field(GDF.allowAdditionalTraits, GedraDataRow.additionalTraitsHint) { type = SCT.boolean }
            field(CTR.counterTokens, CounterTokens.hint) { counterTokensShape() }
        },
        needsClientConfig = true,
    ) { c, request ->
        CounterTokens.bind(c, request[CTR.counterTokens])
        val ref = request[EI.user].toOptStr()?.trim()?.ifEmpty { null }
            ?: throw KdrException.mkInput("A '${EI.user}' (numeric id or email) is required.")
        // Unrestricted, since the `admin` section already confines the caller to `allClients`: the user may be in
        // any client, and their client is what the form is created in. Absent is a 404, as a retrieve of a
        // missing resource is.
        val target = UserService.get(c).resolveUserRef(c, ref, ReadScope.unrestricted)
            ?: throw KdrException("No user matching '$ref'.", code = EXC.notFound)
        // A disabled account or a deleted tombstone is not a valid owner: `resolveUserRef` returns such rows
        // (ids stay resolvable), but the account cannot log in to see or finish the form, and every
        // administrative user edit already refuses one. Refuse here too rather than mint an unreachable form.
        if (target.isDeleted || !target.enabled) {
            throw KdrException.mkInput("The user '$ref' is ${if (target.isDeleted) "deleted" else "disabled"}; a form cannot be created for them.")
        }
        // An allClients admin creates for other users, not for themselves (issue #672) -- the everyday create
        // surface is for one's own forms.
        if (target.userId == c.userProfile.userId) {
            throw KdrException.mkInput("Use the ordinary form-creation surface to create your own forms; this one is for other users.")
        }
        val entries = request[GDF.entries].toJsonListOfMaps()
        // Bound to the target as owner (client, user, org), the caller left as the actor -- so the id is minted in
        // the user's client, ownership is theirs, and `createdBy` is the admin. The same binding the admin-state
        // write makes above.
        val ownerCxt = c.mkSubContext("createOnBehalf", target.client)
        ownerCxt.userId = target.userId
        ownerCxt.org = target.org
        GedraDataService.get(ownerCxt)
            .createGedra(ownerCxt, onBehalfKind, entries, request.getOptBool(GDF.allowAdditionalTraits) == true)
            .toJsonMap()
    }
}

/**
 * The fields that name one workflow as a listing shows it -- its client, id, resolved label, and phase -- shared by
 * the forms listing's workflow summary (issue #791) and the workflow pages' aggregate (issue #792), so the two
 * describe a workflow the same way and change together.
 */
private fun SchTypeBuilder.listedWorkflowFields() {
    property(WCOL.client, "The client whose workflow it is.", required = true)
    property(WFD.workflowId, "The workflow.", required = true)
    property(WFD.label, "Its name, resolved; its id when it has none.", required = true)
    property(WCOL.phase, "Where it stands in its time windows.", required = true) { options(WfPhase.entries) }
}
