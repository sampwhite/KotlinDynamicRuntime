package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchTypeBuilder

/*
 * Endpoint paths and wire field-names for stored gedra data, in `base/kernel` so the front end names them from
 * the same strings the backend serves them under -- a backend rename then breaks compilation here rather than
 * failing at runtime, exactly as `ADEP`/`AFLD` do for the admin console (issue #393).
 *
 * They are pure string constants and drag no `base/common` dependency. The types they describe -- `GedraDataRow`
 * and the patch classes -- stay in `base/common`: a front end needs the names, not the machinery. That is the
 * same split `AuthUserRow` (in `base/common`) and its `ADF`/`AFLD` names (here) already make.
 */

/**
 * Endpoint paths for stored gedra data, and the type names a response is shaped by.
 *
 * **Build a client's path, not the bare shared one.** Each path here also exists per client
 * (`/gedra/acme/formDoc` beside `/gedra/formDoc`, issue #387), and the *shared* copy publishes the **global**
 * schema -- a form built from it offers choices a client has removed and is refused only on save. So a UI
 * names the path through `clientPath(GEP.formDoc, client)` (the kernel helper), or takes it from the
 * `/schema/endpoints` catalog, which already answers with the caller's own client's paths. Reaching for the
 * bare constant as the path selects the global surface; see `gedraSchema`'s note for the failure it causes.
 */
@Suppress("ConstPropertyName")
object GEP {
    /**
     * The schema namespace the gedra endpoints' types live in (issue #950: under core's `kdr` root). Named once so
     * the endpoint module and the search-type key ([formDocsQueryDefName]) cannot disagree about it.
     */
    const val gedraNamespace = "kdr.gedra"

    /**
     * The section the gedra endpoints live in -- every endpoint here is client-shaped, so the whole section is
     * copied per client (issue #387). Was the namespace too, until the namespace took core's root (issue #950).
     */
    const val gedraSection = "gedra"

    const val formDocCreate = "/gedra/formDoc/create"
    const val formDoc = "/gedra/formDoc"
    const val formDocs = "/gedra/formDocs"

    /**
     * The distinct values a text trait takes across the caller's own documents (issue #581): what a filter
     * box's type-ahead suggests. Client-shaped like the rest, so a caller reaches its own client's copy.
     */
    const val formDocValues = "/gedra/formDoc/values"

    /** The type of one suggested value -- a `{value}` wrapper so the listing envelope carries a distinct-count. */
    const val fieldValueType = "FormDocFieldValue"

    /**
     * The named input type of the forms listing (issue #538). Named rather than inline because a per-client
     * copy carries the type *name*, which resolves to that client's variant -- so a client's usage-derived
     * search parameters can ride on it, where an inline field list would be copied literally and could not
     * vary. Its stable fields (offset, user) are authored; the search fields are generated per scope.
     */
    const val formDocsQuery = "FormDocsQuery"

    /**
     * The forms listing's `summary` (issues #791, #1095): what is true of everything the query could return rather
     * than of one page -- the workflows its workflow column may show (`WCOL.workflows`, when asked for), and the
     * user the listing is confined to ([GDF.scopeUser], when it is confined to one).
     */
    const val formDocsSummary = "FormDocsSummary"

    /** The user a listing is confined to, as its summary says them: a [DUF] block; see [GDF.scopeUser]. */
    const val scopeUserType = "FormDocsScopeUser"

    /** One of a listing's columns, as its summary says them: a [ListingColumn]; see [GDF.columns] (issue #1323). */
    const val listingColumnType = "FormDocsColumn"

    /** Imports form documents from search output for a target user (issue #545). */
    const val formDocImport = "/gedra/formDoc/import"

    /** The type naming an import's result -- what was created and what was thrown away. */
    const val importResultType = "ImportResult"

    const val patch = "/gedra/patch"

    /** The resolved-workflow view a creation page renders (issue #534). */
    const val workflowView = "/gedra/workflow/view"

    /** Puts a form into a normal workflow, or takes it back out (issue #794). */
    const val workflowEngage = "/gedra/workflow/engage"

    /** A reviewer approves a workflow's approval task for a form (issue #787). */
    const val workflowApprove = "/gedra/workflow/approve"

    /**
     * An administrator of the form's client reverses an approval (issue #1787): the step named, and every later step and
     * approval of the workflow with it, giving a reason.
     */
    const val workflowReverseApproval = "/gedra/workflow/reverseApproval"

