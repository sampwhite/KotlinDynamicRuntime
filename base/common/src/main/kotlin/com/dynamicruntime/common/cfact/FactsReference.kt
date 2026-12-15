@file:Suppress("MarkdownUnresolvedFileReference")

package com.dynamicruntime.common.cfact

import com.dynamicruntime.common.assistant.ASST
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.workflow.CFU
import com.dynamicruntime.common.gedra.workflow.CFV
import com.dynamicruntime.common.gedra.workflow.CFactPlace
import com.dynamicruntime.common.gedra.workflow.RCF
import com.dynamicruntime.common.gedra.workflow.UIF
import com.dynamicruntime.common.gedra.workflow.ULH
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WfApproval
import com.dynamicruntime.common.page.PGW
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.uiblock.UIB
import com.dynamicruntime.common.gedra.workflow.CFD as ComputeFacts

/**
 * The **facts reference** (issue #1561): what a cfact is, where one comes from, the places a client's configuration
 * tests one, and the syntax of a test -- which is not the `${…}` expression language -- then every fact `base:common`
 * declares, by group. A Markdown document served on the Documents page to anyone, signed in or not, and readable by the
 * assistant's `read_doc`.
 *
 * The list is made from the declarations themselves: [addCommonCFacts] run into a collector of its own, which is the
 * same call `CommonComponent` declares them with, so a fact declared beside the others is listed with its description
 * and whether it reaches the page. Depends on nothing but code, as a generated document must -- which is why a fact an
 * optional component declares (the assistant's) is named in the prose rather than listed: it is not on every node.
 *
 * The live counterpart is `renderCFactReference`, an operator's view of every fact one client knows, with whether each
 * is present for them now. A client's own facts are its configuration, and are listed only there.
 *
 * One Markdown literal, as the other generated references are: `$${…}` substitutes, and a single `${…}` is the page's
 * own text. It sits at the margin because `trimIndent` runs after substitution, where a table's lines would defeat it.
 */
