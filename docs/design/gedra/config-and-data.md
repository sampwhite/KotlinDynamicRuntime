# Gedra config and data

How definitions and stored data are separated, identified, and kept from seeing each other. Written for
whoever has to work inside these rules — developers now, client administrators later — and for the reader who
arrives six months from now wondering why an id looks like that.

It is a companion to [`docs/design/gedra/entry.md`](entry.md), which describes the shape of a single stored entry.
This one is about everything around one: which family it belongs to, whose it is, who may see it, and what
happens when two definitions disagree. What a change of definitions does to values and state already stored is told
case by case in [`value-timing.md`](value-timing.md).

Unlike `docs/design/gedra/entry.md`, this document describes a mixture of what exists and what is intended. Each section
says which, and [What is real today](#what-is-real-today) collects the answer in one place. A rule that is not
yet enforced is still a rule worth knowing, because the code is being written to leave room for it.

## Two families, one shape

A **gedra** is the universal stored entity. There are two families of them:

- **data** — what people entered. Form documents, workflow data, user data, file references.
- **config** — the definitions that give data its meaning. Traits, workflow definitions, and the definitions of
  the client spaces themselves.

**Config stored in a database** is a gedra carrying entries, exactly like data. That is deliberate: editing,
revisioning, auditing and permission-checking get written once and apply to both, and an administrator
authoring a definition is doing an ordinary act rather than a special one.

Entries are instances of traits, so stored config needs traits of its own — declared in `coreConfigTraits`
(#316). They are hardwired rather than contributed, since what may be stored into config is fixed
by us, and they are a different animal from the everyday sort: one of them has to describe a JSON Schema
document, which is checked by *parsing* the candidate rather than by describing our schema layer in schema.

**Config written in code is not.** It is declared directly, with no entry envelope around it, because
the envelope exists to answer *when* and *by whom* — and once config is code, version control answers both
for free. So the wrapper is a **storage** concern rather than a definitional one, and extracting config from
a database unwraps the definition out of its protocol parent before it becomes ordinary code. See
[Where config comes from](#where-config-comes-from-and-where-it-goes).

### The bundle is an authoring unit, not an architectural one

A config bundle holds a set of traits and the workflows that use them, so that `$ref`s and
workflow-to-trait links stay mostly *inside* one object. Links between bundles remain possible and are meant
to be few — few enough that an audit of them would be worth reading.

But what actually groups definitions is the **client in their ids**: every config sharing a client is
assembled together, however many bundles they were written as. That makes granularity a free choice, sized to
the work rather than to the architecture — the same judgement as deciding whether a subsystem's schema, data
classes, service and endpoints belong in one Kotlin file or several.

- Setting up a QA scenario — one client, a simple workflow, a few traits to exercise one behaviour — is
  reasonably **one bundle holding all of it**.
- A serious client might define the client in one bundle, each workflow in its own, and pull separate groups
  of traits into bundles of their own.

Both assemble identically. Nothing downstream can tell how the definitions were divided up, which is what
makes the choice safe to get wrong and cheap to change.

## How an id works

Every gedra is named by a `GedraId`:

```
gd.fd.acme.e20260812130405123AbCd~7
~~ ~~ ~~~~ ~~~~~~~~~~~~~~~~~~~~~~ ~
|  |  |    |                      the 7th row of the import that produced it
|  |  |    an opaque base id -- `e` says an Excel import made it
|  |  the owning client
|  a form document
stored as data
```

The first three segments are structure and are read back out. The last two are not.

**Storage and kind** say which family and what the gedra is: `gd.fd` is a form document, `gc.cd` is a config
bundle. Both abbreviations are two characters, always, so the first six characters of every id line up when
you read a column of them.

**The client** is the owning client space, or the reserved `global` for anything belonging to the deployment
rather than to a client. It is the most consequential segment; see [Client separation](#client-separation). A
**sandbox** client (issue #927) is its parent's id with `:sandbox` appended, so a form document in Acme's sandbox is
`gd.fd.acme:sandbox.e2026…`; see [The sandbox client](../sandboxes.md#the-sandbox-client).

**The base id is opaque.** It is built to be invariant given its inputs, never to be taken apart. Two flavors:

- *Random* — a single letter naming where it came from (`e` an import, `u` somebody in the UI), followed by
  the project's standard time-sortable unique id. The letter is there so a column of ids shows at a glance
  how those objects arrived.
- *Deterministic* — spelled from what makes it unique. A user's own gedra is `u12`; the one workflow a user
  may have is `u12_acmePaymentWf`; a config bundle is its own code-explicit name, `coreTraits`.

Deterministic ids buy something worth knowing: **you can build the id rather than look it up.** "Does this
user already have one of these?" is answered by constructing the id and asking, with nothing stored to say so.

**The suffix** after `~` is optional and means different things by family. For data it is a child's position
within an imported parent — a spreadsheet's rows share their parent's base id and differ by suffix, so a set
that arrived together is visible as such and often traceable back to the row. For config it is the
**revision** (issue #612), and an absent suffix means *the revision active in this context* — which is how a preview
environment and production can name the same workflow and get different answers. Two rules go with it:

- **A revision is a canonical whole number**, spelled the one way its integer prints, so `~3`, `~03`, and `~+3` cannot
  be three ids for one revision: only `~3` is accepted. A data id's suffix is a child index and stays free-form.
- **A present suffix is lineage, not a pin that execution follows.** A stored reference that names a revision (a
  `WfRef` on a gedra, recording which bundle revision shaped it) says which revision was current when it was written,
  for audit and diagnosis. Execution always resolves against the active revision.

Three properties fall out of the format and are worth not breaking:

- **`.` and `~` are unreserved in RFC 3986**, so an id needs no escaping in a URL — except a sandbox's, whose
  client segment holds a `:`. A colon is legal unescaped in a URL path, query, and fragment, but
  `encodeURIComponent` escapes it, so a reader decodes an id before parsing it. The colon is not a separator, so
  parsing is unchanged.
- **The base id is held to `[A-Za-z0-9_]`**, ASCII only. That keeps the separators out, which is what makes
  the format parseable; it keeps a base id a single token to a log tokenizer, so pasting one into a search
  finds it; and it stops a Cyrillic lookalike minting an id that reads identically to a person and differently
  to a cache.
- **Ids sort usefully** — storage, then kind, then client, then origin, then time.

## Client separation

### A client is itself a defined thing

*Built (issue #343; see [`docs/design/client-definition.md`](../client-definition.md)).* A client space is not a bare
string that appears in ids — it is **config**, declared the way everything else is, in a `GedraConfig` of its own.

That definition is **scoped to the client it defines**: the bundle declares the client id and carries that
same id in its own `GedraId`. The apparent circularity is the point rather than a problem — an id can be
constructed before the thing it names exists, so the definition and the space it defines come into being
together rather than one waiting on the other.

It also keeps `global` doing one job. `global` is the home of shared definitions; making it additionally the
registry of who exists would give the one space that never separates a second responsibility, and a
client-scoped definition means a deployment serving one client holds that client's definition in the same
place it holds everything else of theirs.

The client in every id is not bookkeeping. It is the seam the whole stack can be split along, and the depth
of the cut is a choice we make per deployment rather than once for the architecture.

The intent, stated plainly:

- A client can be served by a **different deployment**. That deployment loads *that client only*, plus the
  demo and internal clients we will mandate in code.
- Other deployments do not load it and are not aware it exists.
- It may still live in the **same database**. That is a separate decision from which deployment serves it —
  sharing storage while separating service is a legitimate configuration, and so is separating both.

So the boundary is always the client; what varies is which layers we cut at. A deployment for one demanding
client, sharing a database with everyone else. A deployment with its own database. Eventually its own
everything. The code should never assume more sharing than the current configuration provides, and never
assume less.

### The consequence you will actually feel

**You cannot casually move a user, or their data, from one client to another.**

Moving is an **export followed by an import**, deliberately. It is not a database update, and it is not
something to do on a Tuesday afternoon because somebody was created in the wrong place. Everything that comes
back in receives **new `GedraId`s**, because the client is inside the id.

That last point looks like a cost and is the reason the scheme works. An id names its client, so it cannot be
silently reinterpreted in another client's space. A move that renumbered nothing would leave every id claiming
a client that no longer holds it — which is exactly the sort of quiet inconsistency that survives for months
and then surfaces as a permissions bug.

## Visibility

A client's definitions may reference definitions **they own, or that `global` owns**. Nothing else, with one
exception: a client built on a **template** also sees the template's definitions. Extending a trait and pulling one in
to make it available in a client space are both reaches across configs, and both are bounded this way.

The mechanism is namespace ownership, not a separate store per client:

- A **namespace belongs to exactly one owner** — `global`, or one client. A client's is fixed by its id: its
  config declares into `client.<clientId>` or beneath it, and nowhere else (#949), so no client's types can land
  where a global name or another client's lives. A sandbox (#928) declares into its parent's.
- A config owned by client C may only `$ref` into namespaces owned by **C or `global`**. This holds by
  construction: C's own types sit in C's overlays, never in the global defs, and C's schema is the global defs
  plus C's overlays, so another client's type is simply not there to resolve.
- **The template exception** (issue #945). A client that extends another (`extendsFromClientId`) runs a copy of each
  of the template's configs **in code**, filed under the client. The copy keeps the template's namespace, so no type is
  renamed and a `$ref` inside the template's types still resolves, and the template keeps owning that namespace, so
  the client cannot author into it. Because the copy is the client's own config, an entry the client stores against a
  template trait resolves against the client. A template's configuration made in the app is never copied. Which
  template a creator may name -- any code-defined base for the platform, one marked for public use or one of its own
  customer's for a customer's administrator -- is `extendsFromClientId`'s rule in `client-definition.md` (issues #1567,
  #1820).

Global names are owned by **root** (#950): every component declares the owner root its namespaces live under --
core's one root is `kdr` (`kdr.core`, `kdr.gedra`, ...) -- and a module or config under another owner's root says
so by name (`contributesTo`), config by config. `client` is a reserved root, holding only clients' own
namespaces. Stating it as ownership is what makes the rule survive the arrival of more owners; stating it as a
list of reserved names would not.

Visibility is also *why* two clients may define the same trait id harmlessly — neither can see the other's
(issue #807). Each gets its own trait, and it stops nothing working. Promoting one into code as a global
trait gives it a rooted id (`kdr:…`, or its component's root), so it can never collide with either.

## Two uniqueness rules that only look contradictory

- **`traitId` is unique within a client's view** (issues #807, #951) — a client's own traits and the global ones
  it sees never share an id, **by construction**: a global trait's id is rooted with its owner's root
  (`kdr:name`, `sample:expenseReport`) and a client's is bare (`survey1`), so the two can never meet, and no
  release adding a global trait can take an id a client already uses. A global id is unique across every client
  and gedra kind; a client's own id within that client, and another client may declare the same one and get its
  own. This is what lets stored data carry a trait id and nothing else: the gedra holding an entry names its
  client, so the id resolves among that client's own traits and the global ones, with never two answers. (A
  string usage's search parameter is named for its column, which is the trait unless the column has a `columnId`
  of its own (#1490), so a global trait's carries its root too: `kdr:name`, `kdr:nameContains`.) An entry met
  *outside* its gedra -- in a log line, an export, a queue message -- is unambiguous only beside the gedra's id
  (or its client), so anything carrying entries out carries that too.
- **Type names are namespaced** — so two config bundles may each generate a `NameEntry` without colliding.

The namespace is not scoping traits. It is scoping the *types* that traits create. Anybody who "fixes" the
inconsistency by namespacing trait ids breaks every stored entry, because the stored form has no namespace to
resolve against — the client is what scopes a trait id, and a stored entry already has one.

Code bound to a trait by bare id (a data deriver, a save-time function) must name a **global** trait, which the
boot checks: a client's trait id may be another client's too, and the binding would run on both.

Uniqueness within a client's view would force ugly names — a `name` trait and a `wfDataName` trait meaning the
same thing — except that **a trait declares the set of kinds it applies to**. `name` means the same thing on a
form document and on workflow data, so it is one trait bound to both. Where two traits genuinely are different
concepts, they get different ids, which was the right answer anyway.

### Workflow and task ids follow the same owner rules

*Built (issues #921, #953; templates #1120).* A client's own workflow and its tasks are bare (`loanReview`,
`income`). A **global** workflow is `<root>:<name>` (`kdr:loanReview`), and it is a **template**: no client runs it as
it is. Its task ids are bare, since a workflow made from it has them as its own. Both forms are checked as config is
collected (see [What is checked today](#what-is-checked-today)).

### Workflows made from templates

*Built (issue #1120).* A client takes a workflow from a template by declaring one of its own, under a bare id, that
names the template in `fromTemplate`. What the client stores is an **overlay** of the template, only what it
changed, and the overlay is merged over the template's current definition whenever the workflow is read. A fix to a
template therefore reaches every workflow made from it:

```json
{"workflowId": "eventCoreDetails", "fromTemplate": "kdr:coreDetails", "label": "Event details",
 "tasks": [{"id": "details", "label": "Your event", "traits": [{"traitId": "eventRequest"}]}]}
```

The overlay merges by declared rules, the overlay engine of #985:

- **A task is targeted by its id**, never by restating the task list.
- **A task's traits are restated** by default: the overlay's list is the task's, and an entry naming only its
  `traitId` keeps the template's entry. An overlay that says `"merge": {"traits": "merge"}` on the task names only
  the traits it changes or adds instead.
- **The types the workflow lays out** (`types`) merge by a schema type's own rules, so a layout entry is targeted
  by its field.

A template fixes its structure: its tasks, their saves and approvals, its rules, and its functions. So an overlay may
say only the workflow's label, its tasks' labels and traits, their saves' labels, how it lays out the types its pages
show (`types`, which for a workflow holds layouts only). Anything else is refused. Not a workflow's time windows:
those are its parameters, set per client and in force at once, and never part of a definition or an overlay (issue
#1356). They outlive the workflow: a workflow removed keeps its parameters and their history, so one made again under
the same id runs with the windows the old one had. Each parameter resolves on its own (issue #1386): a scope's own
value, else a sandbox's client's, else a default the client's code declares (`workflowParams` in its configuration in
code, beside the workflow; configuration made in the app cannot hold one), else no limit. Who sees a workflow is a
parameter too, of a workflow of any kind (issue #1384): everybody, or the client's administrators and the people holding
one of its user labels. A workflow made from a template starts as its maker chose, administrators only by default, and
on a client with a sandbox the client's own stays administrators only, so a publish never makes a workflow visible.
A workflow nobody restricted -- one declared in code, a new client's starters, one a bundle write or an import
brought -- is seen by everybody. An editor (the client page's slot form, Design
View) changes the workflow as it runs, and what is stored is the diff from the template. A change the overlay cannot
state, such as a task removed, is refused. If a template later changes in a way an overlay no longer fits, or is
removed, the workflow costs only itself, as an unreadable report does: the load leaves it out and reports it, and
keeps its overlay as stored, so an edit of anything else does not delete it. A write that adds or changes such an
overlay is refused.

There is no shadowing. A client's `loanReview` beside the template `kdr:loanReview` is the client's own, and the
template is nobody's. A client has one creation workflow and one core details workflow; the templates may offer several
of each. A client built on a template client (#945) runs that client's workflows, under the same rule.

A template's rooted id is not a variable name, so where it is named (`fromTemplate`, the client page's catalog) it is
carried as a string.

## A trait's own data lives under `data`

An entry looks like this:

```json
{"traitId": "name", "data": {"name": "My Expense Form"}}
```

The trait's fields sit under `data` rather than beside `traitId`, and the reason is the envelope's future.
`entryId`, `source`, `createdAt`, `updatedAt`, `createdBy` and `updatedBy` are there today; `origin` and
`lockedBy` are coming. In a flat entry, **every one of those additions is a silent breaking change to any
trait that already used that field name** — and it would be found when a client's stored data stopped
validating, long after the fact.

One level down, the envelope grows forever and no trait author notices. The response envelope made the same
call for the same reason: `results` / `item` / `items` keep a handler's payload clear of `requestUri`,
`duration`, and everything added since.

The first trait shows why it is not hypothetical. Trait `name`, field `name`. Flat, that is
`{"traitId": "name", "name": "..."}` — and the day the envelope wants a name of its own there is nowhere to
put it.

## The default variant

Entries are validated through a discriminated union: the `traitId` selects a branch, and the branch says what
that trait's data must look like. The union also declares a **default branch**, where a `traitId` naming no
known branch goes.

That is not laxity. Trait definitions are authored at runtime by people who are not us, so **meeting a trait
this reader has never heard of is an ordinary event**, not a defect. Client separation guarantees it: an
administrative surface looking across clients will meet traits belonging to a client whose config this
deployment never loaded. Without a default branch, one unknown entry takes down the whole payload it arrived
in.

The default branch is deliberately **open** — it declares no fields beyond the discriminator. A closed
catch-all would reject every unrecognized entry that carried anything, which is all of them, and a closed one
that merely dropped the unknown fields would be worse: the entry would pass through emptied, with nothing
saying so.

### But not everywhere

Falling through is right when you are looking across clients and wrong when you are not. Inside one client
every trait is known, so an unrecognized `traitId` there is a caller error and should be reported as one.

The union does not do that reporting. A reader may refuse the default branch (`SchOpts.allowUnknownVariant`
off), but it is **on** by default, and no production reader turns it off. That keeps our reading in step with the
document we publish: a union that declares a default branch says so in its JSON Schema, so a stock validator accepts
an unknown trait, and our own validator agrees with it.

Strictness is applied **at write** instead, where the mistake can be named:

- **A data write refuses a trait its client does not support** (`checkTraitsSupported`, issue #379). A trait id that
  is misspelled, or that belongs to another client, is a 400 unless the caller sends `allowAdditionalTraits`, which
  stores it on the default branch. Only what the call writes is checked, so a document holding an entry written
  earlier, or under the flag, stays editable without it.
- **A state entry naming no state trait this node declares is refused outright** (issue #597). State traits are
  global and component-authored, so there is no flag: an unknown one is a caller's mistake, never a client's
  extension.
- **Reads stay lenient.** An entry already stored, or one met across clients, falls to the default branch.

So leniency is still what a caller opts into, per write, and a mistake in the strict direction reports itself.

## What is checked, and what a failure does
<!-- Theme: #CFGFG -->

Configuration is checked as it is collected at startup. What a problem *does* depends on where the node is
running:

- **Everywhere but production** — the boot is refused. Silence while the author is still at the keyboard is
  how a defect reaches production.
- **Production** — the problem is logged at error, the offending definition is dropped, the first contributor
  wins, and the node serves. Refusing to boot a production node over one bad trait takes down every endpoint
  that had nothing to do with it.

`KDR_GEDRA_CONFIG_CHECK=strict|warn|off` overrides either way.

**Stored configuration is judged differently** (issue #839). A problem in a client's configuration read back
from the database is **forgiven everywhere except unit tests**: logged, the offending definition dropped, and
the rest served, whether the node is local, staging or production. A node refused over stored data leaves no
tool to repair it but hand-written SQL or a temporary code change. `KDR_STORED_CONFIG_CHECK=strict|warn|off`
governs it (default `warn`, `strict` in `unit`), independently of `KDR_GEDRA_CONFIG_CHECK`.

Which rule applies follows **the definition holding the reference**, not whichever side changed last: a stored
workflow naming a function a code change unregistered is a stored problem, and forgiven; a dangling reference
inside code still refuses the boot outside production. Each reported problem names its client, the
stored config holding it (when stored), and the definition at fault.

**A forgiven problem is kept on its client** (issue #840), whatever its origin: the client's definition
(`/admin/client/definition`), its summary row, each stored config's summary and bundle, and a reload's result all
carry an `issues` list, replaced each time the client is loaded. A client whose definition a check dropped still
answers its definition read -- `present: false`, with the issues that say why -- rather than a bare 404.

**Some issues are warnings** (issue #1948): a definition that loads and runs as written, but very likely does not do
what its author meant. One is never refused, at a write or a load, in any mode; it is logged at warn and kept on the
client with the rest, marked `warning: true`, and a write returns it with the reload's issues. An import does not
count it among its failures, and the Clients page lists it as a warning rather than a problem forgiven. The first is an
**optional trait whose data requires a field outside a gate**, listed optional by a task or a form type, or whose
workflow's form requires one. A workflow's form sends an entry for every trait it draws and checks it, so the required
field makes the trait required there. A field required only in a conditional's `then` (a gate), a key field, and a
field a counter fills or that is derived are not warned about. Nor is a trait listed `onlyWithValue` (issue #2071),
which no form sends from there, and which the warning offers as a way out when another workflow collects the trait.

**A fault costs only itself** (issue #841). In a client's own schema, the smallest faulty piece is dropped rather
than the boot or the reload refused: an unregistered `g-optionsSource` -- or, in stored config, one not registered
with `storedConfigMayName` (issue #1193) -- or a bad `g-visibleWhen` loses the keyword,
a bad `g-errors` message or client-written `g-layout` is dropped, a type that will not compile reverts, and a client
cfact that redeclares a global one is left out. Beyond schema: an `includedTraits` entry naming nothing is dropped
rather than the client; a UiBlock or fragment overlay at fault is dropped (a reload now checks them too); a stored
config that will not reassemble, or breaks the extends rule, is skipped rather than refusing the reload; and an
unresolvable layout pull is reported, since delivery already renders it as written. A trait whose own type will not
compile leaves the client's supported set with it, so a workflow collecting it is dropped by the existing check.
Anything that breaks because of a drop is left to the reference checks that already exist.

**Strict at write** (issue #843). Every endpoint that changes a client's stored configuration runs a **trial
reload** of the client with the change in place -- the load's own checks over a scratch copy, nothing published --
and refuses the change with a 400 listing anything it finds that the client's configuration did not already have. A
problem the client already has does not block an unrelated write (or fixing one of two broken configs would be
refused over the other).

**A schema body is held to its shape before that** (issue #1056). A type's `schema` and a trait's `dataSchema` are
checked against the **schema for schema** as part of the write's own gate: every keyword whose value is not of its
shape, every standard keyword this layer refuses and every misspelled `g-` keyword is a failure at its own path
(`kdr:schemaDef[client.acme.Tally].schema.properties.cost.type`), all of them in one refusal, where the trial names
the first it meets in a sentence. The schema for schema is **generated** from the keyword tables the parser reads
(`SchStdKeywords`, `SchGKeywords`), which is the answer to the objection this layer once made to having one: a
hand-kept copy would drift from the keywords, and a generated one has nothing to keep in step. It is served at
`GET /schema/metaSchema`, in our own dialect, with the rules the dialect cannot state listed beside it. It is a
first pass and not a verdict: what a reference resolves to, whether a keyword applies to its type, and what a
client may narrow are still the parser's and the trial's, in their own words.

**A written slot is held to its shape first** (issues #1051, #1052). These endpoints are the outward-facing ones --
a client's own administrators write through them -- so before a write's slots are reassembled they pass a gate
(`configSlotFailures` in `ConfigSlotGate.kt`, run by `reassembleForWrite`, which the bundle write, the import and
`patchConfigs` all go through). **Every slot entry is validated against the shape `coreConfigTraits` declares for its
slot** (compiled as `ConfigSlotShapes`): an unknown key, a missing field, a value of the wrong type or a choice that
is not one is a 400 whose message names each path and what is wrong there, with the failures also structured under
`extraData.failures` as a request's own input failures are. A path names the slot, the entry by its **key**, and the
field: `kdr:clientDef.enabledEnvironments[1]`, `kdr:cfactDef[ready].group`. Beyond the shapes, the gate asks what a
shape cannot say: the client definition's own rules (`readClientDef`, against `WrittenClientInfo`), that a usage
rule's `display` is a template that parses, and that no type is declared twice in `kdr:schemaDef`, where the second
would silently replace the first (a repeat in another slot is either legal -- two overlays of one file are two layers
-- or refused already as what it is).

**Only what a write changes is judged.** The gate is handed the configuration's revision as it stands, and an
entry the write carries unchanged is not judged again -- the trial reload's rule, for its reason: a fault a stored
configuration already has must not refuse an unrelated write to it, and a shape tightened by a later release must
strand nobody. Changing such an entry and leaving it at fault is refused; mending it is how it stops being one.
"As it stands" means on **this node**: an import that restores another deployment's configuration is judged against
what the target holds, so an old fault it carries across is refused there and mended at its source.

**A write never deletes a slot the node does not read** (issue #1153). Every write passes through the model, which
keeps only the slots it knows, and a write is authoritative -- so a node one release behind would otherwise delete a
newer release's entries from each configuration it edited. The stored entries of a slot that is not in this node's
`coreConfigTraits` are therefore carried as they are, whatever the write says (`buildFinalEntries`), and so are the
fields of a file ref's entry this release does not read (`FileRefDef.extra`).

- **It protects the slot after this one, not this one.** The rule arrived with `kdr:fileRefDef`, and the nodes that
  do not read that slot are the nodes that do not have the rule. So **the release that adds file refs is finished on
  every node before the first ref is stored**: until then, a copy or menu edit served by a node still on the old
  release deletes the file refs of the configuration it edits.
- **A node reports an unread slot when it loads one, and does not judge a write by it.** The load says so
  (`unknownSlotsIssue`); a write's trial does not, since no write through this node can have put the slot there, and
  refusing for it would fail every edit on an older node until the release reached it.
- **No write of a node can remove a slot it does not read.** A slot a later release retires stays in its rows until
  that release's own migration takes it out.

**Three things the gate leaves to the trial reload**, which judges them in the document they belong to: a **schema
body** (`kdr:schemaDef.schema`, `kdr:traitDef.dataSchema`) need only be an object here, since parsed on its own it
would be refused for naming a sibling type or for being an alteration of a global one; what is **inside a report's
definition**, since one that does not read is kept as stored and reported, so a configuration may already hold one;
and what is **inside a workflow's definition that is an overlay** -- of a template (#1120) or of the client's code
(`"overrides": "codeOverlay"`, #1657) -- which says only what it changes, so it is judged by what it makes once merged.
The trial refuses a new one of any of them.

A conversion fault the reassembly itself finds in a written body -- a client id holding a colon -- is a 400 for the
same reason, with the fault kept as its cause and its extra data (a parser's code and position) carried up; a fault
not marked a conversion is still a server error. **The rule and the response are separate**: what a valid
definition is does not depend on where it arrives, and what happens to an invalid one does. A write is refused; a row
already stored is read by the lenient reader (`ClientDef.fromInfo`, through `reassembleGedraConfig`), so the deploy
that tightens a rule strands nobody.

The unit is the **client**, not the config. A client's definition is spread across its configs (its `clientDef` in
one, the traits its workflows collect in another), and a stored config depends only on code and its own
client's other configs, never another client's. So every config write takes the **client's** lock (on the
`GedraConfigClientTran` root, keyed by client), and the trial judges the client's configs **as stored**, not as the
node last loaded them:

- **A write or patch** is judged with the client's other *latest* revisions. For a published-only client those are
  its drafts, so a change spanning two configs can be staged.
- **A bulk import** writes each client's bundles in one transaction and judges them as one set, so bundles that are
  only sound together are taken in any order. A client whose set is refused keeps none of it; other clients in the
  same import are unaffected.
- **Publishing** is judged, for a published-only client, against the published set it would then run. For any other
  client the revision is already what it runs.
- **Switching the tier** is judged against the set the client would run afterward.

`GedraConfigService.writeConfig` itself does not trial unless asked (`trial = true`), so a test can still store a
flawed config on purpose to exercise the forgiving load.

**Judged against the stored data, at publish** (issue #935). The trial says whether a candidate configuration is
*valid*; nothing in it says what the candidate does to the rows the client already stores. A sandbox tries a change
against its own data, so a change can look fine there and still hurt the client's when published, which for a
published-only client is the promotion step. So the publish endpoints also compute an **impact report**
(`ConfigImpact`): the candidate is built the way a trial builds it, and every live row is judged under the
configuration the client runs now and under the candidate. Only what the candidate breaks is reported:

- a trait in use the client would no longer support;
- an entry that would no longer validate. An edit of something else on its form is still taken (#2139). The form reads as
  invalid only where the trait is one its core details workflow saves, and only once the form is next written;
- a workflow a form takes part in that would no longer exist -- one live now: a workflow already past its lifetime is
  as if it were not configured, so deleting it is safe and is not reported (issue #1354);
- a task a form's recorded state names that its workflow would no longer define.

A non-empty report refuses the publish, carrying the report, unless the caller acknowledges it. The report covers
the configurations published together, matching publish. Stored state is compared against the candidate's workflows rather than derived
again, since a trial's workflows carry no functions to run, so a state the candidate would only derive
*differently* is not reported. Past `KDR_IMPACT_SCAN_LIMIT` rows nothing is examined, and the report says so; a
publish then asks for acknowledgement all the same.

**Several bundles change together** (issue #1352). A client's definition is spread over bundles, and some changes are
sound only across several of them: a workflow moved from one bundle to another is in both, or in neither, between two
separate changes. So a patch and a publish each take several of one client's bundles, in one transaction under the
client's lock, judged by one trial (and, for a publish, one impact report); a refusal takes all of them back. A
patch may name a bundle that does not exist yet, which it creates in the client's own namespace. A publish skips a
bundle whose latest revision is already published rather than refusing the group. A moved entry is written into its
new bundle with a fresh envelope (`entryId`, `createdAt`/`createdBy` of the move); the old bundle's earlier revisions
keep its history.

A **component's** schema fault follows the rule for code: it refuses the boot outside production, and in production
the faulty keyword, message or layout is dropped and the node serves. A global document that will not compile still
refuses everywhere.

The production path is only survivable because of the default branch above: entries carrying a dropped trait
fall through as unrecognized rather than failing validation. The two decisions hold each other up, which is
worth knowing before changing either.

### File refs: configuration that points outside itself

`kdr:fileRefDef` is the first slot whose entries name something that is not in the configuration: a client's
**file refs** are named files, kept in the file store or on the node's own disk. They have their own document,
[`docs/design/config-file-refs.md`](../config-file-refs.md). It is also where the one change file refs make to the
rules above is described: a file can go missing while nothing in the configuration changes, so a write's trial judges
a ref's file again rather than trusting the last load, and a reload does not refuse for a file that went missing under
a ref the node already serves.

### The boundary, so this does not get over-applied

Production degrades for a **configuration defect on the side** — one trait wrong, the rest of the instance
fine. It does **not** degrade for:

- a **security fence**. Refusing to start a test instance outside `local`/`unit` is absolute, and so is
  anything else whose failure means the wrong people can reach something.
- a **misconfiguration that leaves the node unable to do its job**. Database drift that would make every
  insert fail refuses in production too: a table that cannot be written to is not a defect on the side.

The first fails toward "one feature is wrong". The second fails toward "this is not a working deployment".
Only the first is worth trading for uptime.

### What is checked today

| Check | Refused |
|---|---|
| A `traitId` claimed twice within one owner — a global id twice, or a client's own id twice in that client (#807, #951) | naming both bundles |
| A global config's trait id, cfact, or workflow id that is not `<root>:<name>` under its namespace's root (#951–#953) — a global name and a client's can then never be the same — or a task id in one of its workflows that is not bare, since a template's tasks become a client's (#1120) | naming the rule |
| A component's own cfact (declared in code) that is not `<root>:<name>` under the component's owner root, or under the root its `contributesTo` names; never under `client` (#952) | naming the component and the rule |
| A page feed's name that is not `<root>:<name>` under its component's owner root, or under the root its `contributesTo` names; two feeds of one name (#2093) | naming the component and the rule, or the name |
| A namespace claimed by two owners — a backstop since #949/#950, reached only when production forgave a component namespace under `client` | naming the owner it already has |
| A component namespace off its owner root without `contributesTo`, under `client`, or with no root; a declared type outside its contribution's root; a type name declared twice (#950) | naming the component and the rule |
| A client config declaring outside its own `client.<clientId>` namespace, or a new type declared into another owner's (#949) | naming the client's namespace |
| The same config bundle contributed twice | |
| A client's own trait id, cfact, workflow id or task id holding `:`, or breaking its kind's rule (#921) — a colon is the rooted form global names use, and a trait id may not hold a dot | naming the rule |

Each message names both sides, so a reader is never left hunting the other half.

## Where config comes from, and where it goes

Config is expected to *mature*. An administrator authors definitions through an admin surface, and they live
in the database — quick to change, quick to get wrong, and exactly right while a client is still working out
what they need. As a client's application settles and becomes something we maintain and test, those
definitions move into a source repository and are deployed as code.

Promotion is a **move plus an unwrapping**, and both halves matter.

The move is cheap because the two forms are built by the same objects and identified the same way: a config
bundle declared in code carries a real `GedraId` — `gc.cd.global.coreTraits` — exactly as a stored one does,
so nothing downstream has to know which sort it is holding.

The unwrapping is what makes the result idiomatic code rather than a database dump. Stored config is
wrapped in entries so that a database can answer *when* and *by whom*; extracting it takes the definition out
of that protocol parent and adds it as ordinary config, because the questions the envelope existed to answer
are now answered by the commit history. Carrying the wrapper into code would preserve a record of edits
that git already keeps, in a form nobody would read.

Outstanding configuration warnings must be cleared before a config is promoted. A duplicated trait id is
tolerable while config lives in a database and intolerable once it is code we release and test, and that gate
is what gives the warning teeth.

## What is real today

| | |
|---|---|
| `GedraId`, its format, parsing and minting | **built** |
| The config kind, config bundles, traits, and the entry types they generate | **built** |
| Component-contributed config, and the checks over it | **built** |
| The environment split for those checks | **built** |
| The default branch, open on read; an unsupported trait refused at write unless asked for | **built** — #379, #597 |
| Storing data gedras, and reading them back within a caller's scope | **built** — form documents, #310 |
| Updating a stored gedra's entries | **built** — the patch, #337 |
| Client separation across deployments | intended — nothing loads a subset of clients yet; a deployment will name the clients it loads in its own configuration, independent of its environment name |
| Client-authored config, and the visibility check | **built** — config stored per client (#611), namespace ownership, `traitsFor`, and `$ref` bounded by construction (a client's schema holds only global and its own types) |
| Client spaces defined in config, scoped to themselves | **built** — #343 |
| Traits for stored config, declared separately from data traits | **built** — #316 |
| File refs: a client's named files, in the file store or on the node's own disk | **built** — see [`docs/design/config-file-refs.md`](../config-file-refs.md) |
| Config revisions, and an absent suffix meaning "active" | **built** — #612 |
| Stored configuration forgiven at load: a fault dropped at its finest grain, and kept on the client's `issues` list | **built** — #839–#841 |
| Strict at write: the trial reload, and the slot gate before it | **built** — #843, #1051, #1052 |
| The schema for schema, generated from the keyword tables and served at `GET /schema/metaSchema` | **built** — #1056 |
| A write carrying the slots this node does not read | **built** — #1153 |
| The publish impact report, judged against the client's stored rows | **built** — #935 |
| A patch and a publish across several of a client's bundles, judged together | **built** — #1352 |
| Protection tiers: a client runs its latest revision or only its published one, per environment | **built** — #617 |
| Sandboxes: a client's `<parent>:sandbox`, for trying a change against its own data | **built** — #927, #928; see [`docs/design/sandboxes.md`](../sandboxes.md) |
| Template extension: a client built on a copy of another's configuration in code | **built** — #945 |
| Promotion from database to code | intended |

Anything marked *intended* is a rule the built code is shaped to leave room for, not a promise about when it
arrives. Where the room matters, the code says so at the point somebody would otherwise take it away.
