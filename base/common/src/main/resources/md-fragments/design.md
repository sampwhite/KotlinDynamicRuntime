/- Copy for Design View (issue #1337): for now, the "What is this?" explanations of a workflow's own copy against the
   shared definition's, and of an approval's own copy against its workflow's (issue #2102). Design View's other words are still in the webapp, and belong here as they are moved. Named
   by the shell's UI-config after the home file, since the view has no UI-config of its own. -/

/-where none: Design View's explanation, for whoever edits a workflow's layout. -/
# @ownCopy
# +whatIsThis
A field's copy (its label, description, and hint, the description shown where it is read, and, for a list, the
heading of each entry) and a section's heading and introduction come from its **shared** definition: every workflow
that shows the field shows the same words.

A workflow can have **its own** copy instead, which only its pages show while every other workflow keeps the shared
words. Edit it here, and **Reset to shared** goes back to the shared words. To change the words in every workflow,
edit the shared definition. Wording pulled from a copy file is changed at its key, and so everywhere that key is
used. For a field with a list of choices, **Choices on this form** narrows which of them this workflow offers.

What a type's layout may hold -- each field's copy, which fields a form shows and in what order, and the form's
wording -- is in [the form layouts reference](/docs/reference/form-layouts.md). The keywords a field's definition is
written in are in [the schema dialect reference](/docs/reference/schema-dialect.md).


/-where none: Design View's explanation, for whoever edits a workflow's layout. -/
# @approvalCopy
# +whatIsThis
An approval shows the traits it asks the reviewer to look at, laid out for that approval alone. A field's copy and a
section's heading and introduction start as the **workflow's**: the words the workflow's other steps show.

The approval can have **its own** copy instead, which only it shows while the workflow's other steps keep the
workflow's words. Edit it here, and **Reset to the workflow's** goes back to them. To change the words every step of
the workflow shows, edit the field where the workflow's own steps show it, and to change them in every workflow,
edit the shared definition.

What a type's layout may hold is in [the form layouts reference](/docs/reference/form-layouts.md).