fun factsMarkdown(): String =
    // language=Markdown
    $$"""# Facts

A **fact** is a yes-or-no statement about the request, a task, or a form: the caller is signed in, a task is the next
one to do, a form's core details are complete. A fact is present or absent, and never holds a value. A client's configuration
tests facts to decide who sees a menu entry or a field, who may save a task, and which forms a workflow takes. This
page says where facts come from and how a test is written, and lists the facts the platform declares. The list is made
from the declarations themselves.

## Where facts come from

- **The request.** For every request, the platform works out facts about the caller and the node: whether the caller
  is signed in, how far their administration reaches, and whether the node is a test instance.
- **A task.** As a task is shown, the platform works out facts about it, such as whether it is the one to do next
  (`$${WFC.isCta}`). A task's own functions add facts about the person looking at it: `$${ULH.fn}` gives
  `$${WFC.reviewer}` to a user with the label it names. Every task of a workflow also has the fact of each approval
  the workflow was given, so a later task can wait on an earlier approval.
- **A form.** Facts about a form are kept with it and worked out again whenever it is saved: whether its core details
  are complete, what the core details workflow's functions concluded from its data, and what its workflows say about
  it, such as `$${WSC.finished}`.
- **A workflow.** While a form is in a normal workflow, the workflow has facts of its own about it: what the workflow's
  functions concluded from the form's data, and the fact of each approval a reviewer gave.
- **The caller and the form.** As a form is read for someone, the platform works out whether they own it
  (`$${RCF.isOwner}`), from the form's owner and never from its data. It is never stored, so only a test about one
  person and one form sees it: it is how a step says it is the owner's turn.

A client can declare facts of its own, in the `$${CCT.cfactDef}` slot. A declaration only says that a fact exists, so
that a test may name it. Something then has to set it:

- **A `$${ComputeFacts.fn}` function** reads one field and gives the fact when the field's value is one it maps. In the
  core details workflow, the fact is the form's; in a normal workflow, it is the workflow's.
- **An approval task** names, in its `$${WFD.approval}`, the fact a reviewer's approval gives.
- **A user label.** A declaration with a `$${CCT.userLabel}` gives the fact to a caller who holds that label, for as
  long as they hold it. It is a fact about the caller, as the request's are, so it can be tested wherever those can: a
  form type's `$${FTYPE.setWhen}`, a lock's override, a task's `$${WFD.saveWhen}`. A test about the form whoever looks
  may not name it ([below](#where-you-write-a-test)). The label has to be one the client suggests.

| Key | What it means |
|---|---|
| `$${CCT.name}` | The name a test writes. A client's own is a bare name, such as `isWorkshop`; the platform's begin with `kdr:`. |
| `$${CCT.group}` | A heading the fact is listed under, for people. |
| `$${CCT.description}` | What makes the fact true. |
| `$${CCT.toFrontend}` | Whether the fact is sent to the browser with the page. Off unless set. |
| `$${CCT.userLabel}` | The user label that gives the fact, as above. Absent for a fact something else sets. |
| `$${CCT.scope}` | What the fact is about, below. Required. |

See [Workshop logistics](../demo-client/workshop-logistics.md#a-computed-fact) for a fact the core details workflow
computes, and [Committee review](../demo-client/committee-review.md) for one an approval gives.

## What a fact is about

Every fact declares its **scope**: what it is about. The scope decides what may give the fact, and which tests may name
it, and both are checked when the configuration is: a fact given by something of another scope, or a test naming a
fact its place never sees, is refused, since the test could never be judged on it.

$${scopesTable()}

A step's rules see every scope, so a step can wait on what another workflow established. A workflow cannot see another
workflow's own facts, so it says what the form should know with a `$${WFD.formFacts}` rule: when its `$${WFD.kWhen}`
holds, the workflow gives the form the rule's fact, which is then about the form. See [Vehicle
inspection](../claims-demo/inspection.md#workflow) for a workflow that tells another one the form is ready for it.

## Where you write a test

What a test can see depends on where it is written.

$${placesTable()}

Some tests are about the form whoever looks: an eligibility test, a form-fact rule, a lock's condition, and a trait's
`$${CCT.writeWhen}`. None of them may name a fact about the caller, whether one of the platform's, such as
`$${CFACTS.loggedIn}`, or one a user label gives. "Only a reviewer's forms enter this workflow" can't be an eligibility
test, for example, since its answer would change with whoever looked. They may not name `$${RCF.isOwner}` either, which is
about one person and one form. A lock's override and a form type's `$${FTYPE.setWhen}` are about whoever is writing, so
they may name a fact about the caller, but not `$${RCF.isOwner}`. A test that breaks this is refused when its
configuration is checked.

A trait's `$${CCT.writeWhen}` and a workflow's lock both keep a trait as it is, for different reasons. A lock belongs to a
workflow: it holds only while the form is in the workflow, and lets through whoever may save the task the trait belongs to.
A `$${CCT.writeWhen}` belongs to the trait: it says what has to be true of the form first, such as an approval's fact, and so
holds on a form no workflow has started on. Use a lock for "nobody changes this while it is being reviewed", and a
`$${CCT.writeWhen}` for "this is set only once the form is approved".

A trait's `$${CCT.readWhen}` says who is given the trait at all: a reviewer's private notes, say, with
`$${CCT.readWhen}` naming a fact a user label gives. A caller it leaves out gets the form without the trait, and may not
write it. It covers the whole trait, so a private note is a trait of its own. It hides the entry, not what is worked out
from it: a fact a function concludes from a hidden trait is the form's, and another rule, a list column, or a report can
still show it, which gives the value away. Keeping such a fact from those who may not read the trait is the
configuration's to do. The list of forms leaves the trait out too: its column is empty for such a caller, and a search,
a sort, or a field's suggestions find nothing by its value, and a step assigned to the user it names does not say who.
A file only the trait links is not read through the form either, nor directly by anyone but its uploader and the
client's administrators.

## How a test is written

A test is not an [expression](expressions.md). It has no `${` and `}`, and no values to compare: it names facts, and
joins them.

| Write | Means |
|---|---|
| `$${CFACTS.loggedIn}` | The fact is present. |
| `a$${CFACT.and}b` | Both: every part is present. |
| `a\$${CFACT.or}b` | Either: at least one part is present. |
| `$${CFACT.not}a` | Not: the part is absent. |
| `(a$${CFACT.and}b)\$${CFACT.or}c` | Grouping. |
| `$${CFACT.alwaysName}` | Always true. |
| `$${CFACT.neverName}` | Never true. |

- **`$${CFACT.and}` and `$${CFACT.or}` are not mixed without parentheses.** A test such as `a$${CFACT.and}b$${CFACT.or}c` is refused, since
  a reader would have to know which joins tighter. Write `(a$${CFACT.and}b)$${CFACT.or}c` or `a$${CFACT.and}(b$${CFACT.or}c)`.
- **Every name must be declared.** A test that names a fact nobody declared is refused when its configuration is
  checked, so a misspelling is caught at once. Otherwise `$${CFACT.not}kdr:admn` would always be true, and show something
  to everyone.
- **Prefer the positive form.** `$${CFACTS.anonymous}` says what is meant, where `$${CFACT.not}$${CFACTS.loggedIn}` says it
  by exclusion.
- **Leaving a test out means always,** where a test may be left out. An empty test is refused; write `$${CFACT.alwaysName}`
  to say so.
- **`$${CFACT.neverName}` takes something away.** A client hides one of the platform's menu entries by giving it `$${CFACT.neverName}`,
  and brings one back that a layer beneath turned off by giving it `$${CFACT.alwaysName}`.

## The platform's facts

Every deployment declares these. The last column says whether a fact is sent to the browser with the page. A field's
`$${SCH.visibleWhen}` and a page widget's `$${PGW.cfactExpression}` may name only a fact that is, and see only the
request's facts among them, so the caller's facts marked Yes are the ones they can test. Each is sent by a deliberate
choice. A client's own facts are sent only where its declaration sets `$${CCT.toFrontend}`, and are about its forms, so
a page widget's condition may not name them.

A component a deployment adds can declare facts under a name of its own, as the configuration assistant declares
`$${ASST.onCFact}`. The **Client facts** page, for a client's operators and administrators, lists every fact the client
knows, its own included, with whether each is present for them now.

$${factSections()}
"""