    /**
     * A person in a step's pool takes it, naming themselves in the user field that assigns it (issue #1937): the step
     * then waits on them alone.
     */
    const val workflowTake = "/gedra/workflow/take"

    /** The person a step is assigned to gives it back to its pool, clearing the user field that named them (issue #1937). */
    const val workflowRelease = "/gedra/workflow/release"

    /** The workflow pages' aggregate (issue #792): per workflow, how many visible forms are eligible, engaged, finished. */
    const val workflowAggregate = "/gedra/workflow/aggregate"

    /**
     * What stands behind a form's Needs Review or Finished chip (issue #789): the engaged workflows emitting that
     * singleton cfact, each with its name and its current action as the caller would see it.
     */
    const val formDocSingletonWorkflows = "/gedra/formDoc/singletonWorkflows"

    /** The trait locks holding for the caller on one form (issue #857): what the raw editor draws read-only. */
    const val formDocLocks = "/gedra/formDoc/locks"

    /**
     * The users a user field may name (issue #1937): the active users of the caller's client who hold the labels the field
     * requires, by id and name only, matching a typed `q`. For an editor or an administrator, who may set such a field;
     * refused for anyone else, so a member is never handed the client's user list.
     */
    const val formDocUserCandidates = "/gedra/formDoc/userCandidates"
    const val formDocUserCandidatesType = "FormDocUserCandidate"

    /** Response type of [formDocLocks]. */
    const val formDocLocksType = "FormDocLocks"

    /** Response type of [formDocSingletonWorkflows]. */
    const val singletonWorkflowsType = "SingletonWorkflows"

    /**
     * Recomputes one form's derived state, per-workflow entries included (issue #794). The design asks for this
     * before batch jobs exist, and expects it to stay the preferred way to force a recompute in a test after
     * they do.
     */
    const val formDocRecomputeState = "/gedra/formDoc/recomputeState"

    /**
     * Reads one form's state entries as stored, with no recompute (issue #1366), shown as every read shows them:
     * without a workflow's that is not live, unless [GDF.includeRetired] asks for those too.
     */
    const val formDocStates = "/gedra/formDoc/states"

    /** Response type of [workflowEngage], [formDocRecomputeState] and [formDocStates]: a form id and its state entries. */
    const val workflowStatesType = "WorkflowStates"

    /** The type naming a resolved workflow view -- open by design, like a UiBlock. */
    const val workflowViewType = "WorkflowView"

    /** Saves a workflow task's collected entries (issue #535). */
    const val workflowSave = "/gedra/workflow/save"

    /**
     * Issues the next id of one of the client's counters (issue #1849): what a page shows in a counter's field before
     * the form is saved, with the token the save sends back. See `CTR`.
     */
    const val counterIssue = "/gedra/counter/issue"

    /** Whether a unique field's value is already held by another of an owner's forms (issue #1851). */
    const val uniqueCheck = "/gedra/unique/check"

    /** Response type of [uniqueCheck]: whether the value is taken, and what to say of it. */
    const val uniqueCheckType = "UniqueCheck"

    /** Response type of [counterIssue]: the id and its token. */
    const val counterIdType = "IssuedCounterId"

    /** The type naming a workflow-save result -- either a refusal with reasons, or the created gedra. */
    const val workflowSaveType = "WorkflowSaveResult"

    /** The type naming what a "delete" removed. */
    const val deletedGedra = "DeletedGedra"

    /** The type of one target in a patch: a gedra, and what is asked of it. */
    const val patchTarget = "PatchTarget"

    /** The type of a patch's targets, grouped by gedra kind. */
    const val patchTargets = "PatchTargets"

    /** The type of what a patch did to one gedra. */
    const val patchedGedra = "PatchedGedra"

    /**
     * The global admin state surface (issue #600): read (GET) and replace (POST) one gedra's state directly.
     * On `/admin/…` rather than `/gedra/…` on purpose -- state is global, so this is a deployment-wide admin
     * endpoint (the section gate requires `admin` + `allClients`), not a client-scoped one, and the first path
     * segment is what selects that gate.
     */
    const val adminGedraState = "/admin/gedraState"

    /** The type naming a gedra's state as returned by [adminGedraState]: its id and its state entries. */
    const val gedraStateDoc = "GedraStateDoc"

