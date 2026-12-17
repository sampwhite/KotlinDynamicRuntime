# KotlinDynamicRuntime

![Configure, try it, publish, fill in, review, approve, and report](docs/images/overview.svg)

KotlinDynamicRuntime runs applications built around forms. People enter information, others review and approve it, and
it ends up in reports or another system: a call for talks, a grant program, a vendor's onboarding. Such an application
is not written as code. Its forms, workflows, reports, and wording are configuration: data, with the information a
form collects described in JSON Schema. The configuration changes while the site runs, is tried in a sandbox first,
and reaches people when it is published. An AI assistant can do the configuring too, through a documented API.

It is open source, under the [MIT license](LICENSE), and written in Kotlin, with one code base for the server and the
browser, so the same validation runs in both.

**Try it** on [dynamicruntime.org](https://dynamicruntime.org), a public reference site: register, or continue
as a guest, and follow the walk-through your home page offers.

**[Start here](docs/start-here.md)** says what to read for what you want to do:

- [Use the configuration assistant](docs/start-here.md#use-the-configuration-assistant): describe what you want to the
  AI assistant that is part of a site, and it builds it.
- [Use a site](docs/start-here.md#use-a-site): fill in forms, review them, and approve them.
- [Run a client](docs/start-here.md#run-a-client): set up your organization's forms, workflows, and people, and look
  after them.
- [Build on it](docs/start-here.md#build-on-it): run the runtime yourself, extend it, or contribute to it.
- [Have a program configure it](docs/start-here.md#have-a-program-configure-it): give a program, or an AI of your own, a
  key.

## Background

The proposal for this project is
[Kotlin, KMP, JSON Schema, SDUI, and Claude — the AI's rewrite](https://gyassa.com/personal/kdr-project-ai.html).
The coding philosophy and conventions for the project are described in
[`docs/development/code-guide.md`](docs/development/code-guide.md).

Many applications are built from this one runtime. How a deployment, a component, or a client varies what it does --
and the rule that keeps those variations out of the core -- is mapped in [`docs/extending.md`](docs/extending.md).

## How this was made

Claude, an AI model, wrote most of this repository: the code, and most of the documentation's prose, including the
words the app shows. People chose what to build, made the design decisions, reviewed each change, tested it, and
corrected what it said. The commit history shows the split: each commit names its AI co-author, and review edits are
commits of their own.

That is deliberate. Content that turns out to have been written by AI is usually seen as a lapse. For a business tool
that has to change as fast as the business does, we think it is the goal: an AI should be able to write the forms,
workflows, wording, and documentation, and keep them current, while people decide what is right. This project tests
how far that goes, and its documentation is part of the test.

## The workspace

Two terms recur throughout this project and its documentation. The **workspace directory** is the directory
that *contains* this repository — the (non-versioned) directory that holds the per-deployment
`settings.gradle.kts`, the Gradle wrapper, the deployment configuration, and the runtime data (`h2Database/`,
`private/`, `logs/`, `fileStore/`, and `localFiles/` when a deployment keeps images a file ref names there). The **workspace** is the whole ensemble: the code and data under that directory that
together constitute a running deployment.

Tooling finds the workspace directory by walking up from its own location to the nearest ancestor that holds
a `settings.gradle.kts`; it can be set explicitly with the `KDR_WORKSPACE_DIR` environment variable (see
[Configuration](#configuration)).

## Getting started

Setup is bootstrapped by an idempotent installer, `bin/kdr-install`. It checks that a JDK 25 or newer is present,
creates the per-deployment configuration (`settings.gradle.kts` and `gradle.properties`) from the templates
if they are missing, and offers to add the command-line scripts to your `PATH`.

Run it from the **workspace directory** — the directory that **contains** your `KotlinDynamicRuntime`
checkout, where the per-deployment `settings.gradle.kts` lives:

```sh
cd /path/to/workspace              # the workspace directory, which holds KotlinDynamicRuntime/
./KotlinDynamicRuntime/bin/kdr-install
```

`kdr-install` is safe to re-run at any time — it only changes what needs changing. Re-run it to sync new
configuration (for example, projects a newer `settings.gradle.kts.example` introduces) or to pick up new
installation options as they are added. `kdr-install --reset-how-to` installs nothing and prints how to undo
parts of the install by hand — today, the one `psql` command that empties this deployment's PostgreSQL database
so the next boot starts from scratch.

## Layout

```
base/kernel      # multiplatform (JVM + JS) code shared by backend and front end
base/common      # foundational JVM module (com.dynamicruntime.common)
base/kdn         # dynamic-runtime core, depends on common (com.dynamicruntime.kdn)
config           # configuration builders; re-exports the base modules (com.dynamicruntime.config)
launch           # application entry points; source root is launch/apps (package roots there)
sample           # demo app (file upload/download endpoints) the launcher loads in developer environments
webapp           # Kotlin/JS + React (antd) front end (the browser bundle)
webapp/core      # the front end's code with no React and no page: HTTP, its errors, auth calls, copy (for webapp and embed)
embed            # embed.js: the kernel as a script for websites built on their own stack, held to a size budget
appui            # JVM host that serves the webapp bundle under the /wa context root
edge             # the KdrEdge component: the front door a node booted in the edge role serves (StartEdge)
assistant        # the configuration assistant: Claude configures a client in its sandbox (the Anthropic SDK lives here)
devHarness       # development-only harnesses that drive nodes from outside the gate: multi-node, assistant trials, perf
bin              # convenience command-line scripts (see Command-line scripts below)
build-logic      # included build providing the kdr.kotlin-*-conventions convention plugins
examples         # templates and guides a deployment copies into the workspace directory
deploy/targets   # one properties file per deploy target (host, user, directories), read by kdr-deploy
docs             # design, development, deployment, and demo-client documentation
gradle           # the canonical Gradle wrapper, which kdr-install copies into the workspace directory
.claude/skills   # the house APIs written down for agent sessions, their examples compiled as tests
```

Module dependencies: `base/common` → `base/kernel` (JVM variant); `base/kdn` → `base/common`;
`config` → `base/common` + `base/kdn`; `sample`, `appui`, `edge`, `assistant`, and `devHarness` → `config`; `launch` →
`config` + `appui`, with `sample`, `edge`, `assistant`, and `devHarness` on its runtime classpath only; `webapp` →
`webapp/core` → `base/kernel` (JS variant), and `embed` → `base/kernel`. Nothing may compile-depend on `edge` or
`assistant`, except `devHarness`'s own test of the trials, which runs a trial in-process against the assistant.
`launch` picks up `edge`, `assistant`, and `devHarness` only when the workspace's `settings.gradle.kts` includes them,
and leaves `devHarness` out of the distribution it builds. What belongs in `devHarness`, and what does not, is in the header of its build file.

**`base/kernel` is the one worth knowing about.** Its `commonMain` holds pure, transpile-safe Kotlin — no
`java.*`, no reflection — including the universal exception, the JSON/date/string utilities, the template
evaluator, and the **JSON-Schema model with its parser and validator**. The backend depends on its JVM
variant and the front end on its JS variant, so both run *the same* validation code rather than two
implementations that agree until they do not. Code moved there keeps its original
`com.dynamicruntime.common.*` package, so relocating a file changes no call site.

## Building

This project builds with Gradle (Kotlin DSL) on a JDK 25 toolchain.

**Any JDK from 25 on is enough to start**, one Gradle 9.6.1 can run on: the `java` on your `PATH` runs Gradle and the
`kdr-*` commands, and Gradle fetches JDK 25 for the build when the machine has none. The workspace's `settings.gradle.kts` names Gradle's own toolchain resolver
(`org.gradle.toolchains.foojay-resolver-convention`, issue #1318), which finds a download through foojay.io and
keeps it in `~/.gradle/jdks`, once. Where JDK 25 is installed already, it changes nothing. To refuse the download --
on a build machine, say -- set `org.gradle.java.installations.auto-download=false` in `gradle.properties`; a build
without JDK 25 then stops, saying none matches. A workspace whose settings predate the resolver is offered it by
`kdr-install`.

Shared build configuration — the Kotlin plugin/version, repositories, the JVM toolchain, the Kotest test stack, and
the Dokka link check — lives in a family of three convention plugins under `build-logic/`, so each module's build
script only names its plugin plus its own dependencies:

| plugin | used by |
| --- | --- |
| `kdr.kotlin-conventions` | every other module (plain JVM): `base/common`, `config`, `launch`, `edge`, and the rest |
| `kdr.kotlin-kernel-conventions` | `base/kernel`, which it gives both a JVM and a JS target |
| `kdr.kotlin-multiplatform-conventions` | `webapp`, which declares its own JS target |

### The settings file is supplied per-deployment

By design, `settings.gradle.kts` is **not** part of this repository. It is
provided in the **workspace directory** (the directory that *contains* this one),
so that a single Gradle build can compose source code from multiple repositories for a
given deployment. A ready-to-adapt template is provided at
[`examples/settings.gradle.kts.example`](examples/settings.gradle.kts.example);
`bin/kdr-install` copies it into the workspace directory as `settings.gradle.kts` for you (or copy it by hand
and adjust as needed). The workspace directory is also where the (deployment-specific) Gradle invocation
runs.

The repository ships the canonical Gradle wrapper (`gradlew` and the `gradle/` directory). Because Gradle
runs from the workspace directory, that directory needs its own copy: `bin/kdr-install` copies the wrapper up
when it is missing, and — if the repository's Gradle version later changes — offers to update the workspace
copy to match.

### The webapp (front end)

The `webapp` module compiles Kotlin/JS + React into a browser bundle. There are two ways to run it, both
talking to the same runtime API on `:7070`:

- **Served by the runtime (self-contained).** The `appui` module embeds `webapp`'s *production* bundle as a
  classpath resource (a Gradle task copies `:webapp:jsBrowserDistribution`'s output into `appui`'s resources)
  and serves it as a content server under the `wa` context root. Nothing extra to run: building or running the
  app builds and embeds the bundle automatically, so

  ```sh
  ./gradlew :launch:run          # boots the server on :7070; the bundle is built and embedded as part of this
  ```

  then open `http://localhost:7070/wa`, which is also where the site root, `http://localhost:7070/`, goes. Because the page is served same-origin with the API, the webapp's
  relative `/kda/...` calls reach the runtime directly (no CORS, no proxy). After a front-end change, rebuild
  (`./gradlew :launch:run` or `:appui:build`) and hard-reload the page — the embedded bundle is a build
  artifact, so there is no hot reload on this path.

  **When a front-end crash is unreadable, add `-Pwebapp.dev=true`.** The production bundle is minified, so a
  Kotlin exception arrives with no message and a mangled name — a caught render failure reports itself as
  `ji` at a byte offset. That flag embeds the *readable* build in its place:

  ```sh
  ./gradlew :launch:run -Pwebapp.dev=true    # same URL, same behavior, legible stack traces
  ```

  The same crash then names the Kotlin that failed (`IllegalStateException … at SchemaForm$lambda`). The app
  bar shows a quiet **readable build** badge, so it is obvious which bundle a tab is running. It costs about
  24 MB of bundle rather than 2 MB and a slower first load, so it is a troubleshooting build, not a default —
  and it is one build *or* the other, never both, because Kotlin/JS runs the two executable modes through a
  single compile-sync directory.

  **The app can also be told to fail**, which is the other half of diagnosing it. A small set of debug pages
  exists wherever the deployment permits it (a test instance), reached by URL so a browser test can drive them
  with nothing but a link:

  ```
  /wa/debug                     what the debug area offers
  /wa/debug/state               the resolved app config and refresh generation this tab is running on
  /wa/debug/fault               throws while rendering, so the page error boundary is seen to catch
  /wa/<any page>?fault=shell    throws in the app bar, so the backstop boundary is seen to catch
  ```

  A render failure never blanks the page: an error boundary swaps in a panel inside the shell, leaving the
  navigation usable, and a second boundary behind it catches a failure in the shell itself. Paired with
  `-Pwebapp.dev=true`, a deliberate fault reports the Kotlin declaration that threw rather than a byte offset.
  On a real deployment the debug routes resolve to the home page — they do not exist rather than being refused.

- **Webpack dev server (iterative development).** For live reload and browser debugging, run the dev server on
  `:8080`, which proxies `/kda` to the runtime on `:7070`:

  ```sh
  ./gradlew :launch:run                           # the API (and /wa) on :7070
  ./gradlew :webapp:jsBrowserDevelopmentRun       # the dev server on :8080, proxying /kda -> :7070
  ```

  This uses the development (unminified) bundle with hot reload. See the IntelliJ setup below for attaching a
  JS debugger.

### Running and debugging in IntelliJ

For the IntelliJ run configurations that launch the server and the `webapp`
front end — and the setup for debugging both the JVM server and the browser
front end at once — see [`examples/intellij-dev-setup.md`](examples/intellij-dev-setup.md).

## Command-line scripts

`bin/` holds the deployment's command-line tools. `kdr-install` offers to put them on your `PATH`; otherwise
invoke them by path. `kdr-help` lists them with these same one-line descriptions.

```
kdr-install        Idempotently set up or update this deployment to run the kdr commands (--reset-how-to: how to undo parts).
kdr-backend        Run the backend server (StartKt) via :launch:run.
kdr-edge           Run the edge server (StartEdgeKt) beside an ordinary backend.
kdr-webapp         Start the Kotlin/JS webapp dev server on http://localhost:8080.
kdr-tests          Run every module's tests (the `check` task across every subproject).
kdr-probe          Drive a running instance as a chosen caller: scenarios, or a single call.
kdr-multinode-db   Create, reset or drop the multi-node harness's local Postgres database (kdr_multinode).
kdr-run            Launch any Kotlin main class from the project's runtime classpath.
kdr-create-config  Scaffold the customConfig provider project and wire it into settings.gradle.kts.
kdr-source-dirs    Regenerate the source-directory manifest (current-source-directories.txt).
kdr-prune-branches Delete your own remote branches that have gone untouched for N weeks.
kdr-deploy         Deploy a build to a lightweight node, or roll it back (issue #1243).
kdr-node           Look at a lightweight node, read its log, restart it, or reset its data (issue #1244).
kdr-help           List the kdr commands (and shell functions) with one-line descriptions.
```

`kdr-use` is a shell *function* rather than a script (it changes your shell's `PATH` and workspace, which a
subprocess cannot do); `kdr-install` can add it to your shell's rc file.

Command-line tooling is written in **Kotlin, not shell**: `kdr-run` launches any main class from the runtime
classpath, and each `bin/` script above it is a thin wrapper that does no deciding. See
[`docs/development/code-guide.md`](docs/development/code-guide.md) for why.

## Testing

```sh
./gradlew check        # the whole suite; bin/kdr-tests runs exactly this
```

Use `check`, not `test`. The multiplatform modules (`base/kernel`, `webapp`) have no `test` task at all — they
expose `jvmTest` / `jsNodeTest` — and Gradle runs a named task wherever it exists while saying nothing about
the projects lacking it, so `test` leaves those modules' results silently absent.

`check` also runs `dokkaGenerate`, with Dokka set to fail on any warning. A KDoc `[link]` that does not resolve
therefore fails the gate, as a failing test does.

The multi-node harness, `./gradlew :devHarness:multiNode`, sits outside the gate: it starts three backends on a
dedicated PostgreSQL database and runs its scenario suites against them, which takes a minute or two.
`bin/kdr-multinode-db create` makes that database first (`reset` and `drop` are the other two actions), and
`-Pattach=<urls>` runs the suites against nodes already running instead.

The assistant trials, `./gradlew :devHarness:runTrials -Ptrials=<name>`, sit outside the gate too, since a run
calls the real model and so costs money. Each trial configures a fresh client through prompts alone, and the run writes
a report of what the assistant did, where it varied from what was expected, and the client's whole configuration. The
node it starts, on the first free port of 7076 to 7079, is left running so the result can be looked at;
`:devHarness:stopTrials` lists and stops those nodes, and `:devHarness:restartTrials` starts one again. The
`kdr-testing` skill says more.

The create harness, `./gradlew :devHarness:perfCreate`, sits outside the gate as well, since its numbers mean
something only on one machine at a time. It times creating a form on an in-process node over in-memory H2 -- serially,
on up to sixteen threads, and as the node's forms grow -- from the spans `_debug=timing` returns, and writes a report of
where the time goes under `devHarness/build/perfCreate`.

`kdr-probe` drives a **running** instance as a chosen caller, for the checks a unit test cannot make — real
cookies, the real dispatcher, live roles. Run it with no arguments to list its scenarios.

`-Pkdr.concurrentSpecs=4` runs the specs of `base/common`, `base/kdn` and `sample` four at a time — a bug-finding
run, worth making after a change to caching or to how a client's configuration is resolved. The `kdr-testing` skill
says when, and what a spec on a shared test instance has to hold to pass it.

## Conventions

See [`docs/development/code-guide.md`](docs/development/code-guide.md). In brief: Kotlin everywhere, minimal
reflection, explicit Map-based serialization, lowerCamelCase constants wrapped
in upper-cased acronym objects (always referenced qualified), JSON-schema-driven
configuration, a single universal exception (`KdrException`) and context
(`KdrCxt`) type, and synchronous code on virtual threads rather than coroutines in the backend.

## Configuration

Application behavior is varied at startup largely through environment variables (a deliberate choice
explained in [`docs/development/code-guide.md`](docs/development/code-guide.md)). Each variable is **declared once in
code** as an `EnvVarDef` value — carrying its name, default, and documentation — so the declaration is the reference:
the read path takes a declared def, so a variable nobody declared cannot even be read. Browse the declarations grouped
by area (`DbEnv`, `NodeUtil`, `LogSetup`, and their neighbors). A running node also serves the live set — each variable
and the value it actually resolved to *on that node* — at the operator endpoint `/operator/env/reference`, shown as the
**Environment** view in the app.

The other path is code: a deployment can supply its own configuration class in a project outside this repository,
which the launcher discovers through `ServiceLoader` and selects by the `KDR_CUSTOM_CONFIG` environment variable.
[`examples/custom-config.md`](examples/custom-config.md) shows how, and `kdr-create-config` scaffolds the project.

## Deploying

[`docs/deploy/lightweight-node.md`](docs/deploy/lightweight-node.md) puts KotlinDynamicRuntime on a **lightweight
node**: one small Linux server with an H2 file database and Caddy in front for HTTPS, run as a systemd service of its
own user. It covers the one-time setup, deploying a build, looking at a node, and clearing its data. The reference
instance at `dynamicruntime.org` runs this way.

## A worked example

[`docs/demo-client/`](docs/demo-client/README.md) walks through the **conference demo**, a client built from
configuration alone: a conference's call for talks, with a creation workflow, a core details workflow, three normal
workflows, and two reports. Each page shows one bundle's stored JSON and explains it piece by piece, and the pages are
served in the application as well as here. Start with [the opening page](docs/demo-client/README.md). The demo is
provisioned by the `conf-demo` simulation on any test instance.

[`docs/grants-demo/`](docs/grants-demo/README.md) shows the **grants demo**, a client in its own words: a community
fund's grant program that rewords every piece of copy a client is likely to reword (its site's name, its home page, the
words of its process, and its mails), one theme a page. It is provisioned by the `grants-demo` simulation.

[`docs/claims-demo/`](docs/claims-demo/README.md) shows the **claims demo**, a small insurer's claims: incidents numbered
as their reports are filed, evidence, approval limits by role, and a register for the auditors. It is provisioned by the
`claims-demo` simulation.

## Design documents

[`docs/design/gedra/entry.md`](docs/design/gedra/entry.md) describes the **Gedra entry** — the universal stored entity
the next phase of the project is built around — together with the JSON-schema constructs it needs (a declared
discriminator, `if`/`then`/`else`, `g-primaryKey`, `g-derived`). It was written before any of it existed, as a statement
of intent to design against, and it records what was deliberately left open or postponed. Much of it has since been
built, the schema constructs and the entity store among it. Its section *Changing a gedra: the patch* covers how a
stored gedra is **changed**: why it is a patch rather than an update, what the input looks like, and the endpoints
around it. That design is also mostly built, and the section records why decisions changed as well as what they
became.

[`docs/design/gedra/config-and-data.md`](docs/design/gedra/config-and-data.md) is its companion, about everything
*around* a single entry: how a gedra is identified, how a deployment can be split by client, what one client's
definitions may see of another's, and what happens when two definitions disagree. It marks each rule as built or
intended, because it describes a subsystem partway through being written.

[`docs/design/gedra/states.md`](docs/design/gedra/states.md) covers **state entries**: a second family of entries, kept
beside a form's data rather than in it. It sets out the state traits a client declares, the difference between a
state the platform derives and one a caller asserts, and how states are stored (`GedraDataStates`) and written.

[`docs/design/gedra/value-timing.md`](docs/design/gedra/value-timing.md) says **when values and state change**: what
becomes of defaults, computed values, issued numbers, and a form's state when somebody edits another part of the form, a
rule changes, or the nightly recompute runs, with how to configure a client for each case and the tests that hold it.

[`docs/design/client-definition.md`](docs/design/client-definition.md) describes the **client** — the thing whose id
sits in every `GedraId`, and which turns out to own more than an identifier: which environments it is enabled in, which
traits it supports, what its callers are shown, and what happens to its content when it is not there. Like the others it
was written before the code, and it is grown as decisions settle rather than restated. Much of it is now built. It
opens with [a guide](docs/design/client-definition.md#using-a-clients-definition) to what a definition holds, who
changes each part, and where.

[`docs/design/sandboxes.md`](docs/design/sandboxes.md) describes a client's **sandbox**: a second client, linked to
it, that runs the client's drafts against users and data of its own, so a change is seen working before it is
published. It opens with [a guide](docs/design/sandboxes.md#using-a-sandbox) to turning one on, trying a change in
it, and publishing, then records why a sandbox is built as a client, what it runs, who may enter it and with what
authority, and how it changes the way edits and publishing behave.

[`docs/design/config-file-refs.md`](docs/design/config-file-refs.md) covers a client's **named images**, its
configuration file refs: images its copy shows by name, with the bytes in the file store or on the node's own disk.
It opens with [a guide](docs/design/config-file-refs.md#using-named-images) to adding an image, showing it in copy,
and replacing it, then sets out where the bytes may be and who may name them, how a configuration holding refs is
judged when a file can go missing, and how a ref is served.

[`docs/design/data-files.md`](docs/design/data-files.md) covers **data files**: files uploaded for a form's data, each
held by a record of its own that a trait's field names. It records why a file is a record and not part of the form,
how an upload comes in resumable chunks, what finishing checks -- the bytes are the kind sent, an MP4's video is H.264
-- and who may read a file.

[`docs/design/ui-block.md`](docs/design/ui-block.md) names the **UiBlock** — a registered piece of declared presentation
structure, merged from layers as a fragment is, and the counterpart to Gedra (stored entity data) and fragments (copy).
It opens with [a guide](docs/design/ui-block.md#using-ui-blocks) to changing a block for a client and declaring or
adding to one in a component. It records what a UiBlock is the unit of, and where each kind of reference inside one
resolves: cfact expressions by the backend before the response is built, fragment references by the frontend against
copy it has already cached, and how SDUI data invokes frontend functionality at all — by naming an entry in a hardwired
registry, with the names in shared kernel code so the reference is checkable at boot. It was written as intent, so that the term and the settled decisions
were not buried in an issue thread, and is now largely built.

[`docs/design/user-search.md`](docs/design/user-search.md) describes the **admin user search**: a scan of the
in-memory user cache rather than a SQL query, which is why it can search and sort on values that are not columns, and
the server-driven-UI shape it was given, in which one shared description of the fields drives both the backend and the
console.

[`docs/design/reporting.md`](docs/design/reporting.md) covers **named reports**: a client's chosen trait values — and
facts about a form, its workflows and its owner — promoted to columns, a row per form or per group. It opens with
[a guide](docs/design/reporting.md#using-reports) to making, running, and keeping the history of a report, then sets
out the path grammar, how values are combined within a form and rolled up across a group, the checks a report passes
when configuration loads, and what the cursor-paged run guarantees when forms change during a walk.

`docs/history/` keeps designs that were tried and superseded, left as written so the reasoning is not
lost. Today it holds one, [`gedra-workflow.md`](docs/history/gedra-workflow.md), the first workflow design, retired
before most of it was built.

## Deferred work

Work we have deliberately put off — each with the condition that should make us revisit it — lives in
[`docs/development/deferred-work.md`](docs/development/deferred-work.md), **not** in the issue tracker. The tracker
stays a queue of things to act on soon; deferred items become issues only once their trigger fires. Consult and append
to that file when you defer something rather than leaving a "someday" issue open.

## Contributing

See [`CONTRIBUTING.md`](CONTRIBUTING.md): open an issue to agree on the approach first, then set up with
`bin/kdr-install`, and run the full suite before opening a pull request. The repository's guidance is written for
AI coding agents as much as for people, starting from [`CLAUDE.md`](CLAUDE.md).

## License

[MIT](LICENSE)
