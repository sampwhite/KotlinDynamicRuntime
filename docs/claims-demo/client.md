[← The claims demo](README.md) · [Contents](README.md#the-pages)

# Client

The `base` bundle's `kdr:clientDef` slot holds one entry, which says who the client is. The conference demo's [client
page](../demo-client/client.md) explains each of its keys.

<!-- kdr-doc: bundle=base pointer=/kdr:clientDef/0 -->
```json
{
  "clientId": "claimsdemo",
  "name": "Claims demo",
  "description": "A small insurer's claims: policyholders report incidents, each numbered as it is filed, adjusters assess them, and a claims manager approves the larger payments.",
  "usageType": "demo",
  "audience": "internal",
  "enabledEnvironments": ["unit", "local", "dev"],
  "preload": false,
  "staticConfig": false,
  "includedTraits": [],
  "userLabels": ["adjuster", "region-northwest", "region-southwest"],
  "userLabelNotes": {
    "adjuster": "Give this to the people who assess claims.",
    "region-northwest": "Give this to the adjusters of the Northwest.",
    "region-southwest": "Give this to the adjusters of the Southwest."
  },
  "joinRoles": [
    {
      "name": "policyholder",
      "label": "Policyholder",
      "persona": "member",
      "summary": "Report an incident, see the number it is given, and follow the claim."
    },
    {
      "name": "adjuster",
      "label": "Adjuster, Northwest",
      "userLabels": ["adjuster", "region-northwest"],
      "persona": "editor",
      "nameSuffix": "Adjuster NW",
      "summary": "Assess the Northwest's claims, and approve payments up to $5,000."
    },
    {
      "name": "adjusterSouthwest",
      "label": "Adjuster, Southwest",
      "userLabels": ["adjuster", "region-southwest"],
      "persona": "editor",
      "personaSuffix": "sw",
      "nameSuffix": "Adjuster SW",
      "summary": "Assess the Southwest's claims, and approve payments up to $5,000."
    },
    {
      "name": "manager",
      "label": "Claims manager",
      "persona": "admin",
      "nameSuffix": "Manager",
      "summary": "See every claim, approve the payments over $5,000, and run the claims register."
    }
  ]
}
```

**The client takes no shared trait.** Its `includedTraits` is empty, so its forms do not have the platform's
`kdr:name`, which the conference demo names its talks by. A claim is named by its incident's number instead.

**Three labels, and four roles to join as.** A policyholder is an ordinary user (`member`), who sees only their own
claims. An adjuster is an `editor` with the `adjuster` label and the label of their region, `region-northwest` or
`region-southwest`: being an editor lets them see every claim, the `adjuster` label lets them assess one, and the
region's label decides which claims are theirs to assess (see [Settlement](settlement.md#the-handling-trait)). There is
a role to join as for each region. Two roles of one persona are told apart by a `personaSuffix`, so a person who joins
as both is a different user in each, with the labels of one region each. A claims manager is an administrator
(`admin`). It takes no label, since what it approves asks for an administrator.

**A name that says the role.** One person may try several of these roles, and a claim shows its adjuster by name alone.
So each role but the policyholder's has a `nameSuffix`, which is added to the person's name: Pat is **Pat (Adjuster NW)**
in one and **Pat (Manager)** in another. The policyholder's role has none, because the report's **Your name** field starts
with the name from their profile.

## Columns in the forms list

The `kdr:usageDef` slot says what columns the forms list has beside its own:

<!-- kdr-doc: bundle=base pointer=/kdr:usageDef -->
```json
[
  {
    "traitId": "filing",
    "columnId": "incidentNumber",
    "label": "Incident",
    "display": "${incidentNumber}",
    "substring": true
  },
  { "traitId": "kdr:ftype", "columnId": "kind", "label": "Kind", "display": "${ftype}", "substring": false },
  { "traitId": "incident", "columnId": "place", "label": "Where", "display": "${place}", "substring": true },
  { "traitId": "handling", "columnId": "adjuster", "label": "Adjuster", "display": "${adjuster}", "substring": false }
]
```

| Key | What it means |
| --- | --- |
| `traitId` | The trait the column takes its value from. |
| `label` | The column's heading. |
| `display` | What the column shows, with the trait's fields in `${` and `}`. |
| `columnId` | The column's id, which a search for it and a link to it use. Without one, it is the trait's id. Each column here names its own, after what it shows. |
| `substring` | Whether a search finds a part of the value. A search for `003` finds `INC-20261124-003`. |

**The number comes first,** so it is what a claim is called wherever the app names it, such as the home page's
**Waiting on you**. The conference demo calls a talk by its title, and shows its id in a second column.

**The Adjuster column names a person.** Its field holds a user, so the list shows that user's name, and sorts by it,
rather than the id stored in the field. A search does not look in it, since nobody types an id. The column shows the
claim's adjuster for as long as the claim has one. Whom a step is waiting on now is said beside the step instead, in
the **Workflows** column (see [Who assesses it](settlement.md#who-assesses-it)).

**The Kind column shows the claim's kind of incident** by its label, such as **Vehicle**. It takes its value from the
platform's `kdr:ftype` trait, as [Kinds of claim](kinds.md#the-kind-in-the-forms-list-and-the-register) explains.

One more entry, in the `kdr:listingDef` slot, has the list show each claim's workflows in one column:

<!-- kdr-doc: bundle=base pointer=/kdr:listingDef -->
```json
[{ "workflowLayout": "combined" }]
```

## Menu and home page

The demo's people know a form as a **claim**, so the demo calls it one wherever its words can be changed. The menu is
the first place. The `kdr:uiBlockDef` slot's first entry turns on the Workflows page, which the shipped menu leaves
off, and gives four of the menu's items new labels. Its second rewords two of Home's cards:

<!-- kdr-doc: bundle=base pointer=/kdr:uiBlockDef -->
```json
[
  {
    "blockId": "homeMenu",
    "content": {
      "menu": [
        { "id": "workflows", "cfactExpression": "kdr:loggedIn,kdr:app" },
        { "id": "forms", "label": "My claims" },
        { "id": "clientForms", "label": "Claims" },
        { "id": "files", "label": "My evidence" },
        { "id": "clientFiles", "label": "Evidence" }
      ]
    }
  },
  {
    "blockId": "homeCards",
    "content": {
      "cards": [
        { "id": "waiting", "text": "Claims with a step that is yours to take." },
        {
          "id": "edit",
          "title": "Your client's claims",
          "text": "You see and work on every claim in your client.",
          "jumpLabel": "Your client's claims",
          "links": [{ "label": "Claims", "action": "forms" }]
        }
      ]
    }
  }
]
```

An entry with only an `id` and a `label` changes the words and nothing else, so who is offered each item, and where it
goes, stay as the platform ships them:

| Item | Shipped label | Who is offered it |
| --- | --- | --- |
| `forms` | My forms | A policyholder, who lists only their own claims |
| `clientForms` | Forms | An adjuster or a claims manager, who lists every claim |
| `files` | My files | A policyholder |
| `clientFiles` | Files | An adjuster or a claims manager |

Each page is headed by the label of the item that opens it, so a policyholder's forms list is headed **My claims** and
their files page **My evidence**. Every file in the demo is evidence for a claim, which is why its items say so.

Home's cards are the second entry, `homeCards`. The shipped cards that name forms are **Waiting on you**, which anyone
with a step to take sees, and **Forms**, which leads an adjuster, a claims manager, or an administrator to every claim.
The entry rewords both, naming each card by its `id`. As with the menu, an entry changes only the keys it gives, except
`links`, which it replaces whole.

The second card's link also says how many claims there are, as in **Claims (12)**. Nothing in the entry asks for that: the
shipped card counts the forms the person may see each time it is drawn, and adds the number to the link's label.

The rest of the demo's words are in the `kdr:fragmentDef` slot, which changes the platform's words one key at a time,
as the conference demo's [home page](../demo-client/client.md#home-page) explains:

<!-- kdr-doc: bundle=base pointer=/kdr:fragmentDef -->
```json
[
  {
    "fileId": "home",
    "content": {
      "home": {
        "title": "Claims demo",
        "intro": "The **Claims demo** is a small insurer's claims. A policyholder reports an incident, which is given a number as the report is filed, and adds photographs and a document as evidence. An adjuster assesses the claim and approves a payment of up to $5,000, while a larger one waits for a claims manager. The demo is shared with everyone who joins it: as an adjuster or a claims manager, you see the claims every visitor makes, and they see yours.\n\nAs a policyholder, open **My claims** from the menu, and choose **Create a claim** to report an incident. As an adjuster, this page lists the claims you can assess under **Waiting on you**, and as a claims manager, so does each payment over $5,000, for you to approve. [The demo's pages](/docs/claims-demo/README.md) show the configuration behind each step."
      },
      "forms": {
        "form": "claim",
        "forms": "claims",
        "aForm": "a claim",
        "whatIsThis": "Each row is one **claim**: an incident a policyholder reported, and everything added to it since. Its number, its kind, and where it happened lead the row, and **Contains** lists its parts.\n\nA claim goes through **steps**, such as its evidence and its settlement. Each is something somebody does, and the **Workflows** column shows where the claim stands in each."
      },
      "workflowCell": {
        "waitingOnOwner": "With the policyholder",
        "notStarted": "This claim has not started this step. Start it to work on it."
      }
    }
  }
]
```

| Key | Where it is shown |
| --- | --- |
| `home.title`, `home.intro` | The home page: what the demo is, and where each role starts. |
| `forms.form`, `forms.forms`, `forms.aForm` | What the app calls a form, wherever it names one: the forms list's **Create a claim** and **New claim**, its count of claims, a step's page, and the files page. |
| `forms.whatIsThis` | The forms list, when **What is this?** beside its heading is opened. |
| `workflowCell.waitingOnOwner` | The forms list, for a step waiting on the policyholder, seen by somebody else. |
| `workflowCell.notStarted` | A step's page, under its title, before the claim has started it. |

**One word for a form.** The three `forms` keys `form`, `forms`, and `aForm` are what the app calls a form, and the
sentences a policyholder or an adjuster meets that name one are made from them. So the demo sets the three, and they
read "claim" where the app would say "form": **Create a claim**, *3 claims*, and *Couldn't save the claim.* among them.
Some of those sentences are keys too, for a client that wants one worded otherwise, but the demo has no need to change
any. Only the pages for the platform's own administrators keep "form".

## What the rest of the bundle holds

| Slot | What it holds | Explained on |
| --- | --- | --- |
| `kdr:traitDef` | Ten traits: `incident` and `reporter`, `filing`, `evidence`, `assessment`, `handling`, the questions of three kinds of incident, `vehicles`, `damage`, and `injuries`, and a vehicle's `inspection`. | [Reporting an incident](reporting.md#traits), [Numbering incidents](numbering.md#trait), [Evidence](evidence.md#trait), [Settlement](settlement.md#the-assessment-trait), [its handling trait](settlement.md#the-handling-trait), [Kinds of claim](kinds.md#each-kinds-questions), and [Vehicle inspection](inspection.md#trait) |
| `kdr:ftypeDef` | The kinds of incident: vehicle, property, injury, and something else. | [Kinds of claim](kinds.md#kinds) |
| `kdr:schemaDef` | The words the forms use for a claim's kind. | [Kinds of claim](kinds.md#the-kinds-words) |
| `kdr:counterDef` | The counter that numbers each incident, such as `INC-20261124-003`. | [Numbering incidents](numbering.md#counter) |
| `kdr:cfactDef` | The client's four facts: `settled`, `isAssignedAdjuster`, `isRegionAdjuster`, and `isAssessor`. | [Settlement](settlement.md#the-facts) |

Next: [Reporting an incident](reporting.md).
