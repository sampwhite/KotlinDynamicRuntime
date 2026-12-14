[← Evidence](evidence.md) · [Contents](README.md#the-pages)

# Settlement

The settlement decides a claim, in three steps. First the claim is routed: it is given to one of the insurer's two
regions, the Northwest or the Southwest, and maybe to one adjuster there. Then an adjuster assesses it, recommending
that it be paid, and how much, or declined, and why. The adjuster it was given to does that, or, when it was given to
nobody, any adjuster of its region. Last, the outcome is approved. An adjuster may approve a payment of up to $5,000,
and a larger one waits for a claims manager, but nobody approves an outcome they assessed. The adjuster can save the
assessment as a draft as often as they like. Once they say it is finished they can no longer change it, so what was
approved is what stays on the record, unless a claims manager opens the assessment again.

Four pieces of configuration go into it:

- [the assessment trait](#the-assessment-trait), in the `base` bundle, which works out whether the amount is over the
  limit, and keeps who saved it;
- [the handling trait](#the-handling-trait), in the `base` bundle, which says where the claim is handled;
- [the facts](#the-facts) of an approval, of who assesses a claim, and of who assessed it, in the `base` bundle;
- [the workflow](#workflow), in the `settlement` bundle.

It builds on the conference demo's [committee review](../demo-client/committee-review.md), which explains eligibility
tests, a task that only some people may save, locks, and approval tasks.

## The assessment trait

<!-- kdr-doc: bundle=base pointer=/kdr:traitDef/4 -->
```json
{
  "traitId": "assessment",
  "typeName": "client.claimsdemo.AssessmentEntry",
  "description": "What the adjuster concludes.",
  "appliesTo": ["formDoc"],
  "dataSchema": {
    "type": "object",
    "title": "Assessment",
    "properties": {
      "outcome": {
        "type": "string",
        "title": "Outcome",
        "description": "What the adjuster recommends.",
        "g-options": [
          { "value": "pay", "label": "Pay the claim" },
          { "value": "decline", "label": "Decline the claim" }
        ]
      },
      "amount": {
        "type": "integer",
        "title": "Amount to pay (dollars)",
        "description": "The amount to pay, in whole dollars.",
        "minimum": 1,
        "maximum": 250000
      },
      "reasons": {
        "type": "string",
        "title": "Reasons",
        "description": "Why, for whoever approves it and for the claim's record.",
        "g-longText": true,
        "g-outerWhitespace": "trim"
      },
      "finished": {
        "type": "boolean",
        "title": "Finished with assessment",
        "description": "Yes once the assessment is ready to be approved. Until then it can be saved as a draft, and changed."
      },
      "overLimit": {
        "type": "boolean",
        "title": "Over the adjusters' limit",
        "description": "Whether the amount is over what an adjuster may approve.",
        "g-derived": true
      },
      "assessedBy": {
        "type": "array",
        "title": "Assessed by",
        "description": "Everyone who saved the assessment.",
        "items": { "type": "string", "format": "gedra-user" },
        "g-derived": true,
        "g-writers": true
      }
    },
    "required": ["outcome", "reasons"],
    "if": {
      "properties": {
        "outcome": { "const": "pay" }
      },
      "required": ["outcome"]
    },
    "then": { "required": ["amount"] },
    "else": {
      "not": { "required": ["amount"] }
    },
    "g-onWrite": [{ "fn": "computeValue", "target": "overLimit", "script": "(amount ?: 0) > 5000" }]
  }
}
```

**The amount is asked for only when there is one.** The schema's `if`, `then`, and `else` are standard JSON Schema.
They say that the `amount` is required when the `outcome` is `pay`, and not allowed otherwise. So the form asks for it
once the adjuster chooses **Pay the claim**, and takes it away again if they choose **Decline the claim**.

**The adjuster says when it is finished.** The field `finished` is an ordinary yes or no. The trait does nothing with
it. The workflow reads it to decide when the assessment is done, as [The assessment is
finished](#the-assessment-is-finished) explains.

**The limit is worked out, not typed.** The field `overLimit` has `"g-derived": true`, so no form asks for it, and one
sent by a program is ignored. The type's `g-onWrite` lists what is done with the data each time it is saved. Here that
is one function:

| Key | What it means |
| --- | --- |
| `fn` | The function. The function `computeValue` works out a value from the other fields. |
| `script` | The expression to work out. The expression `(amount ?: 0) > 5000` is true for an amount over 5,000. The `?: 0` says to use 0 when there is no amount, as a declined claim has none. See the [expressions reference](../reference/expressions.md). |
| `target` | The field the result is stored in. |

So every assessment is stored with a yes or a no, and the workflow can ask for it. Changing the limit is changing one
number in this script.

**Who saved it is kept, not typed.** The field `assessedBy` is a list of users, as `"format": "gedra-user"` on its
items says (the [handling trait](#the-handling-trait) explains the format). Its `"g-writers": true` asks the server to
fill it: each time someone saves the assessment and changes it, the server adds them to the list, once. Nobody is ever
taken off, and a save that changes nothing adds nobody. With `g-derived` as well, no form asks for it, and one sent by
a program is ignored. So the list says everyone who had a hand in the assessment, including a claims manager who
corrects it later, and [the approval](#who-approves-it) reads it. A list like this has to be a field of the trait's own,
not inside another field, or the demo reports it as it loads.

## The handling trait

The handling trait holds where a claim is handled: its region, whether the server chooses the adjuster there, and the
adjuster it is given to, if any.

<!-- kdr-doc: bundle=base pointer=/kdr:traitDef/5 -->
```json
{
  "traitId": "handling",
  "typeName": "client.claimsdemo.HandlingEntry",
  "description": "Which region handles the claim, and who there.",
  "appliesTo": ["formDoc"],
  "dataSchema": {
    "type": "object",
    "title": "Handling",
    "properties": {
      "region": {
        "type": "string",
        "title": "Region",
        "description": "The region whose adjusters assess the claim.",
        "g-options": [
          { "value": "northwest", "label": "Northwest" },
          { "value": "southwest", "label": "Southwest" }
        ]
      },
      "autoAssign": {
        "type": "boolean",
        "title": "Assign automatically",
        "description": "Whether the region's adjuster with the fewest open steps is named, when none is."
      },
      "adjuster": {
        "type": "string",
        "title": "Adjuster",
        "description": "The adjuster who assesses it. Enter one if you have a specific adjuster in mind for this claim, otherwise leave this empty to either be assigned automatically or for others to choose.",
        "format": "gedra-user",
        "g-userLabels": ["adjuster", "region-${region}"]
      }
    },
    "required": ["region"],
    "g-onWrite": [{ "fn": "assignUser", "target": "adjuster", "when": "autoAssign" }]
  }
}
```

**The adjuster is a user of the client.** A field with `"format": "gedra-user"` holds a user's id, and the form shows
it as a list of the client's users to choose from, by name. Its `g-userLabels` lists the labels a user has to have,
every one of them, to be chosen. A form naming anyone else is refused when it is saved.

**Who may be chosen follows the region.** A label written with `${...}` is a template, which reads a field beside it.
The label `region-${region}` reads the `region` field, so for a claim in the Northwest it is `region-northwest`, and
only the Northwest's adjusters can be chosen. Until a region is chosen the label cannot be worked out, and nobody can
be chosen. The form says to fill in **Region** first.

Since `region` has a closed list of choices, the demo works out every label the template can come to,
`region-northwest` and `region-southwest`, as it loads, and checks that the client lists them in its `userLabels` (see
[the client](client.md)). A template reading a field the trait does not have is reported then too, since it could
never be worked out.

**The server can choose the adjuster.** The type's `g-onWrite` has the function `assignUser`, which names a user in a
user field when a save leaves it with nobody who may be named there:

| Key | What it means |
| --- | --- |
| `fn` | The function. The function `assignUser` names, of the users who may be chosen in the field, the one with the fewest steps assigned to them that are still waiting, across the client's claims. When two have as few, it names the one whose account was made first. |
| `target` | The user field it fills: here `adjuster`. |
| `when` | An expression that has to be true for it to name anyone. Left out, it always may. Here it is the yes or no `autoAssign`, so it is a choice made as the claim is routed. |

It names someone as the claim is routed, or routed again: when the field is empty on a save that sets the region or
`autoAssign`, or when it names an adjuster of the other region, as it does once a claim is moved there. An adjuster who
may still be chosen is kept, and so is one chosen on the same save. An empty field stays empty on any other save, so a
claim an adjuster gives back goes to its region's adjusters and stays with them until a claims manager routes it again. When nobody may be chosen, the field is left empty, and the claim waits on its region as before. Who it
names is held to the field's labels, as anyone chosen by hand is, but whoever saves the routing does not need to be
someone who may choose an adjuster, since the server chose.

## The facts

An approval asserts a fact, the assessment and its approval ask for three more, and the last three tell the assessment
whether a vehicle claim is inspected yet. The client declares them in the `kdr:cfactDef` slot of its `base` bundle:

<!-- kdr-doc: bundle=base pointer=/kdr:cfactDef -->
```json
[
  {
    "name": "settled",
    "description": "True once the claim's outcome is approved.",
    "group": "claimsDemo",
    "toFrontend": false,
    "scope": "engagement"
  },
  {
    "name": "isAssignedAdjuster",
    "description": "True for the adjuster the claim is assigned to.",
    "group": "claimsDemo",
    "toFrontend": false,
    "scope": "task"
  },
  {
    "name": "isRegionAdjuster",
    "description": "True for every adjuster of the claim's region.",
    "group": "claimsDemo",
    "toFrontend": false,
    "scope": "task"
  },
  {
    "name": "isAssessor",
    "description": "True for everyone who saved the claim's assessment.",
    "group": "claimsDemo",
    "toFrontend": false,
    "scope": "task"
  },
  {
    "name": "isVehicle",
    "description": "True when the claim is about a vehicle.",
    "group": "claimsDemo",
    "toFrontend": false,
    "scope": "form"
  },
  {
    "name": "inspectionRecorded",
    "description": "True once the inspection has a verdict.",
    "group": "claimsDemo",
    "toFrontend": false,
    "scope": "engagement"
  },
  {
    "name": "inspected",
    "description": "True once the claim's vehicle is inspected.",
    "group": "claimsDemo",
    "toFrontend": false,
    "scope": "form"
  }
]
```

The conference demo explains the keys under [A computed fact](../demo-client/workshop-logistics.md#a-computed-fact).
The section [Who assesses it](#who-assesses-it) says what asserts `isAssignedAdjuster` and `isRegionAdjuster`, and
[Who approves it](#who-approves-it) what asserts `isAssessor`. The [details workflow](reporting.md#correcting-a-report)
asserts `isVehicle`, and the [inspection](inspection.md#workflow) the last two.

**A fact's `scope` says what it is about**, and so which tests may ask for it. The demo's facts have three of the four:

| Scope | About | Here | Seen by |
| --- | --- | --- | --- |
| `task` | A step, as one person sees it | `isAssignedAdjuster`, `isRegionAdjuster`, `isAssessor` | The step's own rules: its `saveWhen`, its `approveWhen`, and its `display` |
| `engagement` | The claim's engagement in one workflow | `settled`, `inspectionRecorded` | The rules of that workflow alone |
| `form` | The claim | `isVehicle`, `inspected` | Every workflow's rules, its eligibility tests included |

The fourth, `caller`, is about whoever is asking, as a fact a [user label](../reference/facts.md) gives is. The demo
checks both ends as it loads: what gives a fact has to give one of its own scope, and a test may ask only for facts its
place sees. A step's rules see every scope, which is how the assessment can wait on the inspection.

## Workflow

Here is the whole `settlement` bundle:

<!-- kdr-doc: bundle=settlement -->
```json
{
  "kdr:workflowDef": [
    {
      "workflowId": "settlement",
      "definition": {
        "workflowId": "settlement",
        "entry": "normal",
        "$comment": "The claim is routed to a region, an adjuster there assesses it, and then its outcome is approved: by an adjuster up to their limit, by a claims manager above it.",
        "label": "Settlement",
        "highlightStart": true,
        "eligibility": [
          {
            "id": "reportComplete",
            "test": "kdr:coreDetailsComplete",
            "explanation": "The incident's report has to be complete before its claim is assessed."
          }
        ],
        "tasks": [
          {
            "id": "route",
            "$comment": "An adjuster routes a new claim, and a claims manager may route it again at any time.",
            "label": "Route the claim",
            "traits": [{ "traitId": "handling", "required": true }],
            "saves": [{ "id": "saveRouting", "label": "Save the routing", "kind": "edit" }],
            "functions": [{ "fn": "userHasLabel", "label": "adjuster", "cfact": "kdr:reviewer" }],
            "saveWhen": "kdr:hasAdminLevel|(kdr:reviewer,kdr:isCta)"
          },
          {
            "id": "assess",
            "$comment": "An adjuster saves it as a draft until it is finished, and only while it is the step to do, so it cannot change under its approval.",
            "label": "Assess the claim",
            "keyword": "review",
            "traits": [{ "traitId": "assessment", "required": true }],
            "saves": [{ "id": "saveAssessment", "label": "Save the assessment", "kind": "edit" }],
            "functions": [
              { "fn": "userHasLabel", "label": "adjuster", "cfact": "kdr:reviewer" },
              {
                "fn": "ctaFilterByUser",
                "trait": "handling",
                "valuePath": "adjuster",
                "fact": "isAssignedAdjuster",
                "poolFact": "isRegionAdjuster",
                "selfAssign": true,
                "label": "The claim's adjuster assesses it.",
                "otherwise": {
                  "label": "An adjuster of the claim's region assesses it.",
                  "filter": "isRegionAdjuster"
                }
              }
            ],
            "saveWhen": "kdr:reviewer,kdr:isCta,(~isVehicle|inspected)",
            "doneWhen": "finished",
            "display": {
              "select": [
                {
                  "cfactExpression": "kdr:isCta,isVehicle,~inspected",
                  "mode": "text",
                  "text": "A vehicle claim is assessed once its vehicle is inspected. Record the inspection first.",
                  "disabled": true
                },
                { "mode": "default" }
              ]
            }
          },
          {
            "id": "approveOutcome",
            "$comment": "The computed overLimit decides who it waits on, and nobody who assessed the claim approves it.",
            "label": "Approve the outcome",
            "traits": [],
            "saves": [],
            "functions": [
              { "fn": "userHasLabel", "label": "adjuster", "cfact": "kdr:reviewer" },
              {
                "fn": "ctaFilterByValue",
                "trait": "assessment",
                "valuePath": "overLimit",
                "cases": [
                  {
                    "value": "false",
                    "label": "An adjuster approves the outcome, since it pays $5,000 or less.",
                    "filter": "kdr:reviewer"
                  },
                  {
                    "value": "true",
                    "label": "A claims manager approves the outcome, since it pays more than $5,000.",
                    "filter": "kdr:hasAdminLevel"
                  }
                ],
                "otherwise": {
                  "label": "A claims manager approves the outcome.",
                  "filter": "kdr:hasAdminLevel"
                }
              },
              { "fn": "userInField", "trait": "assessment", "valuePath": "assessedBy", "fact": "isAssessor" }
            ],
            "approval": {
              "cfact": "settled",
              "prompt": "Read the claim and its assessment, then approve the outcome.",
              "button": "Approve the outcome",
              "approveWhen": "(kdr:reviewer|kdr:hasAdminLevel),~kdr:isOwner,~isAssessor",
              "showTraits": ["filing", "incident", "evidence", "assessment"],
              "reverseOnEdit": true
            },
            "display": {
              "select": [
                { "cfactExpression": "settled", "mode": "default" },
                {
                  "cfactExpression": "~kdr:isCta",
                  "mode": "text",
                  "text": "The claim has to be assessed before its outcome can be approved.",
                  "disabled": true
                },
                {
                  "cfactExpression": "isAssessor",
                  "mode": "text",
                  "text": "You assessed this claim, so someone else approves its outcome.",
                  "disabled": true
                },
                { "cfactExpression": "kdr:reviewer|kdr:hasAdminLevel", "mode": "default" },
                { "mode": "text", "text": "The claim has been assessed, and its outcome waits for approval." }
              ]
            }
          }
        ],
        "formFacts": [{ "cfact": "kdr:finished", "when": "settled" }],
        "locks": [
          {
            "traitId": "assessment",
            "when": "#always",
            "writableVia": "assess",
            "overrideWhen": "kdr:hasAdminLevel"
          },
          { "traitId": "handling", "when": "#always", "writableVia": "route" }
        ]
      }
    }
  ]
}
```

**A claim has to be complete to be assessed.** The one eligibility test asks for `kdr:coreDetailsComplete`, which the
[incident details](reporting.md#correcting-a-report) give a claim. With `highlightStart`, an adjuster or a claims
manager sees a claim nobody has started on as theirs to start, since either may save its first task.

### The claim is routed

The `route` task collects the handling trait. Its `saveWhen` admits an administrator, here a claims manager, at any time,
and an adjuster only with `kdr:isCta`, while routing is the workflow's current step. So an adjuster routes a new claim,
and once it is routed only a claims manager can route it again, giving it to another adjuster or moving it to the other
region. An adjuster cannot take a claim for themselves once it has been given to someone, though one routed to nobody
can be taken, as [the next section](#who-assesses-it) says. Its lock lets the handling trait be changed only through
this task, so that nobody else names an adjuster.

**Who is named is judged again when the region changes.** A claim moved to the other region cannot keep an adjuster of
the old one: since the label the field requires is now the new region's, saving the routing with the old adjuster still
named is refused, and the form clears the **Adjuster** field when **Region** is changed. With `autoAssign`, the server
names an adjuster of the new region in their place.

### Who assesses it

The `assess` task's `ctaFilterByUser` function reads the user the form names, and makes the step wait on that user:

| Key | What it means |
| --- | --- |
| `trait`, `valuePath` | The user field it reads: the handling trait's `adjuster`. |
| `fact` | A fact that holds for the user the field names, and nobody else. |
| `filter` | The filter a person has to pass while the field names someone. Left out, as here, it is the `fact` alone. |
| `label` | What the step says to anyone who does not pass that filter. |
| `poolFact` | A fact that holds for every user who has the labels the field requires for this form: here, every adjuster of the claim's region. |
| `selfAssign` | Whether anyone the `poolFact` holds for may take the step while the field names nobody, and the user it names give it back. It needs a `poolFact`. |
| `otherwise` | The filter and the label while the field names nobody. |

So a claim given to an adjuster waits on that adjuster alone, and one given to nobody waits on every adjuster of its
region. A claim with no region yet waits on nobody, since its labels cannot be worked out. Only whoever the step waits
on may save it, as with the approval below. A claim is in **Waiting on you** for exactly those people, so an adjuster
of the Northwest is not shown the Southwest's claims.

**An adjuster of the region can take a claim nobody has.** With `selfAssign`, a claim routed to a region and to nobody
there is open to every adjuster of that region, and any of them can take it. Taking it names them in the **Adjuster**
field, so the step waits on them alone and drops off the other adjusters' **Waiting on you**. The adjuster can give it
back, which clears the field and opens the claim to the region again. Neither needs the routing task, which stays a
claims manager's once a claim is routed: who may take a claim is decided by the same labels that decide who may be
named. When two adjusters take one claim at the same moment, the second is told who took it, and the first keeps it.

**An adjuster who leaves the region stops being the one.** Whether the named adjuster still has the labels the field
requires is asked each time the step is worked out. One who is moved to the other region, or loses the `adjuster`
label, no longer qualifies, and the claim goes back to its region's adjusters with no change to the claim itself.

### The assessment is finished

Most tasks are complete as soon as the traits they require are saved. The `assess` task's `doneWhen` asks for one thing
more. It is an expression over the fields of the task's own traits, and the task is complete only once it comes out
true. Here it is the one field `finished`, so saving the assessment without setting **Finished with assessment** to
**Yes** saves a draft. The task is still the workflow's current step, and it still waits on the same adjuster, who can
come back to it and save it again. A draft has to have what the trait requires, an outcome and the reasons, as any
save does.

An expression can read any field a person fills in on the task's traits, and compare it: `status == 'final'` would work
as well. A field not filled in yet counts as having no value. See the [expressions
reference](../reference/expressions.md). A name in it has to be a field of exactly one of the task's traits, and the
expression has to be able to come out true, or the demo reports it as it loads.

The `assess` task runs `userHasLabel`, which asserts `kdr:reviewer` for a person with the `adjuster` label. Its
`saveWhen` asks for two facts: `kdr:reviewer`, so that only an adjuster may save it, and `kdr:isCta`, so that they may
save it only while it is the workflow's current step. Saving it as finished makes the approval the current step. From
then on the task can be read and not saved.

The lock on `assessment` closes the other ways in. While the claim is in the settlement, the trait may be changed only
by whoever may save the `assess` task, which is nobody once it is finished. Its `overrideWhen` leaves one way: an
administrator, here a claims manager, may change it from the claim's **Raw edit** page, and only by giving a reason,
which is kept with the claim.

So an amount cannot grow after it is approved. A rule this strict is a choice. With `"saveWhen": "kdr:reviewer"` alone,
as the conference demo's review has it, an adjuster could correct their own typing, before the approval and after it.

### A vehicle claim waits for its inspection

A vehicle claim is assessed only once its vehicle is inspected. Two parts of the `assess` task say so, both asking for
facts about the claim that other workflows give it: `isVehicle`, which the details workflow works out from the claim's
kind, and `inspected`, which the [inspection](inspection.md#workflow) gives the claim once its inspection has a verdict.

- **Its `saveWhen` adds `(~isVehicle|inspected)`.** Nobody may save the assessment of a vehicle claim that is not
  inspected yet, and a claim of any other kind is not held up at all.
- **Its `display` says why.** The first branch, while the assessment is the step to do on a vehicle claim not yet
  inspected, shows a note in place of the form. Since the branch is `disabled`, the forms list also gives the note as
  the reason the step waits. The second shows the task as it would be without a `display`, so an assessment already
  done reads as it was saved.

The step stays **Assess the claim**, the settlement's current step, while it waits. It is not on anyone's **Waiting on
you**, since nobody may save it, and the claim is listed there for the inspection instead. Once the inspection is saved,
the assessment opens for the adjuster it waits on, and the claim moves to their **Waiting on you** for it.

A claim whose kind is corrected away from **Vehicle** stops waiting at once. One corrected to **Vehicle** after it was
assessed is not affected, since the assessment is already done.

### A claims manager reopens it

A claims manager can give the assessment back to its adjuster. On **Raw edit** they set **Finished with assessment** to
**No**, with a reason for changing a locked trait. Since `doneWhen` no longer comes out true, the `assess` task is the
current step again. It waits on the claim's adjuster, and the lock opens for them, with no other change to the
claim. To have someone else do it, the manager also [routes the claim again](#the-claim-is-routed), and the step waits
on whoever the routing then names.

An outcome already approved does not stand while this goes on. The manager's change is a change to the assessment, so it
[reverses the approval](#a-change-reverses-the-approval), and the corrected assessment is approved again once it is
finished.

Reopening an assessment counts as having a hand in it. The manager is added to `assessedBy`, like anyone whose save
changes the assessment, so they cannot approve the corrected outcome. For a payment over $5,000 that takes another
claims manager.

### Who approves it

The `approveOutcome` task is an approval, and two keys decide who gives it.

**Who might.** The approval's `approveWhen` admits an adjuster or an administrator, and leaves out whoever owns the
claim and whoever assessed it.

**Who does, for this claim.** The task's `ctaFilterByValue` function reads a field of the form, and picks whom the step
waits on by its value:

| Key | What it means |
| --- | --- |
| `trait`, `valuePath` | The field it reads: the assessment's `overLimit`. |
| `cases` | For each `value`, the `filter` a person has to pass, and the `label` that says so to anyone who does not. |
| `otherwise` | The filter and the label for any other value, or none. |

A filter narrows `approveWhen` and never widens it. Where `overLimit` is `false`, the step waits on an adjuster
(`kdr:reviewer`). Where it is `true`, it waits on an administrator (`kdr:hasAdminLevel`). The `otherwise` is the one
for more authority, so a mistake in the cases sends a claim up to a manager rather than letting it through. A claim is
in **Waiting on you** for exactly the people its step waits on, so a manager is not shown every small payment.

These are approval limits by role. A third limit, for a director, would take a computed text in place of the yes or no
(`"adjuster"`, `"manager"`, `"director"`), a label for directors, and a case for each.

**Not whoever assessed it.** The task's `userInField` function reads a list of users on the form, and makes a fact
hold for each of them while the approval is the workflow's current step:

| Key | What it means |
| --- | --- |
| `trait`, `valuePath` | The user field it reads: the assessment's `assessedBy`, which names everyone who saved the assessment. |
| `fact` | A fact that holds for every user the field names, and nobody else. The client declares it, as it declares the facts of `ctaFilterByUser`. |

The function sets no filter of its own. Its fact, `isAssessor`, is there for the task's other keys to ask for, and
`approveWhen` asks for it negated, `~isAssessor`. So the adjuster who assessed a claim cannot approve it, whatever the
amount, and it waits on another adjuster instead. That goes for a claims manager too: one who corrects an assessment
past its lock, or reopens it, is added to `assessedBy`, so another manager, or for a small payment another adjuster,
approves it. A claim is not in **Waiting on you** for anyone it excludes.

### What the approval shows

Above its prompt, an approval shows the traits of the task before it. The approval's `showTraits` names others instead:
the claim's number, the incident, the evidence, and the assessment, so whoever approves the outcome reads all of it on
one page.

The task's `display` chooses what the step shows, trying its branches in order: once approved, who approved it and
when; before the assessment is finished, a note that it comes first; for whoever assessed it, a note that someone else
approves it, since `isAssessor` can be asked for here as in `approveWhen`; for an adjuster or a manager, what the
approval shows, with the button for whoever the step waits on and its `label` for the other; and for the policyholder,
a line saying that the outcome waits for approval.

### What stays open

Approving the outcome makes the claim **Finished**, with the `formFacts` entry, as the conference demo's [committee
review](../demo-client/committee-review.md#workflow) does. The lock is on the assessment alone. The report and the
evidence can still be changed, so that a policyholder can send a late document, and an adjuster can be shown it.

### A change reverses the approval

The approval's `reverseOnEdit` is `true`, so a saved change to anything it shows reverses it: the claim's number, the
incident, the evidence, or the assessment. The claim is then no longer **Finished**, and the outcome waits to be
approved again, by someone who sees the change. A late document is one such change, and so is a claims manager's
correction of an assessment past its lock. Without `reverseOnEdit`, an approval stands whatever is changed after it.

Only a change of what a person fills in counts. Saving a form unchanged reverses nothing, and neither do the fields the
server fills, such as **Over the adjusters' limit** and **Assessed by**.

## What the adjuster sees

An adjuster's forms list is **Claims**, with every claim. A claim nobody has started on shows **Start Settlement**
highlighted, and is under **Waiting on you**, in the list and on the home page. One click starts it and opens **Route
the claim**: **Region**; **Assign automatically**; and **Adjuster**, a list of the adjusters of the region chosen, by
name. Until a region is chosen the list says *Fill in Region first: who may be chosen depends on it.* The
incident itself is on the claim's own page, which **View Info** in the forms list opens. With **Assign automatically**
set to **Yes** and **Adjuster** left empty, saving names the region's adjuster with the fewest open steps, and the claim
is theirs as if they had been chosen: the step says *This step is assigned to you.* to them.

After **Save the routing**, the claim is under **Waiting on you** for the adjuster it names, or, when it names nobody,
for every adjuster of its region, and nobody else. Under its link the forms list says which: *Assigned to you*, or *Not
taken yet*, and the home page adds the same to the step, *(assigned to you)* or *(not taken yet)*. On a claim not taken
yet, **Assess the claim** has the button **Take it** under the line saying whom it waits on, and once it is pressed the
step is the adjuster's to fill in, with the line *This step is assigned to you.* and the button **Give it back**. The
forms list shows the adjuster it names under **Adjuster**, and, while the assessment waits on them, says so to everyone
else in the claim's **Workflows** column: *Waiting on Ash Adjuster*. The link **Next: Assess the claim** opens the next
step: **Outcome**, **Reasons**, and, once the outcome is **Pay the claim**, **Amount to pay (dollars)**; and **Finished
with assessment**. The claim's status is **Needs Review**. Any other adjuster can read the step and not fill it in, and
above it the step says whom it waits on: *The claim's adjuster assesses it.*, or *An adjuster of the claim's region
assesses it.*

A vehicle claim is different until its vehicle is inspected. Its **Assess the claim** says *A vehicle claim is assessed
once its vehicle is inspected. Record the inspection first.* in place of the fields, and the claim is under **Waiting on
you** for **Record the inspection**, not for the assessment. In the forms list, the claim's **Workflows** column gives
the same note under **Settlement** as the reason it waits. Once the inspection is saved, the assessment opens as above,
and the claim is under **Waiting on you** for it. An injury claim never waits.

With **Finished with assessment** left empty, or set to **No**, **Save the assessment** saves a draft. The claim is still
under the adjuster's **Waiting on you**, and the step can be changed and saved again.

With it set to **Yes**, **Save the assessment** finishes the step, which is then read-only and says *Nothing more is
needed on this step*, and the assessment has two lines the adjuster did not type, **Over the adjusters' limit** and
**Assessed by**, with their name. The next step, **Approve the outcome**, is grayed out for them. The claim's
**Settlement** link in the forms list opens it, and it says *You assessed this claim, so someone else approves its
outcome.* For $5,000 or less the claim is under every other adjuster's **Waiting on you**, and for them the step shows
the claim, its assessment, and the button **Approve the outcome**, which asks the adjuster to confirm. For more, in
place of the button it says *A claims manager approves the outcome, since it pays more than $5,000.*

## What the claims manager sees

A claims manager may route a claim too, and is the only one who can route it again: opening **Route the claim** on a
claim already routed and choosing another adjuster, or another region, gives it to them. A claim nobody has started on is under the manager's
**Waiting on you** until it is routed.

A claims manager's home page lists each payment over $5,000 under **Waiting on you**, such as *INC-20261124-003 —
Approve the outcome*. Opening it shows what the adjuster saw, with the button. Once it is pressed the step says who
approved it, and the claim's status is **Finished**.

To have an assessment done over, the manager opens the claim's **Raw edit**, sets **Finished with assessment** to
**No**, checks **Override the lock**, and says why in the box that appears. After **Save changes** the claim is back
under its adjuster's **Waiting on you**, at **Assess the claim**.

On a settled claim's **Raw edit**, the page says what a change would do before it is saved: *Saving a change to
Filing, Incident, Evidence, or Assessment reverses “Approve the outcome”, which then has to be given again.* After the
save, **Approve the outcome** says who reversed it and what they changed, such as *Approval reversed by Mo Manager
on 2026-12-08: Assessment was changed.*, and waits to be given again.

## What the policyholder sees

The policyholder sees the settlement muted in the forms list until it has started, with *Waiting on someone else* under
it. They can open it and read it, and the approval step tells them that the outcome waits for approval. Once it is
approved they see who approved it, and the claim's status is **Finished**.

Next: [Vehicle inspection](inspection.md).
