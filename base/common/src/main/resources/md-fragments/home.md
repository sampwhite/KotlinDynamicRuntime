/- Copy for the home/shell widget-group: the landing page and the surrounding nav chrome.
   Fetched via /st/<appId>/md/home:<buildId>. Values are Markdown; the frontend renders them with the
   kernel's renderMarkdown(). The links themselves are data (state.links of the home UI-config), not copy --
   only their surrounding wording lives here.

   Every key has a copy note, its own or its namespace's (issue #1799): a comment opening with the word "where",
   saying where a person sees a key a client is likely to reword, so the assistant and the copy editor can find it by
   its place, or `none` and why not. A new key needs one, or `copyNotesTest` fails; docs/reference/copy.md says how to
   write one. A key with a place is also reworded by the grants demo (docs/grants-demo/), whose test says so. -/

# @home
/- The wordmark shown beside the brand mark in the home page's hero. Absent = no hero. -/
/-where App bar: the wordmark beside the brand mark, on every page. -/
# +brand KDR
/-where Home: the page's title. -/
# +title Welcome
/- Under the title (issues #1576, #1794, #1795): links that lead the page's row of jump links, before the links to its
   parts that have a jumpLabel, which are added only where a part is drawn. Empty as shipped: the parts name themselves.
   Drawn as written, so a link here to a part of the page (`#page.demos`) is there for every caller, drawn or not. -/
/-where none: links leading the home page's row of jump links, empty as shipped. -/
# +jumpLinks

/-where Home: the paragraphs under the title. -/
# +intro
This is the **KotlinDynamicRuntime** runtime shell. Everything you see is assembled from data the backend
serves: the layout below comes from a UI-config endpoint, and this copy comes from a Markdown fragment file.

To find your way around, [start here](/docs/start-here.md): it is first under **Documents**, in the menu's Reference
section, and says what to read for what you want to do.


/- The home page's document (issue #1794): Markdown with widget fences, drawn in order by the page renderer, which knows
   nothing of Home. Each widget decides from its own data whether it draws anything; a fence's copy is a key of this
   file. A client or a deployment rewords the title and the intro by their own keys above, and rearranges the page by
   overlaying this one, which is also where a component or a flavor places a word of its own (issue #1795). The
   page widgets reference (docs/reference/page-widgets.md) describes every kind, and shows this document as its worked
   example. -/
/-where none: the order of the home page's parts; a client rewords the title and the intro. -/
# @page
# +home
```kdr-ui
{"id": "testAccess", "widget": "testAccess",
 "$comment": "Drawn only for a session with test access: env-authed, on a test instance."}
```
```kdr-ui
{"id": "hero", "widget": "hero",
 "$comment": "Drawn while home.brand is not blank."}
```
```kdr-ui
{"id": "title", "widget": "pageTitle", "copy": "home.title"}
```
```kdr-ui
{"id": "jumpLinks", "widget": "jumpLinks", "copy": "home.jumpLinks",
 "$comment": "Links to what is drawn below with a jump label, and a call-to-action card's button; drawn only when it has one."}
```
```kdr-ui
{"id": "firstCards", "widget": "cardsBlock", "block": "homeCards", "ids": ["checklist"],
 "$comment": "The new client's checklist, above the introduction: for an administrator of a self-serve client while a step is left."}
```
```kdr-ui
{"id": "assistantIntro", "copy": "publicHome.assistantIntro", "cfactExpression": "kdr:anonymous",
 "$comment": "That an AI can set the reader's client up, for a visitor not signed in; empty where no assistant is offered."}
```
```kdr-ui
{"id": "visitorIntro", "copy": "publicHome.visitorIntro", "cfactExpression": "kdr:anonymous",
 "$comment": "The introduction for a visitor not signed in: the one below, unless the deployment says more to them."}
```
```kdr-ui
{"id": "intro", "copy": "home.intro", "cfactExpression": "~kdr:anonymous"}
```
```kdr-ui
{"id": "cards", "widget": "cardsBlock", "block": "homeCards", "except": ["checklist"],
 "$comment": "Every other card the caller is sent, each by its own condition; a live card only while its read finds something."}
```
```kdr-ui
{"id": "walkThrough", "copy": "publicHome.walkThrough", "cfactExpression": "kdr:publicMember",
 "$comment": "The walk-through's note, for a visitor signed in to the public client."}
```
```kdr-ui
{"id": "ownClient", "widget": "createOwnClient", "jumpLabel": "Your own client",
 "$comment": "Drawn only for a visitor signed in to the public client: making a client of their own, then opening it."}
```
```kdr-ui
{"id": "demos", "widget": "joinableDemos", "copy": "publicHome.demos", "jumpLabel": "Try a demo",
 "$comment": "Drawn only for a visitor signed in to the public client, on a deployment that offers joining a demo."}
```
```kdr-ui
{"id": "docs", "widget": "docLinks",
 "$comment": "Drawn only where the deployment lists its documents inline on Home (homeInlineLinks, off by default)."}
```


/- What the site says of itself where it is linked from elsewhere (issue #1688): the browser tab's title, and the title
   and description a link preview (LinkedIn, Slack, a messenger) shows. The production shell reads them as it serves
   the page, for the caller's client, as plain words: Markdown is reduced to its text. -/
# @site
/-where Browser tab: the title on every page's tab, for the client's signed-in people. -/
# +title KotlinDynamicRuntime
/-where none: what a link preview shows, which reads the deployment's words, since whoever fetches a preview is not
   signed in. -/
# +description Applications built around forms, set up as configuration and changed while they run.


/- What a public test deployment's band says on every page (issue #1697), drawn only on such a deployment
   (`KDR_PUBLIC_TEST_DEPLOYMENT`). Plain words: Markdown is reduced to its text. Empty says the words below. -/
/-where none: a public test deployment's own warning. -/
# @testDeployment
# +band For testing and development only — data here may be reset at any time.


/-where none: the public home page, which only people signed in to the deployment's public client see. -/
# @publicHome
/- The public home page (issue #1324): for a person signed in to `public`, under the intro, what they can do next --
   make a client of their own, or try a demo. Their other users are in the account menu (issue #1672). -/
/- Above the introduction, for a visitor who has not signed in (issue #2151): that an AI sets up what they describe.
   Empty as shipped; the assistant's module fills it, only where a client a visitor makes is offered the assistant, so a
   site without one never promises it. -/
/-where none: seen before signing in, so in the deployment's words. -/
# +assistantIntro
/- The introduction for a visitor who has not signed in, in place of `home.intro` (issue #2154). As shipped it is the same
   words. A deployment that introduces itself at length does it here, as the `reference` flavor does, and says a line in
   `home.intro`, since somebody signed in has read it. -/
/-where none: seen before signing in, so in the deployment's words. -/
# +visitorIntro ${@t("home.intro")}
/- Above the sections (issue #1429). Empty as shipped; the `reference` flavor links its walk-through here. -/
# +walkThrough
/- Above the demo cards (issue #1794): the demos' heading, introduction, and note, each its own key below, so whoever
   rewords one leaves the others alone. -/
# +demos
## ${@t("publicHome.demosTitle")}

${@t("publicHome.demosIntro")}

${@t("publicHome.demosNote")}
# +demosTitle Try a demo
# +demosIntro
Join a demo client with a user of your own email. Each one is shared with everyone who joins it.
/- Under the demos' introduction, above their cards (issue #1692). Empty as shipped: room for a component's word on a
   demo it offers -- the sample's on Acme, say -- without its competing with whoever rewords the introduction. -/
# +demosNote
/- Under the create card's starter workflows (issue #1384). Empty as shipped; the `reference` flavor says how a workflow
   made later is opened to people. -/
# +createClientNote

/-where none: seen before signing in, so in the deployment's words. -/
# @registerCard
/- The Register card's body (issue #1652): a home card for a visitor who has not signed in, wherever anyone may sign in
   (`HCARD.register`). Its title, button, and Log in link are the card's own; this is its text, here so a deployment or
   a flavor rewords it as it does the intro. Empty draws the card with no text. -/
# +text
Register a user of your own with your email address. Most of this site, the walk-through in its documents included,
starts from being signed in. If you have registered before, log in instead.

/-where none: seen before signing in, so in the deployment's words. -/
# @guestCard
/- The guest card's body (issue #1995): a home card for a visitor who has not signed in, where the deployment offers
   guest accounts (`HCARD.guest`, issue #1993). Its title and button are the card's own; this is its text. Empty draws
   the card with no text. -/
# +text
We ask for nothing: no email, no name. You are given a guest ID, which is how you come back. The account ends some days
after it is made. For an account only you can use, register instead.

# @forms
/- What a forms-listing row with no workflows shows in the workflow column (issue #791). A client overlays it:
   "Coming Soon...", a link to the workflow pages, "No workflows available." -/
/-where Forms: the workflow column of a form that is in no workflow. -/
# +noWorkflows —
/- The forms listing's one-click filter onto the forms waiting on you, which Home's card lists. Plain text: the count is
   added after it, "Waiting on you (3)". -/
/-where Forms: the filter above the list onto the forms waiting on you. -/
# +waitingToggle Waiting on you
/- What the filter counts, as its tooltip (issue #2153): a workflow a person may start shows a Start button on its row,
   and is counted only where the workflow highlights its Start. Plain text. -/
/-where none: the tooltip of the filter onto the forms waiting on you; what it says holds for every client. -/
# +waitingHint Forms with a step that is yours to take now. A workflow you can start, but do not have to, is not counted.
/- The forms listing's "What is this?" (issue #1337): what a form is, and the workflows it may be in. -/
/-where Forms: what "What is this?" beside the heading explains. -/
# +whatIsThis
A **form** is one document: what was entered for one request, report or case, kept together. Its parts are
**traits**, such as a name, a site visit, or an expense report. The leading columns show values the client picks
out of them, and **Contains** lists the traits each form holds.

A **workflow** is a process a form goes through, such as a review or a follow-up. It is made of **tasks**, each a
step that somebody does: filling in part of the form, or approving it. One form can be in several workflows at once,
since each one works on the parts of the form it needs. Where the listing shows workflows, a column of the steps
waiting on you comes first, and **Workflows** shows where the form stands in the rest; a client may show them all in
one **Workflows** column. A workflow you can start, but do not have to, is not waiting on you, and has **Start** beside
its name.

/- What the client calls a form (issue #1940): the word, its plural, and with its article. The app's sentences about
   forms use them -- the keys after them, a count ("1 form", "12 forms"), a confirmation, an error -- so a client whose
   forms are claims sets these three and the app says "claim" throughout. The sentences that are keys follow them, so
   their notes say none: each is a template over `${form}`, `${forms}`, and `${aForm}`, reworded only by a client that
   wants other words entirely. -/
/-where Forms: the word for a form in the forms list's buttons, its count, and what it says when it is empty, and on a
   workflow's page and the Files page. -/
# +form form
/-where Forms: the word for forms, in the forms list's count and what it says when it is empty, and on the Files
   page. -/
# +forms forms
/-where Forms: the word for a form with its article, in what a workflow's page and the Files page say of one. -/
# +aForm a form
/-where none: follows the client's word for a form; the forms list's button that makes one. -/
# +newForm New ${form}
/-where none: follows the client's word for a form; a workflow's page's title, editing, while it loads. -/
# +editForm Edit ${form}
/-where none: follows the client's word for a form; the heading over a form opened from the list. -/
# +viewForm View ${form}
/-where none: follows the client's word for a form; the button that deletes a form opened from the list. -/
# +deleteForm Delete ${form}
/- The same words as `newForm`, so the button has one name and the page it opens has it too (issue #2153). A client may
   still give an empty list's its own. -/
/-where none: follows the client's word for a form; the button an empty forms list offers. -/
# +createFirst New ${form}
/-where none: follows the client's word for a form; the list of a person's own forms, while it has none. -/
# +noneYet You haven't created any ${forms} yet.
/-where none: follows the client's word for a form; the list, for an account that may list no forms at all. -/
# +noneToList This account has no ${forms} to list.
/-where none: follows the client's word for a form; the list, when a search leaves nothing in it. -/
# +noneMatch No ${forms} match your search.
/-where none: a workflow's own forms list, an administrator's page; `${state}` is the state it lists. -/
# +noneInState No ${forms} are ${state} here.

/- The Files page's words (issue #1940). Its heading is its menu item's, as the forms list's is; this is the line under
   it, for a person who sees only their own files (`introOwn`) and one who sees every file of their client
   (`introClient`). -/
/-where none: follows the client's word for a form; the Files page's line under its heading. -/
# @files
# +introOwn
The files you uploaded for ${forms}, and the ${forms} that use each. A file no ${form} uses can be removed here, and is
removed by itself after a while; one ${aForm} uses is taken out of the ${form} first.


# +introClient
Every file uploaded for your client's ${forms}, and the ${forms} that use each. A file no ${form} uses can be removed
here, and is removed by itself after a while; one ${aForm} uses is taken out of the ${form} first.


/-where none: the workflow column's finer words (tips, and states a form seldom shows); its links, headings, waiting
   lines, and counts are located one by one. -/
# @workflowCell
/- The words of the forms listing's workflow cell (issue #1598). A link to a workflow that is your turn says its verb:
   the call to action's keyword's (`ctaReview.verb`), else what its step asks in words, else `continue`. One you could
   start says `start`. One waiting on someone else is muted and says why: the call to action's filter label when the
   filter keeps you out, else one of the `waiting...` lines; a workflow frozen outside its relevancy window says when
   it `opens` or `closed`, `${at}` being the moment as the table writes one ("in 3d", "2026-10-30"). A cell of more
   than four links draws three -- every link of your turn always -- and folds the rest behind `more`; a popover of
   links heads each kind with its `...Group` line, and a narrow screen folds the cell to its `...Count` lines. In the
   split layout (issue #1599) your turn has a column of its own, headed by the one keyword in use (its
   `columnHeader`) or by `yourTurnGroup`, and the Workflows cell beside it draws two links of the rest once there are
   more than three. A keyword's filter offers `keywordMine` and `keywordAny`. -/
/-where Forms: the link in the workflow column that starts a workflow on a form, and the button that starts it on the
   workflow's page. -/
# +start Start
/-where Forms: the link in the workflow column to a workflow that is your turn, when its step names nothing more
   specific. -/
# +continue Continue
/-where Forms: a workflow in the workflow column that waits on someone else, when nothing says why. -/
# +waiting Waiting
/-where Forms: a workflow in the workflow column waiting on the form's owner, who is not you. -/
# +waitingOnOwner Waiting on the owner
/-where Forms: a workflow in the workflow column waiting on the people its step names, who do not include you. -/
# +waitingOnOthers Waiting on someone else
/-where Forms: a workflow in the workflow column whose step is assigned to someone else, named by `${name}`. -/
# +waitingOnPerson Waiting on ${name}
/-where Forms: under a workflow in the workflow column that is your turn, when its step is assigned to you. -/
# +assignedToYou Assigned to you
/-where Forms: under a workflow in the workflow column that is your turn, when its step waits on you as one of the
   people who may take it, and nobody has. -/
# +unassigned Not taken yet
/-where Forms: a workflow in the workflow column waiting on an approval you may not give, unless the approval's own
   `waiting` says whom it waits on. -/
# +waitingForApproval Waiting for approval
# +opens Opens ${at}
# +closed Closed ${at}
# +closedUndated Closed
/-where Forms: the heading over the workflows that are your turn, in a cell's list and as the column of them in the
   split layout. -/
# +yourTurnGroup Your turn
/-where Forms: the heading over the workflows you could start, in a cell's list. -/
# +availableGroup Available
/-where Forms: the heading over the workflows waiting on someone else, in a cell's list. -/
# +waitingGroup Waiting
/-where Forms: the heading over the finished workflows, in a cell's list. -/
# +finishedGroup Finished
# +notAvailableGroup Not available
/-where Forms: how many workflows are your turn, where a narrow screen folds the workflow column to counts. -/
# +yourTurnCount ${n} your turn
/-where Forms: how many workflows you could start, where a narrow screen folds the workflow column to counts. -/
# +availableCount ${n} available
/-where Forms: how many workflows wait on someone else, where a narrow screen folds the workflow column to counts. -/
# +waitingCount ${n} waiting
/-where Forms: how many workflows are finished, where a narrow screen folds the workflow column to counts. -/
# +finishedCount ${n} finished
# +notAvailableCount ${n} not available
# +more +${n} more
# +moreTitle More workflows
# +allTitle All workflows
# +notAvailableTip Not available: see why
# +whyNotAvailable Why ${label} is not available
# +noReasons This form does not meet the workflow's conditions.
# +keywordMine Yours
# +keywordAny Anyone's
/- A workflow's page, for a form not in the workflow yet that may start it (issue #1691): the line under its title, and
   the button that starts it says `start`, as the forms list's link does. -/
/-where Workflow: the line under the title, for a form that has not started the workflow. -/
# +notStarted This form has not started this workflow. Start it to work on it.
/- A workflow's page, under a step that asks nothing more of anyone (issue #1694): its required parts are there and
   valid, and saved. It says nothing of being finished, since the step can still be changed; the step list's check
   says the same on hover. `nextStep` is the link to the step after it, `${label}` being that step's name. -/
# +stepSatisfied Nothing more is needed on this step.
# +nextStep Next: ${label} →

/-where none: the line under a field saying its bounds, which a form's layout replaces field by field with a hint. -/
# @fieldBounds
/- The line under a form's field saying the bounds its schema declares (issue #1693), unless the form's layout gives the
   field a `hint` of its own. `${min}` and `${max}` are the bounds as numbers, so a line may compare them, as in
   `${max == 1 ? 'entry' : 'entries'}`, or say "Exactly 6" when they are equal. `text...` is a text field's length,
   `number...` a number's value, `choice...` how many of a list of choices, and `list...` how many entries of any other
   list. A number's bound may leave out the bound itself: `numberMoreThan` and `numberLessThan` say one end so, and `numberBetweenExclusive` both ends when either does
   (`${minExclusive}` and `${maxExclusive}` say which). -/
# +textBetween ${min == max ? 'Exactly' : 'From ' ~ min ~ ' to'} ${max} ${max == 1 ? 'character' : 'characters'}
# +textAtLeast At least ${min} ${min == 1 ? 'character' : 'characters'}
# +textAtMost Up to ${max} ${max == 1 ? 'character' : 'characters'}
# +numberBetween From ${min} to ${max}
# +numberAtLeast At least ${min}
# +numberAtMost Up to ${max}
# +numberMoreThan More than ${min}
# +numberLessThan Less than ${max}
# +numberBetweenExclusive ${minExclusive ? 'More than' : 'From'} ${min} ${minExclusive ? 'and' : 'to'} ${maxExclusive ? 'less than' : 'up to'} ${max}
# +choiceBetween Choose ${min == max ? '' : min ~ ' to '}${max}
# +choiceAtLeast Choose at least ${min}
# +choiceAtMost Choose up to ${max}
# +listBetween ${min == max ? 'Exactly' : 'From ' ~ min ~ ' to'} ${max} ${max == 1 ? 'entry' : 'entries'}
# +listAtLeast At least ${min} ${min == 1 ? 'entry' : 'entries'}
# +listAtMost Up to ${max} ${max == 1 ? 'entry' : 'entries'}

# @formEntries
/- What a form heads each entry of a list with (issue #1714), unless the form's layout gives the field an `entryLabel` of
   its own: "Co-speaker ${n}". `${n}` is the entry's number, counting from 1. -/
/-where Form: the heading over each entry of a list the form shows entry by entry, unless the form's layout gives the field its own. -/
# +label Entry ${n}

# @ftype
/- What a form says under its type when the type cannot be changed later (issue #1904): a form type that may not be
   left, as its configuration says. `${type}` is the type's label. -/
/-where Form: under the form's type, while a type that can't be changed once the form is saved is chosen. -/
# +settles Once the form is saved, its type stays ${type} and can't be changed.
/-where Form: under the form's type, once it is settled. -/
# +settled This form's type was settled when it was saved, and can't be changed.

# @ctaReview
/- The `review` search keyword's words (issue #1596): what a call to action asking for a review is called wherever it is
   shown. A client's overlay rewords them as it rewords other copy. `statusText` is the Status column's chip for a form
   waiting on a review. -/
/-where Forms: the link in the workflow column to a review that is your turn. -/
# +verb Review
/-where Forms: the filter onto the forms needing a review, and a review waiting on someone else. -/
# +filterLabel Needs review
/-where Forms: the heading of the column of reviews that are your turn, in the split layout. -/
# +columnHeader To review
/-where Reports: a review waiting on a form, as a report's table shows it. -/
# +reportLabel Needs review
/-where Forms: the Status column's chip on a form waiting on a review. -/
# +statusText Needs Review


/-where none: the explanation on a workflow's own forms listing, an administrator's page. -/
# @workflowForms
/- A workflow's own forms listing (issue #1337), opened from the Workflows page. -/
# +whatIsThis
A **workflow** is a process a form goes through, made of **tasks**: each a step that somebody does, such as filling
in part of the form or approving it. This page lists the forms by where they stand in this one workflow:

- **Eligible:** the form could start the workflow, and has not.
- **Engaged:** the workflow has started on the form, and work is under way.
- **Finished:** the workflow is done with the form.

A form can be in several workflows at once, so the same form may be listed under another workflow too.


/-where none: the sandbox chip's explanation, for the administrators who try changes there. -/
# @sandbox
/- The sandbox chip's "What is this?" (issue #1337), beneath what the chip says of the sandbox the session is in. -/
# +whatIsThis
![A change is saved as a draft the sandbox runs, and is published to the client's people](img:kdr:sandbox)

A sandbox is where a client's changes are tried before its people see them. It runs the client's **latest**
configuration, drafts included, while the client's own people go on using what was last **published**.

- **Users and data of its own.** Forms made here stay here, and the client's own forms are not shown here.
- **Changes are drafts.** A change to the client's configuration made here (its copy, menu, traits, workflows or
  files) shows here at once. It reaches the client's people only when it is published, from the stored
  configuration on the sandbox's client page.
- **You act with your own access.** Your user here has the access of the user you opened the sandbox from, and loses
  it when that user does.


/- A guest's chip in the bar, and the question before a guest logs out from the bar (issue #2041). `chip` is the chip's
   word; in the account's last days it says when it ends instead: `endsToday`, `endsTomorrow`, or `endsInDays` with
   `${days}`. `logout` names the guest ID, `${guestId}`, since it is the only way back. -/
/-where none: seen only by a guest, who belongs to no client but the deployment's `public` one, so in the deployment's
   words. -/
# @guest
# +chip Guest
# +endsToday Guest · ends today
# +endsTomorrow Guest · ends tomorrow
# +endsInDays Guest · ends in ${days} days
# +logout You'll need your guest ID, ${guestId}, to come back: it is the only way in. Log out?


/-where none: the Documents page, which lists the deployment's documents. -/
# @nav
# +title Documents
# +homeLabel Home
# +emptyNote No documents are available in this deployment.

/- The words of every "What is this?" link in the app, and of closing what one opened (issue #1330): the app's words,
   so the shell's copy rather than each page's. A page's own file holds only the explanation itself. -/
/-where none: the words of every "What is this?" link, the app's own. -/
# @whatIsThis
# +link What is this?
# +hide Hide
