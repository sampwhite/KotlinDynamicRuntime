<!-- kdr-generated: begin -- copied from its generator by `./gradlew :launch:refDocsDump`; edit the generator, not this -->
# Menu and home cards

The menu along the top of every page and the cards on Home are each a **UI block**: a list of items, each with an id,
its words, what it does when chosen, and a condition deciding who is offered it. The platform ships both, a component
may add to them (the configuration assistant adds cards of its own), and a client changes them for itself. Every layer
names an item by its id, so a client's change says only what it changes, and the rest of the item stays as shipped.

This page says how to see a client's menu as it stands, how to change an item, and what the platform ships. The lists
at the end are made from the platform's own declarations.

## A client's menu as it stands

The lists at the end of this page are the **core layer**, not any one client's menu: a component may have added
items, and a client may have renamed, hidden, or shown some. To see what a client's people are offered, read the
client's own:

- **On the Clients page**, the client's **Menu** panel lists every item with its label and who it is shown to, as
  shipped and for this client, and marks what the client changed.
- **Through the API**, `GET /clientAdmin/client/menu/items` answers the same, one entry per item: its label and
  condition as shipped (`baseLabel`, `baseCondition`) and for this client (`label`, `condition`),
  the audience each condition is called, the item it sits under, and the audiences it may be shown to. An item marked
  `deploymentOnly` is the deployment's own, shown only to its operators, to a test instance's sessions, or to a
  debug session, which a client's people are never among.
- **The configuration assistant** reads it with its `read_menu` tool.

Who sees an item is decided by its condition, a test written in [facts](facts.md): `kdr:loggedIn,kdr:app` is offered to
anyone signed in to the application, `#never` to nobody. A condition changes what is offered, never what anyone may
reach: the pages and the API behind an item still decide who may use them.

## Changing an item with an overlay

A client changes a block with an overlay: an entry of the `kdr:uiBlockDef` slot of its configuration, naming the
block and, in its content, each item it changes. The menu's block is `homeMenu` and its items are under
`menu`. An item is named by its `id`, and given only what changes:

