/- Copy for the Clients page (issue #1337): for now, the "What is this?" explanations of its panels and the definition's
   groups (issue #1397), each in the namespace of what it explains, and the note a new workflow's maker reads (issue
   #1384). The page's other words are still in the webapp, and belong here as they are moved. Named by the shell's
   UI-config after the home file, since the page has no UI-config of its own. -/

/-where none: the Clients page's explanations, an administrator's page. -/
# @about
# +whatIsThis
Who the client is.

- **Client id** names the client everywhere it is stored, and never changes.
- **Name** is what the client's people see it called.
- **Description** is an internal note about who, what, or why, which only administrators see.


/-where none: the Clients page's explanations, an administrator's page. -/
# @behavior
# +whatIsThis
How the client behaves for its people.

- **Time zone** is the zone its dates and times are shown and entered in. Changing it moves no stored moment.
- **User labels** are words an administrator puts on this client's users, such as `reviewer` or `siteLead`. A
  label grants nothing by itself, but the client's rules rely on them. A workflow can be **seen** only by its
  administrators and the users given a label, so a workflow for site leads is shown to site leads alone. An approval
  step is taken by a user given the label it names, such as `reviewer`, so a review workflow has nobody to approve
  its forms until some user is given that label. A label can also decide who may take a step, who may read part of
  a form, or who may change something a workflow has locked.
- **Label notes** say, for each label, who should be given it. The Users page shows each note beside its label,
  where a user's labels are chosen.
- **Session hours** is how long a sign-in lasts before the person must sign in again.
- **Refresh interval seconds** is how often an open page that nobody is using reads what it shows again. The
  platform sets it, and a client's own administrator cannot change it.
- **Form states** says whether a change to the client's configuration brings its forms up to date as it is saved,
  or waits to be done by hand under **Form states**, below, or by the nightly recalculation.
- **Email addresses** says whether the client's members see other people's email addresses, as people who all know
  each other would, or only their names. Its editors and administrators always see addresses.


/-where none: the Clients page's explanations, an administrator's page. -/
# @platform
# +whatIsThis
What the platform sets about the client. A client's own administrator sees these, and cannot change them.

- **Audience** is whose the client is: the deployment's own work (`internal`), or a customer's (`customer`).
- **Usage type** is what the client is for: `production`, `dev`, `test`, `demo`, or a `template` other clients are
  built on.
- **Customer id** is the customer the client belongs to, when it belongs to one.
- **Extends** names a template client this one is built on. Its traits, workflows, and copy are this client's
  defaults, which this client's own configuration replaces or rewords.
- **Domain** is the address the client's people reach it at: a prefix of the deployment's domain, or a domain of its
  own.
- **Web resources** names the package of web resources the client presents.


/-where none: the Clients page's explanations, an administrator's page. -/
# @runs
# +whatIsThis
Where the client is defined, and where it runs.

- **Definition** reads **Code**, for a client defined in code, which changes with a release of the application, or
  **Configured**, for one made in the app and changed on this page. A code-defined client may have configuration of
  its own on top: "Code + 2 configured".
- **Enabled in** lists the environments that load the client, such as `local` and `production`.
- **Static config** means that in production the client takes no configuration made in the app, only what its code
  says. Elsewhere it is edited as any client is, and the changes are brought into its code.
- **Preload** means the client's caches are computed before a node reports that it is ready.
- **Plan** is what the client may hold, and how much of it is used.


/-where none: the Clients page's explanations, an administrator's page. -/
# @websites
# +whatIsThis
Websites of this client's own, apart from this application. Each is made for the client's members, or for people who
may become members, and is written in the client's own words. It is a **member site**: a visitor who signs in there is
signed in as a user of this client.

- **Address** is where the website is on this server. Some websites are served by another server, and have no address
  here.
- **Who signs in** is one of three. On some, anyone may register, and becomes a member of this client. On others, only
  the people who already have a user here may sign in, so an administrator makes their users first, on the Users page. On
  the rest nobody signs in, since the pages only show things.
- **Who sees it** says who is shown its pages. Most websites are for this client's people, so somebody signed in to
  another client is shown a page saying so, with a way to sign out. An administrator who looks after several clients sees
  that page too, until they switch to a user in this one.

A website is written in code, and whoever runs the deployment chooses which of them it runs.


/-where none: the Clients page's explanations, an administrator's page. -/
# @formsData
# +whatIsThis
What the client's forms hold, how its forms listing shows them, and the steps people take to fill them in. Where
this page cannot change them, as for a client changed in its sandbox, each section lists what the client has and says
where it is changed.

- **Traits** are kinds of information, such as an expense report or a site visit, each with its own fields. A form
  holds the traits its workflows collect. A workflow can collect only the traits the client has: the platform's
  global traits it chooses to include, and the traits it defines for itself.
- **Listing columns** are columns the forms listing adds for this client's forms, each showing a field of a trait.
  Suppose a conference-session trait records which **track** a session belongs to. With a column for it, the listing
  shows each form's track at a glance, without opening the form, and the forms can be searched and sorted by track.
  **Workflows in the forms list** chooses how the listing shows where each form stands in its workflows.
- **Workflows** are what people do with a form: create it, fill it in, approve it. Most are made from one of the
  deployment's templates, which **Made from** names. The template fixes the steps and their rules, and the client
  names each step and chooses the traits it collects. A workflow written whole, in one of the client's bundles or in
  its code, has no template, and is changed where it is written.
- **Who and when.** **Seen by** says who sees a workflow: everyone, or the client's administrators and the users
  given one of the **user labels** above. Its **time windows** say when it is available at all, and when new forms
  may join it. **On/off** turns a workflow off without removing it.
- **Form states** brings the client's forms up to date with a change to its configuration, such as a workflow added.


/-where none: the Clients page's explanations, an administrator's page. -/
# @traitPreview
# +whatIsThis
The form as people will see this trait in it, drawn from the trait as you have it here, changes and all. Try it:
type a value, pick a choice, and see what each field asks for.

Nothing you enter in the preview is saved or sent anywhere, and no form changes. Only **Save** below keeps your
changes to the trait.


/-where none: the Clients page's explanations, an administrator's page. -/
# @listingColumns
# +whatIsThis
The columns of the client's **forms listing**, beside each form's name and dates. Each column shows one trait's
value, and the listing's search offers a filter for it.

- **The field** a column shows decides how it is searched and sorted. A number or a date gives a range. A field
  with choices offers them and shows their labels. A yes-or-no field gives a Yes or No filter. Any other field is
  text, and **Search by part of the text** adds a filter that matches part of it.
- **More options** take a **value** written by hand, such as two fields joined, which is searched as text unless
  **Reads as** says it is a number, a date, or another kind. A **presentation** changes only how a cell reads, adding
  a unit or a currency, for example, while the column still searches and sorts by its value. **Width** makes a
  column narrower or wider than most.
- **Until it has its own**, a client shows the deployment's default columns. Adding or changing a column makes
  those defaults the client's own, so they stay. Removing its last column brings the defaults back.

**Workflows in the forms list** chooses how the listing shows where each form stands in its workflows: a **Your
turn** column of the steps waiting on the person looking, then a **Workflows** column of the rest, or one
**Workflows** column of them all.

A column changes nothing a form holds. It is stored with the client's definition, and takes effect as the
definition's changes do.


/-where none: the Clients page's explanations, an administrator's page. -/
# @formStates
# +whatIsThis
Each form stores its **state**: which workflows it can take part in, and where it stands in each. The state is
worked out from the form's data and the client's configuration, and it is stored again whenever someone saves the
form. A change to the configuration, such as a workflow added or its entry rules changed, changes what each form
should be offered. This section says which of these is true for this client:

- **Brought up to date as it is saved.** Saving a change, or publishing it for a client with a sandbox, recalculates
  the client's forms, while it holds no more than the deployment's limit.
- **Left for later.** A client whose definition asks for this to be done by hand, or one holding more forms than the
  limit, keeps each form's old state until the nightly recalculation catches up, or until **Recalculate form
  states** does it now.

Recalculating changes no data anybody entered, and keeps every workflow a form has entered and every approval it
has. It runs while you wait, so it is offered only for a client holding no more forms than the limit the page
gives; a larger client is brought up to date by the nightly run.


/-where none: the Clients page's explanations, an administrator's page. -/
# @copy
# +whatIsThis
**Copy** is the words the application shows this client's people: headings, help, buttons, and mails. The client can
reword any of it.

- A **file** holds the copy for one part of the application. For example, `home` holds the words of the app bar and
  the home page, and `clients` holds this page's explanations, this one included.
- Within a file, copy is grouped into **namespaces**, and each piece has a **key**, such as `forms.whatIsThis`.
- Choose a file to see every key with what it says, or search every file by a key's words, its name, or where it
  shows. **Only changed** lists the keys this client has reworded. **Edit** a key to reword it for this client, and
  **Preview** shows it as it will read. **Reset** brings back the words the application shipped with, or, for a client
  defined in code that sets the key, the words its code gives.
- Edits wait on the page until **Save copy**, in the bar at the foot of the window, saves them together. **Discard**
  drops them.

Copy is configuration: for a client with a sandbox, a change is made in the sandbox, as a draft until it is
published.


/-where none: the Clients page's explanations, an administrator's page. -/
# @images
# +whatIsThis
The images this client's people see.

- **Web assets** are the tab icon and the brand mark the app bar shows, in place of the deployment's. A change is
  live at once for everyone in the client, with no draft.
- **Files** are named images that this client's copy can show. They are configuration, as copy is: for a client
  with a sandbox, a change is a draft until it is published.


/-where none: the Clients page's explanations, an administrator's page. -/
# @menu
# +whatIsThis
The **menu** is the list under the app bar's ☰ button. The client can rename an item, hide it, or show it to a
different audience, such as everyone signed in or administrators only.

Hiding or showing an item changes what is offered, not who may reach the page behind it: a page refuses anybody
not allowed to use it, whatever the menu says. **Reset** puts an item back as shipped.

Most of the shipped menu is for the deployment's own operators, test instances, and debugging, which this client's
people are never offered. The list shows only the items they may be, unless asked for every one.

[Menu and home cards](/docs/reference/menu-and-home-cards.md) says more, with every item the application ships and
how to change Home's cards.


/-where none: the Clients page's explanations, an administrator's page. -/
# @sandbox
/- The last paragraph names controls of the app bar (Open sandbox, the sandbox's chip and its Back to, the switcher
   under the user's name), which live elsewhere: keep it in step with the bar when they change (issue #1397). -/
# +whatIsThis
![A change is saved as a draft the sandbox runs, and is published to the client's people](img:kdr:sandbox)

A sandbox is where this client's changes are tried before its people see them.

- **Without one,** a saved change to the client's configuration is live for its people at once.
- **With one,** the client's people run only **published** configuration. Every change is made in the sandbox, as a
  draft until it is published, and this page shows the configuration without changing it.

The sandbox runs the drafts, with users and data of its own, so a change can be seen as the client's people will
see it before it reaches them. Open the sandbox to make and try a change, and publish from the sandbox's page.

**Getting there.** As an administrator of this client, choose **Open sandbox** in the bar at the top of the page.
You become a second version of yourself: a user of the sandbox, also an administrator. The bar then shows a chip
with the sandbox's name in place of Open sandbox. Choose it, and **Back to** the client returns you to your usual
self. Both versions of you are also listed in the menu under your name in the bar, and choosing one switches to it.

[Using a sandbox](/docs/design/sandboxes.md#using-a-sandbox) says more: trying a change, publishing it, and what
is never drafted.


/-where none: the Clients page's explanations, an administrator's page. -/
# @storedConfig
# +whatIsThis
A client's configuration made in the app is kept in named **bundles**, one row each: its definition, its copy, a
trait or a workflow of its own. Every saved change makes a new **revision** of its bundle.

- **Live or draft.** A client without a sandbox runs each bundle's latest revision, so a change is live once it is
  saved. A client with a sandbox runs only what was published, so its latest revision may be a draft: "v3 draft; v2
  live".
- **Publishing** makes the latest revisions live. Select the bundles and publish them together, so that changes which
  only work as a set, such as a workflow moved from one bundle to another, go live at once. A client with a sandbox
  publishes from the sandbox's page, where its drafts can be seen first.
- **Check impact** says first what publishing would do to the forms the client already holds. A publish that would
  change them asks before it goes ahead.
- **Contents** says how many slots and entries each bundle holds, and what its published revision holds when that
  differs. A bundle that holds nothing, in its latest revision and its published one, can be **deleted**. To delete
  one that holds entries, remove them from it on the bundles page, save, and publish the emptied bundle.

Configuration written in code is not listed as bundles of its own. A client changes it on the bundles page, which
stores the change in a bundle named like the code's, whose **Contents** here begin **Changes to its code**.


/-where none: the Clients page's explanations, an administrator's page. -/
# @files
/- The Files explanation shows its own image, a component's (`img:kdr:fileRefs`), and walks a client through replacing
   it with one of its own files: the concept, practiced on the text that explains it. Keep the steps' words in step
   with the page's controls (Add a file, Id, Upload..., Copy, Edit, Insert an image..., Save copy, Reset), and keep
   the first line the image, which step 3 points at. -/
# +whatIsThis
![Copy names an image by where it comes from](img:kdr:fileRefs)

**Files** are named images that this client's copy can show. Copy names an image by where it comes from, never by
its contents:

- `img:` names an image **shipped with the application**, the same for every client, such as the diagram above.
- `ref:` names one of **this client's files**, by the id it is listed under here. Replace a file under the same id,
  and every piece of copy showing it changes with no edit to the copy.

Files are configuration, like copy: for a client with a sandbox, a new or replaced file is a draft until it is
published. **Web assets**, above, are different: a change to one is live at once, with no draft.

To try it, make this explanation show an image of your own:

1. Under **Add a file** below, give an **Id** such as `ourDiagram`, and **Upload…** an image.
2. In **Copy**, further up this page, choose the file `clients`, and find the key `files.whatIsThis`: this
   explanation.
3. **Edit** it. Its first line shows the diagram above, as `![…](img:kdr:fileRefs)`. Replace that line with
   `![Our diagram](ref:ourDiagram)`. Or delete it, leave the cursor where it was, and choose your file under
   **Insert an image…**, which writes the line for you.
4. **Save copy**, in the bar at the foot of the window. This explanation now shows your image to this client's
   people. **Reset** on the key puts the shipped explanation back.

For a client with a sandbox, do this on the sandbox's page, where its configuration is changed, and publish it for
the client's people to see it.

Upload the image first: copy naming a file the client does not have is refused when it is saved.

[Using named images](/docs/design/config-file-refs.md#using-named-images) says more: the kinds and sizes of image a file
may be, and replacing or removing one.


/-where none: the Clients page's explanations, an administrator's page. -/
# @workflows
/- Shown under "Seen by" when a workflow is made from a template (issue #1384). Empty as shipped: the form already says
   who sees the new workflow, and a deployment that teaches -- the `reference` flavor -- adds how to open one up. -/
# +newWorkflowNote


/-where none: the Clients page's explanations, an administrator's page. -/
# @bundlePublishing
# +whatIsThis
A client keeps its configuration in **bundles**, and each change to a bundle makes a new revision of it. For a client
with a sandbox, a change is a **draft**: the sandbox runs it at once, so it can be tried there, and the client's own
people get it only when it is **published**. A client without a sandbox runs every change as soon as it is saved.

- Publish bundles that were changed together at the same time. A workflow in one bundle may need a trait in another,
  and publishing one without the other is refused.
- **Check impact** says what publishing would do to the forms the client already has, such as a form that is in a
  workflow the change removes. A publish that would affect forms asks you to confirm it first.
- On the client's own page, publishing is offered from its sandbox, after the changes have been tried there.
- A bundle that holds nothing, in its latest revision and its published one, can be **deleted** here. To delete one
  that holds entries, remove them below, save, and publish the emptied bundle; then **Delete** is offered.


/-where none: the Clients page's explanations, an administrator's page. -/
# @bundleList
# +whatIsThis
Every bundle the client stores, with what each holds, except those holding its changes to a bundle of its code,
which are shown with that bundle under **From code**, below. A bundle is made of **slots**, one for each kind of thing it
can declare, such as **Traits** or **Workflows**. Each slot holds **entries**, one for each thing declared, named by
its key: a trait by its id, a workflow by its id. What each slot's entries hold, and what an edit of one must send,
is in [the client configuration reference](/docs/reference/client-configuration.md).

- Open a bundle to see its slots, a slot to see its entries, and an entry to see its JSON, exactly as stored.
- When a bundle has a draft over a published revision, each entry is marked **added**, **changed**, **unchanged**,
  or **removed** compared with the published revision. A changed entry shows the draft and the published JSON side by
  side.
- The bundle holding the client's definition is listed first, and the rest by name.

Where the client's configuration is edited here -- a client without a sandbox, or a sandbox's page -- an entry's JSON
can be edited in place, and entries, slots, and bundles added, or entries removed. Each edit is checked as it is typed:
its JSON, its slot's schema, and its key. The edits are kept on the page until **Save** sends them all together. A save
is tried first, and an effect on the client's forms is shown to confirm before it is made. **Show the call** shows the
request a save sends, to make it yourself. A client with a sandbox is edited from its sandbox.

Tick **Portable**, beside an entry's heading, to see and edit the JSON ready to copy into another client: the
client's own name is written `@self`, which is filled in for whichever client it is written to. **Copy**, beside
each JSON heading, copies that JSON as shown; **Copy as portable JSON** on a bundle copies all of it. JSON pasted
from another client, naming that client's own name, is offered as this client's: take it, and its names are written
`@self` too.


/-where none: the Clients page's explanations, an administrator's page. -/
# @bundleCode
# +whatIsThis
What the client runs from code, which no bundle of its own declares.

- **From the client's code:** bundles a component declares for a client defined in code, such as the sample's Acme.
- **From a template's code:** for a client built on a template, such as one started from a starter kit, each of the
  template's bundles, under the name `from_<template>_<bundle>`.

Each entry is shown as the code declares it. **Edit** changes it for this client: the change is stored in a bundle of
the same name, marked to stand over the code's entry, and its line says **changed here**, with the code's version
beside it.

- **A workflow or a type** keeps only what you change, so a later change to the code still reaches the rest. **Detach
  from code** stores it whole instead, so that it stops following the code, and **Follow the code** goes back to
  keeping only the change.
- **Anything else**, such as a trait or a report, replaces the code's entry whole. The columns of the forms list are
  changed as one set, with **Edit the columns**, since a client that declares any column declares all of them.
- **Revert to code** removes the change, and the code's entry comes back. An entry of the code's is never removed: a
  workflow the client does not want is turned off on its page instead.

An entry of the client's own stands over the code's only when it is marked to. A marked entry kept in another of its
bundles does too, and its line says **replaces** the code's, naming the code's bundle. One with the same key and no
mark is flagged **without the mark**, and a save is refused until it is marked. A creation or core details workflow
stands over the code's of the same kind, whatever its id.
