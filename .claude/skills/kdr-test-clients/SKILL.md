---
name: kdr-test-clients
description: Set up an isolated test scenario by creating a NEW CLIENT (with its own traits, workflows, schema) on a SHARED instance, instead of booting a new instance per test. Because form docs, workflows, and users are isolated by a client boundary, a fresh client id is a clean namespace, so one booted node serves many scenarios. Covers the stored-config capability this rests on — the `gedraConfig` DSL (`defineClient`/`trait`/`workflow`/`cfact`), `GedraConfigService.writeConfig`, `GedraConfigReload.reloadClient` (making config live with no restart), the `/clientAdmin/config/{bundle,bundle/write,bundle/publish,reload,publishedOnly}` HTTP endpoints, the latest and published-only protection tiers (#617), and `staticConfig`, which is not a tier (#824). Also covers placing a `TestUser` in the new client, the client-isolation boundary (client-in-id + ReadScope→SQL), and time travel (instance-wide `InstanceClock` today; per-client is a documented but unbuilt seam). Use when writing a test that needs its own client/workflow/trait/schema, when creating or editing a client/workflow/trait/schema in the database at runtime, or when deciding between a new instance and a new client for a scenario.
---

# Creating clients dynamically, and using one per test scenario

Clients, workflows, traits, and schema can be created **in the database at runtime** — they are stored config,
authored with the same DSL as the compile-time `SampleClients` / `SampleTraits`, written to a table, and made
live on a running node with no restart. The headline use is **testing**: because form docs, workflows, and users
are isolated by a **client boundary**, a new client id is a clean namespace. So a test shares one booted instance
and creates a **new client per scenario** rather than paying to boot a node each time.

## The worked example (share one instance, create a client, place a user)

Transcribed in `base/kdn/src/test/.../TestClientSkillExamplesTest.kt`, which compiles it against the live API —
so a signature change breaks the build rather than staling this. Keep the two in step.

```kotlin
// The shared instance (issue #1075) -- create a client per scenario, not a node.
val cxt = TestInstances.default("skillTestClients")

// A sub-context in the client, with a userId so the write names who made it (optional: unset, it is the
// system user).
fun asClient(client: String): KdrCxt = cxt.mkSubContext("setup", client).also { it.userId = 9000L }

// Create a client dynamically: define it, give it a trait, persist the bundle, and reload it live.
fun createClient(client: String, trait: String) {
    val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev,
                audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
            ),
        )
        trait("${trait}Entry", trait, setOf(GedraDataType.formDoc), "The $trait trait.") {
            property("text", "A value.", required = true)
        }
    }
    GedraConfigService.get(cxt).writeConfig(asClient(client), config)   // persist the bundle
    GedraConfigReload.reloadClient(cxt, client)                         // make it live, no restart
}

createClient("scenarioA", "alphaTrait")
createClient("scenarioB", "betaTrait")

val schema = SchemaService.get(cxt)
schema.gedraTraitsFor("scenarioA").map { it.traitId } shouldContain "alphaTrait"     // its own trait
schema.gedraTraitsFor("scenarioA").map { it.traitId } shouldNotContain "betaTrait"   // and only its own
ClientService.get(cxt).present("scenarioA").shouldNotBeNull()                        // the client is present

// Place a user in the new client; its form docs / workflows / data are then isolated by that client.
val user = TestUser.create(cxt, "u@scenarioA.test", userClient = "scenarioA")
user.selfClient() shouldBe "scenarioA"
```

That reload → create-user chain is the whole technique: after `reloadClient`, the client is `present`, so
`becomeUser` accepts it (it refuses a client the node does not carry), and everything the user then creates is
confined to `scenarioA`.

## Why a new client is a clean namespace (the isolation)
<!-- Themes: #CFGFG, #CLCPY, #RDSCP -->

Every gedra's id is `<storage>.<kind>.<client>.<baseId>` (`GedraId`), and each data row carries a read-only
`client` column. Reads are confined by `ReadScope` → SQL (`SqlScopeUtil.scopeConditions`), resolved per request
off the authenticated user's client. So a form doc, workflow-data row, or user in `scenarioA` cannot be seen
from `scenarioB`, even by an `allClients` admin on a client-scoped endpoint. That is what lets one instance hold
many scenarios without bleed — no new node, no teardown. `global` is the reserved owner of shared/app-level data;
you never author into it (`writeConfig` refuses the `global` client, and any namespace but the client's own --
core's `kdr.*` included).

**The service write does not trial; the endpoints do** (issue #843). `GedraConfigService.writeConfig` stores what
it is given (after the namespace/owner guards), so a test can store a deliberately flawed config to exercise the
forgiving load. The **endpoints** -- bundle write, patch, import, publish and the published-only toggle -- pass
`trial = true`: a trial reload of the client with the change in place refuses it (400) when it finds a problem the
client did not already have. A warning (`GedraConfigIssue.warning`, issue #1948) is not refused: it comes back with the
reload's issues. A test writing through the endpoints therefore needs a sound config -- which is the
point.

The trial judges the change **together with the client's other stored configs**, so several bundles written to one
client must be sound as a set: two configs of one client both declaring the cfact `ready`, say, conflict, and the
second write is refused. Give each bundle its own names, or its own client.

**`audience` and `usageType` are the operator's** (issue #820). They carry authority over a client, so a client may
not set them for itself: a **client administrator's** write through `/clientAdmin` must keep them as they are, and
is refused (403) otherwise. A platform operator may set them -- the service write in the example above, an
`allClients` administrator on either surface, an import. So a scenario client created through the service can be
`internal`/`dev`; one whose definition a test rewrites as that client's own `TestUser` must keep what it was given.

## Narrowing a schema after data is captured (no restart)

Testing that a **schema change invalidates already-captured data** — a stored value a later, tighter schema
rejects — used to need a persistent H2 store and two builds (capture on the wide schema, rebuild on the narrow
one, reopen). `reloadClient` replaces the whole dance: the schema narrows **live on one running node**, so a
value valid at capture is rejected once the reload lands. Transcribed and compiled in the same
`TestClientSkillExamplesTest`:

```kotlin
val client = "narrowcap"
fun writeClient(vararg topics: String) {
    val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
        defineClient(ClientDef(clientId = client, name = client, usageType = ClientUsageType.dev,
            audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local)))
        trait("QEntry", "q", setOf(GedraDataType.formDoc), "The q trait.") {
            property("topic", "Topic") { for (t in topics) option(t) }
        }
    }
    GedraConfigService.get(cxt).writeConfig(asClient(client), config)
    GedraConfigReload.reloadClient(cxt, client)
}

writeClient("alpha", "beta")                                              // wide schema
val user = TestUser.create(cxt, "u@$client.test", userClient = client)
val entry = mapOf(GE.traitId to "q", GE.data to mapOf("topic" to "alpha"))
user.postData(GEP.formDocCreate, mapOf(GDF.entries to listOf(entry)))     // capture: accepted

writeClient("beta")                                                      // narrow: drop "alpha", reload live
user.expectError(EXC.badInput, GEP.formDocCreate, mapOf(GDF.entries to listOf(entry)))  // now rejected
```

Two revisions of the same config class (same `name`) rewrite the editable latest **in place** while it is
unpublished, so no `publish` is needed for a client on the latest tier — `reloadClient` picks up the narrowed revision.
Because there is no restart, the captured row is never wiped, so persistence is no longer the point (it was only
ever there to survive the rebuild). Prefer this to the persistent-H2 two-build pattern for any "captured data a
later schema rejects" test.

## The building blocks
<!-- Themes: #RDRUL, #RELSY, #SBXAU -->

- **`gedraConfig(cxt, name, namespace, client) { … }`** (`base/kernel/.../gedra/GedraConfig.kt`) builds one
  config **bundle** for one client. A client's **namespace** is `clientNamespace(client)` -- `client.<clientId>`,
  or beneath it (`client.acme.forms`) -- and nothing else is accepted (issue #949): the write refuses another,
  the load drops it, and a config in code using one fails the boot outside production. Inside the block:
  - **`defineClient(ClientDef(...))`** — exactly one per bundle (a second throws). `ClientDef` needs
    `clientId`, `name`, `usageType` (`ClientUsageType`), `audience` (`ClientAudience`), and
    `enabledEnvironments` (include `ENV.unit` and `ENV.local` so a test node loads it). `staticConfig = true`
    (set only in code) makes it take no configuration made in the app **in production**; elsewhere it is an
    ordinary client.
    - **`testFeatures = setOf(...)`** — test/demo feature names honored only on a test instance (a demo state
      derivation, a `cfactCalc` strict-unknown-cfact throw). It **round-trips through stored config (#696)**, so
      on a test instance you author a test-feature client over the API the same `writeConfig` + `reloadClient`
      way as any other — no boot-fixture component needed (`CfactCalcTest`'s strict client is the reference).
      Off a test instance the guarantee is structural, not yours to enforce: `ClientService` neutralizes a
      stored value on load (`checkClientDefs`) and an explicit `writeConfig` carrying it is **refused** — so a
      test that forces `ACFG.isTestInstance = false` cannot write one, and reads never echo one (the bundle and
      trait reads redact at `GedraConfigRow`). `TestFeaturesBoundaryTest` covers all three faces.
    - **`userLabels = listOf(...)`** — the user labels this client *suggests* (#786). A label a workflow's
      `userHasLabel { label = "…" }` names literally, or a cfact's `userLabel` (#2076), is checked against this list
      when the config loads, so a test that puts that function in its client's workflow must list the label here
      too — otherwise the function is dropped with "does not suggest (userLabels)", which a unit test sees as a
      refused `reloadClient`. Each entry is written once, trimmed: the `ClientDef` constructor refuses a blank, padded
      or repeated one. A *global* workflow's labels are not checked (there is no single client list).
      `UserLabelsTest` (kdn) is the reference.
    - **`customerId`** — the customer that owns the client (#1107), optional; a scenario client needs none.
      **Keep `_` out of a scenario client's id**: an id holding one must fall under a customer's prefix
      (`acme_east`) or the self-serve one (`free_...`), or the load reports it -- a refused `reloadClient` in a
      unit test. Customers are declared with `defineCustomer` in code, or in `hub`'s configuration;
      `CustomerTest` (kdn) and `CustomerCheckTest` (common) are the references.
  - **`trait(typeName, traitId, appliesTo, description) { <SchTypeBuilder> }`** — a trait whose data shape is
    written inline; the `{ … }` is the `kdr-schema-builder` DSL. An overload takes `dataType` (a `$ref`) instead.
    **A trait declared in code gets a `title`** (or a layout heading): it is the trait's name wherever one is shown
    (`traitNameOf`, issue #1520), and without either a person reads its id humanized, "Kdr:name". The sample's
    `SampleInvariantsTest` (sample module) holds every trait loaded at boot to it. A test's own throwaway trait need
    not have one.
    **`writeWhen = "<cfact expression>"`** (issue #2065) is the trait's write rule: an entry is added, changed, or removed
    only while it holds on the form's stored facts and those of the workflows it is in, whoever writes, with no override.
    `writeMessage` is what the 409 says. A new form has no facts, so a rule naming an approval's cfact refuses the trait on a
    create and an import, the creation view leaves it out, and neither a creation nor a core details workflow may require it,
    nor a form type they collect it by (`trait("rel", required = false)`; a trait is required unless it says otherwise). It
    may not name a fact about the caller or a task. Use it for "only once approved", and a workflow's `lock` for
    "not while this is under review". `TraitWriteRuleTest` (kdn) is the reference.
    **`readWhen = "<cfact expression>"`** (issue #2077) is the trait's read rule: a caller is given its entry only while
    it holds on the form's facts, those of the workflows it is in, and the caller's own (request facts, a label fact,
    `kdr:isOwner`); the client's administrators always are. The single read, a create's and a save's answer, and the
    workflow view (a task's traits, an approval's shown traits, its locks) leave it out, while a task's status is still
    judged on the whole form. A caller it hides from gets a 403 writing it, on a patch, a save, or a create, unless the
    server sanctions the write (a grant). A creation view and its save leave out a trait its maker may not read, and a
    creation may not require one no maker could read. Core details may not require one that any owner might not read (a
    label they lack, a fact the form gains later), since they are judged on the whole form. Test with an editor
    (`capabilities = listOf(ROLE.editor)`), who reads every form, to see a form whose trait is hidden from them. The
    forms list (its columns, search, sort, and `GEP.formDocValues` suggestions) shows rows without what is hidden, and
    names no step's assignee a hidden trait chose; `SiteForms` gives a site's forms without it; and a file read through
    a form must be linked by a trait the caller may read there, which also holds an editor reading the client's files,
    though not the file's uploader (issue #2078). `TraitReadRulesTest`
    (kdn) is the reference.
  - **`workflow(workflowId, entry: WfEntry) { <WfDefBuilder> }`** — a workflow definition (or `workflowFromMap`
    for the JSON form). See the compile-time `createForm` workflow in `sample/.../SampleClients.kt` for the
    shape, and the workflow pages of `docs/demo-client/` (from `create-talk.md`) for what each key does -- they are held
    to the code by `ConfDemoDocsTest`. (`docs/history/gedra-workflow.md` is a superseded design; do not follow it.) An
    optional `label = "…"` in the block titles the page over the form (issue #719); like a task's label it is a
    template, so `%{@t("file.ns.key")}` pulls it from a fragment file and the boot checks the pull resolves.
  - **A task that collects its form's type's traits** (issue #1903): `ftypeTraits = true` in a creation or core details
    task's block, beside `trait(…)`; one task of a workflow, and refused on a normal workflow. The client's form types
    ("ftypes") are `ftype("lead", "Lead") { trait("ask") }` (issue #1902). In code, a definition is resolved for a form
    before it is judged -- `WfDeclared.forForm(cxt, client, entries)` -- and `def.traitIdsOverFtypes(types)` answers what
    asks without a form; `WfTask.traits` of the definition as written holds only what the task lists. `FTypeTraitsTest`
    is the example; the claims demo's kinds of incident (`ClaimsDemo.kt`, issue #1949) are one in a client, the
    platform's `kdr:ftype` trait worded for its forms by a `type(...)` for `kdr.core.FTypeData` with a `layout`.
  - **A trait shown only once it has a value** (issue #2071): `trait("score", onlyWithValue = true)` in a task's block or
    an `ftype`'s, for what another workflow collects. It is left out of the task while the form has no value for it (`{}`,
    empty text or lists, and fields the server fills in are not one) and read-only after; a save naming it is refused, and
    the task's status ignores it. Refused with `required = true`, in a creation task, where it leaves a task's save
    nothing to save, and as the target of a `prefillData` function. An ordinary
    `required = false` trait is always drawn, edited, and sent. In code, `task.savedTraitIds` is what a task writes and
    judges, and `task.shownFor(entries)` what a form's page draws. `OnlyWithValueTest` (kdn) is the example.
  - **A normal workflow for some form types only** (issue #1905): `ftypes = listOf("lead")` in its block. A form of
    another type, or of none, does not have it at all -- no state entry (the deriver skips it), its view refused as not
    found, its engage, save, and approvals refused -- and a form whose type changes keeps its engagement hidden, its locks
    released, until the type comes back. `def.appliesTo(ftypeOf(entries))` is the rule; an id the client does not define
    is refused at a write and left out at a load. `FTypeWorkflowsTest` is the example; the claims demo's vehicle
    inspection (`ClaimsDemo.kt`, issue #2084) is one in a client.
  - **What a task's call to action carries** (issue #1594): `keyword(CTAK.review)` in a task block declares its
    search keyword, and an approval task carries `review` without it. **`review` is the only way a form needs review**
    (issue #1596): while an engaged workflow's CTA carries it, the form has `kdr:needsReview` (the Status column's
    Needs Review) and the workflow `kdr:ctaReview` (`CTAK.reviewCfact`, for display branches); a
    `formFact(WSC.needsReview, ...)` rule is refused at write, and a stored one is left out at load, reported, and gone
    after the config's next write. So a test expecting Needs Review engages a form whose next task is an approval or
    carries the keyword, and one expecting none must not. Who may act on it comes from a `ctaFilter`
    function on the task, `function(ctaFilterByValue { trait = "site"; valuePath = "region"; case("northwest",
    "reviewerNorthwest", "Waiting on a Northwest reviewer"); otherwise("reviewerLead") })`: a value in the form's data
    chooses a filter, and `otherwise` (required) decides when none matches, so a gap never opens the task to everyone
    `saveWhen` admits. A filter may name only facts about the person -- the request's, a cfact a `userHasLabel` on
    the **same task** emits, or `kdr:isOwner` -- and the function may read only traits the client has; the load reports anything else,
    which a unit test sees as a refused `reloadClient`. Both are stored with the CTA
    in the workflow's state (`WFS.ctaKeyword`, `WFS.ctaFilterRule`, `WFS.ctaFilterLabel`) and recomputed with it --
    the filter as the **rule** it is, never whether anyone passes it. To make a step wait on the user a form names
    (issue #1937), `function(ctaFilterByUser { trait = "claim"; valuePath = "adjuster"; fact = "isAssignedAdjuster";
    filter = "isAssignedAdjuster|kdr:hasAdminLevel"; otherwise("isAdjuster") })` reads a user field (`user(...)` in the
    trait), holds the client's `fact` -- which the client must `cfact(...)` -- for that user alone, and stores the
    user (`WFS.ctaAssignee`) and the labels the field requires (`WFS.ctaAssigneeLabels`) beside the rule; with nobody
    named who is active and holds those labels, `otherwise` decides, and it is read in place of a user disabled, or
    stripped of one of them, since. The `otherwise` filter may not name the `fact`, which holds for nobody then. A
    `poolFact` (another client cfact) holds for every caller with a user row of the form's client who holds the labels
    the field requires for that form, assigned or not (`WFS.ctaPoolFact`, `WFS.ctaPoolLabels`), so with a templated label
    (`region-${region}`) `otherwise("isRegionAdjuster")` waits on the region's adjusters with one rule, not a case per
    region; with no labels worked out it holds for nobody. `RegionalPoolTest` (kdn) is the reference. With
    `selfAssign = true` (which needs a `poolFact`, and a top-level `valuePath`) a person in the pool may take the step
    while nobody who qualifies is assigned it, and its assignee give it back: `GEP.workflowTake` / `GEP.workflowRelease`
    (`gedraId`, `workflowId`, `taskId`) set or clear the field as a sanctioned write (`GedraWriteGrant`) the trait's lock
    and the editors-only rule let through; a second take is refused (409) naming the taker, and the view offers
    `WVF.canTake` / `WVF.canRelease`. `StepTakeTest` (kdn) is the reference. To keep someone
    from approving their own work (issue #1937), `function(userInField { trait = "assessment"; valuePath = "assessedBy";
    fact = "isAssessor" })` sets no filter: it holds the client's `fact` (declared with `cfact(...)`) for every user the
    field names -- a `writers()` list, typically -- stored on the state (`WFS.ctaNamedFacts`) while the task is the CTA,
    and folded into the caller's facts by the gate (`WorkflowTaskJudge.taskFacts`), the listing (`passesCta`), and Waiting
    on you, so `approveWhen = "...,~isAssessor"` and a `display` branch may name it. Its `valuePath`, as a
    `ctaFilterByUser`'s, must name a user field or a list of them, or the load reports it (`checkUserFieldReads`): a
    wrong one would find nobody and fail open. `SeparationOfDutiesTest` (kdn) is the reference. A task restricting its
    save this way also needs its trait locked to it
    (`lock(..., writableVia = ...)`), or the load refuses it; a write rule (`writeWhen`) does not stand in for the lock,
    since it says when and not by whom. `AssignedStepTest` (kdn) is the reference.
    **The filter narrows who may act** (issue #1595): it is evaluated for each caller (`passesCtaFilterRule`) into the
    task fact `kdr:passesCtaFilter` (`WFC.passesCtaFilter`), absent on the CTA for a person failing it, and `kdr:reviewer`
    is left as the labels say. A person without it may neither save nor approve whatever `saveWhen` or `approveWhen`
    says, is no reviewer of the current work to the owner-only rule or the popover (`SWF.isReviewer`), and the view's
    task carries `WVF.waitingOn`, the filter's label. A test's reviewer therefore
    needs the label the filter names, not only `reviewer`. `CtaFilterTest` (kdn) is the reference.
    **Searching by keyword** (issue #1597): the client's **own** listing, `clientPath(GEP.formDocs, client)`, takes
    `review=mine` (`CTKQ.mine`: the caller may act on the CTA now) or `review=any` once one of the client's workflows
    uses the keyword -- a task's own, an approval's, or one a `ctaFilter` function sets (a function kind lists those in
    `WfFunctionCreation.searchKeywords`); the shared listing takes neither. Asked `withStates`, each row's
    `GDF.waitingSteps` names the steps waiting on the caller (`WaitingSteps`, the rule `needsMe` reads), whose workflows
    are the caller's turn. Both read the kernel classification (`formWorkflowWeights`) over
    stored state, so a test changing who may act re-saves or recomputes the form before it searches.
    `KeywordSearchTest` (kdn) is the reference.
  - **`kdr:isOwner`** (`RCF.isOwner`, issue #1595) is true for the form's owner, worked out from the row on read
    (`RowCfacts`): the owning user on a test instance -- so another persona of the same `TestUser` address is **not**
    the owner -- and any user of the owner's person in production. A task's `saveWhen` and `display`, a CTA filter,
    and an approval's `approveWhen` may name it (`approval(cfact, prompt, button, approveWhen = RCF.isOwner)` for a
    step the owner confirms, which then needs no `userHasLabel`); an eligibility test, a form-fact rule, or a lock's
    `when` or `overrideWhen` naming it is a refused `reloadClient`. An approval with no `approveWhen` is
    `kdr:reviewer,~kdr:isOwner` (`WfApproval.defaultApproveWhen`), the second-person rule, and the view says whether
    the caller may approve as `WVF.canApprove`. `OwnerFactTest` (kdn) is the reference. That answer,
    `canTake`, and `canRelease` are about **now** (issue #2205): none is true until the form is engaged, and while the
    workflow is calculated, so a test engages the form before it reads one. `canSave` and `waitingOn` are about **who**
    the step is for, whatever the form's state.
  - **An approval in its own words** (issue #2017): `approval(..., label = "Final decision", waiting = "Awaiting the
    decision", words = WfApprovalWords(confirm = "Commit this?", ...))`, or the same on a `WfApprovalStep`, replaces the
    page's "approve" words; an approval with steps has none of its own beside them. The `waiting` of one given at once is
    stored as `WFS.ctaFilterLabel` with no rule, and is the listing's reason for it. `ApprovalStepsTest` (kdn) is the
    reference.
  - **A task done only when a field says so** (issue #2053): `doneWhen("finished")` on a normal workflow's task is a script
    expression over the fields of the task's own traits. Until it comes out `true` exactly, the task is not complete with
    every trait there, so it stays the CTA: a save is a draft, its status has `CDF.unfinished`, it has no
    `kdr:taskComplete`, and what follows `kdr:isCta` (a `saveWhen`, a lock `writableVia` the task, Waiting on you) stays
    open. **A test that saves such a task and expects the next step must set the field.** A later edit making it false
    reopens the task, past its lock by `GPF.overrideReason` where `overrideWhen` allows, and reverses an approval
    with `reverseOnEdit`. A field not filled in yet is null, not a fault: `waived || finished` is decided by whichever is
    there, `amount > 5` with no amount is not a yes, and `!onHold` with no answer **is** one. A rule that does not parse, that
    could never come out `true` (`doneWhen("reasons")`, a text: write `reasons != null`), or that reads a field that none of
    the task's traits has, that two have, that is a keyed trait's (`primaryKey`), or that the server computes (`derived`), is
    a refused `reloadClient`. `DoneWhenTest` (kdn) is the reference.
  - **An approval an edit reverses** (issue #2054): `approval(..., reverseOnEdit = true)` (or `approvalSteps`) has a
    patch that changes a trait the approval shows (`WfDef.approvalShownTraits`: its `showTraits`, else the traits of the
    tasks it shows) reverse it, with every later step and approval, as `/gedra/workflow/reverseApproval` does -- whoever
    saves, so a test needs no administrator for it. Fields the server fills (`g-derived`, `g-writers`), a re-sent entry,
    and a later step taken or given back (`selfAssign`) change nothing; the trail's `approvalReversed` event has
    `WFS.editedTraits` in place of a reason, and the view and the locks endpoint list what an edit would reverse as
    `WVF.editReverses`, for the traits the caller may write now (issue #2073). One that shows no trait is a refused
    `reloadClient`. `ApprovalEditTest` (kdn) is the reference.
  - **Data that goes with an approval** (issue #2067): `approval(..., removesTraits = listOf("release"))` (or
    `approvalSteps`) removes those traits from the form when an act takes the approval away while it was whole: a
    reversal, an edit that reverses it, or a withdrawal (or engaging anew). It happens in the act's transaction, past any
    lock or write rule on the trait, and the event records `WFS.removedTraits`. A removed trait reverses another
    `reverseOnEdit` approval that shows it. The view and the locks endpoint say what would go (`WVF.removes`,
    `WVF.alsoReverses`). A trait the client lacks, one creation or core details requires, a form's type, a counter's
    field, and one whose own edit would reverse the approval that removes it (directly or through another) are each a
    refused `reloadClient`; where configuration is forgiven, the first, the form's type, and the counter's field drop the
    workflow. `ApprovalRemovalTest` (kdn) is the reference.
  - **A workflow made from a template** (issue #1120): `workflowFromMap(mapOf(WFD.workflowId to "mine", WFD.fromTemplate
    to "kdr:coreDetails", ...))`, after `workflowTemplates = WorkflowTemplates.lookup(cxt)` in the block -- the map is
    an overlay, only what differs from the template, and is stored as such. Templates are the global workflows (core
    ships `WFT.createForm`, `WFT.coreDetails`, `WFT.collect`); no client runs a global workflow unless it makes one of
    its own from it. `RootedWorkflowTest` (kdn) is the reference.
  - **`cfact(name, group, description, toFrontend, userLabel, scope)`** — the cfacts the client may name in expressions.
    `scope` is required (issue #2088): the cfact's **cscope** (`CScope`), the subject it is about, which the load holds
    both ends to, so a test client that gets it wrong sees a refused `reloadClient` saying which scope to declare. Names
    are unique across cscopes, and an expression never writes one. An approval's fact, or a normal workflow's
    `computeCFactsFromData`, is `engagement` (the form's engagement in that workflow); the core details workflow's
    `computeCFactsFromData`, or a
    `formFact(...)` rule's, is `form`; a fact a task's function gives the person looking (`userHasLabel`'s `cfact`,
    `ctaFilterByUser`'s `fact` and `poolFact`, `userInField`'s `fact`) is `task`; a label's is `caller`. An eligibility
    test sees only `form` facts, a form-fact rule's and a lock's `when` the `form` and `engagement` ones, a lock's
    `overrideWhen` and a form type's `setWhen` only `caller` ones, a trait's `readWhen` all but `task` ones, and a task's
    `saveWhen`, `approveWhen`, and `display` all four (`CFactPlace` lists them). In a map-form declaration it is
    `CCT.scope to "form"`. With a `userLabel` (issue #2076) the fact is present while the caller holds that label, a fact
    about the caller that a form type's `setWhen`, a lock's `overrideWhen`, or a trait's `readWhen` can test; the client
    must suggest the label, and a trait's `writeWhen` may not name the fact. `LabelFactsTest` (kdn) is the reference.
  - **A step that waits on another workflow** (issue #2088): every rule of a task sees the facts the form's state holds
    -- the form's, and its engagement's in the workflow -- so a workflow gives the form a fact of the client's own, declared `form`,
    with `formFact("inspected", "inspectionRecorded")`, and another workflow's task names it in its `saveWhen` and a
    `display` branch. The view, the save and approve endpoints, and Waiting on you agree. `FormFactsTest` (kdn) is the
    reference, and the claims demo's settlement waits on its inspection that way.
  - **Not `stateTrait(...)`.** State is global, declared by components (issue #873): a client's config declaring
    one is refused at write, and a client-owned config in code declaring one refuses the boot outside production.
  - A `schemaDef` slot exists for plain schema types too; most schema rides in via a trait's data shape. **Not one
    named as a type the client's own trait generates** (issue #1542) -- its `<Name>Entry`, or the `<Name>Data` of a
    trait whose data is written inline: the trait's type replaces it, so the load reports it (a refused
    `reloadClient` in a unit test), the trial refuses a write adding one, and a config in code declaring one refuses
    the build. A type the trait refers to by name (`trait(..., dataType, ...)`) is the trait's data, and fine.
    `TraitTypeClashTest` (kdn) is the reference.
- **`GedraConfigService.get(cxt).writeConfig(clientCxt, config)`** persists the bundle. What must be named is
  the **client** -- the config names its own, and the write binds the context to it whatever it was bound to, so
  ownership stamps from the right owner. A `userId` is optional (attribution; unset, it is the system user);
  `asClient(...)` sets one because acting as a user in the client is the usual way a test picks its client.
  Writing is revision-aware (issue #611): first write is version 1; rewriting an unpublished latest edits in place;
  writing after a publish mints the next revision.
- **`GedraConfigReload.reloadClient(cxt, client)`** is *the* thing that makes config dynamic. It withdraws the
  client's previously-loaded stored config, adds the new through the same boot checks (rolling back on any
  throw), then swaps each service's derived state — `SchemaService.reloadClient`, `ClientService.recheck`
  (which is how a *newly created* client becomes `known`/`present`), the fragment/UiBlock overlays, and
  `WorkflowService.reloadClient`. A request in flight keeps the store it started with; the next request sees the
  new one. **No restart.**
- **A sandbox reloads with its parent** (issue #928). A client whose `ClientDef` sets `sandbox = true` has a live
  sandbox client, `sandboxOf(client)` = `<client>:sandbox`, running the parent's config in code and **latest**
  stored revisions whatever the parent's tier (copied under its id by `SandboxConfigs`), with users and data of its
  own. `reloadClient(parent)` reloads it too and returns its result in `.sandbox` (`.all` is both); a sandbox can
  also be reloaded on its own. A test wanting a preview client sets the flag on the parent and places a
  `TestUser` in the sandbox (`userClient = sandboxOf(parent)`) -- `SandboxClientTest.kt` is the reference.
- **Admin in a sandbox comes from the parent** (issue #929). For a working sandbox administrator, create the
  admin in the **parent** and have it `postData(AEP.openSandbox, emptyMap())`, which moves that session to the
  person's own sandbox user (created on first use) and records who opened it: that user then **acts as the parent
  user it was opened from** -- its roles, and its organization when it is the parent's own (issue #1196), asked
  at every request, whatever the sandbox row holds -- and with none at all once that user is disabled; such a
  session can still switch away through `AEP.leaveSandbox` (issue #1197), which is not gated by role. The
  console's user info for a sandbox user adds what it acts with (`ADF.actingRoles`) and, for an opened one,
  `ADF.opened` and -- when the caller may know of that user -- which user it was opened from (`ADF.openedBy`,
  `ADF.actsAsClient`); setting the roles or org of an opened user is refused (issue #1198). To change what it may do, change the **parent** user's roles or organization.
  A `TestUser` created straight into the sandbox is the sandbox's own: it acts with its row's roles, except that
  `admin` takes effect only while its identity has an enabled, registered admin user in the parent (or an
  `admin`+`allClients` one; a user provisioned and not yet claimed counts for nothing, issue #1200) and `allClients` never does -- and one at `level = ROLE.admin` whose address has no
  user in the parent acts with **no roles at all**, by design. On one holding `admin`, another level (`operator`)
  takes effect only while the person's user outside holds it, as `admin` does (issue #1199); so a test wanting a
  sandbox operator gives that level to the person's user in the parent, or makes the sandbox user without `admin`.
  The console refuses granting a level beside `admin` in a sandbox. The access report (`_debug=explainAccess`, under
  `withTestAccess`) names each withheld role's rule (`SS.rolesWithheld`) and whom an opened user acts as
  (`SS.sandboxActsAs`). `SandboxAccessTest.kt` is the reference.
- **Config edits in a sandbox act on the parent, as drafts** (issue #930). A sandbox has no configuration of its own:
  the `/clientAdmin/config/...` endpoints and the copy and menu editors, called in one, read and write the parent's,
  attributed to the person's parent user, and a write reloads the parent (so the sandbox shows it, while the
  parent -- published-only, as every client with a sandbox is -- keeps its published revision). The editors save a **draft** from a sandbox
  (result `mode` = `EDM.draft`) and publish at once for a client without one. **A client with a sandbox is changed from
  it alone** (issue #1824): an editor's save, or a `/clientAdmin/config/bundle/*` write, patch, publish, revert, or
  delete, made from the client itself is refused (`SandboxEdits.requireChangedInSandbox`: a 409 carrying
  `EDM.notAsExpected`, which the page re-reads on) -- only the published-only toggle is the client's own. The operator's
  `/admin/client/config/*` routes (`ACEP`) are not held to it: they name the client itself, as `publishAcme` does.
  So a test edits such a client from its sandbox: an `allClients` administrator names
  `sandboxOf(parent)` as the client, and a client-scoped one opens the sandbox first. A client whose sandbox the node
  does not carry is the exception: its bundles are written from itself, so its configuration can be mended.
  `SandboxEditsTest.kt` is the reference.
- **Code may file an overlay under a sandbox** (issue #940): a config built with `client = sandboxOf(parent)`
  and the **parent's** namespace (`clientNamespace(parent)`), which the sandbox runs and the parent does not -- a
  per-client feature flag, promoted by moving it into the parent's code. It layers above the parent's code and
  below its stored revisions (so a configured copy or menu change wins over the overlay's); only a config made in the app,
  or imported, under a sandbox is refused. An overlay for a parent without the `sandbox` flag is reported on the
  parent and not loaded, and one repeating the parent's code is reported. `SandboxOverlayTest.kt` is the reference.
- **The sample's acme has a sandbox** (issue #994), so it is published-only: a sample test that stores config for
  acme -- through an editor or `writeConfig` -- publishes it before asserting what acme serves (`publishAcme` in the
  sample's tests does what the client page's Publish does). A scenario that needs a client without a sandbox, or one on
  the latest tier, takes a dynamic client of its own as above; the sample's globex has none either.

Stored config is **added beside** the config declared in code in the same collector, keyed by the client in its
id — downstream services can't tell a configured client from a code-defined one.

**A stored entry stands over code only when it says so** (issue #1634). An entry whose key matches one of the client's
**code layer** -- its template's code, its own code, and in a sandbox the sandbox's code -- must carry
`"overrides": "code"` (`CCT.overrides`; in the DSL, `overridesCode("tplNote", "tplFlow")` in the `gedraConfig` block,
or `columns = true` for the forms list's columns). Marked, it stands over the code's entry of the same key, whole, by
the keys `ConfigKeys` states (the rule a client's own configuration already stands over its template's copies by): a
trait, type, cfact, workflow, report, file ref, counter, or ftype by key, a creation or core details workflow by its kind, the columns
as one set. The load cuts what it stands over out of the code (`CodeOverrides`, `GedraConfigLoadService.cutSource`), so
a code-defined client such as acme can now be edited through stored configuration. **Unmarked**, a write's trial
refuses it, saying what it would replace and where ("which template 'tplbase''s 'base' also declares"), and so does a
patch's dry run; configuration stored before the mark loads as it always did, with an issue saying to mark it. **Marked
over nothing**, it is refused. **Nothing removes a code entry**: turn off what is not wanted instead (a workflow's
`enabled`, #1635); a `$removed` is a `$` note, which no stored entry may hold. An override may sit in any stored bundle,
and the editor files it in the one named like the code bundle it covers (issue #1646): `base` over the code's `base`,
`from_starterKit_base` over that copy. The two share an id, and sit side by side because a config's key adds that it is
stored (`GedraConfig.configKey`); the collector and the loader's records go by the key.
A test that stores an entry over a template's or a code client's marks it; `CodeLayerTest.kt` and the sample's
`AcmeCodeOverrideTest.kt` are the references.

**A workflow or a type may instead hold only what it changes** (issue #1657): marked `"overrides": "codeOverlay"`
(`CCT.overridesCodeOverlayValue`), the stored entry is an **overlay**, merged over the code's entry of its key as the
code is now on every read (`mergeCodeOverlay`, by `codeWorkflowMergeSpec` or `codeTypeMergeSpec`), so a later change to
the code reaches every part the client left alone. Only those two slots take the value (`codeOverlaySlots`), and the
client's definition takes a narrow one that says only whether it has a sandbox (`clientDefOverlayKeys`, issue #1677,
which the Clients page's sandbox switch writes for a client defined in code); on any other slot the write refuses it.
The merged definition then stands over the code's as a whole override does, so nothing past the read knows the
difference, and a write stores the overlay **as written**, never what it merged into (`GedraConfig.codeOverlays`). The
DSL has no overlay: a test writes the entry itself, beside a config built in the DSL, through `reassembleGedraConfig`
(which keeps an overlay as written when it is given no code) and `writeConfig`:

```kotlin
val overlay = mapOf(
    CCT.workflowId to "tplFlow", CCT.overrides to CCT.overridesCodeOverlayValue,
    CCT.definition to mapOf(WFD.workflowId to "tplFlow", WFD.tasks to listOf(mapOf(WFD.id to "a", WFD.label to "Mine"))),
)
```

- **The rules are open over a client's own code**, unlike a workflow made from a global template: an overlay may
  change any part. A workflow's tasks and saves are targeted by id and keep the code's order, so an overlay can neither
  add, remove, nor move one; its eligibility tests, form-fact rules, and locks may be added to; its id and kind are the
  code's. A type's properties **merge** (a named body replaces the code's, `null` removes it), unlike an alteration's,
  which restates the set. A change no rule can state is the editor's to refuse, pointing to **Detach from code**: the
  entry stored whole, as an override, which stops following the code by choice. There are no tombstones: what a
  client does not want, it turns off (#1635).
- **A list without keys** (a task's `functions`, a type's `required`) is restated by an overlay that mentions it, and
  stops following the code; `restatedCodeLists` says where, and the editor shows it.
- **At a write**, an overlay that does not merge over the code as it is -- naming a task the code does not have, a
  workflow the code does not declare -- is refused by the trial, and by a patch's dry run.
- **At a load**, after the code changed under it, an overlay is forgiven part by part: the part with nothing left to
  target is dropped, the rest applies, and the client's issues and the boot checks say what was dropped
  (`codeOverlayIssues`). One that does not read at all leaves the code's entry running, kept as stored.
- **Editors that rewrite an entry whole** -- Design View's workflow and shared-type edits -- read an overlay merged
  over the code and store the rewrite as the difference again (`StoredWhole`). One holding parts the code no longer has
  is refused there, pointing to the bundle editor, which says what a save of it drops.
- **A template's type** may be overlaid, or overridden whole, under the template's name: a type a stored config stands
  over code with keeps the code's name, so the rule that a client's new types live in its own namespace does not apply.
- **What an overlay does not fix:** it is configuration. When the code changes the shape of a trait that has stored
  data, the data still needs a migration or a reset.

`CodeOverlaysTest.kt` is the reference, its last case changing a template's code under an overlay as a deploy would.

## The HTTP path (driving it as an admin)
<!-- Themes: #CFGFG, #RELSY -->

The same capability is exposed under the `clientAdmin` section (a `ROLE.admin` confined to the caller's own
client), issue #627 — the config id is always built from `cxt.client`, so a caller can only touch their own:

| Path (`CFEP`) | Method | Purpose |
| --- | --- | --- |
| `/clientAdmin/config/bundle/write` | POST | write a whole bundle (authoritative; `impliedDelete` default true; `reload` to make it live) |
| `/clientAdmin/config/bundle/patch` | POST | edit slot entries of one or more configs in one transaction, judged together (`configs: [{name, edits}]`; a config not yet written is created; `reload` to make it live; issue #1352). `dryRun` answers without storing; an edit's `expectUpdatedAt`/`expectNew` refuses (409) a stale write (issue #1434) |
| `/clientAdmin/config/bundle/publish` | POST | publish the latest editable revision of one or more configs, together (`names`; `acknowledgeImpact` to go past an impact report; `reload` to make it live) |
| `/clientAdmin/config/bundle/delete` | POST | delete an empty config -- its latest and published revisions hold no entries (`name`, `expectUpdatedAt` as read; 409 if written since; `reload`; issue #1461). Its revisions are disabled, so one made again under the name starts past them |
| `/clientAdmin/config/bundle/impact` | GET | what publishing them together would do to the client's stored data (`names`; `IMP`, issue #935) |
| `/clientAdmin/config/editor` | GET | every config's latest revision, with the published one beside a draft, and each slot's entry type, key fields, and `$defs` -- the bundle editor page's one read (issue #1436). A bundle fetch takes `revision=published` for the published revision alone |
| `/clientAdmin/config/reload` | POST | reload this client on this node |
| `/clientAdmin/config/bundle` / `/bundles` | GET | fetch one / list this client's configs (`portable=true` on a fetch answers in portable form: the client's own namespace as `client.@self`, which every write resolves to the client it writes to; issue #1435) |
| `/clientAdmin/config/publishedOnly` | POST | set the protection tier |

**What a slot's entries hold, and what each edit action's `data` must carry** (the key alone for `deleteOrNoOp`, the
fields to change for `addOrMerge`, the whole entry for `addOrReplace`), is the generated client configuration
reference (issue #1476): its Markdown at `GET /st/<appId>/doc/client-configuration` on a running server, or **Documents** →
**Client configuration**; the repository holds a copy in [`docs/reference/client-configuration.md`](../../../docs/reference/client-configuration.md).
The endpoints' input schema types an edit's envelope (`slot`, `action`, `expectUpdatedAt`, `expectNew`) and leaves
`data` an object for the gate to judge.

**To create a client over HTTP, use `POST /admin/client/create`** (`ADEP.clientCreate`, issue #1054; a full-scope
admin): typed fields in, and the client written, published and present on return -- no bundle to build and no reload
to remember. `ClientCreateEndpointTest.kt` is the reference. The bundle write still creates one, and is what adds
its traits and workflows afterwards.

**A write waits for a reload unless it asks for one** (issue #1156): pass `CFEP.reloadField` (`"reload": true`) on a
write, patch or publish -- or on their `/admin/client/config/...` twins -- and the client is reloaded once the change
is stored, exactly as the reload endpoint does it (on this node, then announced to its peers), with how it went under
`reload` in the answer. That is the call a test or a demo wants. Left out, the change is stored but not run until a
reload is asked for, which is the deliberate step a production change takes.

Drive them with a `TestUser` (`admin.postData(CFEP.reload, emptyMap())`); `GedraConfigEndpointTest.kt` is the
reference. **A written `kdr:clientDef` must be a valid `WrittenClientInfo`** (issue #1051): build it with
`ClientDef(...).toInfo()` rather than by hand, since an unknown key, a missing field (`enabledEnvironments`
included) or a flag that is not a boolean is a 400 naming the path -- on the bundle write, the patch and the import
(`ClientDefGateTest.kt`). **Every other slot entry is held to its declared shape too** (issue #1052,
`ConfigSlotGateTest.kt`): a cfact needs its `group` and `description`, a flag is a boolean, a usage rule's `display`
must parse. Build a bundle's slots with `gedraConfigToEntries(gedraConfig(...) { ... })` rather than by hand where
you can. A test that needs a malformed entry *stored* cannot get one through these endpoints: it stores a built
config with `GedraConfigService.writeConfig` (which gates nothing), or reads one with `reassembleGedraConfig`, the
load's lenient reader. And **`TestUser.postData` does not assert the call succeeded** -- it returns the `results` of
whatever came back -- so assert something of the result, or a refused write passes silently. **A file ref
(`kdr:fileRefDef`, issue #1153) points at bytes outside the configuration**, so a config holding
`fileRef(refId, hash)` needs those bytes in the file store first -- `FileStoreService.put` at
`FileRefService.keyOf(client, hash)`. `writeConfig` stores it either way (it does not trial); it is the
`reloadClient` after it that refuses, since a missing file is a problem and stored problems are strict in `ENV.unit`
-- as a *trialled* write (`trial = true`, or any endpoint) refuses up front. The ordinary way to get one is the
upload itself, `TestUser.upload(UADEP.clientFilesUpload, mapOf(CCT.refId to …, FREF.file to ContentData(…)))`,
which stores the bytes and patches the entry (`ClientFileRefsTest.kt`). To see what a load does with a ref that is
no good -- a malformed one goes in through `writeConfig` with `fileRefFromMap(mapOf(…))` -- boot your own instance
with `GCFG.storedCheckEnvVar` at `warn`, where the problem is recorded and the rest loads; the same file shows it.
**A ref to a local file** (`fileRef(refId) { local(root, path) }`, issue #1154) needs the file on disk instead,
under a root in a temporary directory the instance is booted with -- `mapOf(LFENV.dir.name to dir.absolutePath)`,
the root being a directory under it -- since a unit test is given no location by default; a write of one through
an endpoint needs `TestUser.createFullAdmin`, a client's own administrator being refused. What a client's own
administrator may write is a **client's own** ref (`fileRef(refId) { clientLocal(root, path) }`, issue #1164), on
an instance that opens the root to clients (`LFENV.clientRoots.name to "approved"`): the file is then looked for
in the client's own directory, `<root>/<clientId>/<path>`, and nowhere at all where the root is not open
(`LocalFileRefsTest.kt`). **Publishing does not go live immediately** — it stamps `publishedAt`, changing which revision a
later reload/boot picks up for a **published-only** client. A client on the **latest** tier loads its latest revision
whether published or not. The tier is `publishedOnly(client) = toggled(client, env) || asksForSandbox(client)`
(`GedraConfigControl`; issue #930): a client whose code-defined or **published** definition sets `sandbox = true` is
published-only whatever the toggle says, so a test wanting a client on the latest tier leaves the flag off.

**A publish can be refused over the client's stored data** (issue #935). For a published-only client the publish
endpoints compute an impact report (`ConfigImpact`): rows whose trait the publish drops, whose entries would stop
validating, or whose workflow or recorded task it removes. A non-empty report refuses the publish (`errorCode`
`IMP.refusedCode`, the report in `extraData`) unless the request sends `IMP.acknowledgeImpact = true`. A test that
publishes such a change on purpose acknowledges it; `GedraConfigService.publish` called directly checks nothing
unless asked (`impact = ImpactGate.refuse`). `ConfigImpactTest.kt` is the reference.

**`staticConfig`** is not a tier (issue #824): set only in code, it makes the client take no configuration made in
the app in production -- writes refused, stored config ignored -- and leaves it an ordinary client everywhere else.

## How config reaches a node
<!-- Theme: #RELSY -->

- **On a running node:** `reloadClient` (above) — per client, live, and targets **only the node it runs on**.
- **At boot:** `GedraConfigLoadService` (a startup service ahead of `ClientService`/`SchemaService`) reads the
  tier-appropriate latest revision of every class and adds it to the collector, so a restarted **persistent**
  node picks up what a peer wrote. Loading is **off for in-memory** nodes unless `KDR_LOAD_STORED_CONFIG` forces
  it — an in-memory test builds its clients with `writeConfig` + `reloadClient` in-process instead.
- **Across a multi-node cluster:** `ClientSyncService` (issue #618) — the peers' fallback to a one-node reload. A
  reload (or boot load) **announces** its per-client marker into a shared `ClientSyncTracking` row (after a
  reload, `ClientSyncService.announceReload(cxt, result)`, which also announces a sandbox's own marker); every other
  node reads that row once per request (node-global throttle ~250ms, request-driven like the table caches, no
  timer) and reloads any client whose marker moved past what it last ran. So a change written and reloaded on one
  node reaches the rest without a per-node call. It is **off exactly when the boot load is off** (`loadEnabled`),
  so an in-memory single-instance test never relies on it — there, `reloadClient` on the one node is the whole
  story.

## Time travel

There is a real clock abstraction (issue #160), but read the scope carefully for scenario tests:

- **`InstanceClock`** (`instanceConfig.clock`) is **instance-wide**: `advanceBy` / `setAbsolute` / `freeze` /
  `unfreeze` / `reset`, read through `KdrCxt.instanceNow()`. In a test call it directly
  (`cxt.instanceConfig.clock.advanceBy(31.days)`) or POST the `forTestingOnly` `/fixture/clock` endpoint
  (`TCLK` + `ClockOp`). `TimeTravelTest.kt` is the reference for all five ops.
- **Persisted `createdAt`/`updatedAt` use `instanceNow()`** — so aging stored data means moving the instance
  clock.
- **The consequence for the shared-instance technique:** instance-wide travel moves time for **every** client at
  once. A test that ages data takes an instance of its own: the shared ones (`TestInstances`, `SampleTestInstances`)
  refuse to have their clock moved (`InstanceClock.refuseTravel`, issue #1925), since a jump signs out the users of every
  spec running beside it. One that only needs two stamps to differ can wait a few milliseconds instead.
- **Per-client time travel is a documented but unbuilt seam:** `KdrCxt.nowTimeOffsetInSeconds`
  (`now() = instanceNow() + offset`) is called out in its own KDoc as "the seam a future client-scoped clock
  would layer on," idle today. It would move a client's `now()` cheaply, but **not** its persisted timestamps
  (those read `instanceNow()`) — routing persistence through a per-client clock is the real work, and the reason
  per-client aging isn't free yet.

## Gotchas

- **Each instance name gets its own in-memory DB** (issue #836), so specs no longer see each other's rows —
  but every case sharing a spec's instance shares its DB, and so do instances pointed at one `KDR_DB_NAME`
  (`mkTestBootCxt("x", "x", mapOf("KDR_DB_NAME" to "mySpecDb"))`, the way a restart test gives both its boots
  one database). So still name clients uniquely: a durable scheme is to **suffix the client id with the issue
  number** — `narrowcap589`, the way Cedar suffixed test fixtures with the Jira number — which makes a collision
  essentially impossible without thinking about it. (A per-spec prefix works too; the examples above keep short
  names only for readability.) A user created with no `userClient` lands in the default client — `public`, or
  `hub` for one holding `allClients` (`createFullAdmin`, issue #799) or created at the `admin` level (issue
  #805: an administrator in `public` reaches only their own users, so a client admin belongs in a real client)
  — whose stored config accumulates across the spec's cases; prefer placing users in your own client. A scoped
  admin and the users it administers must share a client, so place both.
- **Collisions are strict in `unit`/`local`, degraded in production:** a client declaring a rooted trait id (a
  colon is the global side's, issue #921), a client declaring one `traitId` twice, or a config outside its own
  `client.<clientId>` namespace, fails the reload in a test (which is what `GedraConfigReloadTest`'s rollback case
  checks) but is tolerated live. A client's ids are bare and global ones rooted (`kdr:name`, issue #951), so a
  scenario client's `name` is its own trait beside core's, and two **different** clients may each declare the same
  `traitId` (issue #807) -- each gets its own -- so scenario clients need no prefixed ids.
- **`writeConfig` binds to the config's client** — a context bound to another client is not refused (the write
  re-binds it), and a `userId` is not required. It refuses the reserved `global` client, and any namespace but
  `client.<clientId>`, outright.

## Reference implementations and docs

- `base/kdn/src/test/.../GedraConfigReloadTest.kt` — the service path (write + reload + isolation + rollback).
- `base/kdn/src/test/.../GedraConfigEndpointTest.kt` — the HTTP path as an admin.
- `base/kdn/src/test/.../GedraConfigTierTest.kt` — the latest and published-only tiers, and `staticConfig`.
- `base/kdn/src/main/.../confdemo/ConfDemo.kt` — **the full worked example of a client definition** (issue #1137): the
  conference demo, a client split into a `base` bundle and a bundle per workflow, built with the DSL and provisioned
  by the `conf-demo` simulation -- or, where a deployment says so (`ConfDemo.fromCodeKey`, set by the `reference`
  flavor, issue #1668), declared in code by the `kdn` component.
  `docs/demo-client/` walks through its JSON for a reader, and `ConfDemoDocsTest` holds
  the two together. Read it for how the pieces fit; keep this skill's own examples short and test-shaped.
- `base/common/.../gedra/GedraConfigService.kt` / `GedraConfigReload.kt` / `GedraConfigControl.kt` — the runtime.
- Design docs (under `docs/design/`, also served in-app): `docs/design/gedra/config-and-data.md` (the model) and
  `docs/design/client-definition.md` (the `ClientDef` spec).

For the schema DSL used inside a `trait`, see `kdr-schema-builder`; for booting and `TestUser`, `kdr-testing`.