| Key | What it means |
|---|---|
| `id` | Which item. Required, and never changed: it is how every layer finds the item. |
| `label` | The words shown. |
| `cfactExpression` | Who is offered it, as a test written in [facts](facts.md). |
| `action` | What choosing it does: a string opens the page it names, one of [the pages an action opens](#the-pages-an-action-opens), and an array calls a function, then its arguments. `["openPage", "<key>"]` opens a [page of the client's own](page-widgets.md#pages-of-your-own), which the client must have. |
| `parentId` | The item it sits under, for one level of nesting. A parent is drawn as a group header and has no action of its own. |
| `displayOrder` | Where it sorts. The platform's items are spaced 100 apart, so an item can land between two. |
| `inBar` | `true` to show it in the bar along the top too, [one click away on every page](#the-item-in-the-bar). |

**Turning one on.** The platform ships the **Workflows** item withdrawn, since only a client with normal workflows has
anything to show there. The conference demo turns it on for everyone signed in, with one entry in its `base` bundle
(see [the abstract page](../demo-client/abstract.md)):

```json
{
  "blockId": "homeMenu",
  "content": {
    "menu": [{ "id": "workflows", "cfactExpression": "kdr:loggedIn,kdr:app" }]
  }
}
```

**Hiding one.** Nothing is ever removed from a block: an item is withdrawn by giving it the condition `#never`.
So the shipped item stays in the list, and why it is gone can be read from the item:

```json
{ "id": "catalog", "cfactExpression": "#never" }
```

**Relabeling one.** Give it only the new words; who sees it and where it goes stay as shipped:

```json
{ "id": "docs", "label": "Help" }
```

**Putting one back.** Remove the entry from the overlay, and the item is as shipped again. An overlay can also give
`#always`, which shows an item to everyone, on every node, whatever a layer beneath it said.

**Adding one.** An item with an id no layer beneath has is added to the block. It needs a label and a
`displayOrder`, since an overlay's items are never numbered for it, and almost always a condition: without one it
is offered to everyone, on every node. An item that is chosen needs an action too. A group header for items of the
client's own has none, since a header is only drawn over the items naming it in their `parentId`.

### The item in the bar

One item of the menu is also a link in the bar along the top, beside the brand, so its page is one click away wherever a
person is. As shipped it is **My forms** (`forms`) or **Forms** (`clientForms`), whichever the person is offered.
The link has the item's own label, so renaming the item renames the link, and hiding the item takes the link away.

The bar shows the first item, in the menu's order, that has `"inBar": true` and is offered to the person, and
never more than one. To show another, take the mark off the shipped items and give it to that one:

```json
{
  "blockId": "homeMenu",
  "content": {
    "menu": [
      { "id": "forms", "inBar": false },
      { "id": "clientForms", "inBar": false },
      { "id": "workflows", "inBar": true, "cfactExpression": "kdr:loggedIn,kdr:app" }
    ]
  }
}
```

The item has to open one of [the application's pages](#the-pages-an-action-opens), not a page of the client's own. On a
narrow screen, such as a phone's, the bar has no room for the link, and the item is found in the menu.

### What is checked

An overlay is checked when its configuration is written, and refused for a block nobody registered, a fact that is not
declared, a call to a function the application does not have, nesting that is not one level under a header with no
action, or an item marked for the bar that opens no page. In a client with a sandbox, the write is made from the
sandbox, and is a draft until it is published.

## The pages an action opens

An action's string is a page's **name**, from this table, and never its address: `"newForm"` opens the New form.
A string that names no page is refused when the configuration is written, and an address given in its place, such as
`"/forms/new"`, is refused with the name to give instead. A link written in Markdown, as in a card's words or a page's, is
the other way around: it gives the page's address, `[Start a form](/wa/forms/new)`, which works wherever the app is
served.

| Name | Address in Markdown | What it is |
|---|---|---|
| `home` | `/wa/` | Home. |
| `newForm` | `/wa/forms/new` | The New form: starts a form, with the client's creation workflow. For anyone signed in. `?ftype=<id>` after its path starts it with that form type chosen. |
| `forms` | `/wa/forms` | The forms list: a person's own, or every form for an administrator or an editor. |
| `workflows` | `/wa/workflows` | The client's workflows, with how many forms are in each. |
| `files` | `/wa/files` | The files forms hold. |
| `profile` | `/wa/profile` | The person's own account. |
| `docs` | `/wa/docs` | The documents the deployment lists. |
| `login` | `/wa/login` | Logging in. |
| `register` | `/wa/register` | Registering. |
| `claim` | `/wa/claim` | Claiming an account an administrator created. |
| `guest` | `/wa/guest` | Continuing as a guest, with a guest ID and no email. Where the deployment offers guests. |
| `reports` | `/wa/reports` | Reports. For an administrator. |
| `users` | `/wa/users` | The client's users. For an administrator or an editor. |
| `clients` | `/wa/clients` | The client's own page: its configuration. For an administrator. |
| `customers` | `/wa/customers` | The customer's page. For an administrator of its root client. |
| `apiKeys` | `/wa/api-keys` | API keys. For an administrator. |
| `catalog` | `/wa/catalog` | The endpoint catalog. |
| `cfacts` | `/wa/operator/cfacts` | The client's facts. For an operator or an administrator. |

A page decides for itself who may use it, so an item that opens one belongs under a condition its readers meet. A
component's pages and the deployment's own are not in the table, though an action may name them too.

## Changing an item with the menu editor

The client's **Menu** panel changes one item at a time without any JSON, and the endpoints behind it do the same:
`POST /clientAdmin/client/menu/set` renames an item, hides it (`#never`), or shows it to an audience, and
`POST /clientAdmin/client/menu/reset` takes the client's changes to it back. Each writes the same overlay a
hand-written one is, into the client's stored configuration: live at once, or, for a client with a sandbox, a draft its
sandbox shows until it is published, made from the sandbox's **Menu** panel.

The editor shows an item to an audience chosen by name, never to a condition written by hand. These are the audiences
it offers, and an item may also be put back to the one it shipped with:

| Audience | Condition |
|---|---|
| Everyone | `kdr:app` |
| Everyone signed in | `kdr:loggedIn,kdr:app` |
| Signed-out visitors | `kdr:anonymous,kdr:signInOpenToSome,kdr:app` |
| Administrators | `kdr:administersClient,kdr:app` |
| Administrators and editors | `kdr:seesClientForms,kdr:app` |
| Signed-in people who are neither administrators nor editors | `kdr:loggedIn,~kdr:seesClientForms,kdr:app` |
| Operators and administrators | `kdr:isClientOperator,kdr:app` |

## Home cards

Home's cards are the block `homeCards`, their items under `cards`, and change the way the menu's items do:
named by id, hidden with `#never`, reworded with a new `title` or `text`. They have no editor, so a
change is an overlay in the client's configuration.

**Adding one.** This is a whole overlay, adding a card with a button that starts a form, for anyone signed in:

```json
{
  "blockId": "homeCards",
  "content": {
    "cards": [
      {
        "id": "startForm",
        "title": "Start a form",
        "text": "Begin a new one here. The ones you have made are under [your forms](/wa/forms).",
        "action": "newForm",
        "actionLabel": "Start a form",
        "cfactExpression": "kdr:loggedIn,kdr:app",
        "displayOrder": 50
      }
    ]
  }
}
```

| Key | What it means |
|---|---|
| `id` | Which card. Required, and never changed. |
| `title` | The card's heading. |
| `text` | The card's words, in Markdown. |
| `action` | The page its button opens, by [its name](#the-pages-an-action-opens). Always a page: a card's action never calls a function, so a page of the client's own is linked from the card's words instead, at its address. |
| `actionLabel` | The words on the button. **A card without them has no button**, whatever its action. |
| `links` | Links drawn under its words, each a `label` and an `action` naming a page. An overlay that gives them replaces them all. |
| `actionFirst` | `true` for the page's call to action: its button is drawn before its words. |
| `jumpLabel` | The words of a link to the card, in the row of links under Home's title. |
| `cfactExpression` | Who is shown it, as a test written in [facts](facts.md). Left out, everyone is. |
| `displayOrder` | Where it sorts. A card added by an overlay needs one: 50 puts it ahead of the platform's shortcuts for administrators and editors, and after what waits on the reader. |

**Where a card is drawn** is a page's to say, not the card's. Home is a page written as copy (the
`home` file's `page.home` key), and each `cardsBlock` fence in it draws the cards it names, or every
card it does not leave out. A card is drawn by the first fence that names it, so the shipped page draws the checklist
above the introduction and the rest below it. To move a card, change the page, as
[Page widgets](page-widgets.md#cardsblock) describes. A [page of the client's own](page-widgets.md#pages-of-your-own)
draws cards the same way, so a card may appear there as well as on Home.

A card whose body is copy is the exception: it names a key of the `home` copy file in `textCopy`, and the page
draws that key's words in place of its `text`, so an overlay's `text` changes nothing there. Reword such a card's
body as any copy is reworded, with the copy editor. The platform's are
**Register** (`registerCard.text`) and **Continue as a guest** (`guestCard.text`).

A card's condition decides only from facts that are cheap to know. A card whose words depend on the client's data, such
as what waits on the reader, or how many forms there are, names a `kind`, and the page reads that data when it draws the
card. An overlay that rewords such a card keeps its `kind`, and so what it reads. This overlay
hides the new client's checklist:

```json
{
  "blockId": "homeCards",
  "content": {
    "cards": [{ "id": "checklist","cfactExpression": "#never" }]
  }
}
```

## The core menu

Every item the platform ships to a client's people, in the order it is drawn. "Shown to" is the item's condition as
shipped, with the name the menu editor gives it where it has one. An item with no condition is offered on every node; a
header is drawn only while an item under it is shown.

The deployment's own items are left out, each with what is under it:
**Become deployment admin**, **Become a user…**, **Clients**, **Customers**, **Operator**, **Simulations**, and **Debug**.
Each is shown only to the deployment's operators and administrators, to a test instance's sessions, or to a debug
session, never to a client's people.

| Id | Label | Under | Does | Shown to |
|---|---|---|---|---|
| `home` | Home |  | Opens `home` | Everyone: `kdr:app` |
| `account` | Account |  | Group header | Everyone: `kdr:app` |
| `profile` | Profile | Account (`account`) | Opens `profile` | Everyone signed in: `kdr:loggedIn,kdr:app` |
| `logout` | Log out | Account (`account`) | Calls `["logout"]` | Everyone signed in: `kdr:loggedIn,kdr:app` |
| `login` | Log in | Account (`account`) | Opens `login` | Signed-out visitors: `kdr:anonymous,kdr:signInOpenToSome,kdr:app` |
| `register` | Register | Account (`account`) | Opens `register` | Signed-out visitors: `kdr:anonymous,kdr:signInOpenToSome,kdr:app` |
| `guestSignIn` | Continue as a guest | Account (`account`) | Opens `guest` | Signed-out visitors, where guests are offered: `kdr:anonymous,kdr:guestSignInOffered,kdr:app` |
| `forms` | My forms |  | Opens `forms` | Signed-in people who are neither administrators nor editors: `kdr:loggedIn,~kdr:seesClientForms,kdr:app` |
| `clientForms` | Forms |  | Opens `forms` | Administrators and editors: `kdr:seesClientForms,kdr:app` |
| `files` | My files |  | Opens `files` | Signed-in people who are neither administrators nor editors, where forms hold files: `kdr:loggedIn,~kdr:seesClientForms,kdr:clientHoldsFiles,kdr:app` |
| `clientFiles` | Files |  | Opens `files` | Administrators and editors, where forms hold files: `kdr:seesClientForms,kdr:clientHoldsFiles,kdr:app` |
| `workflows` | Workflows |  | Opens `workflows` | Nobody until a client turns it on (`#never`) |
| `users` | Users |  | Opens `users` | Anyone at the administrator level, and editors: `(kdr:hasAdminLevel\|kdr:isEditor),kdr:app` |
| `myClient` | My client |  | Opens `clients` | Administrators of this client alone: `kdr:administersClient,~kdr:isDeploymentAdmin,kdr:app` |
| `myCustomer` | My customer |  | Opens `customers` | Administrators of a customer's root client: `kdr:administersCustomer,~kdr:isDeploymentAdmin,kdr:app` |
| `reports` | Reports |  | Opens `reports` | Administrators: `kdr:administersClient,kdr:app` |
| `apiKeys` | API keys |  | Opens `apiKeys` | Administrators who are not guests: `kdr:administersClient,~kdr:guest,kdr:app` |
| `reference` | Reference |  | Group header | Everyone, on every node |
| `docs` | Documents | Reference (`reference`) | Opens `docs` | Everyone: `kdr:app` |
| `catalog` | Endpoint catalog | Reference (`reference`) | Opens `catalog` | Everyone, on every node |
| `cfactReference` | Client facts | Reference (`reference`) | Opens `cfacts` | Operators and administrators: `kdr:isClientOperator,kdr:app` |

## The core home cards

Every card the platform ships to a client's people, in the order it is drawn, leaving out the deployment's own as the
menu above does. A component's cards, such as the configuration assistant's, are not among them.

| Id | Title | Shown to |
|---|---|---|
| `register` | Register | `kdr:anonymous,kdr:signInOpenToEveryone,kdr:app` |
| `guest` | Continue as a guest | Signed-out visitors, where guests are offered: `kdr:anonymous,kdr:guestSignInOffered,kdr:app` |
| `waiting` | Waiting on you | `kdr:loggedIn,kdr:clientHasWaitingWorkflows,kdr:app` |
| `drafts` | Unpublished drafts | `kdr:administersClient,kdr:clientHasSandbox,kdr:app` |
| `checklist` | Getting started | `kdr:administersClient,kdr:selfServeClient,~kdr:inSandbox,kdr:app` |
| `edit` | Forms | Administrators and editors: `kdr:seesClientForms,kdr:app` |
| `administer` | Your client | Administrators of this client alone: `kdr:administersClient,~kdr:isDeploymentAdmin,kdr:app` |
<!-- kdr-generated: end -->

## About this file

**Everything above this section is generated.** A running server makes its lists of the core menu, the core home
cards, and the menu editor's audiences from the platform's own declarations, so they cannot disagree with what it
ships. Read it on the server's **Documents** page, under **Reference**, then **Menu and home cards**, where anyone may
open it without signing in. On the public reference site it is at
[dynamicruntime.org/wa/docs/menu-and-home-cards](https://dynamicruntime.org/wa/docs/menu-and-home-cards).
`./gradlew :launch:refDocsDump` copies it into this file, and the suite fails while the copy is behind the code, so edit
the generator (below), never the copy.

On a running server, a link to this file opens the guide itself.

## Where it comes from

| What | Source |
| --- | --- |
| The core menu | `homeMenuBlock` in [`HomeEndpoints.kt`](../../base/common/src/main/kotlin/com/dynamicruntime/common/home/HomeEndpoints.kt) |
| The core home cards | `homeCardsBlock` in [`HomeCardsBlock.kt`](../../base/common/src/main/kotlin/com/dynamicruntime/common/home/HomeCardsBlock.kt) |
| The audiences the menu editor offers | [`HomeMenuAudiences.kt`](../../base/common/src/main/kotlin/com/dynamicruntime/common/home/HomeMenuAudiences.kt) |
| The guide, made from these | [`MenuReference.kt`](../../base/common/src/main/kotlin/com/dynamicruntime/common/home/MenuReference.kt) |
