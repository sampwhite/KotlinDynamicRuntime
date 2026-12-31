# When values and state change

A person types an answer. Before it is stored it may be trimmed or converted, given a default, or used to compute another
value. Once it is stored, the form's state is worked out from it: whether the form is complete, which facts hold of it, and
which workflow step it waits on. Each of these is simple by itself. What surprises people is how they combine with something
that happens later: somebody edits another part of the form, a rule changes, or the nightly recompute runs.

This page says what the platform does today in the cases that come up most, why, and how to configure a client so that they
cause no trouble. It is for whoever configures a client, and for whoever changes the code that saves a form. It does not
explain how each feature works by itself. For that, see [`entry.md`](entry.md) for entries and how they are edited,
[`states.md`](states.md) for state, and the [schema dialect reference](../../reference/schema-dialect.md) for the functions
that compute values.

Each case names the tests that hold it. Each of those tests opens with its story in plain English, so they are the place to
read the details. A check (`NamedTestsTest`) fails when a test named here is renamed or loses its story.

## What is worked out, and from what

| | Worked out from | When | Worked out again by the recompute |
| --- | --- | --- | --- |
| **A default** | nothing; it is in the schema | when an entry is saved without an answer it must have | no |
| **A computed value** (`computeValue`, `summarizeTable`) | the other answers of the same entry | when that entry is saved | yes |
| **A time stamp** (`stampWhen`) | the same entry, and the clock | when a save of the entry makes its condition true | no |
| **An assigned user** (`assignUser`) | the same entry, and who is busy | when the entry is saved, and what it depends on has changed or the user no longer qualifies | no |
| **A counter's number** | the counter | when the form is created | no |
| **Derived state**: completeness, facts, workflow steps | all of the form's stored data, its recorded state, and the current configuration | after every save of the form, in the same transaction | yes |
| **Recorded state**: engagements and approvals | nothing; somebody did it | when they do it | no |

