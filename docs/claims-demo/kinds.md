[← Reporting an incident](reporting.md) · [Contents](README.md#the-pages)

# Kinds of claim

An accident on the road and a burst pipe are both claims, but an adjuster needs to know different things about each:
which vehicles were involved, or what was damaged and whether it is safe now. The demo asks for them with **form
types**. A form type is a kind of form that a client defines, with the traits a form of that kind collects. Every claim
has one, the kind of incident, chosen as the report is filed, and the report then asks the questions of that kind.

Four pieces of configuration go into it, all in the `base` bundle:

- [the kinds](#kinds), one form type each;
- [the traits of each kind's questions](#each-kinds-questions);
- [the words the forms use for a claim's kind](#the-kinds-words);
- [the columns that show the kind](#the-kind-in-the-forms-list-and-the-register), in the forms list and the register.

The two workflows that take the report and correct it each ask for the kind with one more key, as [Collecting a
kind's questions](#collecting-a-kinds-questions) explains. A kind can also decide which steps a claim has: the [vehicle
inspection](inspection.md) is for vehicle claims only.

## Kinds

The `kdr:ftypeDef` slot lists the client's form types:

<!-- kdr-doc: bundle=base pointer=/kdr:ftypeDef -->
```json
[
  {
    "ftypeId": "vehicle",
    "label": "Vehicle",
    "description": "A road accident, or damage to a vehicle.",
    "traits": [{ "traitId": "vehicles", "required": true }],
    "mayLeave": true
  },
  {
    "ftypeId": "property",
    "label": "Property",
    "description": "Damage to a home or a building, or to what is in it.",
    "traits": [{ "traitId": "damage", "required": true }],
    "mayLeave": true
  },
  {
    "ftypeId": "injury",
    "label": "Injury",
    "description": "Someone hurt.",
    "traits": [{ "traitId": "injuries", "required": true }],
    "mayLeave": true
  },
  {
    "ftypeId": "other",
    "label": "Something else",
    "description": "Anything the others do not cover. It asks no more questions.",
    "mayLeave": true
  }
]
```

| Key | What it means |
| --- | --- |
| `ftypeId` | The kind's id. A claim has it stored as its type. |
| `label` | What the kind is called where a claim's kind is chosen, and in the forms list and the register. |
| `description` | What a claim of the kind is, for whoever reads the configuration. |
| `traits` | The traits a claim of the kind collects, in order, each with whether it is required. |
| `mayLeave` | Whether a claim of the kind may be changed to another kind once it is saved. |

**Something else lists no traits.** It is a kind that only classifies. A claim of that kind is asked nothing more than
every claim is.

**A kind can be corrected.** Each kind has `mayLeave` set to `true`, so a policyholder who chose the wrong one can
change it on the claim's own page. Left out, `mayLeave` is `false`, and a claim's kind is settled once its report is
filed: the form then says, as the kind is chosen, that it cannot be changed later. The demo allows a change because the
wrong kind is the likeliest mistake on a report, and a claim's answers for the kind it leaves stay stored, unasked.

A form type can also say who may give a form that type, with a `setWhen` expression over the facts of whoever is
saving. None of the demo's kinds needs one, since every policyholder may report any kind.

## Each kind's questions

The vehicle kind's trait asks about the policyholder's vehicle and the others involved:

<!-- kdr-doc: bundle=base pointer=/kdr:traitDef/6 -->
```json
{
  "traitId": "vehicles",
  "typeName": "client.claimsdemo.VehiclesEntry",
  "description": "The vehicles involved.",
  "appliesTo": ["formDoc"],
  "dataSchema": {
    "type": "object",
    "title": "Vehicles",
    "properties": {
      "yourVehicle": {
        "type": "string",
        "title": "Your vehicle",
        "description": "Its year, make, and model, and its license plate.",
        "g-outerWhitespace": "trim"
      },
      "drivable": {
        "type": "boolean",
        "title": "Can it still be driven?",
        "description": "Leave it clear if you are not sure.",
        "default": false
      },
      "otherVehicles": {
        "type": "integer",
        "title": "How many other vehicles were involved?",
        "description": "None, if yours was the only one.",
        "minimum": 0,
        "maximum": 20
      }
    },
    "required": ["yourVehicle", "drivable", "otherVehicles"]
  }
}
```

The property kind's asks what was damaged:

<!-- kdr-doc: bundle=base pointer=/kdr:traitDef/7 -->
```json
{
  "traitId": "damage",
  "typeName": "client.claimsdemo.DamageEntry",
  "description": "What was damaged.",
  "appliesTo": ["formDoc"],
  "dataSchema": {
    "type": "object",
    "title": "Damage",
    "properties": {
      "damaged": {
        "type": "string",
        "title": "What was damaged?",
        "description": "Each thing, and how badly.",
        "g-longText": true,
        "g-outerWhitespace": "trim"
      },
      "estimate": {
        "type": "integer",
        "title": "What do you think repairs will cost?",
        "description": "A rough figure, in whole dollars. Leave it empty if you have no idea.",
        "minimum": 1,
        "maximum": 250000
      },
      "secured": {
        "type": "boolean",
        "title": "Is the property secure now?",
        "description": "Locked, covered, or otherwise safe from more damage.",
        "default": false
      }
    },
    "required": ["damaged", "secured"]
  }
}
```

The injury kind's asks who was hurt:

<!-- kdr-doc: bundle=base pointer=/kdr:traitDef/8 -->
```json
{
  "traitId": "injuries",
  "typeName": "client.claimsdemo.InjuriesEntry",
  "description": "Who was hurt, and their treatment.",
  "appliesTo": ["formDoc"],
  "dataSchema": {
    "type": "object",
    "title": "Injuries",
    "properties": {
      "injured": {
        "type": "string",
        "title": "Who was hurt?",
        "description": "Their names, or how they were involved if you do not know them.",
        "g-outerWhitespace": "trim"
      },
      "details": {
        "type": "string",
        "title": "What are the injuries?",
        "description": "As far as you know them.",
        "g-longText": true,
        "g-outerWhitespace": "trim"
      },
      "treated": {
        "type": "boolean",
        "title": "Was anyone treated?",
        "description": "By a doctor, a hospital, or an ambulance crew.",
        "default": false
      },
      "treatedAt": {
        "type": "string",
        "title": "Where were they treated?",
        "description": "A hospital or clinic, and its town.",
        "g-outerWhitespace": "trim"
      }
    },
    "required": ["injured", "details", "treated"],
    "if": {
      "properties": {
        "treated": { "const": true }
      },
      "required": ["treated"]
    },
    "then": { "required": ["treatedAt"] },
    "else": {
      "not": { "required": ["treatedAt"] }
    }
  }
}
```

They are ordinary traits, explained on the conference demo's [core details
page](../demo-client/talk-core-details.md#traits). Three things here are worth a word.

**A yes or no starts at No.** Each yes-or-no field has a `default` of `false`, so the form draws it as a box left
clear, and a report filed without ticking it says No. Without a default, a required yes or no starts unanswered, and
saying No would take ticking the box and clearing it again.

**A question asked only on a yes.** The injury trait asks where the injured were treated only when **Was anyone
treated?** is answered **Yes**. Its `if`, `then`, and `else` say so: when `treated` is `true`, `treatedAt` is required,
and otherwise it is not there at all. The form shows the field only while it applies. The
[assessment](settlement.md#the-assessment-trait) asks for an amount the same way.

**A kind's traits are a form's like any other.** Nothing about a trait says which kind it belongs to: the kind lists it.
A claim may even hold a trait its kind does not list, which is what happens when its kind is changed.

## The kind's words

A claim's kind is stored in a trait the platform defines, `kdr:ftype`, which a client has as soon as it defines a
form type. The platform calls it **Form type**, with one field, **Type**, whose choices are the client's form types.
The demo calls it something a policyholder would recognize, with an entry in the `kdr:schemaDef` slot of its `base`
bundle:

<!-- kdr-doc: bundle=base pointer=/kdr:schemaDef/0 -->
```json
{
  "typeName": "kdr.core.FTypeData",
  "schema": {
    "g-layout": {
      "$comment": "The platform's form type, as the demo's forms show it.",
      "label": "Kind of incident",
      "schemaFields": [
        {
          "field": "ftype",
          "label": "What kind of incident was it?",
          "description": "Choose the closest. The questions at the end follow from it."
        }
      ]
    }
  }
}
```

The entry's `typeName` is the trait's data type: the platform's namespace, `kdr.core`, then `FTypeData`. An entry that
names one of the platform's types changes it for this client alone. This one gives it a field layout, `g-layout`, with
a `label` for the trait's section and words of its own for its one field (see [Field
layouts](../demo-client/reference.md#field-layouts)). The conference demo renames the platform's name trait the same
way, in [Creating a talk](../demo-client/create-talk.md#the-traits-name).

## Collecting a kind's questions

The report's task lists `kdr:ftype` first, so the kind is the first thing asked, and says `"ftypeTraits": true`:

<!-- kdr-doc: bundle=reportIncident pointer=/kdr:workflowDef/0/definition/tasks/0 -->
```json
{
  "id": "describe",
  "label": "What happened",
  "traits": [
    { "traitId": "kdr:ftype", "required": true },
    { "traitId": "incident", "required": true },
    { "traitId": "reporter", "required": true },
    { "traitId": "filing", "required": false }
  ],
  "ftypeTraits": true,
  "functions": [
    { "fn": "prefillFromOwner", "userAttribute": "name", "targetTrait": "reporter", "targetValuePath": "name" }
  ],
  "saves": [{ "id": "file", "label": "File the report", "kind": "create" }]
}
```

With `ftypeTraits`, a task also collects the traits of its form's kind, after those it lists. So the questions of the
kind come at the end of the report, after **Reported by**. Choosing a kind redraws the form with that kind's
questions, and one save stores the kind and its answers together. A report of a kind whose questions are not answered
is not filed, as a report missing any required trait is not.

The [correction workflow](reporting.md#correcting-a-report) does the same, after the incident's number, so a claim's
own page shows its kind's answers, and changing the kind there asks the new kind's questions. Only a creation or core
details workflow's task can say `ftypeTraits`, and only one task of each.

## The kind in the forms list and the register

The forms list's **Kind** column takes its value from the `kdr:ftype` trait:

<!-- kdr-doc: bundle=base pointer=/kdr:usageDef/1 -->
```json
{ "traitId": "kdr:ftype", "columnId": "kind", "label": "Kind", "display": "${ftype}", "substring": false }
```

The trait's one field is `ftype`, which holds the kind's id, and the list shows each by its label, **Vehicle**, as it
does any field with choices. A search for a kind finds it by either. The claims register's **Kind** column takes its
value from the same field, with the path `form.kdr:ftype.ftype`, and groups by it (see [The claims
register](register.md)).

## What the policyholder sees

The **Report an incident** page opens with a section, **Kind of incident**, whose one field asks **What kind of
incident was it?** Below it are **Incident** and **Reported by**.

Choosing **Vehicle** adds a section at the end, **Vehicles**, with its three questions. Choosing **Property** in its
place swaps it for **Damage**, and **Something else** removes it. Nothing is saved until **File the report**, which
refuses a report whose kind's questions are not answered, and marks what is missing.

A link can make the choice ahead. The address `/wa/forms/new?ftype=vehicle` opens the report with **Vehicle** chosen,
which a client's own site could link to as "Report a road accident".

In the forms list, the claim's **Kind** reads **Vehicle**. On the claim's own page, its kind can be changed: after
**Edit**, choosing **Injury** asks the questions of an injury, and **Save** stores the new kind with its answers.

Next: [Numbering incidents](numbering.md).