    /**
     * Create a form document **on behalf of another user** (issue #672 Slice 3). On `/admin/…`, gated `admin` +
     * `allClients` like [adminGedraState]: the caller names a user (id or email), the form is owned by that user
     * in *their* client, and the caller is the actor stamped into the audit. The shared/`allClients` create
     * surface (`/gedra/formDoc/create`) is untouched; this is the separate on-behalf path.
     */
    const val adminFormDocForUser = "/admin/formDocForUser"
}

/**
 * Field and value names for the form-document import (issue #545): its input parameters, its result envelope,
 * and the discard categories. Each name matches its value, so a frontend and the handler read one spelling.
 */
@Suppress("ConstPropertyName")
object GIF {
    /** Input: the copied data to import -- a single form document, or a `{items: [...]}` wrapper. A Map. */
    const val data = "data"

    /** Input: throw away an entry whose trait the target client does not support (default true). */
    const val forgiveUnknownTraits = "forgiveUnknownTraits"

    /** Input: throw away an entry that fails validation rather than rejecting the whole import (default false). */
    const val forgiveInvalidEntries = "forgiveInvalidEntries"

    /** Input: keep the incoming entry ids instead of minting fresh ones (default false; env-auth only). */
    const val preserveEntryIds = "preserveEntryIds"

    /** Response: the documents created, each with its assigned gedra id and the traits excluded from it. */
    const val imported = "imported"

    /** Response: what was thrown away, one row per (category, trait) with a count. */
    const val discarded = "discarded"

    /** Response (imported[]): the traits excluded from this document, by trait id. */
    const val excludedTraits = "excludedTraits"

    /** Response (discarded[]): which kind of failure this row counts. */
    const val category = "category"

    /** Response (discarded[]): how many entries were thrown away for this (category, trait). */
    const val count = "count"

    // Discard categories.
    /** An entry whose trait the target client does not support. */
    const val unknownTrait = "unknownTrait"

    /** An entry that failed validation against its trait's schema. */
    const val invalidEntry = "invalidEntry"

    /**
     * An entry whose file fields were taken out (issue #1838): the data files they named do not travel with an export,
     * so an import keeps the rest of the entry and drops them -- or, for an entry that does not validate without them
     * (a file field its trait requires), leaves the entry out. Counted per entry, not per field.
     */
    const val dataFile = "dataFile"
}

/** Field names for a gedra's wire shape (see `GedraDataRow.toJsonMap`). Each name matches its value. */
@Suppress("ConstPropertyName")
object GDF {
    /**
     * Whether this call may write traits the client does not support. **Defaults to false** (issue #379).
     *
     * A client's `includedTraits` says which traits its people work with, and by default that is what a write
     * is held to -- so a typo in a `traitId`, or a trait belonging to somebody else's client, is refused
     * rather than quietly stored as an unrecognized shape. Set true to write outside the client's schema
     * deliberately: importing another client's export, or storing a trait this node has not loaded a
     * definition for.
     *
     * It governs **what this call writes**, not what the gedra already holds. A document carrying an entry
     * from before is still editable without the flag, as long as this call is not itself writing an
     * unsupported trait -- otherwise one legacy entry would make a document permanently unpatchable.
     *
     * Reads are unaffected. An unrecognized entry is always carried on the way out, which is what the
     * union's open default branch is for (#301) and what lets one client read another's export at all.
     */
    const val allowAdditionalTraits = "allowAdditionalTraits"
    const val gedraId = "gedraId"

    /** Names a workflow to act on, e.g., the input of the view endpoint (issue #534). */
    const val workflowId = "workflowId"

    /** Names the workflow task a save targets (issue #535). */
    const val taskId = "taskId"

    /**
     * Names the approval step an approve gives (issue #1702): the step the page showed, so a stale page cannot give
     * another. Absent, the task's one step, which only an approval that declares no steps has.
     */
    const val stepId = "stepId"

    /** Why an administrator reverses an approval (issue #1787): required, recorded on the workflow's trail and shown on the task. */
    const val reason = "reason"

    /** The longest [reason] a reversal takes: a sentence or two, not a document. */
    const val maxReasonLength = 500

    /** Names the save option chosen within a task (issue #535). */
    const val saveId = "saveId"
    const val gedraKind = "gedraKind"
    const val client = "client"
    const val userId = "userId"
    const val org = "org"
    const val entries = "entries"

    /**
     * On a workflow's `edit` save (issue #2140): by trait id, the fields the page has controls for, when that is not all of
     * the trait. The save writes those -- one its entry leaves out is cleared -- and leaves every other field as stored, but
     * for one those answers rule out, which is cleared. A dotted path names a part of an object (`address.city`); a list is
     * named whole.
     */
    const val pageFields = "pageFields"

