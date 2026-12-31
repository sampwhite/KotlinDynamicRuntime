## The forms listing is named for whose forms it shows (issue #1091)
<!-- Theme: #RDSCP -->

"My forms" for a caller who lists only their own; "Forms" for one who administers a client, whose listing is every
form in it. Three places say it and all three agree: the **menu entry**, the **page heading** and the **back link**
from a form.

- **One rule, asked twice.** The backend's `AdminRules.isClientAdministrator` -- which is also how far the caller's
  reads reach (`ReadScopeRules.forCaller`). The menu asks it as a cfact (`kdr:administersClient`): two entries for
  the one page, mutually exclusive, `HMENU.forms` "My forms" and `HMENU.clientForms` "Forms". The page is told it
  as the home config's `administersClient` feature. **Not** `canManageUsers` and not the admin level: both are true
  for a `public` self-administrator, who reads only their own forms.
- **The page is called what its menu entry is called.** The page reads its name from the shell, not from a fetch of
  its own (`ShellFacts`, `useShellFacts`): `App` provides what the app bar's config read said (`shellFactsOf`), which
  includes the label of whichever entry of the caller's menu routes to the forms listing. So the heading and the back
  link follow a client's renaming of the entry, and a move between pages names the page at once. With no such entry
  (a client hid it) the name falls back on the caller's fact, and until the shell has been told -- a moment after a
  hard reload, or for good if its config could not be read -- it is "Forms", which is true whoever is looking
  (`formsListingName`).
- **`backToListing` draws a component** (`BackLink`) so its label can follow the context; `backLabel(page, facts)` is
  the pure rule. Every other listing has one name.
- **The page's own copy says "the forms", never "your forms"** (`formsLoadFailureLead`, the raw editor's hint): it is
  read by administrators looking at other people's forms as often as by their owners.
- **Reports is offered by the same fact** (`administersClient`): its endpoints admit a client's administrator, so a
  `public` self-administrator is offered neither it nor the Clients entries.
- **Two ids to a client's menu overlay.** A rename or a hide of `forms` keeps meaning what the client's ordinary
  users see; `clientForms` is its administrators' entry, listed beside it in the Clients page's menu editor.

## What a client calls a form (issue #1940)