/**
 * The cscopes a cfact may declare (issue #2088): what each is about, what gives one, and which places see it -- the last
 * from [CFactPlace], what the load checks.
 */
private fun scopesTable(): String {
    val gives = mapOf(
        CScope.caller to "The request, and a client's `${CCT.userLabel}`.",
        CScope.task to "A task's functions, about the person looking: `${ULH.fn}`, `${CFU.fn}`, `${UIF.fn}`, and the facts " +
            "the platform works out as a task is shown.",
        CScope.engagement to "A normal workflow's `${ComputeFacts.fn}` function, an approval, and the workflow's search keyword.",
        CScope.form to "The core details workflow's `${ComputeFacts.fn}` function, and a workflow's `${WFD.formFacts}` rule.",
    )
    // The places the load checks, and for the caller's facts the ones that see the request's alone, held to it by checks
    // of their own.
    val alsoSeenBy = mapOf(
        CScope.caller to listOf(
            "a menu entry's `${UIB.cfactExpression}`", "a field's `${SCH.visibleWhen}`", "a page widget's condition",
            "a task's CTA filter",
        ),
        CScope.task to listOf("a task's CTA filter, for the facts its own functions give"),
        CScope.engagement to listOf("a trait's `${CCT.writeWhen}`"),
        CScope.form to listOf("a trait's `${CCT.writeWhen}`"),
    )
    val rows = CScope.entries.map { scope ->
        val seenBy = (CFactPlace.entries.filter { scope in it.sees }.map { it.words } + alsoSeenBy.getValue(scope)).joinToString("; ")
        "| `${scope.name}` | ${scope.words.replaceFirstChar { it.uppercase() }} | ${gives.getValue(scope)} | " +
            "${seenBy.replaceFirstChar { it.uppercase() }}. |"
    }
    return (listOf("| Scope | About | Given by | Tests that see it |", "|---|---|---|---|") + rows).joinToString("\n")
}