    /**
     * A stored row's **computed display values** (issue #537): a list of `{traitId, label, value, kind}` the
     * list and read endpoints attach from the caller's client's trait-usage rules, so the forms table shows
     * the columns a client declared. Derived -- neither sent nor stored.
     */
    const val displayValues = "displayValues"

    /**
     * A listed row's **trait names** (issue #1543): a map from each of its entries' trait ids to the trait's name, by the
     * rule every page names a trait with (`traitNameOf`), worked out for the **row's** client. A listing spans clients for
     * a caller who sees them all, and the page's catalog is one client's, which knows neither another client's own traits
     * nor its name for a global one. Derived: attached to a listed row and to a single read, never sent nor stored.
     */
    const val traitNames = "traitNames"

    /**
     * A read form's **files** (issue #1838): by data file id, the name, kind, size, and status of each file its fields
     * name, so the form's data holds only the id and what it says of a file is never stale. Derived: attached to a single
     * read when the form names a file, never sent nor stored.
     */
    const val files = "files"

    /**
     * A read form's **users** (issue #1937): by user id, the name and whether the user is still active, of each user its
     * user fields name ([com.dynamicruntime.common.schema.SFMT.user]), as the reader may see them -- a member of a client
     * that hides addresses is never sent one. Derived: attached to a single read when the form names a user. A listing's
     * row with its states adds the user each step's waiting reason names (`WFS.ctaAssignee`), whom no field may name.
     */
    const val users = "users"

    /** In [users] (issue #1937): whether the named user is still active, false once disabled or removed. */
    const val active = "active"

    /** In [users] and a candidate (issue #1937): the name shown for a user, null when the reader may be shown none. */
    const val shownName = "shownName"

    /** The labels a user field requires (issue #1937), its `g-userLabels`, as the candidates endpoint is asked them. */
    const val labels = "labels"

    /**
     * In a forms listing's `summary` (issue #1323): **the listing's columns**, one `{traitId, label, kind,
     * presentation?}` per trait-usage rule, in column order. Said once for the listing rather than on every row, since
     * the presentation is the column's, not the row's; each row's [displayValues] carry only its value.
     */
    const val columns = "columns"

    /**
     * In a forms listing's `summary` (issue #1596): **each search keyword's words** for the caller -- its verb, filter
     * label, column header, report label, and status text ([com.dynamicruntime.common.gedra.workflow.CTKF]) -- resolved
     * for the caller's client, overlays applied, so a page shows a client's wording for a keyword without a copy lookup
     * of its own.
     */
    const val ctaKeywords = "ctaKeywords"

    /**
     * In a forms listing's `summary` (issue #1596): the same words as **each other client with a row on the page** says
     * them, by client id -- for the cross-client view, whose rows come from every client, so a row's status reads in its
     * own client's wording, as its trait names do ([traitNames]). Absent when every row is the caller's client's.
     */
    const val ctaKeywordsByClient = "ctaKeywordsByClient"

    /**
     * The document's **owner** as a block of user-type information (issue #580): a `{name?, email}` map keyed
     * by [DUF], attached to a listed row for a caller who may see other users' documents. Absent -- not empty --
     * for an ordinary caller, whose rows are all their own, and on a single read.
     *
     * Its own block rather than flat `ownerName`/`ownerEmail` keys because more of this kind of information is
     * coming: who last **updated** the document (an administrator may edit another user's), and when the owner
     * created and last touched it -- as distinct from the row's [updatedAt], which any user's edit moves. Each
     * of those is a block of the same [DUF] shape (`owner`, later `updatedBy`), so a frontend learns one shape
     * rather than a widening set of `ownerX`/`updatedByX` keys.
     */
    const val owner = "owner"

    /**
     * List param (issue #600): when set true, `GET /gedra/formDocs` attaches each form's [states]. A boolean
     * on a GET, so it needs `allowCoerce` where declared -- the query string carries it as text.
     */
    const val withStates = "withStates"

    /**
     * Param of `GET /gedra/formDoc/states` (issue #1366): when true, the entries of workflows that are not live --
     * deleted from the configuration, or past their lifetime -- are answered too, and [retiredWorkflows] names them.
     */
    const val includeRetired = "includeRetired"