A client whose forms are claims or applications says so once: the `home` file's `forms` namespace has the word
(`form`), its plural (`forms`), and with its article (`aForm`), and the app's sentences about a form are made from them
(`FormWords`, from the shell's copy as `ShellFacts.formWords`, covered by `FormWordsTest`). Which words are keys:

- **Keys of their own**, each a template over `${form}`, `${forms}`, and `${aForm}`, with a `none` copy note since they
  follow the words: **New form** (`newForm`, also a creation workflow's title while it loads), **Edit form**
  (`editForm`), **View form** and **Delete form** (`viewForm`, `deleteForm`), the empty list's button (`createFirst`,
  **New form** too, so the button has one name and the page it opens has it, issue #2153), and its empty lines
  (`noneYet`, `noneToList`, `noneMatch`, and a workflow listing's `noneInState`, over `${state}` too). A client's
  template that names something it is not given falls back to the shipped sentence.
- **Words in code**, never keys: the count and "Show more" (`listingCountText`, `showMoreBar`, given the two words), the
  saved note (`savedNotShownNote`), the delete questions (`deleteFormQuestion`, `deleteRowQuestion`), the errors, a
  workflow's page's notes (`workflowNote`, `coreDetailsNote`), the core details page, the raw edit page a form's own page
  links (`EditFormPage`), the "Showing forms for" box over another user's forms (`FormsScopeBar`), a workflow listing's
  line and a workflow's phase (`workflowDrillNote`, `workflowPhaseText`), the Workflows page's empty line, and Home's
  "Waiting on you" card's unnamed form (`FormWords.aFormCapitalized`). A sentence opening with the word uses the
  capitalized article.
- **"form" stays** on the admin pages (Clients, Customers, Reports' counts, form states, a workflow's windows), the
  trait-picker create page a client with no creation workflow falls back to (`NewFormPage`), the client switch's note,
  and **Create a form for a user…**: the platform's words for the platform's people.

A new sentence about a form on a page a client's people see takes `useShellFacts().formWords` and says the word, not
"form".

## A trait is named by one rule (issue #1520)

The Contains column and the form view's "Contains:" line name each trait as every page does: its data type's layout
`label` (one line since issue #1534), then its data type's `title`, then its id humanized (`summarizeForm`, through the kernel's
`branchDisplayName` and the catalog's `fieldLayouts`). So the listing says what the form's heading says, follows a
rename in the trait designer, and follows a client's alteration of a global trait's heading. The trait choice and the
entry headers in a friendly form use the same rule (`friendlyBranchLabel`); the sort by Contains still orders by the
trait ids.

**The names come from the row first** (issue #1543). Each listed row, and a single read, carries `traitNames`: its
entries' trait names worked out on the server by the same rule (`formTraitNames`) for the **row's** client, once per
client on the page, with that client's copy for a pulled heading. `summarizeForm` uses a row's name and falls back to the
catalog for a trait it has none for. This is for the cross-client view below, whose rows come from every client while
the catalog is the admin's own client's: from the catalog alone, another client's own trait would be named by its id,
and a global trait that client renamed would get the admin's client's name for it.

## A form's info page shows its core details (issue #1571)

A row's **View Info** opens the form through its client's core details workflow (`CoreDetailsEditPage`), so the page
shows the form's **core details** -- what every form carries -- and not the traits its workflows collect. A line under
the title says so (`coreDetailsNote`), unless the workflow has help of its own (`workflowHelp` copy), which says it in
the client's words instead; **View raw** shows everything. Listing the workflow traits on the page is in
`deferred-work.md`, under someone wanting a form's whole data in one place.

## A form being read says what its values are (issue #1876)

Every read-only view of a form -- the info page, an approval showing traits, a task with no save, a form kept to its
owner as an editor sees it -- is `SchemaForm` with `editable` false and `friendly` true, which `readsOnly` names. Such a
form gets the class `read-only`, and:

- **Labels in one column, values in the next** (`.schema-form.read-only` in `app.css`): a label takes the column's
  width, 220 pixels, and wraps within it, so values line up whatever the labels say; each value starts level with its
  label's first line, so long text no longer starts above its label. A wide value (pretty JSON, a table) still takes the
  row's whole width, under its label. Below 600 pixels a label sits over its value. The
  workflow page's step rail goes above the task below 640 pixels, since beside it the task had no room.
- **Nothing about entering a value** (`fieldFrame`): no required mark, and no bounds or layout hint. The description is
  the layout's `readDescription`, words for whoever reads the value; without one, a description only where
  `describesValue` says it explains the value -- a field nobody enters, computed (`g-derived`) or counted
  (`g-counter`). An entered field's `description` says what to type, so it goes. Showing an explanation behind a "?"
  rather than under the value, and explaining each value of a choice, are in `deferred-work.md`. **This is decided field by field**, from
  the field's own `editable`, not the form's: a field that cannot be filled in on an editable page -- a locked trait, a
  form kept to its owner, a computed field -- also shows no required mark, hint, or entered-field description, while the
  page's other fields keep theirs. Only the column layout belongs to the whole form (its `read-only` class).
- **A moment in the client's zone** (`friendlyValueText`): a `date-time` reads as `formatTimestamp` has it ("Nov 20,
  2026, 10:30 AM GMT-8"), as the editable field shows it, not as stored. A day alone stays as it is.

The endpoint catalog's read-only view is not friendly: it documents the wire, so it keeps its required marks, hints, and
raw values.

## The forms listing across clients (issues #668, #714)
<!-- Theme: #CLCPY -->

An `allClients` admin's forms listing starts as the **cross-client view**: every client's rows, a Client ID column
(headed as an id, since that is what it shows and sorts by, issue #1438), and the admin's *own* client's columns and
filters. Choosing a client in the `Client:` selector changes the **whole surface**, not just the rows: `loadForClient`
re-fetches the catalog with `client=X`, so the list, get, patch, delete and values endpoints become X's `/gedra/X/…`
copies, the columns and filter fields come from X's `formDocs`, and `client=X` still rides as the row filter. The path
alone also confines the rows to X: on a client's own copy, an `allClients` caller reads that client's rows
(`ReadScopeRules.forCaller` and `KdrCxt.clientFromPath`, issue #1575). The rules that follow from that:

- **A form's client comes from its gedra id, never from the selector.** The raw editor and the core details page read
  it with `formClientOf(id)` and ask the backend for the endpoint on *that* client's surface
  (`fetchFormEndpoint` → `/schema/endpoint?resolveClient=true&client=X`). The backend resolves the copy **and
  falls back** to the shared endpoint for a client that varies nothing — a page must never form a
  `/gedra/<client>/…` path itself, because only the catalog knows whether the copy exists (an exact lookup
  found nothing for `public`, and the edit page said the account had "no way to edit forms").
- **The workflow view and its save follow the resolved path.** `clientOfResolvedPath` says whether the view
  came from X's copy; the save posts to the same copy, so a core details workflow is edited under X's rules.
- **Every way home from a save goes through `formsListingReturn`.** The editors' Done (#726) and all three create
  surfaces -- the trait picker, the creation workflow, create-for-user -- go home the same way: the listing's search,
  sort and chosen client carried back, and the row flagged to flash. (A core details workflow *save* stays on the form;
  Done is what returns.) A create goes through `formsCreateReturn`, which adds two rules: it is marked (`hlc=1`) so a
  row the listing cannot show is announced rather than silently absent, and it returns **only while the user is still on
  the page the create was launched from** -- capture `routeParams()` before the `launch`, because a slow response must
  not pull someone out of wherever they went next. Keep the save button busy across that navigation (no `running =
  false`, no `finally` reset): the page unmounts a tick later, and a live button in between makes a second form.
  Create-for-user returns to the listing it was launched from, as it was (#762 review; see the next bullet).
  `formsArrivalNote` is the reading half, and names the reason (filter, sort, or neither). A new save surface calls the
  helpers; it does not build its own address. #758 was the workflow create keeping an in-place "Form created" page after
  the picker had moved to this return (#663).
- **"New form" creates in the caller's own client**, so it is not offered under a chosen client and the note
  under the selector says so. Creating for someone else is its own surface, **Create a form for a user**
  (`CreateForUserPage`, #727): pick the user, then fill in the form drawn from *that user's client's* create
  schema and posted to the admin on-behalf endpoint. Both create pages draw the client's create schema and
  omit the same fields (`formCreateOmittedFields`: the power flag and `user`) -- the user is the page's answer,
  appended to the body by `formForUserBody`, never a box in the form (#762 was one page drawing it). A success
  returns to the listing the page was launched from **as it was**, never to the user's client's listing: that
  switched the admin's Client selector to a client they never chose, and the cross-client view shows the new
  row with its Client column anyway.
  Within the caller's own client, **New form** and the creation workflow offer a user picker
  (`FormUserPicker`) to whoever `createsFormsForOthers` admits: an administrator or an editor (#1433).
- **A form kept to its owner** (`kdr:ownerOnly`, #1433) is read-only for an editor who is neither its owner
  nor a reviewer of its current work: the locks answer and the workflow view say `keptToOwner`, the raw editor
  draws the form uneditable, and the workflow pages offer no Save or Start, each saying why once
  (`TraitLockCopy.keptToOwner`, the server's refusal word for word).
- **Engaging opens the form for editing** (#1496). A workflow page's **Start** (issue #1691: the button says **Start**
  and its line *This form has not started this workflow...*, both the `workflowCell` copy's `start` and `notStarted`
  through `ShellFacts.workflowWords`, as the list's link says it; the endpoint and the code keep "engage"), once it
  succeeds, puts `edit=1` in
  the address (`engagedRoute`, replaced rather than pushed) before the view is read again, so the page lands where
  the Workflows column's link to a workflow that is the caller's turn opens (`workflowPageRoute(..., edit = true)`). The remount
  still asks `offersEdit` of the task shown, so a workflow whose open step is someone else's lands read-only.
- **A highlighted Start engages on arrival** (#1662). Its link carries `engage=1` (`HP.engage`, `workflowPageRoute(...,
  engage = true)`) beside the first task and `edit=1`; the workflow page engages as its Start button would, then takes
  the flag out of the address, so a reload or Back never engages twice. A form that can no longer engage (already in,
  or not eligible now) drops the flag, the refusal shown as Start's is.
- **A satisfied step says so, and offers Next** (issue #1694). On a workflow page that shows one task at a time beside
  the rail, a step whose rail entry draws the green check, with nothing unsaved (`stepSatisfied`), says *Nothing more
  is needed on this step* beside its Save, with the rail's check: what the step asks of anyone is there and valid.
  Never "complete", since the step can still be changed; the rail's tooltip says the same (`railExplanation`). Both
  are the `workflowCell` copy's `stepSatisfied`. A task with a `doneWhen` (#2053) that everything is there for, and whose
  data does not say it is finished, has the empty mark and *Not finished yet* in its tooltip; the view gives the rule, so
  unsaved values are judged by it too (`localTaskStatus`). When the workflow has a next task (`nextTaskAfter`), a link-styled
  **Next: <step> →** (`nextStep`) opens it as choosing it in the rail does -- the task being left gets its whole
  check, its working values stay -- and asks nothing about whether the caller may act on it, so on a finished workflow
  it steps forward one task at a time. It shows while the step is complete with unsaved edits too, and is not offered
  for a next task its display disables, as its rail entry is inert; a task's own availability, when tasks gain one,
  belongs in the same rule.
- **An approval shows what it approves** (issue #1695). Above its prompt -- or above its display's text -- an approval
  task draws the traits of the tasks its approval shows (`showTasks` on the view's approval, which the backend
  resolves: those the approval names, else the nearest earlier task that collects traits; `approvalShownTraits`),
  through the same `traitSection` as their own task, read-only since an approval saves nothing. None on a step its
  display disables. **Or the traits it names** (issue #1875, `showTraits`), which no task of its workflow need collect:
  the view's approval sends them (`shownTraits`) with the form's entries for them (`entries`, parsed as `shownValues`),
  and `traitSection` draws those values in place of a task's (`shownBy`). An approval laying out what it shows its own
  way sends its own `fieldLayouts`, which stand in for the view's, for named traits and shown tasks' alike.
- **An approval may be given in steps** (issue #1702). The view's approval speaks of the step waited on
  (`currentStep`: its prompt, button, and `waiting`) and lists every step (`steps`). The page draws a line per step
  given, by its label (`givenStepLines`), above the prompt, in place of the one approved line once all are given; the
  approve names the step it showed (`stepId`), so a stale page is refused (409) rather than giving the next step. Who
  the step waits on is the view's `waitingOn` (the step's rule is the CTA filter), else the approval's `waiting`.
  Neither is shown while the form is not in the workflow, or once it has closed (issue #2205): nobody can give it then, so
  the page says that instead (`approvalNotUnderWay`), of the step and never of "approving", as the approval may be a commit.
- **An approval says itself in its own words** (issue #2017), since it is often a commit or a filing rather than an
  approval. Beside its prompt and button, the view's approval sends the current step's `confirm`, `confirmNote`, `unsaved`,
  and `failed` (the kernel's `WfApprovalWords`, parsed as `words`), each where the configuration gives it, and the page
  says its own otherwise (`approveQuestion`, `approveConfirmText`, `approveUnsavedText`, `approveFailedText`). An approval
  given at once may have a `label` and a `waiting` too, as a step does: its record then reads "Final decision by Robin on
  …" in place of "Approved by Robin on …", and the forms list gives its `waiting` as the reason in place of the client's
  `waitingForApproval` (`waitingReasonOf`). A label also stands for "approval" in everything said about reversing it
  (**Reverse “Final decision”…**), and an approval given at once is called by it among the later ones a reversal or an edit
  takes (`approvalName`); without one, by its task. The reason under a waiting link is copy, drawn as inline Markdown as the
  form draws it, with a person's name in it escaped.
- **An administrator reverses an approval** (issue #1787). A step given carries `canReverse` for an administrator of
  the form's client while the workflow is calculated (`WorkflowApprovals.mayReverse`, the rule the endpoint enforces),
  and the page draws **Reverse approval…** under its line: `DangerConfirm` with a required reason (`askReason`), its
  question naming the later steps and approvals that go with it (`reversalQuestion`, `reversalTakesWith`), then
  `POST /gedra/workflow/reverseApproval` with the step, and a reload through `onApproveSettled`, a refusal shown by the
  task as "Couldn't reverse the approval." (`ApproveRefusal.lead`). Like approving, it waits while another approval or
  reversal runs (`blocked`) and while any task holds unsaved edits. A step reversed in this engagement and not given
  again shows `reversedLine` above the prompt -- who, when, why, and "with “…”" when it went with an earlier approval --
  to everyone who sees the task, until it is approved again. One a saved change reversed (`reverseOnEdit`, #2054) says
  what was changed in place of why ("Assessment was changed.", the step's `reversedEdited`).
  The approve confirmation says its own `confirmNote`, else "Only an administrator can reverse an approval.", or for a
  `reverseOnEdit` approval that a saved change to what it shows reverses it too (`approveConfirmText`), which is said after
  a `confirmNote` as well.
- **A trait held for the caller says why, where it is shown.** The view and the locks answer list `lockedTraits`
  (`TraitLock`): a workflow's lock (#857), or a trait whose write rule does not hold on the form (#2065), which has a
  `writeMessage` in place of a workflow and is never overridable. The workflow form draws either read-only and leaves it out
  of the save, with a line under its heading on a task the caller may save (`heldLines`): the rule's message, or "Locked
  while this claim is in the Settlement workflow." -- *while*, since "locked by Approval" read as though approving had
  locked it. The raw editor says both in a notice above the form (`heldNotice`) and on the section (`lockNoteFor`). It keeps
  a locked section editable, since an override may save it, and draws a ruled one read-only with no remove
  (`elementHeld`), leaving its trait out of the choices for a new section (`traitsNotOffered`).
- **Creation leaves out a trait a new form may not hold** (#2065). The creation workflow's view comes without it, so the page
  decides nothing. The trait pickers (`NewFormPage`, `CreateForUserPage`) read the catalog's `notAtCreation`, which is the
  named client's, and offer no section of those traits.
- **A save that would reverse an approval says so first** (#2054). The view and the locks answer list `editReverses`:
  per trait the caller may write now (past its locks and its write rule, and none on a form kept to its owner, #2073),
  each approval given now that a saved change to it would reverse, with the later approvals that go with it. So the
  page filters nothing out: the workflow form puts a heads-up line under such a trait on a task the caller may save
  (`editReversesHere`), and the raw editor one line per approval naming its traits (`editReversesLines`); approvals of
  two workflows are each named with their workflow. Either ends with
  the traits those approvals take from the form (#2067, each entry's `removes`): "It also removes Release from the form."
  The reverse confirmation says the same of its step (`removes`), with any approval of another workflow that goes for
  showing one of them (`alsoReverses`), in `reversalQuestion`. The page has no control that withdraws a form from a
  workflow, so no confirmation of one either.
- **A workflow's listing is its own page** (`page=workflowForms`, issue #792): where a count on the Workflows
  page leads. `FormsPage` draws it in workflow mode -- the workflow as heading, a state switch, `← Workflows` --
  with the workflow and state riding the address as search keys (`formsDrillKeys`) so showing more, sorting and a client
  switch carry them, but kept by Clear and part of the page's history identity, never a chip. Every way home
  reads the listing off `from` (`formsListingOf`, honouring only the two forms listings), so a form opened
  there returns there; a `page=forms` address naming a workflow is routed to the workflow's listing, so old links
  still open where they did.
- **A workflow's listing with no form to start on offers to make one** (issue #2149). A workflow's listing has no New form
  button, since a new form is in no workflow yet. The exception is the listing of every form the workflow applies to (no
  state chosen, nothing narrowing it, every row loaded) where none is one the workflow can start on
  (`workflowLacksForm`): it says the workflow runs on a form already made, or can start on none of those listed
  (`workflowNeedsFormNote`), over **New form**. The new form comes back to this listing, flashed,
  with the workflow's Start in its row. It is offered only for a workflow a new form may start (`startsOnNewForm`:
  normal, and in its engagement window), read from the workflow view with no form; that view also gives the heading its
  label when no listed form shows the workflow, as the summary then does not name it.
- **A keyword count on the Workflows page** (issue #1600): for each search keyword some listed workflow's calls to
  action may carry, the aggregate's `keywords` count the forms whose call to action in that workflow carries it --
  **Anyone's** (`any`) and **Yours** (`mine`) -- under the keyword's `columnHeader` ("To review"), a blank pair for a
  workflow that carries none. The words are the aggregate summary's `ctaKeywords` (across clients, a count's tooltip
  takes its own client's from `ctaKeywordsByClient`; the header stays the caller's) and the `home` file's
  `workflowCell.keywordAny`/`keywordMine`. A count leads to the workflow's **engaged** listing narrowed by
  `workflowKeyword`/`workflowKeywordWhose` (`workflowKeywordDrillRoute`), a drill-down pair of its own declared on every
  listing endpoint: the keyword's search parameter (`review=mine`) asks of every workflow and only a client's own listing
  takes it, while a cross-client caller's drill goes to the shared one. The line under the heading adds the chip's words,
  "-- Needs review: Yours" (`keywordCountWords`), and choosing a state, Engaged included, drops the pair. Backend and page
  count by one rule (`matchesWorkflowKeyword`), so a count and its forms cannot disagree.
- **Choosing a client drops the `user` scope** (`formsSearchForClient`): a user belongs to one client. A shared
  `client=X` link opened by a caller without `allClients` drops the selector from the search too
  (`formsInitialSearch`), since no control would let them clear it.
- **Publish the surface with its rows.** `loadForClient` stages the catalog, endpoints, search and first page
  in locals and publishes them together, so a failed switch leaves the previous surface whole rather than X's
  controls over the old rows.

## A status a search keyword sets reads in the client's words (issue #1596)

The listing's summary carries `ctaKeywords`: each search keyword's words (verb, filter label, column header, report
label, status text), resolved on the backend for the caller's client, so a client's overlay of the `home` file's
`ctaReview` namespace is what shows. The Status column's chip and the status filter read a status a keyword sets --
Needs Review is `review`'s -- through `formStatusLabel`, falling back to `FormStatus.label` before the summary arrives.
In the cross-client view a row's chip reads in **its own** client's words, as its trait names do: the summary adds
`ctaKeywordsByClient`, the same words for each other client with a row on the page, and the table picks the row's
(`CtaKeywordWords.byClientFrom`). The filter and its chip stay in the caller's client's words.
The verb is on the Workflows cell's links (#1598, below); the other words wait for the pages that show them (#1599, #1600).

## What each workflow asks of the caller, and the keyword search (issue #1597)

The backend half of the call-to-action cell, which the Workflows cell draws (#1598, below):

- **The classification** is `formWorkflowWeights` in the kernel: each workflow of a row's cell, from its states, weighed
  `yourTurn`, `waiting`, `available`, or `settled`. It replaces `WfColumnCategory` for the cell, which stays the
  workflow pages' phase (their counts and drill-down). The one input it cannot read from state, whether the caller may
  act on a call to action, is the rule of "Waiting on you" below: a workflow is the caller's turn exactly when a step of
  it waits on them. Asked `withStates`, a row carries its `waitingSteps` as it does with `needsMe`, and the page passes
  their workflow ids as the function's `mayAct`. So the page, `needsMe`, and the keyword search run one rule.
- **The keyword search** is a parameter per keyword on a **client's own** listing (`/gedra/<client>/formDocs`), for the keywords
  its workflows use: `review=mine` (the caller's turn for a review) or `review=any` (awaiting review, whoever acts). The
  shared listing has none, so the page offers the quick filters only where it lists one client. Applied before paging,
  so `numAvailable` counts the matches.

## The Workflows cell draws what each workflow asks of the caller (issue #1598)

The cell is the classification drawn: all of it in the `combined` layout, and the rest beside a Your turn column in
`split` (#1599, below). The page
decides nothing about what is actionable: `workflowCellOf` runs `formWorkflowWeights` with the row's `waitingSteps` as
its `mayAct`, joins each workflow to the summary, and gives each link its words. `FormsTable` only draws.

The page draws five kinds of link (`WorkflowCellKind`), in this order. The classification's `settled` weight is split
into its two kinds, since "settled" is not a word for anyone to read.

| Kind | Looks | Says |
| --- | --- | --- |
| Your turn | a filled accent pill, opening the task ready to edit | a verb and the workflow: the CTA keyword's verb ("Review", the client's words), else the step's `actionText`, else "Continue" -- or, for a highlighted Start (#1662), "Start", its link engaging the form and opening the first task |
| Available | an accent outline, opening the workflow to engage | "Start" and the workflow |
| Waiting | a muted link, opening the task to look at, with its reason under it | why, from the row's `waitingReasons` or the summary -- also a highlighted Start that waits on someone else (#1690), opening the workflow without engaging |
| Finished | small, with a check, opening its last task | the workflow |
| Not available | small and faint, opening a dialog with the reasons | the workflow |

- **A muted link always says why.** The backend gives each row `waitingReasons` (with `withStates`): for each step
  waiting on someone else, whom (`WfWaitsOn`: `filter`, `approval`, `owner`, or `others`) and, when the CTA filter is
  what keeps the caller out, its label resolved in the row's client ("Waiting on a regional reviewer"), and the
  assignee when the step is assigned to someone else (below), whom the link names. A save its rule keeps from the caller
  says why when the step's display gives them a disabled note in its place (issue #2088, `SingletonWorkflows.displayNote`):
  an assessment waiting for an inspection reads as the note, not "Waiting on someone else". A workflow
  frozen outside its relevancy window has none; the summary's entry for it carries `opensAt` or `closedAt`, and the
  link says "Opens in 3d" or "Closed 2026-10-30", the moment as the table writes one. A step the row gives no reason
  for (a call to action not computed yet) says "Waiting". `waitingReasonOf` picks the words.
- **Every word is copy**: the `home` file's `workflowCell` namespace (`WorkflowCellWords`), which a client overlays --
  the verbs and reasons, each kind's heading (`...Group`) and count (`...Count`, over `${n}`), the fold's button
  (`more`) and its popovers' titles, the tooltips, and the reasons dialog. `opens` and `closed` are templates over
  `${at}`. Until the copy arrives the shipped words show.
- **A fixed order**: by kind as in the table, then the workflows' declared order (the summary's), never the order the
  state entries arrive in. So as people act, a link moves only when its kind changes, and the rest keep their places.
  It is the page's order, not `WfWeight`'s, which puts waiting ahead of available.
- **A crowded cell folds** (`workflowCellFold`): up to four links are all drawn; past four it draws three and folds the
  rest behind "+N more", so a fold hides at least two. **The caller's turn never folds**: those links come first, are
  all drawn however many there are, and count toward the three -- two of them, two to start, and two not eligible draw
  the two and one to start, and fold three. The fold opens a popover, "More workflows", with each kind under its own
  heading. In the `split` layout the cell holds no turn of the caller's, so it folds sooner: up to three drawn, past
  that two and "+N more" (`WorkflowCellFoldAt.split`).
- **A narrow screen folds the whole cell to its counts** ("1 your turn · 2 available", `workflowCellCounts`), a button
  opening all the links, grouped the same way. `app.css` chooses which shows (below 640 px), so the cell draws both.
- **Only the caller's turn opens in edit mode** (`linkEdits`): a waiting link opens its task to be looked at, which the
  drilled listing's double-click follows too.

## The split layout: a Your turn column, and the keyword filters (issue #1599)

How the cell is drawn is the client's **listing setting**, `workflowLayout` (`combined` or `split`, default `split`), in
the `kdr:listingDef` slot: one entry per client, holding what applies to its listing as a whole. A stored entry stands
over its code's or template's, which stands over the default (`GedraConfigCollector.listingFor`). The listing's summary
always carries it (`GDF.workflowLayout`); the page reads it and decides nothing, and the setting changes the drawing,
never the classification.

- **The Your turn column** (`split` only, before the Workflows cell): the strong links alone, never folded, beside the
  rest. It sorts on the backend by how many of a form's steps wait on the caller (`GSORT.yourTurn`, worked out over
  the whole matched set before paging, as `needsMe` is), most first on the first click, so the caller's work comes to
  the top. A row whose every link is the caller's turn leaves the Workflows cell empty rather than a dash.
- **Its header** (`yourTurnHeader`): the one keyword in use's `columnHeader` ("To review", the client's words), else
  -- none in use, or several -- "Your turn" (`workflowCell.yourTurnGroup`), with the count of forms that are the
  caller's turn, "To review (4)". The count (`GDF.yourTurnCount`) comes with the workflow summary: what `needsMe`
  would list over the client's scope, whatever the search, so it does not change as the reader filters. The keywords
  in use are those whose parameter the listing's endpoint declares (`keywordsInUse`), so the shared listing has none.
  One keyword in use heads the column even when some of its links carry no keyword (a save, say).
- **The keyword filters**: one filter-well group per keyword in use, headed by its `filterLabel`, choosing **Yours**
  (`review=mine`) or **Anyone's** (`review=any`, for someone overseeing the work), with a chip, "Needs review: Yours"
  (`keywordFilterChips`). The choices' words are `workflowCell.keywordMine` and `keywordAny`.
- **On a narrow screen** only the Your turn column has to survive: the Workflows cell folds to its counts as ever.
- **The Clients page sets it** (`clients-page.md`).
- **The listing is short of width, not of height**, so with the Your turn column the others gave some back: the Actions
  links stack one a line (`row-actions-stacked`), halving the column (115 px, 165 in a drilled listing); `Contains` is
  guaranteed 160 px rather than 200; and each display column is 144 px rather than 160.
- **The columns a reader acts in come first** after the client's display columns: Your turn, Workflows, then Status;
  then Contains, the owner, Client ID, the two dates, and Actions. So on a demo screen about 1100 pixels wide what
  asks something of the reader is in view without scrolling sideways. With no display column, Contains stays first,
  since the first column is pinned left as the row's identity.

## A column's filter and cells follow its field (issues #1500, #1508)

The listing's summary carries each column's `choices` when its `display` is a lone `${field}` over a field that
offers them (`ListingColumn.choices`, from the column's search shape, which the backend resolves
against the client's schema). A field whose choices are drawn from a source (`g-optionsSource`, such as the form's type,
`kdr:ftypes`) has them asked of the source as the client when the listing is read (issue #1970,
`SchemaService.listingColumnsFor(cxt, client)`), so a type renamed or added shows at its client's next reload; its search
parameter names the source rather than listing them. The page reads them from the columns it already has; there is no
second fetch. A column
over a number field arrives with kind `number` even when its usage declares none, so the page draws a range for it;
the query schema says the same.

- **The cell shows the label** (`presentedValue` → `presentColumnValue`), unless the column has a presentation of its
  own. The row's value stays the stored one, which is what the backend searches and sorts by.
- **The filter box suggests the choices by label** before anything is typed, then the choices matching what is typed
  ahead of the values the values endpoint finds (`valueSuggestions`, pure). It stays an `AutoComplete`, open to
  anything typed or pasted. A box is drawn even where the surface has no values endpoint, when the column has choices.
  A pick fills the label, which the backend's search matches as well as the value.
- **A user field's column names a person** (issue #1937): a lone `${field}` over a `gedra-user` field is marked
  `user` (`ColumnSearchShape.user`, `ListingColumn.user`), and its cell is the user its id names, through
  `userNameText`, as a user field shows one (`presentedValue`, from the row's `GDF.users`), with no
  tooltip of the id behind it. The backend sorts it by the name the caller is shown (`UserFieldUsers.shownNamesOf`, one
  read per client of the matched set), and no search looks in it: it mints no parameter and is left out of the free-text
  term (`textSearchColumns`), since an id is nothing a person types. The claims demo's Adjuster column is one.
- **A boolean column is a yes-or-no** (kind `boolean`, issue #1508): its cells read Yes or No (`yesNoText`, unless
  it has a presentation), its filter is a closed Yes/No `Select` cleared for any, as the Status filter is, and its
  chip says `First talk: Yes`. Closed, unlike a choice column's box: a boolean has only two answers, and none can
  have gone stale.
- **A date column's range is two day pickers** (`dayBoundInput`), writing the `yyyy-mm-dd` the bound takes; the
  backend reads a day as the upper bound as the whole day. A bound that does not read as a date (an old link) gets
  the text box instead, so it can be seen and cleared. The number range keeps its text boxes.

## Waiting on you (issue #1637)

The listing's `needsMe` keeps the forms with a step **waiting on the caller**: an engaged workflow, not done, whose
current task is theirs to take. Done is the cell's finished (`workflowDoneIn`): every task complete, or the workflow has
asserted `kdr:finished`, which it may do before its last task -- so a workflow the cell draws finished waits on nobody. The backend judges it (`WaitingSteps`), from each form's stored state, by the rule the save and
approve gates apply, narrowed to the person the step names:

- an approval waits on whoever may give its current step (by default a reviewer who does not own the form), and its
  CTA filter -- for an approval in steps, the step the state stores (`ctaStep`, issue #1702), whose rule is the filter;
- a save whose task names someone (`saveWhen`) waits on whoever that admits, and the filter;
- a save that names nobody waits on the form's **owner**, not on every administrator its gate would admit;
- a task with neither a save nor an approval waits on nobody;
- a step **assigned to a person** (issue #1937, a `ctaFilterByUser` function, which stores `ctaAssignee` on the state)
  waits on that person alone while they qualify -- active, and holding the labels the user field requires
  (`ctaAssigneeLabels`) -- whoever else its filter admits: a manager the filter lets act by an override does not find it
  here. Once the person is disabled, or loses one of those labels, it waits on whoever the stored fallback admits
  (`ctaFallbackRule`), with no write to the form needed. A `poolFact` the state stores (`ctaPoolFact`, with the
  labels it asks for, `ctaPoolLabels`) is held for a caller with those labels, so a fallback naming it waits on the
  claim's region, say. Such a step's waiting entry says which it is (`SWF.assignedToYou` when the caller is the
  assignee, `SWF.unassigned` while nobody has it, its pool may take it (`ctaPoolTakes`), and the caller is in that
  pool), and the Workflows cell and Home's card say so beside the link ("Assigned to you" / "Not taken yet", copy keys
  `assignedToYou` and `unassigned`). With `selfAssign` on the function, the step's page offers the pool **Take it** and
  the assignee **Give it back** (`WVF.canTake` / `canRelease`, `/gedra/workflow/take` and `/release`);
- a workflow's **Start** (issue #1662) waits on whoever could act on its first task, by the same rules, when the
  workflow highlights it (`highlightStart`) and the form is eligible for it, not yet in it, and open to new forms. Such
  a step carries `startsWorkflow`, so its link (here, and on Home's card) engages the form first. It only routes: who
  may engage is the eligibility tests' alone, and no CTA filter applies before the form is in. To anyone the first task
  does not ask, such a Start is **waiting** rather than available (issue #1690): the summary says the workflow
  highlights its Start (`highlightStart`), and `waitingReasons` gives the first task's reason, so nobody is invited to
  begin another person's work. A Start the workflow does not highlight is **not counted**, though its row shows a
  Start button: the toggle's tooltip says so (`forms.waitingHint`), and the page's "What is this?" (issue #2153).

And a save waits on nobody the owner-only rule (issue #1433) keeps out: an editor, on a form kept to its owner, who is
neither its owner nor a reviewer of its current work. An approval is not a change to the form, so that rule never keeps
anyone from one.

Since #1597 this is also the classification's one input it cannot read from state: a workflow is the caller's turn
exactly when its step waits on them, so the Workflows cell's strong links and a keyword search's `mine` (`review=mine`)
follow the same rule.

Each row listed with it, or with `withStates`, carries its `waitingSteps` (the workflow, the task, and what it asks of
the caller in words); a `withStates` row also carries `waitingReasons`, whom each other step waits on (issue #1598).
Two controls set it, and Clear removes it. The **toolbar toggle**, beside Filters, is the one-click way to the forms
Home's card lists (`waitingToggle`, `withWaitingToggled`): "Waiting on you (3)" in the `forms.waitingToggle` copy, an
accent outline off and the filled your-turn pill on, applied at once over the applied search (a draft not applied
stays a draft). Its count is the summary's `yourTurnCount`, every form waiting on the caller whatever else is
filtered, so it does not move as a search narrows; at zero it stays, dimmed, and while on it can always be turned
off. Since the pressed toggle says the filter is on, the filter takes no chip. The filter well's **Waiting on you**
select (`Only those`, cleared for any) is the other, beside the rest of the filters. Both are offered where a step can
wait -- the caller's client has a normal or core details workflow (the shell's `hasWaitingWorkflows`, the rule Home's
card is offered by) -- to a caller who sees across clients, and whenever it is applied, so it can be cleared. It
combines with every other filter and the search, and rides the address like them. Home's "Waiting on you" card links
to this listing (`waitingListingRoute`), where the toggle then shows pressed.

The backend judges each form once per request (`WaitingSteps.of` keeps each form's answer), so a row's steps are the
answer that let it through the filter. It asks whether the caller owns a form only once a workflow of it has a step to
judge, and in production reads the owners' identities for all of a listing's rows in one batch (`readOwners`).

Within the caller's read scope, like every listing, and `review=mine` too: a reviewer who is neither an administrator
nor an editor cannot list other people's forms, so their reviews do not show here (`deferred-work.md`).


## A unique value is asked about as its field is left (issue #1851)

A field that must be unique for its owner (`g-unique`) is asked about when it is left (`useUniqueChecks`,
`/gedra/unique/check`): on the workflow form, the trait picker, the create for another user, and the raw editor. The answer
shows under the field for as long as the field holds the value asked about, so it needs no clearing. It is asked for the
form's owner when editing, and for the user a form is being made for, whose change asks again about the fields already
left; an answer about the one before is not shown (`takenFailures`). A taken value is a failure of the code `valueTaken`,
which a layout's `errors` or the schema's `g-errors` rewords. A save refused for it is shown under the field too, with
"See the field marked above." by Save for as long as it is marked (`UniqueChecks.refused`, `refusedShown`, issue #1918): a
refusal names the trait and the field as data (`EP.failures`, each with its trait), and the page finds the field, as the
latest render draws it. A field it does not draw, or that has changed since, has the message by Save. An answer never blocks
Save, and an ask that fails says nothing: the save's refusal is what holds the value.

## A failure is named where it is shown (issue #1918)

A validation message names no field ("Value must be at least 3 characters."), since it is read under one. A place that
lists failures away from their fields puts in front what its own form calls each (`failureLabel`, `FieldFailures.kt`):
the task rail's tooltip, and a save's refusal under Save (`saveError`), which comes with the entries' failures as data.
The label is the way to the field, a step's label or an entry's heading at a time ("Co-speaker 2, Email"), after the
trait's name where the place lists more than one trait's, with its key when it may have several entries ("Yearly — 2024").
The words are the page's too (`failureWords`): the layout's message, else the schema author's with this form's label.
`fieldLabelOf` (kernel) is the one rule for a field's label:
the layout's, the field's own title, its name in words. The endpoint catalog keeps paths, as it documents the wire.

**A save that did not go through says so in both places** (issue #2111): at each field, and beside Save, since on a long
form the fields may be scrolled away. A refusal from the server keeps its full words by Save and marks each field it names
(`RefusedSave`, `refusedInTrait`, `refusedInEntries`), for as long as the entry holds what was sent: any change to the entry
may be the one that answers it, so a mark needs no clearing. A failure of a field the form does not draw is said by Save
only. A reset, or another user picked for the form, drops them all. When the page's own check stops a workflow form's
Save, it says "See the fields marked above." until what the check found is put right, followed by what is wrong with any
field the form does not draw (`stoppedSave`); the other form pages have their summary there. A field flagged as it is left
says nothing by Save.

## Computed values follow what is typed (issue #2126)

Every form page works a trait's computed values out as the form is filled in, where the served schema marks them as ones a
page may (`WorkedOut.kt`; the rule is in the `kdr-schema-builder` skill). Each is drawn read-only as it now stands, and the
fields a condition on one decides come and go as with any other condition.

- **What is typed in a field that goes is kept.** Retyping 500 as 600 passes through nothing, 6, and 60, and the reason
  typed for the 500 is still there. It stays in the page's `values`, hidden, and `withoutRuledOut` takes it out of
  whatever is checked, sent, or compared as unsaved, so a change to it alone is no unsaved change. A save leaves it with
  the form (`keepingRuledOut`), each entry's with that entry, found by its trait and key. An ordinary condition's
  field is taken off with its value, as before (`settle`).
- **Ask with the values in hand.** `FormOpts.workingOn(type, values, tables)` gives the options for a form holding those
  values, so a page asks again for any others: the ones a save sends, or the ones an id lands in. Each page has this as
  `optsFor`. A check without it (`checkInput`, `checkFormInput`, `taskUnsaved`) treats the values as unknown.
- **Unknown stays undecided** (issue #2111): an input the viewer is not shown, a table whose grid has not read its file, or
  an edit that merges leaves the field offered and unmarked. A grid that leaves the page, as when another task is drawn, leaves
  its rows with it for this (`TableDrafts.leave`), so a saved task does not read as unsaved.
- **Numbers are the ones the save reads.** A 5 typed in a `number` field is a whole number once sent, and a script divides
  two of those as whole numbers, so `pageValues` reads what is typed the same way.
- **Stored data is judged by its stored value.** Whether a problem in a field the form does not draw was there already
  (`withoutUnseen`) is asked with the computed value stored beside it, as the save asks it.

## A counter's id is shown before the form is saved (issue #1849)

A field a client's counter fills (`g-counter`) is drawn read-only on every form page, with no required mark, since
nobody types it (`SchemaForm`). A page asks `/gedra/counter/issue` for the field's id itself (`CounterIds.kt`), and the
save sends the ids' tokens in `counterTokens`, which no page draws (`formCreateOmittedFields`):

- **The workflow form** (`WorkflowForm`) asks, while the form can be saved -- as a create opens, or as an edit starts on
  a form whose counter field is empty -- for every counter field its tasks' forms draw that still lacks an id
  (`counterSlotsToFill`). Keyed by those fields, so a view read again in place that adds one asks for it. A create for
  another client asks that client's copy of the endpoint.
- **The trait picker** (`NewFormPage`) and **the create for another user** (`CreateForUserPage`) ask as a section of
  such a trait is added (`useCounterIds`, over `counterSlotsInEntries`), keyed by the sections still lacking one so
  typing asks nothing, and put each id in the first section of its trait that wants one (`withCounterId`). The create for
  another user asks the picked user's client.
- **The raw editor** asks for none: an empty counter field stays empty there.

**An id is asked for only once the form draws its field** (`wantsId`, issue #2112), by the form's own plan: not one the
current answers rule out (the number only a refund has), the viewer is not offered, or the layout leaves out, nor one
whose place a computed field decides that the page cannot work out (issue #2111, `forbiddenOnForm`), which only the save can
settle. An answer that rules the field out takes its id off the form, and the page keeps the id (`KeptId`), so changing the answer back puts
the same one back. On an edit the id the form stores comes first (`storedIds`), since a stored id never changes.

Every ask uses up an id: a page left without saving, a refresh, or an id still kept when the form is saved is a gap in the
count, which is the intended trade (the issue). So is one still on its way when an answer changes. A failed ask says
"Couldn't get this form's id." under the form, and the field stays empty; an id another counter gave in the same ask is
kept for the next one.

**A counter that issues at save** (`issue: onSave`, issue #1852) trades the preview for fewer gaps. The catalog and the
workflow view say which counters do (`countersOnSave`, from their `counters`), and every create page then:

- asks none of theirs for an id, and draws none of their fields while it is empty (`FieldHidden.givenAtSave`); the
  workflow form draws no section for a trait with nothing else to show (`hiddenUntilSaved`), and still sends its entry,
  for the server to fill, saying "There is nothing to fill in here. The form is given its id when you save it." when that
  leaves a task no section, with Save live, since there is an id to give;
- names the ids the server gave on arrival at the listing ("The form T-042 was created."), on screen or not: they ride
  the return as `hli` (`HP.createdIds`, `idsGivenAtSave`), as transient as the flash, and a JSON list, since a prefix may hold a comma.

An edit adding such a field asks for its id when Save is clicked, once the form's check has passed, and keeps it in the
form, so a save refused after that sends the same id again. Which fields a section is given is the form's own plan
(`fieldsGivenAtSave`, over `formFieldPlan`): one its layout leaves out, the viewer is not offered, or the answers rule out
is given none, and the save would be refused it. An id its counter will not issue leaves the field empty, and the save
goes on.

## The workflow form follows the form type as it is chosen (issue #1904)

A creation or core details task that collects its form's ftype's traits (issue #1903) and draws the ftype field itself is
sent, beside its traits, what it draws for each ftype the caller may choose (`WVF.byFtype`, with none as one of them):
each list made on the server by the kernel's rule (`forFtype`), the one the save and the status go by, with the schema
closure, layouts, and prefill defaults covering them all. The page (`WorkflowForm`) draws the view as its values hold it
(`drawnFor`, over `chosenFtype`), so choosing a type redraws the task with no request, and the checks, the required marks,
"unsaved", and the save follow what is drawn: what was typed for another ftype stays on the page, drawn again if that
ftype is chosen again, and is not sent. One save stores the ftype and its traits, since the save goes by the ftype it sends.

- **Where it does not switch:** a task that collects the traits but leaves the ftype to another task (it goes by the
  stored one until that task is saved), a form whose ftype may not be left -- drawn read-only, and not sent
  (`WVF.fixedTraits`, `savedTraits`) -- and Design View drawn for an ftype it was asked for.
- **A choice that can't be undone says so** (`ftypeNote`, a `.heads-up` line), under the type while the page is edited: an ftype that may not
  be left is marked in the view (`WVF.settles`, beside each choice's `label`), and while it is chosen the page says the
  type stays that once saved; on a form whose ftype is settled, it says it was settled when saved. Worked out from the
  configuration, so no copy has to repeat it; the words are the home file's `ftype` namespace (`FtypeWords`, through
  `ShellFacts`), which a client may reword.
- **Opened with an ftype:** `/wa/forms/new?ftype=<id>` (`HMENU.newFormFtypeParam`, `HP.ftype`) starts with it chosen,
  when the page offers it (`withGivenFtype`), so a menu item (`openPath`) or a link in copy opens a form of one kind.
- A client with many ftypes sends more than it draws; fetching an ftype's part as it is chosen could replace that later
  without changing what the page does.

## A file field uploads a file, then holds its id (issue #1840)

A trait field of format `gedra-file` (`dataFile(...)` in the DSL) draws `DataFileField` wherever a form is filled in --
the raw editor, the workflow pages, the create pages -- since `controlKind` picks it from the schema
(`ControlKind.DataFile`). Read-only, the same field draws `DataFileValue`: the file's name as a link to its content,
its kind and size, and an image or a `<video preload="metadata">` in place (`.data-file-preview`, at most 480 by 360).

- **The kinds a field takes are said under the whole field**, with its other hints (`derivedHintLines` in
  `FieldBounds.kt`), not inside the control: there they made the control two lines tall, and the row's centering put
  the label between **Upload…** and the note. A list of files says them once, above its bounds; a layout `hint` replaces
  them; a field that cannot be filled in leaves them out. Only a table field uploaded as a file, outside a form page,
  says them in its control.
- **A guest is not offered an upload** (issue #1995): the field says why (`guestNoUploads`) in place of **Upload…**,
  which the server would refuse, and still offers **Remove** for a file the field holds. Told by the shell's facts
  (`ShellFacts.guest`).
- **A pick is judged by its first bytes before anything is sent** (`judgePick`, the kernel's `FileKindSniff` over the
  field's kinds), so a JPEG named `.png`, a PDF picked for a photo, or a file past the field's size is refused in the
  browser with what it is. The kind found, not the browser's guess at a type, is what the upload is sent as.
- **A file of 8 MiB or less goes in one request** (`/files/upload`); a larger one is begun and sent in chunks, each
  hashed with SubtleCrypto (or the kernel's `Sha256` where a page has none: plain HTTP to an address that is not
  localhost), the last of which finishes it (`DataFileApi.upload`). A chunk with no answer, or a 5xx or 429, is sent
  again after 1, 2, 4, and 8 seconds -- a 429 is also what a last chunk sent again gets while the first still finishes
  the file; a 409 that says where the upload is resumes there; anything else stops it with the server's message. The
  one-request upload is sent again only after a 429, since one whose answer was lost may have made the file.
- **The upload is the hook `useDataFileUpload`** (issue #1938), which the single field and each file a list is
  uploading both run: its end calls the `onDone` of the latest render, never the one it started under -- the schema
  form's emit closes over the values of its render, so a stale one would undo what was typed elsewhere while the file
  went up. A component that unmounts -- its section removed, the page left -- cancels its upload and aborts it on the
  server. `uploadProgress` and `stoppedUpload` draw its progress and its Resume and Discard for both.
- **A CSV file's link saves a copy made safe for a spreadsheet** (`SpreadsheetCopyLink`, issue #1881), never the stored
  text, in the field and read-only alike.
- **A table field** (`isDataTable()`, issue #1884) is `ControlKind.DataTable`. Read-only it draws `DataTableValue`
  (`DataTableView.kt`): the file's name and size and **Download CSV** (the guarded copy), then its rows under the
  field's columns in the order the row type declares them -- a choice by its label, a yes or no in words, numbers right
  aligned -- in a `.data-table-scroll` of at most 420 pixels, a footer summing up each column as the grid will
  (`TableSummary.defaultFor`: a sum for a number, a count otherwise), and how many rows. The file's text is read once
  through `/files/content` and kept by its id with its parse (`DataTableApi`, the 16 used most recently), so **Download
  CSV** reads nothing again. Edited, it is a **data grid** (`DataGrid.kt`, issue #1885; see `webapp/CLAUDE.md`'s "Data
  grid"): rows typed or pasted, a summary picker per column, the first ten problems listed under it, each focusing its
  cell. The create page, the raw editor, and the workflow pages each keep a `TableDrafts`: Save first saves every changed
  grid as a new CSV file and sets it in its field, a grid's problem stops the save, a grid's unsaved rows enable Save,
  and Reset reloads the grids.
- **The field takes the file's id only once the file is ready**, so the form's values never hold one still uploading,
  which a save would refuse. An upload stopped by the network keeps its id and the browser's file in the component, and
  offers **Resume** (asks `/files/upload/status`, sends from `nextOffset`, or the last chunk again when every byte is in)
  and **Discard** (aborts it). A reload loses them, and the sweep removes what was left.
- **A file's record is read once per page load** (`DataFileCache`): seeded from a form's `files` when the view or the
  raw editor reads one, else asked of `/files/info` by the field. The workflow pages read the workflow view, which
  carries no `files`, so there each field asks. A 4xx is "File unavailable"; no answer or a 5xx is "could not be read
  just now", with **Try again**.
- **A last chunk answered 429 is waited out**, not retried four times: another request is finishing the file, which
  for a large one outlasts a retry. It is sent again every few seconds (`finishingWaitMs`) up to three times the
  server's claim lease (`DFILE.finishLeaseMs`), the bar at 100% and "Checking the file…" beside it.
- **The note names what else a kind is known as** (`FileKind.alsoKnownAs`, `dataFileKindsText`): "MP4 video (a
  QuickTime .mov too) or WebM video", since the MP4 kind takes a QuickTime movie.
- **A list of files uploads from its field** (issue #1938): a list whose items are files and not tables
  (`uploadsFromField`, recognized from the schema, so no layout asks for it) draws `DataFileListField` under its label
  (`renderFileList` in `SchemaFormLists.kt`), with no **+ Add**, whose empty entry held nothing until a file was picked
  in it. Its **Upload…** picks several files at once (`FilePickButton.onPickedFiles`), each judged as a single field's
  pick is, and reads **Upload another…** once the list holds a file. Each file uploads with its own progress
  (`ListUploadRow`), kept in the component, not the form's values, and is added at the list's end once ready, in the
  order the uploads finish; a stopped one offers Resume and Discard, and a refused one Dismiss. The files it holds are
  drawn below it, each its link, kind, size, and preview with its ✕, keyed by its file (`elementKeys`). Read-only, a list
  of files is a `dataFileList`, as is a **map of files**, each under its key. Editing a map of files is still the JSON
  map editor (`deferred-work.md`).
- **A list keeps its maximum** (`maxItems`, issue #1938; the rules are pure, in `ListLimits.kt`): a file uploading
  counts against it, only the files that fit are taken, the first picked, and the field says what it left out ("2
  files were not added: this list holds at most 4.") and which picks it refused, by name, until a file is removed. Once
  a bounded list holds an entry, it says its count beside its Add or picker ("3 of 4"); at the maximum the Add or
  picker is hidden and the count stays. Every list does this, not only a list of files.
- **A list's Add names the next entry by the layout's `entryLabel`** (`addButtonLabel`): **Add Co-speaker 3** for
  `Co-speaker ${n}`, since its author wrote it as the noun. Without one it stays **+ Add**: the form's default entry
  heading ("Entry 3") names no thing, and a noun guessed from the field's name eventually reads as nonsense.
- **Verified in the browser pane** by setting the hidden `input.file-picker`'s `files` from a `DataTransfer` and
  dispatching `change`, since the OS picker cannot be driven; a playable WebM comes from a canvas through
  `MediaRecorder`, where no ffmpeg is at hand. A network failure is simulated by wrapping `window.fetch`, which every
  request goes through (`fetchCompleted`).

## A step assigned to someone else names them (issue #1937)

When a step is assigned to a person (a `ctaFilterByUser` function) who still qualifies, and the caller is not them, the
row's waiting reason for it carries the assignee's id (`WFS.ctaAssignee`, as a string), and the Workflows cell says
"Waiting on Ash Adjuster" (`waitingOnPerson`, over `${name}`) by the name the row's read sent (`GDF.users`, which adds
each reason's assignee the row's fields do not name: `UserFieldUsers.withAssignees`). With no name to give -- a name the
caller may not see -- it says the filter's label, as a step nobody is assigned does. It is said beside the workflow it belongs to,
and only while the step waits: there was an **Assigned to** column, removed since it spoke of a form when an assignment
is a workflow's step's, and went blank once the step was done. "Whose claim is this" is a display column over the user
field instead (above).

The states cache pulls each row's assignees out as it loads (`StepAssignees`), so `needsMe`, and a keyword search
asking only `mine`, settle a row whose every step is assigned to someone else who still qualifies, by comparing ids
(and asking once per user whether they still qualify) before any rule (`WaitingSteps.settled`).

## A user field names a person by their id, and shows their name (issue #1937)

A trait field of format `gedra-user` (`user(...)` in the DSL) draws `UserField` wherever a form is filled in, picked by
`controlKind` (`ControlKind.User`). It holds the user's id, never their name or address.

- **Only an editor or an administrator may set one** (`ShellFacts.reach`: `managesUsers` or `editsClient`), as the save
  check holds them to. They get a searchable antd `Select` over `/gedra/formDoc/userCandidates`, asked once the list is
  opened, and again as typed, the field's `g-userLabels`, what is typed, and the form's client (`userCandidatesArgs`):
  the client's active users holding the labels, by id and name. A templated label (`region-${region}`) is resolved
  against the trait entry's data, which `SchemaForm` provides as `UserFieldDataContext` (the whole value at the root, or
  the sub-object at `traitDataField`); while it cannot be worked out the picker offers nobody and says to fill in the
  field it reads first (`userLabelsWaitText`). A pick its labels change under -- the value unchanged, the labels not
  those it was picked, loaded, or reset under (`userPickStale`) -- is cleared, for a caller who may set the field, since
  the save would refuse it. The form's client is `UserFieldClientContext`, which the
  edit page and the workflow form provide, so an administrator of every client is offered the users of the form's client
  rather than their own. Anyone else sees the name of whoever it names, since choosing among the client's people needs a
  view of them a member is not given. Until the shell has told the page what the caller may do, the field is drawn as
  the picker. A list of users is the usual growing column of the same control, drawn without its add and remove for
  a caller who may not set one (`maySetUsers`, `listChangeable`): every such change is one the save refuses.
- **A name comes from the form's read**, never a lookup per field: a form's `users`, a listing row's, and a workflow
  view's (`GDF.users`) fill `UserNameCache` (the edit and forms pages, and `WorkflowApi`'s `viewOf`), and a pick adds the
  one picked. The listing's rows carry them because the forms page shows a form from its row when the row is on the page,
  making no single read; the page's users are read once for all its rows. What the cache holds is one caller's, so a
  session change empties it: one made here (`afterSessionChange`), and one the app bar notices (`UserNameCache.heldFor`).
  `userNameText` shows a name, "(name not shown)" for a user whose address is all there is and the reader may not see
  it -- a member of a client whose definition leaves `membersSeeEmails` off -- "(no longer active)" beside one since
  disabled, and "Unknown user · id" for one the page was told nothing of.
- **Read-only** the field draws `UserValue`, the same name; a list of users, their names on one line.