/** Each place a test is written: what it decides there, and which facts it sees. */
private fun placesTable(): String {
    val same = "The same as `${WFD.saveWhen}`."
    val formAndWorkflow = "The form's, and the workflow's own."
    val rows = listOf(
        Triple("A menu entry's `${UIB.cfactExpression}`", "Whether the entry is shown.", "The request's: the caller and the node."),
        Triple(
            "A field's `${SCH.visibleWhen}`, in its schema",
            "Whether the field is on the form. A write that would change a field kept off is refused.",
            "The request's, and only those sent to the browser.",
        ),
        Triple(
            "A [page widget](page-widgets.md)'s `${PGW.cfactExpression}`",
            "Whether the widget is drawn on the page. It is judged in the browser.",
            "The request's, and only those sent to the browser.",
        ),
        Triple(
            "A task's `${WFD.saveWhen}`", "Who may save the task. Without one, anyone who can see the form may.",
            "The request's, the task's, those the task's functions give the person looking, and `${RCF.isOwner}`.",
        ),
        Triple(
            "An approval's `${WFD.approveWhen}`",
            "Who may approve the task. Without one, a reviewer who does not own the form: `${WfApproval.defaultApproveWhen}`.",
            same,
        ),
        Triple(
            "A filter a task's `${CFV.fn}` or `${CFU.fn}` function gives",
            "Whom the task waits on while it is the workflow's next step. It narrows `${WFD.saveWhen}` and " +
                "`${WFD.approveWhen}`, and never widens them. Its answer for the person looking is `${WFC.passesCtaFilter}`.",
            "The request's, those the task's functions give the person looking, and `${RCF.isOwner}`: none of the " +
                "task's or the form's, so a list of forms can test it without reading them. A `${CFU.fn}` filter may also " +
                "name the client's fact that holds only for the user the form assigns the task to, and its pool fact, which " +
                "holds for every user who has the labels the form's user field requires. Any filter may name the fact a " +
                "`${UIF.fn}` function of the task holds for every user a field of the form names.",
        ),
        Triple(
            "A `${UIB.cfactExpression}` in a task's `${WFD.display}`",
            "Which of the task's displays is shown: the first whose test passes.", same,
        ),
        Triple(
            "A `${WFD.test}` in a workflow's `${WFD.eligibility}`", "Whether a form may enter the workflow.",
            "The form's alone, never the caller's, so the answer can be kept with the form.",
        ),
        Triple(
            "A `${WFD.kWhen}` in a workflow's `${WFD.formFacts}`", "Whether the workflow gives the form the rule's fact.",
            formAndWorkflow,
        ),
        Triple("A `${WFD.kWhen}` in a workflow's `${WFD.locks}`", "Whether the lock holds.", formAndWorkflow),
        Triple(
            "A lock's `${WFD.overrideWhen}`", "Who may change the locked trait anyway.", "The request's, for whoever is writing.",
        ),
        Triple(
            "A trait's `${CCT.writeWhen}`",
            "Whether the trait may be added, changed, or removed, by anyone and on every path: a page, an endpoint, a new form, " +
                "or an import. Nobody may override it.",
            "The form's, and those of every workflow it is in, as they stood before the write, so one save can't both " +
                "satisfy the rule and rely on it. A new form has none. Never the caller's, nor a task's.",
        ),
        Triple(
            "A trait's `${CCT.readWhen}`",
            "Whether the caller is given the trait's entry when they read the form, and so may write it. A client's " +
                "administrators always are.",
            "The form's, and those of every workflow it is in, and the caller's: the request's, a user label's, and " +
                "`${RCF.isOwner}`. A new form has none of its own, and its maker owns it. Never a task's.",
        ),
        Triple(
            "A form type's `${FTYPE.setWhen}`", "Who may set a form to the type.", "The request's, for whoever is writing.",
        ),
    ).map { (where, decides, sees) -> "| $where | $decides | $sees |" }
    return (listOf("| Where | What it decides | The facts it sees |", "|---|---|---|") + rows).joinToString("\n")
}

/** The platform's facts, a section for each group in the order the groups are first declared. */
private fun factSections(): String {
    val defs = SchemaCollector().also { addCommonCFacts(it) }.cfacts.values
    return defs.groupBy { it.group }.entries.joinToString("\n\n") { (group, inGroup) ->
        val rows = inGroup.map { def ->
            "| `${def.name}` | ${def.description.replace("|", "\\|")} | `${def.scope.name}` | ${if (def.toFrontend) "Yes" else "No"} |"
        }
        val header = listOf("### $group", "", "| Fact | What makes it true | Scope | Reaches the page |", "|---|---|---|---|")
        (header + rows).joinToString("\n")
    }
}