    /**
     * In the answer of `GET /gedra/formDoc/states` with [includeRetired] (issue #1366): the workflows, sorted, whose
     * entries an ordinary read would leave out. Said once for the answer rather than on each entry, whose envelope
     * every trait shares; a caller tells the entries apart by their `workflowId`.
     */
    const val retiredWorkflows = "retiredWorkflows"

    /**
     * List param (issue #791): with [withStates], also answer the workflow column's `summary` -- a pass over every
     * form the caller may see, so a page asks for it when it first loads or its forms change, not on every page
     * turn, search or sort (none of which change it).
     */
    const val withWorkflowSummary = "withWorkflowSummary"

    /**
     * List param (issues #695, #789): only forms whose **status** -- what the forms list's Status chip shows, by
     * `formStatusOf` -- is this one of the `FSV` values. The core details workflow's own three, or a workflow's
     * Needs Review or Finished where the core details would read Valid. Named `coreDetailsStatus` until issue #1571
     * found it was the form's status all along.
     */
    const val formStatus = "formStatus"

    /**
     * List param (issue #1637): only forms with a step **waiting on the caller** -- an engaged workflow whose current
     * task is theirs to take: an approval they may give, a save the task's own rule names them for, or, on a task that
     * names nobody, their own form's. A save waits on nobody the owner-only rule (issue #1433) keeps out -- an editor,
     * on a form kept to its owner, who neither owns it nor reviews its current work -- while an approval is never kept
     * from anyone. Judged from each form's stored state by the rule the save and approve gates apply, within the
     * caller's read scope; the same rule makes a workflow the caller's turn in the classification (issue #1597). With
     * it, each row carries its [waitingSteps].
     */
    const val needsMe = "needsMe"

    /**
     * On a row listed with [needsMe] (issue #1637) or [withStates] (issue #1597): the steps waiting on the caller, each
     * its workflow's id and label, the task's id, and what it asks of them in words (`SWF.actionText`), in the form's
     * state order. With the states it is also the one thing the classification (`formWorkflowWeights`) cannot read
     * from them: a workflow is the caller's turn exactly when a step of it waits on them, so the page runs the
     * classification with these as its `mayAct` and draws what the backend's keyword search counted.
     */
    const val waitingSteps = "waitingSteps"

    /**
     * On a row listed with [withStates] (issue #1598): why each of the form's steps that waits on someone else does, so a muted link in the
     * workflow cell can say so. One entry per engaged workflow whose current task, still calculating, is not the caller's to take: its
     * workflow id, whom it waits on (`WfWaitsOn`), and the CTA filter's label resolved for the row's client (`WFS.ctaFilterLabel`) when the
     * filter keeps the caller out and has one, the approval's own `waiting` (issue #2017) when it is an approval they may not give, or the
     * note the step's display shows them in its place (issue #2088) when it is a save its rule keeps them from. A workflow frozen outside
     * its relevancy window, or whose call to action is not computed, has none: the listing's summary says when a frozen one closed or
     * opens.
     */
    const val waitingReasons = "waitingReasons"

    /**
     * In a listing's `summary` (issue #1599): how the listing's client draws each row's workflows, a `WorkflowLayout`
     * name -- the client's listing setting, which the page reads rather than deciding. Always present.
     */
    const val workflowLayout = "workflowLayout"

    /**
     * In a listing's `summary`, with [withWorkflowSummary] (issue #1599): how many forms of the listing's scope have a
     * step waiting on the caller -- what [needsMe] would list, whatever the search -- the count the Your turn column's
     * header gives ("To review (4)").
     */
    const val yourTurnCount = "yourTurnCount"

    /**
     * In a listing's `summary` (issue #1095): **the user the listing is confined to**, when the request named one
     * (`user`) -- who the server resolved that to. The request may name the user by id or by address, and an address
     * names a *person*, whom the server resolves to their default user; without this a caller is shown one of that
     * person's users' documents and never told which. Said by the listing itself, from the one resolution that
     * confined the rows, so it cannot be a different user than the rows are of, and it costs no lookup. A [DUF]
     * block with every field of it. Absent when the request named no user.
     */
    const val scopeUser = "scopeUser"

    /**
     * A gedra's **state entries** (issue #600): a list of `StateEntry`s, attached to a listed form when
     * `withStates` is asked for, and the payload of the admin state endpoints. Derived -- read from the states
     * cache, neither sent to create nor stored on the data row -- and absent, not empty, when not requested.
     */
    const val states = "states"

    const val createdAt = "createdAt"
    const val updatedAt = "updatedAt"