**The recompute** works out again what can be worked out again. It runs every night over every form (see
[`states.md`](states.md#derived-state-computed-and-kept-current)). It also runs when an administrator presses **Recalculate
form states**, and on the spot after a change to the configuration of a client with few forms. It takes a form's computed
values first, and its state after them.

## The rules these follow

Most of the cases below follow from these rules:

1. **A save changes only what it speaks for.** A merge speaks for the fields it sends. A replacement speaks for the whole
   entry. A form speaks for the fields it shows.
2. **Only people change answers.** A recompute never changes one.
3. **What records an event is kept.** A stamp, an assigned user, an issued number, and an approval each say that something
   happened, and nothing that happens later can work them out again.
4. **What can be worked out again follows what it is worked out from**, though not always at once: at the next save of the
   entry for a computed value, at the next save of the form for its state, and at the recompute for both.
5. **A value sent back as it was is no change.** It is compared after it has been converted, so it may come back in another
   spelling.
6. **A save answers for the problems it causes**, and not for those it finds.
7. **A rule about the form is asked of the form as it stood before the save.**

The places where a case departs from them are collected under [Where the rules stop](#where-the-rules-stop).

## Answers and defaults

### A field left out of an edit

Two groups of people fill in one long questionnaire. Group A saves its own questions. What happens to group B's answers?

**What happens.** It depends on what the save speaks for. A merge leaves every field it does not send as it was. A
replacement clears every optional field it does not send. A workflow whose layout lists its fields (an `authoritative`
layout), or a website's page that names the fields it has (`pageFields`), is in between: the fields it shows are written,
one left empty is cleared, and all others stay as they were.

**Why.** Leaving a field out may mean "I have nothing to say about it", or "there is no answer". Only the sender knows which,
so the save has to say.

**Configuring it.** When several workflows share a trait, give each an authoritative layout listing its own fields. A program
that changes one field should send a merge.

**Tests:**

- `ConditionDefaultsTest`: "a merge leaves a stored answer alone, whatever its default"
- `FieldsShownTest`: "each workflow's save writes the fields its form shows, and leaves the other workflow's answers"
- `PageFieldsTest`: "the fields a page has are written, and the others stay as stored, whatever the page thinks they
  are"
- `PageFieldsTest`: "without the page's fields an entry is replaced"

### A default is filled in over a stored answer

A refund was declined, so its `flag` says yes, where the default is no. A program corrects the amount, and sends the whole
entry back without the flag.

**What happens.** The flag becomes no. The entry is replaced, the old answer goes with it, and the field must have an answer,
so it gets its default. The program is told nothing.

**Why.** It follows from what a replacement means. It is worth its own entry because a cleared answer is noticed, and a wrong
one is not.

**Configuring it.** Where a wrong answer would matter, require the field and give it no default. A replacement that leaves it
out is then refused.

**Tests:**

- `ConditionDefaultsTest`: "a replacement that leaves an answer out stores its default over it"
- `PageFieldsTest`: "a default is not stored over an answer the page does not show"

### A default and a real answer look the same

A report has a hidden question, whether it needs a closer look, whose default is no. An administrator looks at the report and
decides that it does not.

**What happens.** The stored answer is no, as it was before. Nothing records that somebody decided it. The report's author may
still delete the report, which they could not do had the administrator said yes. An import does the same thing to a document
that says nothing: it is stored as no.

**Why.** Recording where each value came from would reach into every read and every write, for the few fields where it matters.

**Configuring it.** Where "nobody has said" and "no" are different, require the field and give it no default, or offer a third
choice, such as "not reviewed yet", and make that the default.

**Tests:**

- `HiddenDefaultsTest`: "the maker of an entry may delete it with its hidden default"
- `HiddenDefaultsTest`: "an answer that happens to be the default does not keep the entry from being deleted"
- `HiddenDefaultsTest`: "the maker of an entry may not delete it once someone has given a hidden answer"
- `ConditionDefaultsTest`: "an import stores the default too"

### A field hidden from the person saving

Only administrators see whether a report is flagged, and one has flagged it. The author cannot see that. They reword the
report and save.

**What happens.** The flag stays, whether the author's save leaves it out or sends it back as it was. An attempt to change it
is refused. When the author's own answers mean that the hidden field must now have a value, its default is stored.

**Why.** Somebody who cannot see a field cannot mean anything by leaving it out.

**Configuring it.** A field that is always required cannot be hidden from anybody. One that a condition requires can be, and
then it needs a default. Without one, somebody whose answers call for it is refused for a field they cannot see. To hide a
whole trait, use its read rule: an edit that names a trait hidden from whoever sends it is refused, whatever it would do.

**Tests:**

- `HiddenDefaultsTest`: "a save by someone not offered the field keeps its stored value"
- `HiddenDefaultsTest`: "a change of answer by someone not offered the field stores its default"
- `GatedDateWriteTest`: "a hidden day and moment sent back as stored are kept"
- `GatedDateWriteTest`: "a change to a hidden day or moment is refused"

### An answer that no longer applies

A purchase over 100 has to say why, and whether it is over 100 is computed. Somebody corrects the amount from 500 to 5, and
the reason is still filled in.

**What happens.** The platform's own forms work out for themselves that 5 is not over 100. They take the reason off the form as
the amount is typed, and leave it out of what they save. What was typed there is kept while the form is open, and comes back if
the amount goes up again. A save that does send the reason is refused, naming it, until it is cleared. That is what happens on
a page that cannot work the value out, because the value depends on the clock, say, or on an answer hidden from this person.
If the reason is on none of the page's controls, it is cleared for them, since they have no way to do it. In every case the
new amount is what counts. What the stored entry, or the page, said about the purchase being large is not asked.

**Why.** What a person wrote is not dropped without their knowing, as long as they can see it.

**Configuring it.** Show a field that depends on an answer on the same form as that answer. In a merge, send the dependent
field as null beside the answer that rules it out.

**Tests:**

- `ComputedConditionTest`: "an edit that makes a purchase large is asked for the reason, whatever was stored"
- `ComputedConditionTest`: "an edit that makes a purchase small again is refused until its reason is cleared"
- `PageValuesParityTest`: "a page and a save give the same values for the same answers"
- `StoredProblemTest`: "an edit that contradicts a stored value is refused, naming it and not the form's old problem"
- `PageFieldsTest`: "an answer that rules out a field the page does not show clears it, where it would otherwise refuse
  the save"
- `PageFieldsTest`: "a computed value that rules out a field the page does not show clears it too"
- `PageFieldsTest`: "a page that shows the field an answer rules out is refused instead"

### A value sent back unchanged

A page shows a trait that a reviewer's workflow has locked, beside one the person may edit. It sends both back.

**What happens.** The locked trait is the same as it was, so the lock has nothing to refuse, and the other is saved. An
approval that is taken back on an edit stays. An assigned user stays. Whoever saved is not added to those who wrote the entry.
Neither the order of the fields, a blank for a field with no answer, nor another spelling of the same date makes a change.

**Why.** Pages send back what they were given. If that counted as an edit, a lock on one trait would stop work on the others.

**Configuring it.** Nothing is needed.

**Tests:**

- `PageFieldsTest`: "a locked trait the visitor did not change does not refuse the save"
- `ApprovalEditTest`: "an entry sent back unchanged reverses nothing"
- `ApprovalEditTest`: "a change no approval shows reverses nothing"
- `AssignUserFlowTest`: "a date sent back as stored is no change, though the client's own endpoint coerces it (issue
  #2060)"

### A rule tightened over stored data

A note could be any length. The client now allows ten characters, and some stored notes are longer.

**What happens.** A form with a long note can still be edited. The save is refused only for a problem it causes, so somebody
may change the title, or who wrote the note. Whoever changes the note itself has to bring it within the limit, since a shorter
note that is still too long is their doing. The old problem is not forgotten: the form reads as invalid.
See [An old problem does not refuse an edit](entry.md#an-old-problem-does-not-refuse-an-edit) for the exact rule, and the few
old problems that do refuse an edit.

**Why.** The person correcting a title may not see the note, or may not know what it should say.

**Configuring it.** Put a rule in the schema if data that breaks it is wrong. Put it in the workflow's layout, as a required
field or a shorter list of choices, if it is only what you want from people now. The workflow's rule is asked of that
workflow's own saves. Data that misses it stays valid, and that workflow's task reads as unfinished.

**Tests:**

- `StoredProblemTest`: "an edit of one trait is saved while another holds an old problem, and the form then reads as
  invalid"
- `StoredProblemTest`: "the old value changed to another the rule refuses is refused, however much nearer"
- `FormRequirementsTest`: "a field the form requires is refused missing on its save, and only there"
- `FormRequirementsTest`: "data saved elsewhere that misses a form's requirements leaves that form's task unfinished"

## Computed values

### A formula is corrected after figures were stored

A total has been worked out wrongly, and the formula is corrected. Some forms were saved long ago, some have been approved,
and some are locked.

**What happens.** Nothing moves at the moment the formula changes. A stored figure is corrected when its entry is next saved,
or by the recompute. A save of another entry on the same form leaves it. Then it depends on how the entry is protected:

| The entry | At the recompute | The form then counts as |
| --- | --- | --- |
| is free | corrected | up to date |
| may not be written, by its trait's write rule | kept as it was; other entries are corrected | up to date, though it holds an old figure |
| is locked by a workflow | kept as it was; other entries are corrected | up to date, though it holds an old figure |
| was shown by an approval that does not lock it | corrected; **the approval stands** | up to date |

Once the write rule allows the entry to be written again, or the lock is gone, the form counts as out of date, and the next
recompute corrects the entry. A page that sends a protected entry back as it was does not stop the person from saving the rest.

The recompute also leaves every entry as it was when the new figures would break a rule that the old ones did not.

**Why.** A protected entry should stay as people saw it, and the rest of the form has no reason to wait for it. Approvals are
taken back when a person changes an answer, and here nobody has.

**Configuring it.** A figure that somebody signs should not move afterward. Give its trait a write rule that stops holding
once it is approved, or lock it in the workflow that approves it. Do not count on `reverseOnEdit` to notice a corrected
formula. If figures held by a write rule have to be corrected, take back the approval first. For a client that
publishes its changes, the impact report says which forms a new formula would change before it is live.

**Tests:**

- `SchemaWriteFunctionsTest`: "a changed script reaches stored forms through the recompute"
- `SchemaWriteFunctionsTest`: "the impact report says that a changed script would recompute stored values"
- `SchemaWriteFunctionsTest`: "a recompute that would itself leave a problem is left out, the values staying as stored"
- `TraitWriteRuleTest`: "a recompute leaves a held trait's computed value as it was, and refreshes the others"
- `TraitWriteRuleTest`: "a held trait sent back as it was is no change, though its computed value is out of date"
- `FormStateTimingTest`: "a recompute leaves a locked entry's computed value as it was until the lock is gone, and
  refreshes the others"
- `FormStateTimingTest`: "a locked entry sent back as it was is no change, though its computed value is out of date"
- `FormStateTimingTest`: "an approval stands when the recompute corrects a figure it approved"

### A computed value its own field does not accept

A total may be at most 50, and the items somebody enters come to 60.

**What happens.** The save is refused, on a new form and on one there is, whether or not the total is required. The message is
at the total and says what it came to: "Works out to 60. Value must be at most 50." A value that cannot be worked out at all,
such as an amount divided by a count of 0, refuses the save too. An answer that is not given yet does not: the total is left
empty until it is. A table reports its own computed columns in the same way, on the cell.

A total that was stored before the limit was set is left as it is, by the recompute and by an edit of anything the total is not
worked out from. An edit of one of its items has to keep to the limit.

**Why.** An empty total looks like work not finished yet, and nobody would know that it had come to too much. The person who
entered the items can correct them, and an edit that leaves the items alone did not cause the problem.

**Configuring it.** A form that people fill in does not show a computed field, unless it sums up a grid on the form, so the
message appears beside Save, under the field's label. Give the field a message of its own that says which answers to look at.
Where a value of 0 is an ordinary answer, have the formula allow for it: `count > 0 ? amount / count : null`. That formula, too,
leaves the field empty until there is a count.

**Tests:**

- `SchemaWriteFunctionsTest`: "a computed total over its limit refuses the save, saying what it came to"
- `SchemaWriteFunctionsTest`: "a computed value that cannot be worked out refuses the save"
- `SchemaWriteFunctionsTest`: "a total a new limit no longer takes is left as stored until somebody changes what it is worked
  out from"
- `SchFunctionsTest`: "a value the target's type does not take is cleared, and is a fault saying what it came to"
- `SchFunctionsTest`: "a formula that asks about an answer not given yet waits for it"
- `DataTableTest`: "aComputedCellItsColumnCannotHoldIsAProblem"

## What records an event

### A counter's number, on a create and on an edit

A clerk creates a receipt without a number. Later they add a receipt to a form that had none.

**What happens.** A create is given the next number, whichever way the form is made, if the form's answers call for one. A
create that is refused uses up no number. An edit is given none. If the number is required, the save is refused unless it
brings a number the counter has issued, with the token that proves it. The platform's own pages ask for one first.

**Why.** On a create, everything is checked before a number is taken. An edit works on a form that others may be changing, and
does not yet take numbers.

**Configuring it.** Put a numbered trait on the form that creates it. A program that adds one to an existing form has to ask
the counter for a number first.

**Tests:**

- `FormCountersTest`: "a create leaving a counter's field out is given the next id, on each create path, and answers
  with it"
- `FormCountersTest`: "a create refused by its check uses up no id"
- `FormCountersTest`: "an edit adding a counter's field still sends an issued id with its token"

### A mistake has already earned a number

A job over 100 is given a permit number. Somebody typed 500 where they meant 50, and the form was saved.

**What happens.** The number never changes and never goes away. It also holds the answer that called for it: 500 can become
600, which still needs a permit, but it cannot become 50, whatever the person sends and whoever they are.

**Why.** Others may have written the number down, or acted on it. Nothing that happens on the form can take that back.

**Configuring it.** The mistake was to issue the number before anybody had stood by the data. **A number that others will act on
belongs in a trait of its own, issued after an approval that locks the data.** The approval may be the form owner's own, with
words that ask them to check the data, and say that it cannot be changed afterward. The number has to be in a trait of its
own, because a condition works only within a trait. Beside the amount, it would still hold the amount.

**Tests:**

- `ComputedConditionTest`: "a stored counter's number holds its form to the answer that asked for it, computed or not"
- `ComputedConditionTest`: "the answer behind a stored number may change while it still asks for one"
- `FormCountersTest`: "a stored id does not change, and the rest of the entry still does"
- `TraitWriteRuleTest`: "the trait is written only while the form is approved"

### A time stamp that is kept, cleared, and set again

A client's form has a trait with a yes-or-no question, "Released?", that somebody answers on the form. The question is the
client's own. The platform has no state called "released", and no fact is worked out here. Beside the question, the trait has a
computed field, `releasedAt`, with `stampWhen` on the condition that the answer is yes. Somebody answers yes, others edit the
form several times, the answer is changed to no, and later to yes again.

**What happens.** The stamp is the time of the save that changed the answer to yes. It is kept as long as the answer stays yes,
whatever the edits leave out or send. It is cleared when the answer becomes no, and set to the new time when it becomes yes
again. The first time is not kept. Where the answer is already yes and there is no stamp, as on a form older than the stamp,
it stays blank. Neither the recompute nor an edit of something else sets it.

The condition may also read a computed value. A corrected formula that makes it true sets no stamp, whether the recompute or an
edit comes first. One that makes it no longer true clears the stamp. Where a computed value calls for another field, and that
field has a default, the condition may read the default too: the save that fills it in sets the stamp.

**Why.** The stamp says since when something has been true. Only a save that makes it true can say so. Any other time would
look like a real one and be wrong, and nobody could correct it, since a stamp that is sent is ignored.

**Configuring it.** If the first time matters too, ask for it in an ordinary field. When a stamp is added to a trait that already
has data, expect it to be blank on every form whose answer is already yes, until the answer is changed to no and back again. An
imported form is a new one here, so if its answer is yes, its stamp is the time of the import. If people know the real dates, give
the trait an ordinary date field for them.

**Tests:**

- `StampWhenFlowTest`: "a creation save stamps the release, and a sent stamp is ignored"
- `StampWhenFlowTest`: "the stamp is kept through edits that leave it out or send another"
- `StampWhenFlowTest`: "the stamp is cleared on unrelease"
- `StampWhenFlowTest`: "released again later: the new time, not the first one"
- `StampWhenFlowTest`: "a recompute keeps the stamp, and finds the form current"
- `StampWhenFlowTest`: "what was true before the stamp existed stays without one, until it is made true again"
- `StampWhenFlowTest`: "an imported form is stamped with the time of the import"
- `StampWhenFlowTest`: "a default that only the configuration has added is given no time by the recompute"
- `ComputedConditionTest`: "what is worked out from a default that a computed value asks for is stored by the same save"
- `PageFieldsTest`: "a field cleared by a computed value is gone for a time stamp that asks about it"

### An assigned user who no longer qualifies

A claim goes to whichever of its region's adjusters has the least open work (`assignUser`). Cara has it. Then Cara leaves the
region, or the claim moves to another one, or Cara gives it back.

**What happens.** Nothing changes by itself: Cara keeps the claim until somebody edits the entry. The next edit that changes
anything in it, even only the due date, gives it to an adjuster who qualifies, or to nobody if there is none. Somebody who
still qualifies keeps it, however busy they are. Once the claim has been given back, or if nobody qualified at first, later
edits name nobody until something the choice depends on changes, such as the region. The recompute never names or replaces
anybody.

**Why.** People rely on who has the work, so it moves only when somebody works on the entry, and not overnight.

**Configuring it.** `assignUser` can have a condition, such as a yes-or-no question of the client's own. While it is not met,
nobody is named or replaced. Where work must not change hands without notice, let people turn it off, or leave the function
out and have a manager choose.

**Tests:**

- `AssignUserFlowTest`: "a named user who still qualifies is kept"
- `AssignUserFlowTest`: "a user of the old region is replaced when the claim moves"
- `AssignUserFlowTest`: "an edit of anything else replaces a user who no longer qualifies"
- `AssignUserFlowTest`: "a field given back stays clear through later edits, until the claim is routed again"
- `AssignUserFlowTest`: "a recompute, or a save changing nothing, names nobody new"

## The form's state

### State follows the save

A buyer raises a small purchase to a large one. Large purchases are listed for a manager, by a fact about the form.

**What happens.** The save works out the purchase's size from the amount, stores both, and then works out the facts from what
is stored, before it answers. It makes no difference whether the save came from a workflow, the raw editor, or a program.
Completeness, validity, and the step each workflow waits on follow in the same way.

**Why.** The data and the state are stored together or not at all, so nothing can read one without the other.

**Configuring it.** A fact may be worked out from a computed value. Nothing else is needed for it to follow. A computed value
cannot read a fact, or another entry: it sees only its own entry.

**Tests:**

- `FormStateTimingTest`: "a fact worked out from a computed value follows the save that changes it"
- `CfactCalcTest`: "a later edit recomputes the derived cfacts from the new data"
- `CoreDetailsEditTest`: "a raw patch that completes the core details refreshes core details state -- not only the core
  details save (#675)"

### A save cannot satisfy a rule and rely on it

Only a large purchase may be given a reason, by the trait's write rule. The buyer sends the larger amount and the reason in one
save.

**What happens.** The save is refused, all of it. Saved one after the other, both go through.

**Why.** The rule is asked of the form as it stood before the save. Otherwise, anybody could satisfy a rule for themselves in
the save it is there to stop. Locks, read rules, and the approvals a save would take back are judged in the same way. A
condition within one entry (`presentWhen`) is different. It is part of the schema, and is asked of the entry as it will be
stored.

**Configuring it.** Where two answers are given together, put them in one trait and use a condition. Use a write rule where the
second has to wait for something that happened earlier, such as an approval. The two then belong to different tasks.

**Tests:**

- `FormStateTimingTest`: "a save cannot make a fact true and rely on it"
- `TraitWriteRuleTest`: "a new form may not hold the trait, whichever way it is made"

### The rules change, or time passes, and nobody saves

A client adds a workflow, tightens a rule, or corrects a formula. Or a workflow's window closes at midnight. Nobody saves the
forms it applies to.

**What happens.** A form's stored state stays as it was until the form is saved or the recompute reaches it. A small client's
forms are recomputed with the change itself. A larger client's forms wait for the night. Until then, **a form's own page and the
list of forms may disagree**: the page checks the answers as it draws them, and the list reads the stored state. When a computed
value changes, the facts that depend on it follow in the same recompute.

A workflow past the end of its relevancy window is no longer worked out at all. A form that was in it keeps the state it had,
even if its answers change later.

**Why.** A change of configuration may reach thousands of forms, and the list could not be filtered quickly if it had to judge
each form as it drew it.

**Configuring it.** After a change to a client with many forms, recalculate their states from its page, or tell people that
lists and reports are right the next morning. Leave a workflow's relevancy window open for as long as its forms may still be corrected.

**Tests:**

- `FormStateTimingTest`: "a corrected formula reaches the figure, and the fact that follows it, at the recompute"
- `CoreDetailsEditTest`: "a schema narrowed after capture makes a task invalid, with the failure's friendly wording
  (#700)"
- `CoreDetailsEditTest`: "a schema narrowed after capture leaves the form listed as valid until it is next saved"
- `FormStatesRecalcTest`: "a workflow added after forms exist reaches them once their states are recalculated, and a
  second run
  finds them current"
- `FormStatesAutoRecalcTest`: "a workflow added to a small client reaches its forms at once, and the result says so"
- `FormStatesAutoRecalcTest`: "a client holding more forms than the limit is left for the nightly run, and the result
  says how
  many and the limit"
- `WorkflowWindowsTest`: "past relevancy an engaged form's state is frozen, and an unengaged one's is gone"

### What somebody recorded is kept until somebody changes it

A reviewer approved a form's notes, and a colleague signed the form off. The owner then corrects the notes.

**What happens.** With `reverseOnEdit`, the save takes back the approval that shows the notes, and every later one. The state
worked out after the save has the form waiting on the first approval again, no longer finished, and without the facts the
approvals gave. Without `reverseOnEdit`, the approvals stay. A recompute takes back nothing, whatever it changes.

**Why.** An approval says what a person did. It cannot be worked out from the data, so only an act ends it: an edit by a person,
a reversal, or taking the form out of the workflow.

**Configuring it.** Use `reverseOnEdit` where an approval is of what the form says. Use a lock where the data should not change
at all once it is approved.

**Tests:**

- `ApprovalEditTest`: "a change to what an approval shows reverses it and every later one, whoever saves, and says what
  changed"
- `FormStateTimingTest`: "an approval stands when the recompute corrects a figure it approved"

## Where the rules stop

In the cases above, the platform departs from its own rules in a few places, or picks one of two things that different uses
would want. They are collected here. Each has a link to its case, which says how to configure a client for it, and the test
that shows it.

- **An edit of anything else can replace an assigned user.** Rule 3 would keep them. An edit that only moves a due date
  replaces somebody who no longer qualifies. See
  [An assigned user who no longer qualifies](#an-assigned-user-who-no-longer-qualifies).
  - `AssignUserFlowTest`: "an edit of anything else replaces a user who no longer qualifies"
- **A figure held by a write rule or a lock counts as up to date.** By rule 4 it is not, since the formula would now give
  another. See [A formula is corrected](#a-formula-is-corrected-after-figures-were-stored).
  - `TraitWriteRuleTest`: "a recompute leaves a held trait's computed value as it was, and refreshes the others"
  - `FormStateTimingTest`: "a recompute leaves a locked entry's computed value as it was until the lock is gone, and
    refreshes the others"
- **An approval stands over a figure the recompute has corrected.** Rule 3 keeps the approval and rule 4 corrects the figure,
  so the approval is now of a figure that nobody approved. See
  [A formula is corrected](#a-formula-is-corrected-after-figures-were-stored).
  - `FormStateTimingTest`: "an approval stands when the recompute corrects a figure it approved"
- **An edit is given no counter number**, while a create is. See
  [A counter's number](#a-counters-number-on-a-create-and-on-an-edit).
  - `FormCountersTest`: "an edit adding a counter's field still sends an issued id with its token"
