[← Settlement](settlement.md) · [Contents](README.md#the-pages)

# Vehicle inspection

A road accident is usually settled on what an adjuster sees of the vehicle, not only on what the policyholder reported.
The demo has a step for that: an adjuster inspects the vehicle, and records what they found. It is a **normal
workflow**, like the evidence and the settlement, except that it belongs to vehicle claims alone. A property claim, an
injury, or something else does not have it at all.

Two pieces of configuration go into it:

- [the inspection trait](#trait), in the `base` bundle, which holds what the inspection found;
- [the workflow](#workflow), in the `vehicleInspection` bundle, which is bound to the vehicle
  [kind of claim](kinds.md), and which tells the claim once its vehicle is inspected, so the
  [settlement](settlement.md#a-vehicle-claim-waits-for-its-inspection) can wait for it.

## Trait

<!-- kdr-doc: bundle=base pointer=/kdr:traitDef/9 -->
```json
{
  "traitId": "inspection",
  "typeName": "client.claimsdemo.InspectionEntry",
  "description": "What an inspection of the vehicle found.",
  "appliesTo": ["formDoc"],
  "dataSchema": {
    "type": "object",
    "title": "Inspection",
    "properties": {
      "inspectedOn": {
        "type": "string",
        "format": "date",
        "title": "When was it inspected?",
        "description": "The day the vehicle was seen."
      },
      "findings": {
        "type": "string",
        "title": "What did the inspection find?",
        "description": "The damage seen, and anything that does not match the report.",
        "g-longText": true,
        "g-outerWhitespace": "trim"
      },
      "verdict": {
        "type": "string",
        "title": "Can it be repaired?",
        "description": "A total loss would cost more to repair than the vehicle is worth.",
        "g-options": [
          { "value": "repair", "label": "Yes, it can be repaired" },
          { "value": "totalLoss", "label": "No, it is a total loss" }
        ]
      },
      "estimate": {
        "type": "integer",
        "title": "What will repairs cost?",
        "description": "In whole dollars, as the inspection puts it.",
        "minimum": 1,
        "maximum": 250000
      }
    },
    "required": ["inspectedOn", "findings", "verdict"],
    "if": {
      "properties": {
        "verdict": { "const": "repair" }
      },
      "required": ["verdict"]
    },
    "then": { "required": ["estimate"] },
    "else": {
      "not": { "required": ["estimate"] }
    }
  }
}
```

Its fields are for the adjuster who did the inspection. A day is a string with the format `date`, so the form asks for
a day and no time.

**A question asked only on one answer.** A vehicle that is a total loss is not repaired, so the trait asks what repairs
will cost only once **Can it be repaired?** is answered **Yes, it can be repaired**. Its `if`, `then`, and `else` work
as the injury's do on [Kinds of claim](kinds.md#each-kinds-questions), with a choice in place of a yes or no.

**An answer the adjuster has to give.** The choice has no default, so an inspection cannot be saved until the adjuster
says which it is. That suits a judgment the claim's payment depends on, where the report's yes-or-no questions start at
No to spare the policyholder a click.

## Workflow

Here is the whole `vehicleInspection` bundle:

<!-- kdr-doc: bundle=vehicleInspection -->
```json
{
  "kdr:workflowDef": [
    {
      "workflowId": "vehicleInspection",
      "definition": {
        "workflowId": "vehicleInspection",
        "entry": "normal",
        "$comment": "For vehicle claims only. An adjuster records what an inspection of the vehicle found.",
        "label": "Vehicle inspection",
        "highlightStart": true,
        "ftypes": ["vehicle"],
        "tasks": [
          {
            "id": "inspect",
            "label": "Record the inspection",
            "traits": [{ "traitId": "inspection", "required": true }],
            "saves": [{ "id": "saveInspection", "label": "Save the inspection", "kind": "edit" }],
            "functions": [{ "fn": "userHasLabel", "label": "adjuster", "cfact": "kdr:reviewer" }],
            "saveWhen": "kdr:reviewer"
          }
        ],
        "functions": [
          {
            "fn": "computeCFactsFromData",
            "trait": "inspection",
            "op": "isInList",
            "valuePath": "verdict",
            "valueMapping": [
              { "value": "repair", "cfact": "inspectionRecorded" },
              { "value": "totalLoss", "cfact": "inspectionRecorded" }
            ]
          }
        ],
        "formFacts": [{ "cfact": "inspected", "when": "inspectionRecorded" }],
        "locks": [{ "traitId": "inspection", "when": "#always", "writableVia": "inspect" }]
      }
    }
  ]
}
```

**It is for vehicle claims only.** The workflow's `ftypes` lists the kinds of claim it is for, by id. A claim of any
other kind does not have the workflow: the forms list shows nothing of it, its page cannot be opened for that claim,
and the workflow's counts leave the claim out. Left out, as on every other workflow of the demo, `ftypes` means every
kind.

That is not what an eligibility test does. The conference demo's [workshop
logistics](../demo-client/workshop-logistics.md) is for workshops only through an eligibility test, so every other talk
is still shown the workflow, with the reason it cannot start. A form type says the workflow has nothing to do with the
form, and an eligibility test says the form is not ready for it yet:

| | A claim of another kind | A claim that fails an eligibility test |
| --- | --- | --- |
| Shown on the claim | No | Yes, with the test's explanation |
| May be started | No | No |

**An adjuster records it.** The one task runs `userHasLabel`, as the
[settlement's](settlement.md#the-assessment-is-finished) do, so `kdr:reviewer` holds for anyone with the `adjuster`
label, and its `saveWhen` asks for that fact. Any adjuster may record the inspection, whatever the claim's region, since
whoever inspected the vehicle is the one who knows what was found.
With `highlightStart`, every adjuster sees a vehicle claim nobody has inspected as theirs to start.

**It tells the claim once the vehicle is inspected.** The settlement's assessment of a vehicle claim waits for the
inspection, and a workflow sees only its own facts and the claim's, not another workflow's. So the inspection says so in
two steps. First, its `computeCFactsFromData` function, which works as the conference demo's [computed
fact](../demo-client/workshop-logistics.md#a-computed-fact) does, gives the workflow the fact `inspectionRecorded`
whenever the inspection has a verdict, either of the two. Then its `formFacts` rule gives the claim the fact `inspected`
whenever `inspectionRecorded` holds. A rule's `cfact` is the fact it gives the claim, and its `when` is a test of the
workflow's facts and the claim's, like an eligibility test.

The two facts are declared with different scopes (see [The facts](settlement.md#the-facts)): `inspectionRecorded` is
about the claim's engagement in this one workflow, so only this workflow's own tests see it, and `inspected` is about
the claim, so every workflow's tests do. The rule is what turns one into the other.

**What was found changes only through the task, while the claim is a vehicle claim.** The lock lets the inspection
trait be written only by the `inspect` task, so the policyholder cannot change it on the claim's **Raw edit**, as they
could a trait no workflow locks.

**A change of kind.** Every kind may be changed (see [Kinds](kinds.md#kinds)), and the inspection does not stop that. A
vehicle claim corrected to another kind loses the workflow, as if it had never had it, but nothing is deleted: the
inspection trait stays on the claim, and the claim's place in the workflow is kept. While the claim is of another kind
the lock is released, since a workflow the claim does not have holds nothing. Corrected back to a vehicle, the claim has
the workflow again, and the lock with it.

The claim stops being `inspected` with the change, too, since a workflow the claim does not have gives it nothing. That
does not hold up the settlement, which waits for an inspection only while the claim is about a vehicle. Corrected back
to a vehicle, the claim is `inspected` again, from the inspection it kept.

So the policyholder can change what the adjuster recorded: correct the kind away from **Vehicle**, change the inspection
on **Raw edit**, and correct the kind back. The claim then shows the changed inspection in the adjuster's step. The demo
allows it, so that a claim filed under the wrong kind can always be corrected. An insurer for whom an inspected claim's
kind is settled would add a lock on the platform's form type trait, `kdr:ftype`, so that once the inspection has started
the kind cannot change.


## What the adjuster sees

In the forms list, a vehicle claim nobody has inspected shows **Start Vehicle inspection** highlighted, beside **Start
Settlement**, and the home page lists it under **Waiting on you** with both steps, such as *INC-20261211-001 — Route the
claim; Record the inspection*. A claim of any other kind shows only the settlement and the evidence, and never waits on
anyone for an inspection.

One click starts the inspection and opens **Record the inspection**: **When was it inspected?**, **What did the
inspection find?**, and **Can it be repaired?**, which starts as *(choose)*. Choosing **Yes, it can be repaired** adds
**What will repairs cost?**, and choosing **No, it is a total loss** takes it away again. After **Save the inspection**
the page says *✓ Saved.*, the claim no longer waits on anyone for the inspection, and the step can still be changed and
saved again. The settlement's **Assess the claim**, which said the vehicle is inspected first, now opens for the claim's
adjuster, and the claim is back under their **Waiting on you**.

## What the policyholder sees

On a vehicle claim, the forms list shows **Vehicle inspection** muted, with *Waiting on someone else* under it, until an
adjuster saves it, and then **✓ Vehicle inspection**. Opening it shows what was found, read-only, under the line
*Someone else completes this step; you can see it here.*

A policyholder who corrects the claim's kind to **Injury** on the claim's own page no longer sees the inspection in the
claim's **Workflows** column. Corrected back to **Vehicle**, the claim shows **✓ Vehicle inspection** again, with what
the adjuster recorded.

Next: [The claims register](register.md).
