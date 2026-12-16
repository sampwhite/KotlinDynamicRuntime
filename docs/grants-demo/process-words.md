[← The home page](home-page.md) · [Contents](README.md#the-pages)

# The words of the process

A client's people know their process by its own words. To the fund, a form is an application, starting a workflow is
beginning a step, and a review is a score. The platform ships general words (Start, Continue, Review), which fit any
process and name none. This page rewords what the forms list, a workflow's page, a form, and a report call things, so
the fund's people read their own process wherever it is shown.

Here is the whole `formsWords` bundle:

<!-- kdr-doc: bundle=formsWords -->
```json
{
  "kdr:fragmentDef": [
    {
      "fileId": "home",
      "content": {
        "forms": {
          "form": "application",
          "forms": "applications",
          "aForm": "an application",
          "noWorkflows": "No steps yet",
          "waitingToggle": "Needs you",
          "whatIsThis": "Each row is one **application**: a request for a grant, and everything entered for it. **Contains** lists its parts.\n\nAn application goes through **steps**: its budget, and a reviewer's score. Each is something somebody does, and the column beside the application shows where it stands in each."
        },
        "workflowCell": {
          "start": "Begin",
          "continue": "Pick up",
          "waiting": "Waiting its turn",
          "waitingOnOwner": "With the applicant",
          "waitingOnOthers": "With someone else",
          "waitingOnPerson": "With ${name}",
          "assignedToYou": "Given to you",
          "unassigned": "Not yet claimed",
          "waitingForApproval": "Awaiting the fund's decision",
          "yourTurnGroup": "Yours to do",
          "availableGroup": "Ready to begin",
          "waitingGroup": "With others",
          "finishedGroup": "Done",
          "yourTurnCount": "${n} yours to do",
          "availableCount": "${n} ready to begin",
          "waitingCount": "${n} with others",
          "finishedCount": "${n} done",
          "notStarted": "This application has not begun this step. Begin it to work on it."
        },
        "formEntries": {
          "label": "Line ${n}"
        },
        "ftype": {
          "settles": "Once saved, this application stays ${type}, and its kind can't be changed.",
          "settled": "This application's kind was fixed when it was saved, and can't be changed."
        },
        "ctaReview": {
          "verb": "Score",
          "filterLabel": "Needs a score",
          "columnHeader": "To score",
          "reportLabel": "Needs a score",
          "statusText": "Needs a Score"
        }
      }
    }
  ],
  "kdr:uiBlockDef": [
    {
      "blockId": "homeMenu",
      "content": {
        "menu": [
          { "id": "forms", "label": "My applications" },
          { "id": "clientForms", "label": "Applications" }
        ]
      }
    },
    {
      "blockId": "homeCards",
      "content": {
        "cards": [
          { "id": "waiting", "text": "Applications with a step that is yours to take." },
          {
            "id": "edit",
            "title": "The fund's applications",
            "text": "You see and work on every application to the fund, and see who its people are.",
            "jumpLabel": "The fund's applications",
            "links": [
              { "label": "Applications", "action": "forms" },
              { "label": "Users", "action": "users" }
            ]
          }
        ]
      }
    }
  ]
}
```

Its words are in the `home` file, in five of its namespaces. Beside them, the bundle renames the menu's two items that
open the forms list, and rewords two of Home's cards, as the end of [The words](#the-words) explains.

| Namespace | What it holds |
| --- | --- |
| `forms` | The forms list's own words: what the app calls a form, its filter, its explanation, and what a form in no workflow shows. |
| `workflowCell` | The workflow column's links and headings, and the line on a workflow's page before a form begins it. |
| `formEntries` | What a form calls each entry of a list. |
| `ftype` | What a form says under its type when the type can't be changed later. |
| `ctaReview` | The words of the call to action `review`, which the demo's review task carries. |

## The words

| Where it is | Key | As shipped | In the demo |
| --- | --- | --- | --- |
| Forms: the workflow column of a form that is in no workflow. | `home: forms.noWorkflows` | — | No steps yet |
| Forms: the filter above the list onto the forms waiting on you. | `home: forms.waitingToggle` | Waiting on you | Needs you |
| Forms: the word for a form in the forms list's buttons, its count, and what it says when it is empty, and on a workflow's page and the Files page. | `home: forms.form` | form | application |
| Forms: the word for forms, in the forms list's count and what it says when it is empty, and on the Files page. | `home: forms.forms` | forms | applications |
| Forms: the word for a form with its article, in the forms list's Create a form button and on a workflow's page. | `home: forms.aForm` | a form | an application |
| Forms: what "What is this?" beside the heading explains. | `home: forms.whatIsThis` | A **form** is one document: what was entered… | Each row is one **application**: a request for… |
| Forms: the link in the workflow column that starts a workflow on a form, and the button that starts it on the workflow's page. | `home: workflowCell.start` | Start | Begin |
| Forms: the link in the workflow column to a workflow that is your turn, when its step names nothing more specific. | `home: workflowCell.continue` | Continue | Pick up |
| Forms: a workflow in the workflow column that waits on someone else, when nothing says why. | `home: workflowCell.waiting` | Waiting | Waiting its turn |
| Forms: a workflow in the workflow column waiting on the form's owner, who is not you. | `home: workflowCell.waitingOnOwner` | Waiting on the owner | With the applicant |
| Forms: a workflow in the workflow column waiting on the people its step names, who do not include you. | `home: workflowCell.waitingOnOthers` | Waiting on someone else | With someone else |
| Forms: a workflow in the workflow column whose step is assigned to someone else, named by `${name}`. | `home: workflowCell.waitingOnPerson` | `Waiting on ${name}` | `With ${name}` |
| Forms: under a workflow in the workflow column that is your turn, when its step is assigned to you. | `home: workflowCell.assignedToYou` | Assigned to you | Given to you |
| Forms: under a workflow in the workflow column that is your turn, when its step waits on you as one of the people who may take it, and nobody has. | `home: workflowCell.unassigned` | Not taken yet | Not yet claimed |
| Forms: a workflow in the workflow column waiting on an approval you may not give, unless the approval's own `waiting` says whom it waits on. | `home: workflowCell.waitingForApproval` | Waiting for approval | Awaiting the fund's decision |
| Forms: the heading over the workflows that are your turn, in a cell's list and as the column of them in the split layout. | `home: workflowCell.yourTurnGroup` | Your turn | Yours to do |
| Forms: the heading over the workflows you could start, in a cell's list. | `home: workflowCell.availableGroup` | Available | Ready to begin |
| Forms: the heading over the workflows waiting on someone else, in a cell's list. | `home: workflowCell.waitingGroup` | Waiting | With others |
| Forms: the heading over the finished workflows, in a cell's list. | `home: workflowCell.finishedGroup` | Finished | Done |
| Forms: how many workflows are your turn, where a narrow screen folds the workflow column to counts. | `home: workflowCell.yourTurnCount` | `${n} your turn` | `${n} yours to do` |
| Forms: how many workflows you could start, where a narrow screen folds the workflow column to counts. | `home: workflowCell.availableCount` | `${n} available` | `${n} ready to begin` |
| Forms: how many workflows wait on someone else, where a narrow screen folds the workflow column to counts. | `home: workflowCell.waitingCount` | `${n} waiting` | `${n} with others` |
| Forms: how many workflows are finished, where a narrow screen folds the workflow column to counts. | `home: workflowCell.finishedCount` | `${n} finished` | `${n} done` |
| Forms: the link in the workflow column to a review that is your turn. | `home: ctaReview.verb` | Review | Score |
| Forms: the filter onto the forms needing a review, and a review waiting on someone else. | `home: ctaReview.filterLabel` | Needs review | Needs a score |
| Forms: the heading of the column of reviews that are your turn, in the split layout. | `home: ctaReview.columnHeader` | To review | To score |
| Forms: the Status column's chip on a form waiting on a review. | `home: ctaReview.statusText` | Needs Review | Needs a Score |
| Workflow: the line under the title, for a form that has not started the workflow. | `home: workflowCell.notStarted` | This form has not started this workflow. Start… | This application has not begun this step. Begin… |
| Form: the heading over each entry of a list the form shows entry by entry, unless the form's layout gives the field its own. | `home: formEntries.label` | `Entry ${n}` | `Line ${n}` |
| Form: under the form's type, while a type that can't be changed once the form is saved is chosen. | `home: ftype.settles` | `Once the form is saved, its type stays ${type} and can't be changed.` | `Once saved, this application stays ${type}, and its kind can't be changed.` |
| Form: under the form's type, once it is settled. | `home: ftype.settled` | This form's type was settled when it was saved, and can't be changed. | This application's kind was fixed when it was saved, and can't be changed. |
| Reports: a review waiting on a form, as a report's table shows it. | `home: ctaReview.reportLabel` | Needs review | Needs a score |

**A call to action's words go together.** The demo's review task carries the keyword `review`, which asks the people
who may act on it to review the application. The keyword's five words are in the `ctaReview` namespace: the link a
reviewer follows, the filter onto the applications waiting for one, the column of them, the chip in the Status column,
and a report's label. The demo changes all five, so a reviewer reads "Score" wherever the review is shown.

**An approval has words of its own.** The review's last step is an approval task, but what it does is commit the
reviewer's decision, so a committed denial that the platform called "Approved" would read as the opposite. The words
around an approval's button are keys of the approval itself, in the workflow, so one task can say "commit" while another
says "approve". Here is the approval of the demo's **Commit the decision** task:

<!-- kdr-doc: bundle=workflows pointer=/kdr:workflowDef/3/definition/tasks/1/approval -->
```json
{
  "cfact": "decided",
  "prompt": "Read the score and the decision, then commit it. Once you do, the applicant sees the decision.",
  "button": "Commit the decision",
  "label": "Final decision",
  "waiting": "Awaiting the fund's decision",
  "confirm": "Commit this decision?",
  "confirmNote": "The applicant sees it once you do. Only an administrator can reverse it.",
  "unsaved": "Save or undo your changes before committing the decision.",
  "failed": "Couldn't commit the decision.",
  "showTraits": ["kdr:name", "request", "proposal", "score"]
}
```

| Key | What it says | Left out |
| --- | --- | --- |
| `label` | What its record calls it once it is given, before who gave it and when, and what it is called where it is reversed. | Approved |
| `waiting` | Who it waits on, for anyone who may not give it, on the form and in the forms list. | Waiting for a reviewer to approve this. |
| `confirm` | What the button asks before anything happens. | Approve this application? |
| `confirmNote` | The line under that question. | Only an administrator can reverse an approval. |
| `unsaved` | What is shown while unsaved changes keep it from being given. | Save or undo your changes before approving. |
| `failed` | What is shown, before the reason, when it could not be given. | Couldn't approve the application. |

In the forms list, an approval with no `waiting` says the client's `workflowCell.waitingForApproval` instead. The demo
says the same words in both, so an approval added later without words of its own still reads as the fund's.

**What a list's entries are called** is one key for every list a form shows entry by entry, so it is general words: the
demo's are `Line ${n}`. A form's layout can give one list words of its own (its `entryLabel`), which then win over this
key for that list. A layout can instead ask for a list whose entries are a few plain fields to be shown as a grid (its
`listAs`), a row for each entry, and a row has no heading. The demo's budget lines are a grid, so its people never see
these words. It rewords them anyway, as it does the words for a form's type below.

**What a form says under its type** is two keys, `ftype.settles` and `ftype.settled`: a client whose forms have types
says them when a type can't be changed once saved. The demo's applications have no types, so its people never see
these words. It rewords them anyway, as it rewords every key a client is likely to reword.

**One word for a form.** The keys `forms.form`, `forms.forms`, and `forms.aForm` are what the app calls a form, and
the sentences an applicant or a reviewer meets that name one are made from them: the forms list's **Create an
application** and **New application**, its count of applications, what it says when it is empty, and a step's page. So
the demo sets the three rather than each sentence. Several of those sentences are keys too (each one's note says it
follows the word), for a client that wants one worded otherwise.

**Some words are not copy.** The menu's **My forms** is a menu item, not copy, so the bundle renames it in a
`kdr:uiBlockDef` slot instead: **My applications** for an applicant, and **Applications** for a reviewer, who lists every
application. The forms list is headed by the item that opens it, so its heading follows. A client renames its menu's
items on its **Menu** panel, beside **Copy** on its page under **Clients**. Home's cards are data in the same way, so the
bundle's `homeCards` entry rewords the two that name forms: **Waiting on you**, which a reviewer sees when an
application waits on them, and **Forms**, the card that leads a reviewer or an administrator to every application, now
**The fund's applications**. An entry names a card by its `id` and changes only the keys it gives, except `links`,
which it replaces whole.

## What you see

Join the demo as an applicant (see [Try it](README.md#try-it)), and open **My applications** from the menu.

1. Choose **Create an application**, and type a project's name and an amount. Under **Proposal**, choose its **Kind of
   project** and say **Why it matters** (both required here), and choose **Create the application**.
2. In the forms list, the application's workflow column offers **Begin** on its **Budget** step, and says its
   **Review** is **With someone else**. On a narrow screen the column folds to counts: **1 ready to begin · 1 with
   others**.
3. Choose **Begin**: the **Budget** page opens, and the line under its title says **This application has not begun this
   step**. Choose **Begin** there: **Budget lines** is a grid with the columns **Item** and **Cost (dollars)**. Choose
   **Add row** and type a line, or paste lines from a spreadsheet, then choose **Save the budget**.
4. Back in the list, choose **View Info**. **Your application** shows everything the application holds so far, and
   **Edit** opens it to change. The budget is here too, and can be filled in here as well as in its own step. The score is
   not here yet, because it is for a reviewer to give, and the applicant sees it only once the decision is committed.

Then join as a reviewer, from the same card on the home page, and open the forms list.

1. The list has a **To score** column. An application whose review nobody has begun offers **Begin** there, and its
   **Budget** step, which is the applicant's, says **With the applicant**.
2. Choose **Begin**: the review opens, ready for a score. Back in the list, the link says **Score**, and the
   application's **Status** says **Needs a Score**.
3. Open **Filters**: **Needs a score** narrows the list to the applications waiting for one.
4. Choose **Score**, give a score, notes for the applicant, and a **Decision**, and choose **Save the score**. The review
   moves on to its last step, **Commit the decision**. Until a reviewer commits it, the applicant's workflow column says
   **Awaiting the fund's decision**, and **Your application** still has no score.
5. Choose **Commit the decision**. It asks **Commit this decision?** first, and once you confirm, the step says **Final
   decision**, with your name and the day. (If you joined the demo as a reviewer, your name there has **(Reviewer)**
   after it.) The applicant's **Your application** now shows the score, which they can read but not change.

On a test instance of your own, sign in as the demo's administrator and open **Reports**: the **Applications** report's
**Review** column says **Needs a score** for each application waiting for one.

Next: [The mails](mails.md).
