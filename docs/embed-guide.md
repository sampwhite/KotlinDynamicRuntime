# Using KDR from your own site: `embed.js`

`embed.js` lets a website built on its own stack use KDR: register a visitor by an emailed code, sign them in, and
create a form from the site's own page, in the site's own look. It is KDR's kernel compiled to JavaScript, so it talks
to the backend exactly as KDR's own web app does.

This page says how to serve KDR beside your site, how to load the script, how to mark up a form for the script to
pick up, and the calls your page's code makes.

## Serve KDR under your site's host name

Your site reaches KDR on its own host name: its web server passes KDR's context roots through to the node. The roots a
page using `embed.js` needs are the API root, `/kda`, and the web app's root, `/wa`, which serves the script. Because
the page and KDR then share an origin, a visitor's session is an ordinary first-party cookie, and nothing the script
does is a cross-origin request.

With Caddy in front of a node listening on its own loopback port, that is a line per root:

```
reverse_proxy /kda/* 127.0.0.1:7070
reverse_proxy /wa/* 127.0.0.1:7070
```

The roots are configurable, which is what lets them sit beside a site's own paths. If your deployment changes the API
root, tell the script before it loads:

```html
<script>window.kdrCfg = { contextRoots: { api: "api/kdr" } };</script>
```

A site that cannot serve KDR under its own host name is not supported yet: see
[deferred work](development/deferred-work.md#when-a-site-cannot-serve-kdr-under-its-own-host-name).

## Load the script

`GET /kda/app/embed/script` answers where the script is and its integrity hash:

| Field | What it is |
|---|---|
| `src` | The script's address, with its content hash: `/wa/embed.js:1a2b3c`. |
| `integrity` | The script's Subresource Integrity hash, `sha384-...`, so a browser runs only the script your page was written for. |

Put them in your page's script tag:

```html
<script defer src="/wa/embed.js:1a2b3c" integrity="sha384-..." crossorigin="anonymous"></script>
```

Both change with each build of the script, so update the tag when you update the node. The script defines one global,
`window.kdr`, adds no CSS, and changes nothing on the page until your code calls it.

**A page you do not update with each build** can load the script by its bare address instead. The node serves it with
`Cache-Control: no-cache` and an `ETag`, so the browser asks each time whether its copy is still current, and fetches
the script again only when the node has a new one. Such a tag has no `integrity`, since the bytes change with each build
and a hash written into the page would then stop the script from running:

```html
<script defer src="/wa/embed.js" crossorigin="anonymous"></script>
```

**A page the node serves itself**, a member site's page under `/cp`, can have both. Mark the bare tag `data-kdr-pin`, and
the node pins it as it serves the page: it replaces the `src` with the hashed address and adds the integrity hash. The
same page served by any other web server keeps the bare tag, and works all the same.
[Member sites](member-sites.md#pages-the-node-serves) says more.

**On a node behind the env gate,** which sends anyone without env access to a Google sign-in, the gate lets the script
through to everyone. Each endpoint your page calls must be open to a visitor to your site, who has no env access: on
the deployment's allow list (`envGateAllowList`), or, for the page of a [member site](#a-page-of-a-member-site), among
the site's calls. The calls below use these:

| Call | Endpoints |
|---|---|
| `sendCode` | `GET /auth/form/createToken`, `POST /auth/newContact/sendVerify` |
| `register` | `PUT /auth/user/createInitial`, `PUT /auth/user/setLoginData`, `GET /auth/self/info` |
| `sendSignInCode` | `GET /auth/form/createToken`, `POST /auth/user/sendVerify` |
| `signIn` | `POST /auth/login/byCode`, `GET /auth/self/info` |
| `signInOrRegister` | `POST /auth/login/orRegister`, `GET /auth/self/info` |
| `me` | `GET /auth/self/info` |
| `signOut` | `GET /logout` |
| `createForm` | `POST /gedra/<client>/workflow/save` |
| `myForms` | `GET /gedra/<client>/formDocs` |
| `getForm` | `GET /gedra/<client>/formDoc`, and with `withApprovals`, `GET /gedra/<client>/formDoc/states` |
| `deleteForm` | `DELETE /gedra/<client>/formDoc` |
| `copy`, `fillCopy` | `GET /app/site/copy` |
| A form from your markup | `GET /gedra/<client>/workflow/view`, `POST /gedra/<client>/workflow/save`, and `GET /auth/self/info`; for [a form that edits one](#a-form-that-edits-one-that-exists) in a `normal` workflow, `POST /gedra/<client>/workflow/engage` too |

## A page of a member site

A page that belongs to a [member site](member-sites.md) names the site on its script tag:

```html
<script defer src="/wa/embed.js:1a2b3c" integrity="sha384-..." crossorigin="anonymous" data-kdr-site="grants"></script>
```

A visitor who registers from the page then joins the site's client, as the site's member, and one who signs in is
signed in as their user there, which they get the first time if they have none. Without `data-kdr-site`, a new visitor
registers into the deployment's default client, and signing in signs them in as the user they already have.

The mail with the visitor's code is in the words of the site's client, and from the sender's name the client gives its
mails, so a visitor hears from the business whose page they are on. It reads the same whether or not the address has an
account.

When the site's client is a shared demo space, where other visitors see what they do, the visitor must say they
understand that the first time they join it. Your page asks them, and passes their answer as `acknowledged`:

```js
await kdr.register(email, code, { name, acknowledged: true });
await kdr.signIn(email, code, { acknowledged: true });
await kdr.signInOrRegister(email, code, { name, acknowledged: true });
```

Without it, joining such a client is refused with a message saying why.

On a node behind the env gate, a live site's registering and signing in calls are open to its visitors, and so are its
copy (below) and the calls the site declares. A page that makes any other call still needs it on the allow list.

A site may be [for its client's existing users](member-sites.md#who-signs-in-through-it) only. Its page uses
`sendSignInCode` and `signIn`, which signs the person in as the user they already have in the client. One who has none is
refused once they have entered their code, with a message saying so. `sendCode`, `register`, and `signInOrRegister` are
refused through it, and their calls are not opened behind the env gate. A site that signs nobody in opens none of either
kind, `kdr.me()` among them, and has no code mailed, on any node.

A visitor signed in to the application in another client is not the site's visitor. A page the node serves under `/cp`
is not shown to them, and they see a placeholder instead ([Member sites](member-sites.md#who-is-shown-its-pages)),
unless the site is declared with `shownToEveryone`. A page of such a site, like a page served elsewhere, is shown to
everyone, so if it registers visitors or signs them in, it first asks `kdr.me()`: a `client` other than the site's means
the visitor is signed in elsewhere, and signing in from your page would end that session. Offer them `kdr.signOut()`
first.

### The client's words on the page

A member site's page can show its client's own words, which the client's administrators reword without touching the
page. Mark each element with `data-kdr-copy`, naming a key of a fragment file the client has as `namespace.key`, and call
`fillCopy` with the file's name:

```html
<h1 data-kdr-copy="welcome.title">Small grants for the places we share</h1>
<div data-kdr-copy="welcome.intro">
  <p>The fund gives small grants to neighborhood projects.</p>
</div>
```

```js
await kdr.fillCopy("grantsSite");
```

Each element keeps what your page wrote until the words arrive, and for good when the client has no words under its
key, so the page reads well either way. The words are Markdown, and the element decides how much of it they may use:

| Element | Its words become |
|---|---|
| A block: `div`, `section`, `article`, `main`, `aside`, `header`, `footer`, `li`, `td`, or `blockquote` | Markdown blocks: paragraphs, lists, and headings. |
| `title`, `option`, or `textarea` | Plain text. |
| Any other, such as a heading, `p`, `span`, `a`, or `button` | One line of Markdown: emphasis and links, but no paragraphs. |

The words are the client's even for a visitor who is not signed in, because the page names its site. So `fillCopy`, and
`copy`, which answers the words without placing them, need `data-kdr-site` on the script tag.

## A form from your page's own markup

Your page can keep its own form, in its own markup and look, and let the script check it and send it. The script picks
up every `form` with a `data-kdr-form` attribute, which names the client's workflow that creates the form:

```html
<form data-kdr-form="create" data-kdr-ftype="interest">
  <label for="name">Your organization</label>
  <input id="name" name="kdr:name.name">

  <label for="useCase">What would you use it for?</label>
  <textarea id="useCase" name="inquiry.useCase"></textarea>
  <p class="error" data-kdr-error-for="inquiry.useCase"></p>

  <p class="error" data-kdr-error></p>
  <button type="submit">Send</button>
</form>
```

When the visitor submits it, the script reads the controls, checks what they hold by the rules the server runs on a
save, shows any problem on the field it is about, and, when there is none, creates the form as the signed-in visitor.
The page is the form's layout, so it shows the fields you choose, in your order and your words.

| Attribute | On | What it does |
|---|---|---|
| `data-kdr-form` | the form | The id of the workflow that creates the form, or, with `data-kdr-id`, edits it. Required. |
| `data-kdr-client` | the form | The client whose workflow it is. Left out, the signed-in visitor's own client. |
| `data-kdr-id` | the form | The id of a form that exists, which this one edits ([below](#a-form-that-edits-one-that-exists)). Left out, the form creates one. |
| `data-kdr-task` | the form | The task that saves the form. Left out, the workflow's first task with a save that creates, or, with `data-kdr-id`, that edits. |
| `data-kdr-save` | the form | That save, by id. Left out, the task's first save that creates, or, with `data-kdr-id`, that edits. |
| `data-kdr-ftype` | the form | The form type your page fixes. It is sent as the form's type, even if a control on your page names another. |
| `data-kdr-dev` | the form | Reports on the browser's console what your markup lacks or names wrong (below). |
| `data-kdr-choices` | a select, or a text or number box | Shows the choices the server gives for the field ([below](#the-servers-choices-for-a-field)). |
| `data-kdr-error-for` | any element in the form | Shows the problem with the field it names, such as `inquiry.useCase`. |
| `data-kdr-error` | any element in the form | Shows what is wrong with the form as a whole, or with a field your page has no control for. |

**A control's `name` is the trait's id, a dot, and the field's path** in that trait's data: `inquiry.useCase`, or
`kdr:name.name` for the form's name. A path reaches into an object with a dot and into a list with an index:
`contact.city`, `items[0].qty`. A control whose name has no dot, such as a newsletter box of your own, is not sent.

**Rows of a list may be numbered with gaps.** A page that adds and removes rows, such as the lines of a budget, can give
each new row the next number and never reuse one, so `lines[0]`, `lines[2]`, and `lines[5]` are three rows once the
rows between them were removed. The script closes the gaps: it sends the rows in the order of their numbers, numbered
from 0, and leaves out a blank row, such as one the visitor added and left empty: a row whose text is all empty, with
nothing chosen. A lone checkbox is yes or no either way, so a row that has one is never blank. A problem with a row is
still shown at the row's own controls, by the number your page gave it, so the error element for `budget.lines[5].item`
shows the problem the server found with the third line. When every row is left out, a form that creates one does not send
the list at all, and one that edits one clears it. Either way, a list the workflow requires is reported at the list's own
name, `budget.lines`.

**A form type can also be chosen on the page.** When the workflow collects different traits for each form type and the
form has no `data-kdr-ftype`, a control named `kdr:ftype.ftype` (a select or a radio group, say) picks the type. The form
is then checked and sent with the traits of the type the visitor chose, as the web app does.

**What each control holds:**

| Control | What it holds |
|---|---|
| A text box, text area, number, date, or single select | Its text, which the field's type then reads: `"12"` in a number field is 12, and empty text is no value. |
| One checkbox under a name | Yes or no. For a field that holds a list, a list of its value when checked, and nothing when not. |
| Several checkboxes under one name | A list of the checked ones' values. |
| A radio group | The checked one's value. |
| A multi-select | A list of what is selected. |

Buttons and file inputs are not read, and neither are a named fieldset or output.

**On a form that creates one, a trait whose controls are all left blank is not sent.** Empty text and an unchecked lone
checkbox hold no answer, so a trait the task does not require is left out when the visitor fills in none of it, and its
own required fields are not asked for. Fill in any of it, and the whole trait is checked. A trait the task requires is
always sent, so an unchecked box there means no. On a form that edits one, blank controls clear what the form has
([below](#a-form-that-edits-one-that-exists)).

**A trait the task only shows is never sent.** A task can list a trait with `onlyWithValue: true`, to show what another
workflow collected, and its save refuses the trait. Show its data from `kdr:loaded`
([below](#a-form-that-edits-one-that-exists)) rather than in controls.

**Problems are shown the browser's way**, so your CSS styles them. A control with a problem gets `aria-invalid="true"`
and the message as its custom validity, which the `:invalid` selector matches, and your `data-kdr-error-for` element
for it shows the message. A problem with a field your page has no control for goes to your `data-kdr-error` element,
under the field's name. The exception is a problem the form being edited already had there, such as an answer given before
a rule was tightened: your visitor can do nothing about it, so the save goes ahead and leaves it as it was. Editing a
control clears what was shown for it. A save the server refuses over a particular
field, such as a value another form already holds, is shown the same way. While a control has a problem, the browser
also stops the form's submit until the visitor changes any control, since a fix may be elsewhere, such as unticking the
box that made a field required. The submit then checks the whole form again.

**The form says how it went**, for your page's code and CSS. It sets `data-kdr-state` to `submitting`, then `saved`,
`invalid`, `unsaved`, or `failed`, and `aria-busy` while it is sending. It also dispatches one of these events, each
with a `detail` in plain JavaScript:

| Event | When | `detail` |
|---|---|---|
| `kdr:saved` | The form was saved. | `item`: the form created, or, for a form that edits one, `{ gedraId }` naming it. Its id is `item.gedraId` either way. |
| `kdr:invalid` | Something entered is wrong, and is now shown. | `problems`, each a `name` and a `message`. |
| `kdr:unsaved` | The workflow still needs a trait your page sent nothing for. | `unmetTraits`, their ids. |
| `kdr:failed` | It failed for another reason, such as nobody being signed in. | `error`, as a call's rejection is. |

```js
document.querySelector("form[data-kdr-form]").addEventListener("kdr:saved", e => {
    location.href = "/thanks?form=" + encodeURIComponent(e.detail.item.gedraId);
});
```

**The visitor signs in first.** The form is created as the signed-in visitor, so your page registers or signs them in
with the calls below before they submit it. Submitted with nobody signed in, it fails with a message saying so.

**Check your markup while you build the page.** With `data-kdr-dev` on the form, the first check (a submit, or
`kdr.checkForm`) reports on the console the required fields your page has no control for, and the controls whose names
the workflow does not know, or that ask for choices the script cannot draw. For a form that edits one, a required field that
form already has is not reported.
`kdr.checkForm(form)` resolves with the same report at any time once someone is signed in, and shows the form's problems
on the page as a submit would.

**A form your page adds later** is picked up when your code calls `kdr.attachForms()`. The script picks up the forms
already on the page by itself.

### The server's choices for a field

A field's choices may come from the server, so your page cannot write them ahead of time: they differ by visitor, are read
from the form being edited, or follow another field, as a chapter's follow the section. Mark the field's control
`data-kdr-choices`, and the script draws them:

```html
<label for="section">Section</label>
<select id="section" name="reading.section" data-kdr-choices><option value="">Choose a section</option></select>

<label for="chapter">Chapter</label>
<select id="chapter" name="reading.chapter" data-kdr-choices><option value="">Choose a chapter</option></select>

<label for="place">Where you read it</label>
<input id="place" name="reading.place" data-kdr-choices>
```

- **A select** gets an option for each choice, after the first option your page wrote if its value is blank. Anything else
  your page wrote in it is replaced, but for a choice the field offers that your page marked `selected`. With no blank
  option, nothing is selected until the visitor chooses, and nothing is again after the form is reset.
- **A text or number box** gets them as suggestions, in a `datalist` the script adds at the end of the form. That suits a
  field that takes other values too.
- **Any other control is yours to write**: a group of radio buttons or checkboxes has your own markup around each. So is a
  control without the attribute, which is left alone.

**Choices that follow another field** change as the visitor changes that field's control. While it is empty, only the
choices that belong to no value of it are offered. In a list, a row follows its own row: `rows[2].chapter` follows
`rows[2].section`. When your page has no control for the field followed, the value the form has stored decides. If your code
changes a control itself, dispatch a `change` event on it, as a visitor's own change does.

**A choice already made is kept** when the field no longer offers it, as KDR's web application keeps it. A select shows it
by its value, until the visitor picks another. So is one the visitor picked before the server's choices were drawn.

**When they are drawn:** once the visitor is signed in, as the page loads or after `signIn`, `register`, or
`signInOrRegister`; for a form that edits one, as it is filled, before its values are set; and for a row your page adds
later, as it is added. If they could not be loaded, the next submit asks again. `kdr.loadChoices(form)` asks the server
afresh at any time, and resolves once they are drawn, so your page can then set one itself:

```js
await kdr.loadChoices(form);
form.elements["reading.section"].value = "2";
form.elements["reading.section"].dispatchEvent(new Event("change", { bubbles: true }));
```

With `data-kdr-dev` on the form, the console names each control that asks and is given none, such as one whose field has no
choices, and says why when they could not be loaded. `kdr.checkForm(form)` lists such controls as `undrawn`. A field of a
type whose fields depend on another answer (a union) is one of them.

### A form that edits one that exists

A form can also change a form the visitor already has, through a task's `edit` save: a budget for an application, say,
in a workflow of its own. Give the form a `data-kdr-id` naming the form it edits, as `myForms` gives its `id`. Your page
usually sets it from its own address, and then calls `kdr.loadForm(form)`:

```html
<form id="budget" data-kdr-form="budget" data-kdr-client="grantsdemo">
  ...
</form>
<script>
  const form = document.getElementById("budget");
  form.setAttribute("data-kdr-id", new URLSearchParams(location.search).get("id"));
  kdr.loadForm(form);
</script>
```

**Its controls are filled from the form's data**, the data of the traits the task collects: a text box with its text, a
checkbox or radio button checked when the data holds its value, a multi-select with the values the data lists. Only
controls whose field has a value are changed. A form whose markup already has `data-kdr-id` is filled as it is picked
up, and `kdr.loadForm(form)` fills one whose page names the form later. Each call asks for the data afresh.

**It is sent only once it has been filled.** Until then its controls are blank because nothing was loaded, not because the
visitor emptied them. If loading failed, such as when nobody was signed in yet, call `kdr.loadForm(form)` again once it can
work. A submit before that sends nothing: the script fills the form, and fails with a message asking the visitor to check
the answers and save again.

**A page that draws rows adds them first.** Before it fills the controls, the script dispatches `kdr:loaded` on the
form, with each trait's data in `detail.data`, by trait id. A listener that adds a row for each line, named `lines[0]`
to `lines[n]`, has them filled as the other controls are:

```js
form.addEventListener("kdr:loaded", e => {
    const lines = (e.detail.data.budget || {}).lines || [];
    lines.forEach(() => addRow());
});
```

**A `normal` workflow the form is not in yet is engaged first.** Such a workflow saves a form only once it is engaged
with it, so the first submit engages the form, then saves it. A form already engaged is not engaged again. The
workflow's eligibility tests still apply: a form that fails them is not engaged, and the form fails with the reasons.

**It changes only the fields it has controls for.** Every other field of a trait keeps what the form has, so a page can
show two questions of ten and leave the rest alone, and a field the workflow requires is not asked for while the form
has it. Where a visitor leaves one of your controls blank, the field's answer is cleared. That holds for a whole
section too: empty every control of a trait the task does not require, and its answers are cleared, though a field the
trait itself requires is still asked for. A trait your page has no control for is not sent.

**An answer can clear a field your page does not show.** When a field is allowed only with some answer to another, such as
an explanation only when there is a problem, and your page has the question alone, then answering no clears the
explanation. Show both if the visitor should see what goes.

**A stored value a control cannot show is kept** until the visitor changes that control: a choice your select does not
offer, say, which leaves the select blank. (One marked `data-kdr-choices` is given an option for it.) With `data-kdr-dev` on the form, the console names such controls as the form is
filled, and `kdr.checkForm(form)` lists them as `unshown`.

Three things decide what counts as a field your page has:

- **A part of an object is a field of its own.** With a control for `contact.city` and none for `contact.zip`, the zip
  stays as it is.
- **A list is your page's whole.** Rows have nothing to match them by, so the rows your page sends replace the ones the
  form has, and a part of a row that your page has no control for is lost: give each row a control for everything it
  holds, hidden if the visitor is not to see it. Your page has to fill a hidden control itself, from `kdr:loaded`, since
  the script does not change one.
- **A disabled control is not read**, as a browser sends nothing for one, and its field stays as it is. To clear a field,
  leave its control enabled and blank. A list is the exception, since it is sent whole: once the visitor can change any
  part of it, its disabled controls are sent as they stand, so rows shown but locked are kept. The script fills disabled
  controls like the others.
- **A control your page has removed still counts** if it was there when the form was loaded, so a visitor who removes every
  row of a list clears it.

**It submits as a form that creates does**: the same check, the same problems shown on the same fields, and the same
events, but `kdr:saved` names the form saved rather than holding it.

## The calls

Every call returns a Promise. It resolves with plain JavaScript (objects, arrays, strings, numbers, and booleans), and
it rejects with an `Error` whose `message` is fit to show. When the backend refused the request, the error also has its
HTTP `status`, its `errorCode`, and its `traceId`, so your code can tell a mistyped code (a 400) from a dropped
connection (no status), and quote the trace when it asks for help.

| Call | What it does |
|---|---|
| `kdr.sendCode(email)` | Emails a code to an address: to one that is new here, for `register`, or to any, for `signInOrRegister`. |
| `kdr.signInOrRegister(email, code, { name, acknowledged })` | Signs the visitor in with the code `sendCode` mailed, registering the address first when it has no account, so your page need not ask which it is ([below](#when-your-page-does-not-ask)). Takes what `register` takes, and resolves as `me` does. `name` is for a visitor who has no name here yet: one who has a name keeps it. |
| `kdr.register(email, code, { name, acknowledged })` | Registers the address with the code `sendCode` mailed, which also signs the visitor in. `name` is optional. Resolves with who is now signed in, as `me` does. The deployment decides which client a new user belongs to, or, on a [member site's page](#a-page-of-a-member-site), the site does; `acknowledged` is for a site whose client is a shared demo space. |
| `kdr.sendSignInCode(email)` | Emails a sign-in code to an address already registered here, for `signIn`. |
| `kdr.signIn(email, code, { acknowledged })` | Signs the visitor in with the code `sendSignInCode` mailed. Resolves as `me` does. On a [member site's page](#a-page-of-a-member-site), signs them in as their user in the site's client, which they get when they have none, unless the site is for existing users only. |
| `kdr.me()` | Who is signed in: `authId` (`anonymous` when nobody is), and the `client` and `userId` of whoever is. |
| `kdr.signOut()` | Signs the visitor out. |
| `kdr.myForms({ client, limit, offset, withApprovals })` | A page of the forms the visitor sees in a client, most recently changed first: their own, or, for one who is an editor or administrator there, the client's, as the web application's forms list shows them. Behind the env gate, an editor or administrator without env access [sees only their own](member-sites.md#what-a-live-site-changes). Resolves with `forms`, `total`, and `hasMore`. Each form has its `id`, `client`, `createdAt`, `updatedAt`, `traits` (its trait data, by trait id), and `columns`, the forms list's columns, each a `label` and the form's `value`. With `withApprovals: true`, each also has `approvals`: every approval step given in a workflow the form is in, as its `workflow`, `task`, and `approvedAt`, counting only those of the form's current time through that workflow, as the web application does. |
| `kdr.getForm({ client, id, withApprovals })` | One form, by the `id` that `myForms` gives, shaped as `myForms` shapes each, with its `approvals` when `withApprovals` is true. A form the visitor may not see is refused, with `status` 404. |
| `kdr.deleteForm({ client, id })` | Deletes one form, by the `id` that `myForms` gives. It asks the visitor nothing, and your page has no call that brings the form back, so confirm with them first. Resolves once the form is gone, with its `id`. A form that is missing, already deleted, or not the visitor's to see is refused, with `status` 404; one the deployment's own rules keep is refused with the rule's message to show. An editor or administrator of the client can delete others' forms too, as `myForms` shows them. |
| `kdr.copy(file)` | A [member site's page](#the-clients-words-on-the-page) only: the client's words in its fragment file `file`, each namespace to its keys' Markdown. |
| `kdr.fillCopy(file)` | A member site's page only: puts the words of `file` into each element marked `data-kdr-copy`. Resolves with how many it filled. |
| `kdr.createForm({ client, workflow, task, save, traits })` | Creates a form through a client's creation workflow: its id, the task and save that create, and the data of each trait the save collects, by trait id. Resolves with the save's answer: `saved` says whether the form was created, `item` is the form when it was (its id is `item.gedraId`), and, when it was not, `unmetTraits` lists the traits it still needs. |
| `kdr.checkForm(form)` | Checks a form your markup gives (above) without sending it, and shows its problems on the page. Resolves with `valid`, `problems` (each a `name` and a `message`), the development report's `missing` and `unknown`, `undrawn`, the controls that [ask for choices](#the-servers-choices-for-a-field) and are given none, and `unshown`, the controls of a form that edits one that cannot show the value it has. A form that edits one is filled first if it was not yet. |
| `kdr.loadForm(form)` | Fills a form that edits one that exists (its `data-kdr-id`, [above](#a-form-that-edits-one-that-exists)) from that form's data, after dispatching `kdr:loaded`. Resolves with the data, each trait's by trait id. |
| `kdr.loadChoices(form)` | Draws the choices of the controls marked `data-kdr-choices` ([above](#the-servers-choices-for-a-field)), asked of the server afresh. Resolves once they are drawn. |
| `kdr.attachForms()` | Picks up the forms with `data-kdr-form` your page added since the script loaded. |

### When your page does not ask

`register` is for a new address and `signIn` for a known one, which suits a page about signing up or signing in: it asks
the visitor which they want. A page that signs the visitor in on the way to something else, such as a form they came to
send, can leave the question out. It takes an address, sends it a code, and calls `signInOrRegister`, which works for a
visitor who is new and for one who sent the form last month.

The page is not told which the visitor is until the code has proven the address is theirs, and a wrong code gets the
same answer either way. An address whose user an administrator disabled is refused.

### A whole journey

From an address to a form:

```js
await kdr.sendCode(email);
// The visitor types the code they were mailed.
await kdr.signInOrRegister(email, code, { name });
const result = await kdr.createForm({
    client: "acme", workflow: "create", task: "start", save: "create",
    traits: {
        "kdr:name": { name: "Our grant program" },
        "kdr:ftype": { ftype: "interest" },
        inquiry: { useCase: "Grant applications and their reviews." },
    },
});
if (result.saved) console.log("Created", result.item.gedraId);
else console.log("Still needed:", result.unmetTraits);
```

A workflow's ids, and the fields of each trait, are in the client's configuration: its bundle editor shows them, and the
[client configuration reference](reference/client-configuration.md) says what each part holds.

## Try it on a test node

A test node serves a page that does all of this, `/wa/embed-test.html`: it registers or signs in a visitor by code,
reading the code back from the node's test mail, and submits a form from plain markup to the sample client acme's
creation workflow. Since a visitor registers into a client of the deployment's choosing, it also offers to sign the
address in as a user of acme. Its source is a page like yours, in `appui/src/main/resources/webapp/embed-test.html`.