    /**
     * The workflow reference a gedra was created under, when a creation workflow made it (issue #533): a
     * `WfRef` text -- bundle id and workflow id. Configuration lineage, recorded once and never rewritten;
     * absent for a gedra created any other way. A key in the gedra's `data` map, not a trait, so every trait
     * stays user-editable.
     */
    const val creationWorkflowId = "creationWorkflowId"
}

/**
 * The field names inside a document's **user-information block** (issue #580) -- [GDF.owner] today, and the
 * `updatedBy` and per-user timestamps to come, which share this shape. A `D`ocument-`U`ser `F`ield. Each name
 * matches its value; only the fields a caller may see are attached, so a reader treats every one as optional.
 */
@Suppress("ConstPropertyName")
object DUF {
    /** The user's display name, present only when the account has one that is not its email (issue #580). */
    const val name = "name"

    /** The user's email (their login id), absent where the caller may not see it: a visitor of a shared demo, another's. */
    const val email = "email"

    /** The user's numeric id: which user this is, where an email is a person who may have several (issue #1095). */
    const val userId = "userId"

    /** The client the user belongs to (issue #1095). */
    const val client = "client"

    /** The user's persona (issue #1097): which of the person's users this is, `PERSONA`'s value -- `member`, `admin`. */
    const val persona = "persona"

    /** What tells same-persona users of one address apart (issue #1097); present only when the user has one. */
    const val personaSuffix = "personaSuffix"
}

/**
 * The properties inside a document's user-information block ([DUF]) -- declared once, beside the field names,
 * so a block's shape lives in one place rather than re-listed at each site (issue #580). The [GDF.owner] block
 * composes it today, and the `updatedBy` block to come will too. The persona is always present; the name only when the
 * account has one that is not its email, the email only where the caller may see it (issue #2039), and the personaSuffix
 * only when the user has one, so those three are optional (issue #1097 added the persona pair, so a person's users can be
 * told apart). All are
 * computed, never sent -- the caller marks the containing block `derived`, and that carries to these, so they are
 * not repeated as such.
 *
 * The property *type* defaults to string (see `property`), which is what all of them are; a caller composes this into
 * a `kObject` property whose own presence is already gated (an ordinary caller gets no block at all).
 */
fun SchTypeBuilder.userBlockProperties() {
    property(DUF.name, "The user's display name, when it is not the email.")
    property(
        DUF.email,
        "The user's email (their login id). Absent where the caller may not see it: a visitor of a shared demo sees only their own.",
    )
    property(DUF.persona, "The user's persona: which of the person's users this is ('member', 'admin'); it grants nothing.", required = true)
    property(DUF.personaSuffix, "What tells the user apart from the address's other users of the same persona, when it has one.")
}

/**
 * The properties of a block that says **which user** (issue #1095): [userBlockProperties] -- which carry the persona
 * and its suffix -- and the two things that with them make this one of a person's users and no other, the id and
 * the client. For [GDF.scopeUser], where the point is to say which of a person's users a listing resolved an
 * address to.
 */
fun SchTypeBuilder.identifiedUserBlockProperties() {
    userBlockProperties()
    property(DUF.userId, "The user's numeric id.", required = true) { type = SCT.integer }
    property(DUF.client, "The client the user belongs to.", required = true)
}

/** Field names for a patch's request and its answer (issue #337). Each name matches its value. */
@Suppress("ConstPropertyName")
object GPF {
    /** The request's targets, keyed by gedra kind. */
    const val targets = "targets"

    /** Within a target: the edits asked of that one gedra. */
    const val edits = "edits"

    /**
     * On a patch (issue #857): the writer's reason for overriding the trait locks its edits touch -- asking is
     * explicit, so a patch without one is refused by a lock even from someone who may override it. Recorded on the
     * locking workflow's trail.
     */
    const val overrideReason = "overrideReason"

    /** In the answer: what became of each edit, keyed by the trait it named. */
    const val outcomes = "outcomes"

    /** In an outcome: whether the edit changed anything. */
    const val applied = "applied"

    // On a refusal partway through a patch of several targets (issue #1307), under the error's `extraData`: the
    // targets apply one transaction each, in order, so some may already have landed when one is refused.

    /** The targets that committed before the refusal, each as the answer would have given it: its id and outcomes. */
    const val committed = "committed"

    /** The id of the target the refusal is for. */
    const val refused = "refused"

    /** The ids of the targets after it, never attempted. */
    const val notAttempted = "notAttempted"
}
