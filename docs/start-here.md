<!-- The documentation's front door (issue #1510): what to read, by what the reader wants to do. Listed first on a
     site's Documents page, and linked from the README's first screen and the home pages. A new guide joins the path
     it serves here, so this page stays the one map. Its links are repo-relative, so they work on GitHub and in the app
     alike. -->

# Start here

**Gedra** runs applications built around forms. People fill in forms, others review and approve them, and the results end
up in reports or another system: a call for talks, a grant program, a vendor's onboarding. Each such application is a
**client**: one organization's forms, workflows, people, and wording. All of it is configuration, which the client's
administrators change while the site runs, with no code to write or deploy. They can also describe what they want to an
AI assistant, which writes the configuration for them.

Gedra is the product. **KotlinDynamicRuntime** is the open-source engine it runs on, and the name of the repository that
holds the code and this documentation. [About Gedra](dynamicruntime-org/about-gedra.md) says where the names come from.

The easiest way to see it is to try it. [dynamicruntime.org](https://dynamicruntime.org) is a public reference site,
where you can register with your email address, or continue as a guest without one, join a demo as one of its people or
as the person who runs it, and make a client of your own. Everything on it is erased every month, sometimes sooner, so
nothing you do there lasts, and nothing can break anything for long. Register or continue as a guest first:
[the walk-through](walk-through.md), and the demos it takes you through, start from being signed in.

## Describe it to the AI

The quickest way to see what the site does, in about ten minutes:

1. Choose **Continue as a guest** on the home page of [dynamicruntime.org](https://dynamicruntime.org).
2. Make a client of your own, with the **Create your own client** card.
3. Open **Configuration assistant** from the menu, switch it on, and tell it what you want people to be able to do.
4. Try what it made in your client's sandbox, where nobody else sees it, and ask for changes until it is right.
5. Publish it, and open it to your client's people when you are ready for them to have it.
6. Go back to your client, create a form, and fill it in.

[The walk-through, part 1](walk-through.md#part-1-describe-it-to-the-ai), takes you through these steps one at a time,
with the words to type to the assistant.

## What to read

| You want to | Read |
| --- | --- |
| Have the site's AI assistant build what you describe | [Use the configuration assistant](#use-the-configuration-assistant) |
| Work on forms in a site somebody else runs | [Use a site](#use-a-site) |
| Set up and run a client for your organization | [Run a client](#run-a-client) |
| Run the runtime yourself, or change its code | [Build on it](#build-on-it) |
| Have a program, or an AI of your own, configure a client | [Have a program configure it](#have-a-program-configure-it) |

## Use the configuration assistant

For a person who runs a client and would rather say what it should do than work in its editors. The assistant is a part
of the site, so it needs no API key of yours. A guest can use it too.

1. **[The walk-through, part 1](walk-through.md#part-1-describe-it-to-the-ai).** On a reference site, you make a client,
   switch the assistant on, and tell it what you want in a message the page gives you. Then you try what it made,
   publish it, and use it.
2. **What to ask it for.** A workflow, the fields a form has, the wording of a page or a mail, the menu, the cards on the
   home page, the columns in the forms list, or a report. It saves what it makes as a draft that only your client's
   sandbox runs, and it never publishes. It cannot invite people, change their roles, or read what they entered in forms.
3. **[The walk-through, part 4](walk-through.md#ask-the-configuration-assistant-for-it),** where the assistant shows you
   the JSON of a workflow and explains it before it saves anything, and then adds an approval to it.
4. **[The sandbox](design/sandboxes.md#using-a-sandbox),** for how a draft is tried and published, whoever wrote it.

## Use a site

For a person who fills in forms, reviews them, or approves them.

1. **[The walk-through, part 2](walk-through.md#part-2-the-conference-demo).** On a reference site, you join the
   conference demo as a speaker, submit a talk, and answer its questions. Then you join its committee and review the
   talk you submitted. Each step says what to choose and what to type.
2. **Your home page.** In a client, your home page lists the forms **waiting on you**, each with the step that is
   yours to take, and the forms list marks a step you can take now with a highlighted button, so you do not have to
   know where to look.
3. **"What is this?"** Beside the heading of many pages in the app, this link opens a short explanation of the page:
   what a form is, which workflows it may be in, and what the sandbox is.

## Run a client

For a person who sets up a client and looks after it: its forms and workflows, its people, and its words.

1. **[The walk-through, part 3](walk-through.md#part-3-configure-it-yourself).** On a reference site, you use the
   editors of a client of your own. You open its sandbox, where changes are tried before anyone else sees them, and look
   at what the AI assistant made in part 1, if you did that part. Then you change the client's words, design the
   information a form collects, make a workflow, try it, change its form in Design View, and publish it. Last, you add a
   person, choose who sees the workflow, and read its report.
2. **The Getting started checklist,** on a new client's home page, which lists the first things a client needs before
   its people use it, and checks each one off once it is done.
3. **The "What is this?" links on your client's page.** Each panel of **My client** explains itself: the
   sandbox and publishing, the workflows, the menu, the words and images a client shows, and the rest.
4. **[What a client is](reference/what-a-client-is.md),** a client as a whole, in the order to read it: its
   definition, its people and forms, its configuration, its sandbox and publishing, and its pages.
5. **[Making changes](reference/making-changes.md),** for each kind of change to a client: the editor that makes it,
   and why an editor is preferred to writing the configuration as JSON.
6. **Guides to [the client's definition](design/client-definition.md#using-a-clients-definition),
   [the sandbox](design/sandboxes.md#using-a-sandbox), [reports](design/reporting.md#using-reports), and
   [named images](design/config-file-refs.md#using-named-images),** each at the top of its design note: what a
   definition holds and who changes each part, trying a change and publishing it, making and running a report, and
   adding an image a page shows.
7. **[The client configuration reference](reference/client-configuration.md),** for the bundle editor, which shows a
   client's whole configuration as JSON. It lists every part of the configuration and what each holds.

## Build on it

For a developer who runs the runtime, extends it, or contributes to it.

1. **[The README](../README.md#getting-started),** to set up a checkout and start a server of your own.
2. **[Extending](extending.md),** for every way a deployment, a component, or a client varies what the runtime does,
   and the rule behind them.
3. **[UI blocks](design/ui-block.md#using-ui-blocks),** for the menu and Home's cards as data: declaring a block in
   a component, or adding to the platform's.
4. **[The conference demo](demo-client/README.md),** a client built from configuration alone, its JSON explained one
   piece at a time.
5. **[The grants demo](grants-demo/README.md),** a client in its own words: every piece of copy a client is likely to
   reword, reworded theme by theme.
6. **[The claims demo](claims-demo/README.md),** a claims process: incidents numbered as they are filed, evidence, and
   approval limits by role.
7. **[The schema dialect](reference/schema-dialect.md),** for the JSON Schema keywords the runtime reads, and its own.
8. **[Deploying a lightweight node](deploy/lightweight-node.md),** to run a site of your own on one small server.
9. **[Using KDR from your own site](embed-guide.md),** for `embed.js`: registering a visitor and creating a form from a
   site built on its own stack.
10. **[Contributing](../CONTRIBUTING.md)** and **[the code guide](development/code-guide.md),** before you change the
   code. The README lists [the design documents](../README.md#design-documents) behind each part.

## Have a program configure it

For a program, or an AI of your own that works from outside the site, given the site's address and an API key. A guest
cannot have a key, so register with your email address to make one. For the AI that is part of the site, see
[Use the configuration assistant](#use-the-configuration-assistant).

1. **[Using the API](api-guide.md),** which is all a program needs: what a client is made of, what every call has in
   common, and a recipe for each job. A site serves it to programs at `/st/api/doc/api-guide`, and its endpoint catalog
   names that address.
2. **[API keys and access tokens](api-keys-and-tokens.md),** for how a key is made, used, and limited.
3. **[The walk-through, part 4](walk-through.md#part-4-for-developers),** in which you work with a workflow's JSON, and
   then make a key that lets a program, or an AI outside the site, make a change through the API.
4. **[What a client is](reference/what-a-client-is.md),** a client as a whole, in the order to read it: what to
   know before configuring one.
5. **[Making changes](reference/making-changes.md),** for each kind of change to a client, the editor and endpoint that
   make it, and the site's configuration assistant's tool. Read it before writing a client's configuration as JSON.
6. **[The client configuration reference](reference/client-configuration.md),** for every part of a client's
   configuration.
7. **[Validation messages](reference/validation-messages.md),** for every code a refused value is reported with, what
   each means, and how to give one a message of your own.
8. **[Expressions](reference/expressions.md),** for the `${…}` language that copy, columns, layouts, and computed values
   are written in, and its functions.
9. **[Facts](reference/facts.md),** for the yes-or-no facts that decide who sees a menu entry or a field, who may save a
   task, and which forms a workflow takes.
10. **[Copy](reference/copy.md),** for the Markdown that pages, mails, and labels are written in, and the fragment files
    copy is kept in.
11. **[Menu and home cards](reference/menu-and-home-cards.md),** for how a client's menu and the cards on its home
    page are changed, and every item the platform ships.
12. **[Report paths](reference/report-paths.md),** for how a report's columns name where their values come from, and
    every attribute a path can end in.
13. **[Form layouts](reference/form-layouts.md),** for what a type's layout may hold: each field's copy, which fields
    a form shows and in what order, the form's wording, and how a client's layout changes the shared one.
14. **[Roles and access](reference/roles-and-access.md),** for what each role grants, who may call each part of the
    API, whose data a caller reads, and how to ask a site why a call is refused.
15. **[The reference index](reference/README.md),** for every reference in one place, with the two a site does not
    serve: the environment variables, and every endpoint with who may call it.

Most of this documentation was written by an AI and reviewed by people;
[the README says why](../README.md#how-this-was-made).
