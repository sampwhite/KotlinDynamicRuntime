---
name: kdr-testing
description: Test and verify changes in KotlinDynamicRuntime — booting your own server to drive it by curl, kdr-probe or browser, and writing in-process unit tests. Covers -Pwebapp.dev=true for a readable frontend bundle when a crash reports minified nonsense. Covers the KDR_PORT/in-memory server conventions (and the don't-touch-7070 rule), the kdr-probe scenario host for driving a running instance as a chosen caller (and extending it, which needs no permission), the _debug=explainAccess tag for why a caller cannot see an endpoint, mkTestBootCxt/mkBootCxt with config overlays including ACFG.isTestInstance to test how a real node behaves, the focused-vs-flow test split and the conventions a shared-instance flow test needs, TestHttpClient and its response-extraction idioms, injecting env-var options through the instance config, selecting your own config object via KDR_CUSTOM_CONFIG to set config values that have no env var, and the TestUser/become-user helper for authenticated tests. Use whenever writing or reviewing a test, verifying a change end-to-end, or booting and driving the app in this codebase — even when the request just says "check that this works" or "run the app".
---

# Testing and verifying changes

There are two ways to confirm a change in this repo, and they share the same boot machinery underneath:

- **Manually** — boot your own instance and drive it with `curl` or the in-app browser. Best for HTTP/UI
  behavior and for anything you want to *see* end to end.
- **Unit tests** — exercise the request pipeline in-process with `TestHttpClient`, no sockets. Best for
  regression coverage and fast, deterministic checks.

Prefer doing both for a behavioral change: a focused unit test for the contract, and a quick live drive to
confirm it works in a running instance (that combination has caught things each alone missed).

## First: are you in a git worktree?

Check before running anything, because the failure here is a **green build that tested the wrong source tree**
— not an error you would notice:

```bash
[ "$(git rev-parse --git-dir)" != "$(git rev-parse --git-common-dir)" ] && echo "in a worktree"
```

If you are, the workspace-root advice below misfires. A worktree is created *inside* the repo (at
`<repo>/.claude/worktrees/<name>`), and the repo is inside the workspace — so "the nearest ancestor holding a
`settings.gradle.kts`" resolves to the real workspace, whose `settings.gradle.kts` maps every project at a
fixed relative path:

```kotlin
project(":base:kernel").projectDir = file("KotlinDynamicRuntime/base/kernel")
```

That is the **main checkout**. Build from there and Gradle compiles and tests somebody else's working copy
while your edits sit unread. It succeeds, which is what makes it dangerous — a file you added is simply "no
tests found", and a change you made is simply absent.

Build a workspace of your own, once, and point `KDR_WORKSPACE_DIR` at it. Everything else here — the `bin/`
wrappers, `kdr-backend`, `kdr-probe` — already honours that variable, so nothing downstream changes:

```bash
WT=$(git rev-parse --show-toplevel)                                   # this worktree
MAIN=$(cd "$(dirname "$(git rev-parse --git-common-dir)")" && pwd)    # the main checkout
SRC=$(cd "$MAIN/.." && pwd)                                           # the workspace above it
WS="$HOME/kdr-ws-$(basename "$WT")"                                   # yours, outside both

mkdir -p "$WS"
ln -sfn "$WT" "$WS/KotlinDynamicRuntime"          # the whole trick: this name, your worktree
cp "$SRC/settings.gradle.kts" "$SRC/gradle.properties" "$WS/"
# The settings file also names these as workspace siblings; symlink whichever it references.
ln -sfn "$SRC/customConfig" "$WS/customConfig"
ln -sfn "$SRC/playground" "$WS/playground"

export KDR_WORKSPACE_DIR="$WS"
cd "$WS" && "$WT/gradlew" check
```

Verified end to end, including a full `check`. Three things worth knowing:

- **Prove it once.** Add a test that exists only in your worktree and run it. From the main workspace it
  reports `No tests found`; from yours it runs. That five-second check is the difference between building
  your work and believing you are.
- The side workspace grows its **own `kotlin-js-store/yarn.lock`**, so it cannot fight the main one — the
  first `check` is slower (~45s against ~20s) while it resolves JS dependencies.
- `customConfig` and `playground` are *symlinked*, so their `build/` directories are shared with the main
  workspace. Fine in practice; do not run both builds at the same moment.

Tear the workspace down with the worktree — it is only symlinks and two copied files.

## Running the suite

**`./gradlew check`** from the workspace root is the whole suite. Use it before claiming a change is green.
`bin/kdr-tests` runs exactly that.

**`./gradlew test` is the tempting wrong answer**: `test` comes from the JVM plugin, so it does not exist at
all in the multiplatform modules — `:base:kernel` and `:webapp` expose their tests as
`jvmTest`/`jsNodeTest`/`allTests`. Gradle runs a named task wherever it exists and says nothing about the
projects lacking it, so `test` leaves both modules' results *simply absent* — no failure, no mention. Note
that costs `:base:kernel`'s **JVM** tests too, not only frontend ones. While iterating, narrow with a module
task instead: `./gradlew :base:kdn:test --tests '*AuthFlowTest*'`.

If the build dies at **`:kotlinStoreYarnLock`** ("Lock file was changed"), note the catch-22: the remedy task
`kotlinUpgradeYarnLock` cannot run, because the store task fails the build before it is reached. Break the
cycle by forcing a re-resolve first:

```bash
./gradlew clean kotlinUpgradeYarnLock --rerun-tasks
```

The lock lives at the workspace root (`kotlin-js-store/yarn.lock`), outside the versioned repo, so each
workspace drifts on its own and every checkout hits this independently.

### Specs in several JVMs, and the order each ran (issue #1581)

`:base:kdn:test` shares its specs among **three JVMs** (`maxParallelForks`, in `base/kdn/build.gradle.kts`); every other
module runs one. Each JVM runs whole specs one at a time, in order of their qualified names, and boots its own shared
instances. A spec can depend on what ran before it on a shared instance -- #1575 was `OwnerOnlyTest`'s forms, left on
the default instance, breaking `RefusalEnumerationTest`'s listing -- and which specs share a JVM changes as specs are
added. So each JVM records the specs it ran, in order, one line each:

```
base/kdn/build/spec-order/test/jvm-<worker>.txt     # also base/common and sample: one file each
```

To reproduce a failure that depends on order, name the specs up to and including the failing one from its JVM's file
and run them in **one** JVM:

```bash
./gradlew :base:kdn:test -Pkdr.testForks=1 --tests com.dynamicruntime.kdn.OwnerOnlyTest --tests com.dynamicruntime.kdn.RefusalEnumerationTest
```

The files are cleared as a run starts, so they always describe the last run. `-Pkdr.testForks=N` sets `kdn`'s JVM count
for any run. The recording is in each module's Kotest `ProjectConfig` (`SpecOrder`); the three copies stay identical.

### Concurrent specs: a bug-finding run (issue #1078)

```bash
./gradlew :base:common:test :base:kdn:test :sample:test -Pkdr.concurrentSpecs=4 --rerun
```

Runs four specs at a time, each on a thread of its own, in the three modules that carry a Kotest `ProjectConfig`
reading the flag (`base:common`, `base:kdn`, `sample`). Unset, specs run one after another, as always; a malformed
value fails the build rather than quietly running sequentially. All three were clean at four as of #1078.

**Run it after a change to anything shared across requests or threads**, which ordinary sequential tests cannot
exercise:

- **Caching** -- the table caches (`common/sql/cache`), what a cache refresh or pin depends on, or any new cache.
- **Resolving a client's configuration** -- the collectors, a reload, the schema stores, the client or customer
  sets, anything a reload swaps while requests read it.

Concurrency found real races in exactly these: a cache missing a row written during another thread's refresh
(#1256), a transaction reading a cache another thread changed under it (#1266), and requests reading the schema
collector while a reload changed it (#1264). A failure that appears only under the flag is a lead, not noise.

A spec on a shared instance (`TestInstances`) has to hold when other specs run beside it:

- **Count only what is yours.** Give the users or forms you count a prefix of your own and count through a search
  on it, rather than counting the whole instance.
- **Use clients of your own.** A demo provisioned by its simulation takes a suffix (`provisionDesignDemo(cxt,
  "edit984")`); the unsuffixed one belongs to the spec testing the simulation.
- **Never change instance-wide state** -- caching switched off, a swapped service, the clock. That takes an instance
  of your own (`TestInstances`' rule), with a comment saying why. The clock is enforced: a shared instance's refuses to
  be moved (issue #1925). The rest is not.
- **Never change what is the whole JVM's beside other specs** -- a system property, a static another spec sets. An
  instance of your own does not help; mark the spec `@Isolate` (Kotest's), and it runs alone. `PreBootConfigFileTest`
  is the example.
- **Check content, not identity, against live stores.** A reload replaces every schema store; compare what a
  context holds with itself, not with the service's current one.
- **Ask about your own write.** `SqlTableCache.markChanged()` returns the write's number and `hasCovered(it)` says
  whether a completed reload covers it; "is anything pending" depends on everyone else's writes.

### `check` also validates KDoc `[link]`s (Dokka)

`./gradlew check` runs **Dokka** (`dokkaGenerate`, wired into every module's `check`), whose job here is not
the HTML it produces but the side effect: it resolves every KDoc `[link]` and **fails the build on any that
dangles** (issue #491). A `[name]` in KDoc is a real cross-reference, not emphasis — so a renamed `$ref`, a
comment moved to a package that doesn't import its target, or a `[localVar]` that was never a declaration now
breaks the build here instead of surviving to a manual review.

- **When `check` fails on it**, the task message only says `warningCount=N`. To see *which* links, run the
  generator directly: `./gradlew dokkaGenerate` prints `Couldn't resolve link: [X] in File.kt` for each. An
  **up-to-date** Dokka task prints nothing, so a silent run is not proof of a clean one — add `--rerun-tasks`
  when you need the warnings re-emitted.
- **The usual causes, and their fixes** (all seen in the wild): the target isn't imported in this file →
  import it; a prose word or a local `val` got written as `[x]` → backtick it; a **cross-module** link the
  module can't see (`base:kernel` → `base:common`, or `common` → a module that depends on it) → drop to a
  backticked plain name (kernel especially cannot name `common` — see the code-guide rule); a link points at a
  *file* rather than a declaration (`[Start]` for `Start.kt`) → backtick the filename.
- **What it does NOT catch: *orphaned* doc comments** — a `/**` block stranded above the wrong declaration
  (e.g. left behind when code moved). That comment is validly attached to whatever now follows it, so Dokka
  sees nothing wrong. Only reading, or a purpose-built adjacency check, finds those; the Dokka gate is blind
  to them by construction.

## Booting your own server (manual)

Run Gradle from the **workspace root** — the parent of the versioned repo, where the live
`settings.gradle.kts` and `gradlew` sit. Never hardcode that path: it differs per checkout. Resolve it the
way `bin/_common.sh` does — from `KDR_WORKSPACE_DIR` if set, else the nearest ancestor holding a
`settings.gradle.kts`. **In a worktree that ancestor walk finds the wrong workspace** — see the worktree
section above, and set `KDR_WORKSPACE_DIR` first. Start your **own** instance on a free port; do **not** bind
or kill port `7070`, which is the developer's IntelliJ instance.

**Pick the port; do not assume 7071.** The developer holds 7070, and any other session — a worktree beside
you, an earlier one you forgot — may already hold 7071. The way that fails is quiet: your boot dies with
`java.net.BindException: Address already in use`, and then the readiness poll below **succeeds anyway**,
because somebody else's server is answering on that port. You go on to drive their instance and read it as
yours. Both halves are verified; the backgrounded boot is what hides the first from you.

```bash
# Resolve the workspace root (run from anywhere inside the checkout).
WS="${KDR_WORKSPACE_DIR:-$(d=$PWD; while [ "$d" != / ] && [ ! -f "$d/settings.gradle.kts" ]; do d=$(dirname "$d"); done; echo "$d")}"

# Take the first free port at or above 7071 -- never 7070.
for p in $(seq 7071 7099); do lsof -i:$p -sTCP:LISTEN -t >/dev/null 2>&1 || { PORT=$p; break; }; done

# KDR_DEFAULTS_FILE=none: inherit nothing from a defaults file that is not yours (issue #802) -- drop it only
# in a secondary workspace whose defaults file is the agent's own.
cd "$WS" && KDR_DEFAULTS_FILE=none KDR_PORT=$PORT KDR_IN_MEMORY_ONLY=true ./gradlew :launch:run > /tmp/srv-$PORT.log 2>&1 &
# wait for it, then hit it:
for i in $(seq 1 180); do curl -sf http://localhost:$PORT/kda/health >/dev/null && { echo up; break; }; sleep 1; done
```

If you need certainty that the instance answering is the one you started — after a collision, or when reusing
a port — `/health` reports `nodeStartTime`, the node's `nodeName`, and its `nodeAddress` (`ip:port`). Start yours
with a `KDR_NODE_NAME` of its own (issue #1871) and check the name comes back; a server that started before your launch,
or answers by another name, is not yours.

The `bin/` wrappers do the workspace resolution for you, so `KDR_PORT=$PORT KDR_IN_MEMORY_ONLY=true
kdr-backend` is the same boot from any directory if `bin/` is on your `PATH`.

- `KDR_PORT` moves off 7070 (any free port). `KDR_IN_MEMORY_ONLY=true` uses in-memory H2, so there is no
  database contention — omit it only when the test needs a specific database or its content. It also keeps
  **files** in memory (`FileStoreService`), so your server writes no `fileStore/` into the workspace.
- **A unit test's files are in memory too**, whether or not it runs in memory otherwise. To test on a real
  directory, name both: `KDR_FILE_STORE_TYPE=local` and `KDR_FILE_STORE_DIR=<a temp dir>` — with no directory
  named the boot is refused, since the default is in the workspace. To test the S3 path, set
  `KDR_FILE_STORE_TYPE=s3` and put a stand-in `S3Api` in the instance config under
  `FileStoreService.s3ApiConfigKey` (`FakeS3Api` in `base/common`'s tests keeps objects in a map and records
  every call); the real client is refused in a unit test.
- **A client's file** is stored and read through `FileStoreService.get(cxt).forOwner(cxt, client)` (issue #1282);
  the service's own calls refuse a key under `clients/`.
- **The local files a file ref may name** (`KDR_LOCAL_FILES_DIR`, issue #1154) default to `localFiles/` in the
  workspace, which a server of yours would read. Nothing is ever written there, but to try a local ref name your
  own: `KDR_LOCAL_FILES_DIR=<a scratch dir>`, with each root a directory under it. **A unit test is given no
  location at all** and a relative one is refused, so a test names a temporary directory through its instance
  config -- `Startup.mkTestBootCxt(name, instance, mapOf(LFENV.dir.name to dir.absolutePath))` -- and writes the
  files its source configuration names *before* it boots, a missing one being a refused boot.
- `:launch:run` rebuilds and embeds the current `:webapp` bundle, so it serves your frontend changes at `/wa`.
- API endpoints are under the **`/kda`** context root (`/kda/health`, `/kda/auth/self/info`, …).
- **Env vars flip options at boot** — the most useful lever for testing a config-gated behavior without
  touching code: `KDR_IN_MEMORY_ONLY`, `KDR_PORT`, `KDR_OBFUSCATE_ERRORS` (obfuscate sensitive errors),
  `KDR_TEST_INSTANCE` (mark a test instance: expose `forTestingOnly` endpoints, simulate email). Each is
  declared once in code as an `EnvVarDef`; a running node serves those it has read, with each variable's resolved
  value, at the operator `/operator/env/reference` view. **The startup log says what took effect**: the line
  "Environment variables in effect" lists every variable that is set and where it came from, and a warning after it
  names a `KDR_` name that is no variable, which a misspelled one is.
- **A variable the Gradle daemon has not already seen will not reach the server.** `:launch:run` forks the
  node from the **daemon**, and it inherits the daemon's environment rather than your command's — so a
  variable you add on a later invocation, when a daemon is already up, silently never arrives. Nothing
  fails: the node boots and behaves as though you had not set it, so you read a *result* that is
  really a missing input. Look for the variable in the log's "Environment variables in effect" line, and add
  `--no-daemon` when it is not there. Of a node whose log you do not have, ask the process what arrived:

  ```bash
  ps eww $(lsof -ti :$PORT | head -1) | tr ' ' '\n' | grep '^KDR_'
  ```

  The same applies to `kdr-backend` and `kdr-edge`, which are `:launch:run` underneath. It does **not** apply
  to `kdr-run`, which ends in `exec java -cp <pathing jar>` and therefore runs with your shell's environment
  exactly — one more reason to prefer it for anything scripted.
- **The node is a child of the daemon, not of whoever started it** — the same fact, wearing a more alarming
  face. A node launched from IntelliJ through a Gradle run configuration comes up under the `GradleDaemon`,
  so IntelliJ's stop button has nothing to stop and the run outlives the IDE that appears to own it. It still
  carries `-agentlib:jdwp`, so it still *looks* like an IntelliJ run. Seen as: an edge on 8010 serving a page
  from before a change, which IntelliJ denied owning. A plain `kill` of the listener is enough:

  ```bash
  lsof -nP -i :$PORT -sTCP:LISTEN          # confirm the pid first
  lsof -ti :$PORT -sTCP:LISTEN | while read -r p; do kill "$p"; done
  ```

  Check the **listener** specifically. A browser holding `CLOSE_WAIT` sockets on the same port can come back
  ahead of the server in a bare `lsof -ti`, which hides it behind an unrelated process.
- **A config value with no env var** (a UI tuning value like a refresh interval, or any `AppConfigBuilder`
  property) — set it in your *own* config object and select it with `KDR_CUSTOM_CONFIG=ClaudeConfig`, so you
  never edit the developer's `KdrConfig` (their run's config can't break yours, and vice versa). Full recipe,
  addressed to you, in the **"For Claude"** section of `<repo>/examples/custom-config.md` — the repo-root
  `examples/` directory, not one beside this skill.
- **In zsh, never name a shell variable `GID` / `UID` / `EUID` / `EGID` / `PPID`.** These are built-in
  *read-only integer* parameters, so assigning a non-numeric string to one (a gedra id captured from
  `id=$(curl … | …)`, say) makes zsh evaluate the value **arithmetically** and fail the whole line with
  `(eval):N: bad floating point constant` — thrown at the assignment, **before** `curl` runs, so it reads as a
  curl/encoding bug when it is nothing of the sort. Prefer a lowercase name (`gid`, `gedra_id`): lowercase
  never collides with zsh's uppercase specials, and this bites only in zsh (in bash `GID` is an ordinary
  name).

**A crash in the frontend reports minified nonsense by default.** The deployed bundle is webpack's production
build, so a Kotlin exception arrives with no `message` and a mangled `name` — a caught render failure reports
itself as `ji` at a byte offset. Add **`-Pwebapp.dev=true`** to embed the *readable* build instead (issue #230):

```bash
cd "$WS" && KDR_DEFAULTS_FILE=none KDR_PORT=$PORT KDR_IN_MEMORY_ONLY=true ./gradlew :launch:run -Pwebapp.dev=true
```

The same crash then reports `IllegalStateException … at DebugFault$lambda`, naming the Kotlin declaration. Same
filename, same URL, same behavior — only the readability differs. Reach for it the moment a frontend failure is
not obvious; it costs a rebuild and about 24 MB of bundle (vs 2 MB), so it is a troubleshooting build, not a
default. A build embeds **one or the other**, as the property says; running the dev server beside a production
start no longer makes the production bundle rebuild, though a development webpack after a production build reruns in a
few seconds (issue #2133, `webapp/CLAUDE.md`).

Pair it with the debug fault routes (issue #227) to make the app fail on demand:
`/wa/debug/fault` for a page failure, `/wa/<any page>?fault=shell` for the shell.

**Stop it and free the port when done** — kill by *your* port, not a remembered one. With several sessions
about, a hardcoded number is how you take down somebody else's server:

```bash
PID=$(lsof -i:$PORT -sTCP:LISTEN -t); [ -n "$PID" ] && kill "$PID"
```

That is a SIGTERM, a stop asked for (issue #1921): the log's last lines are "Controlled shutdown requested (SIGTERM)"
and the shutdown's outcome, and `:launch:run` ends with "Stopped on request (exit 143)", not a failed build. A run
that ends any other way but 0 still fails it, so a failed build is now a crash worth reading.

## Driving it with curl
<!-- Themes: #ENVAT, #SECGT -->

The examples below write `7071` for readability; use the port you actually took.

```bash
# A success envelope carries requestUri/duration/contentHash + results/item/items.
curl -s http://localhost:7071/kda/app/ui/config | jq .

# Authenticate with a cookie jar. /fixture/becomeUser creates-or-finds a user and logs you in (test endpoints
# are on here because of KDR_IN_MEMORY_ONLY, and answer this curl because a direct local request is assumed
# env-authed -- the fixtures exist only for a caller with env auth, issue #1149):
JAR=/tmp/cookies.txt
curl -s -c "$JAR" -X POST http://localhost:7071/kda/fixture/becomeUser -H 'Content-Type: application/json' \
  -d '{"email":"alice@example.com","level":"admin"}' | jq .results
curl -s -b "$JAR" http://localhost:7071/kda/auth/self/info | jq .results   # now acts as alice
```

A **content differential** confirms a stable-vs-changing value: call twice unchanged (same `contentHash`),
then change an input (different `contentHash`). `/demo/schema/sample` (POST) and `/fixture/schema/complex` (PUT) are ideal
— pure, parameterized, no auth.

**Reach for `kdr-probe` (below) as soon as more than one caller is involved.** The cookie-jar form above is
fine for a single ad-hoc call and treacherous past that: a jar passed through an unquoted shell variable never
reaches `curl`, every request silently runs anonymous, and the output is a plausible table rather than an
error. That has happened, and the wrong answer cost far more than a crash would have.

**Why can this caller not see that endpoint?** `_debug=explainAccess` answers it directly, on
`/schema/endpoints` and `/schema/endpoint` (issue #215). Under `_meta.accessExplained` it reports the roles the
catalog filter actually compared — *after* the live-role refresh, which is the value worth seeing — and every
withheld endpoint grouped by section with the role that section demands:

```bash
curl -s -b "$JAR" 'http://localhost:7071/kda/schema/endpoints?_debug=explainAccess' | jq '._meta.accessExplained'
```

It answers only a caller with **test access** -- a test instance *and* effective env auth (issue #1149) -- or a
session in ENV DEBUG, silently: elsewhere the key is simply absent, because naming the privileged surface to any
caller who asks would undo the hiding it exists to explain. Every diagnostic `_debug` tag (`explainAccess`,
`explainScope`, `explainInput`, ...) is fenced the same way, through `KdrCxt.hasDebugDiagnostic`. Without it, a
filtering bug shows up only as a count one lower than expected. What each role and section admits, the sandbox rules
the report names, and each of its keys are in [the roles and access reference](../../../docs/reference/roles-and-access.md).

**Which words exist** (issue #1334): each is a `DebugTagDef` declared beside the code that reads it and contributed by
its component's `debugTags()`. `hasDebug` and `hasDebugDiagnostic` take the def, and a word no loaded component
declared is refused when checked, so the list is complete. `/app/ui/config` lists them, each with what it does and
its kind (explain, log or alter), under `state.debugTags`, to a caller the words answer. The app bar's debug box
offers them from a "+ tag" picker beside it. To send one from a test, use its `.name`: `mapOf(EP.debug to
SS.explainAccess.name)`. A new word is a `DebugTagDef` added to its component's list.

**What did this request log?** `_debug=captureLogs` (issue #1173) returns the request's log lines under
`_meta.logs`, on a success and on an error alike, and keeps them down to debug whatever the topics are set to, so one
request's debug output needs no node-wide `KDR_LOG_LEVEL=debug`. Each line is its level, topic, and message, plus an
exception's class and message (not its stack). The capture is capped, and `_meta.logsOmitted` counts what the cap left
out. It is fenced like the other diagnostic tags, since log lines carry internals. Lines logged before the session
is restored are not kept, because the fence cannot be decided earlier.

```bash
curl -s -b "$JAR" -X POST 'http://localhost:7071/kda/admin/user/setName?_debug=captureLogs' \
  -H 'Content-Type: application/json' -d '{"userId": 5, "name": "x"}' | jq '._meta.logs'
```

**Logging more for one request:** `_debug=logSql` (issue #1334) logs every SQL statement the request runs, at debug
on the `sql` topic, with its name, its SQL, and its bound values through `RequestArgsLog` (a secret by name redacted,
an address masked, a long value abbreviated). It is logging switched on for one request rather than for the node. On
a node logging at info the lines reach none of the node's sinks, so pair it with `captureLogs` to read them:
`_debug=logSql,captureLogs`.

`_debug=logFileStore` (issue #1650) does the same for the file store: a line per call the request makes, at debug on
the `fileStore` topic, naming the store, the operation (`put`, `get`, `meta`, `delete`, or `list`), the bucket and key,
what came of it, and **how long it took** -- `File store (s3) meta web-assets/clients/acme/web/favicon: absent, 41.2 ms`.
On S3 a call is a network round trip, so this is how to see where a slow request's time went. A read answered from a
memo never reaches the store and logs nothing. Pair it with `captureLogs` too, and with `logSql` to see both kinds of
I/O at once.

**Where did the time go?** `_debug=timing` (issue #1990) returns the request's spans under `_meta.timing`, and adds
them on one line to its log line, which a timed request writes at info (issue #2002): its phases (`input`, `handler`,
`send`, ...), each SQL statement by name (`sql iGedraData`), each transaction (`tran createGedra`) with its lock and
commit, waits for a pooled connection (`db.connectionWait`), and, for a create, its steps and write hooks. Since issue
#2002 also:

- `pause <reason>`, each wait made on purpose (`pause auth.floor`, `pause fileStore.reread`), and `password.hash`;
- `reload <client>`, holding `reload.client <id>` for the client and its sandbox, each with its steps (`reload.schema`,
  usually most of it);
- `http <method> <host>`, a call another server answers, and `fileStore <operation>`, a call to the file store (on S3,
  another server too);
- `derive <deriver>` per state deriver, and per workflow `workflow.cta`, `workflow.cfacts`, and `workflow.eligibility`
  with its id; `workflow.aggregate`; and a report run's `report.scan`, `report.read`, and `report.group`;
- `docs.buildIds`, the shell config's Documents list, slow only on a node's first call, which generates the documents
  made from code and hashes those kept as files.

A name run twice under one parent is one span with a count, and each span with children gives its own time apart from
theirs. Fenced like the other diagnostic tags, since the spans name what a request runs. In a test, `client.timing =
true` times every request the client sends, whoever the caller is, without putting the spans in the response: read them
from the returned handler's `timer`. Code adds a span with `cxt.timed("name") { ... }`, which costs a null check when
nothing is timing, and waits on purpose with `cxt.pause(ms, "reason")`, never a bare `Thread.sleep`, so a timing tells the
wait from slow work. The names something reads back are in `SPAN`. The create harness (`./gradlew :devHarness:perfCreate`)
is built on it.

```bash
curl -s -b "$JAR" -X POST 'http://localhost:7071/kda/admin/user/setName?_debug=timing' \
  -H 'Content-Type: application/json' -d '{"userId": 5, "name": "x"}' | jq '._meta.timing'
```

**Which tests are slow, and why?** `-Pkdr.testTiming=true` (issue #2002) times every test of a run, in the modules with
a Kotest `ProjectConfig` (`base:common`, `base:kdn`, `sample`), and ranks them in `build/test-timing/test/report.html`,
whose address the run prints:

```bash
./gradlew :base:kdn:test -Pkdr.testTiming=true --rerun
```

Each test gets a timer of its own, which every context with none answers (`TestTiming`), so one tree holds its direct
calls, each request it sends (`request <method> <path>`), and any instance it boots (`boot <instance>`). The report ranks
by a test's own time -- less its `pause` and `password.hash` spans, slow on purpose -- and gives each test's spans, the
largest first. Its "Untimed" column is time no span accounts for: the test's own code, or work on another thread (a
request on a virtual thread, a background job), which a timer, being a stack, cannot follow. A spec's setup -- what its
body runs as it is built, an instance booted or a client written for its tests -- is in none of them, so it is timed as
a row of its own, `<Spec>: (setup)`. The first test and the first setup each test JVM started are marked "first in its
JVM": they also pay for what the JVM does once (loading classes, compiling hot code), so read their time with that in
mind. A plain run clears the report, so one there is always the last run's.

The HTML report sorts by any column, filters by a test's name, and folds each test's whole span tree under its row.
Beside it, `report.md` has the same table, but a Markdown cell is one line, so its spans stop three levels down and a
long line is cut short (`…`); it is there to search or paste. `./gradlew :base:kdn:testTimingReport` rewrites both from
the run's `jvm-*.tsv` files without running the tests again. A report of a busy module is a few megabytes, too large for
the Browser pane to open as a file: serve its directory (`python3 -m http.server`) and open it from there.

## Probing a running instance (`kdr-probe`)

`bin/kdr-probe` drives a **running** server as a chosen caller (issue #215). Its callers sign in through `becomeUser`
and its simulations are fixtures, so it needs **test access** (issue #1149): a test instance reached directly, where a
local request is assumed env-authed. Start one first, then:

```bash
kdr-probe                                             # lists the scenarios
kdr-probe catalog-diff                                # what each rung is shown by /schema/endpoints
kdr-probe access-matrix /health /admin/users          # callers x paths -> status codes
kdr-probe grant-then-call                             # grant a rung to a live session, re-probe it
kdr-probe design-demo [suffix]                        # runs the design-demo simulation (#997)
kdr-probe report-demo                                 # runs the report-demo simulation: sample report data (#1005)
kdr-probe report-history-demo                         # report-demo plus five days of dated report snapshots (#1036)
kdr-probe impact-demo [suffix]                        # runs the impact-demo simulation: a draft to publish (#935)
kdr-probe listing-demo [suffix] [forms] [users]       # long lists: 650 forms and 550 users by default (#1316)
kdr-probe form-states-timing [counts...]              # times a client's form-state recalculation, stale and current (#1412)
kdr-probe call --as operator GET /operator/system/info # one request, no session to keep
kdr-probe --url http://localhost:7099 catalog-diff    # somewhere other than the default 7071
```

**The rule that keeps it honest: one call may be flags; more than one call is a scenario in Kotlin, never
shell.** A multi-call check needs session state across those calls, and composing one-shot invocations
externally puts that state back into cookie files threaded through shell — relocating the mistake the tool
exists to retire, with argument quoting added on top.

**It is yours to extend, at will and without asking.** Adding a scenario is a function in `ProbeScenarios.kt`
and a line in `Probe.scenarios` — deliberately routine, not a design event. A check you are about to do for the
**second** time is already a scenario; the hand-rolled version is the one that silently lies. And the cost is
lower than it looks: wall clock here is dominated by the server boot, so the scenario can be written *during*
the boot you would be waiting through anyway. Reuse decides, not effort — genuinely single-use exploration
should use `call` rather than growing the registry.

**Scenarios report; they do not assert.** Anything worth asserting belongs in kotest, where it runs on every
`check`. `ProbeSession`'s method names echo `TestHttpClient`'s precisely so a scenario that earns its keep can
be promoted into a test with mechanical edits rather than a rewrite.

**Read the last line.** Every run ends with `kdr-probe: completed <name>` or `kdr-probe: FAILED <name> — …`,
and a `FAILED` line distinguishes an instance that could not be reached from a defect in the probe itself.
Scenarios print as they go, so a run that dies partway leaves output that reads as a short but finished report
— and piping through `grep` or `tail` loses the exit code. **Absence of the completion line means the report is
incomplete however complete it looks.**

## Simulations: canned scenarios a person can set up (issue #997)
<!-- Theme: #RELSY -->

A **simulation** provisions a scenario -- clients, users, data -- on a test instance in one call, the way the tests do,
so a person doing UAT (or reviewing a page) can set it up and look -- a person with env auth, since like every fixture
a simulation exists only for a caller with test access (issue #1149). It is a `forTestingOnly` endpoint declared with
`simulationEndpoint(name, description, inputFields) { cxt, request -> SimulationReport }` (`common/simulation`), at
`/fixture/simulate/<name>`, tagged `simulation`. Its report says what it provisioned, the users to sign in as (each
with a purpose) and where to start; the webapp's **Simulations** page and `kdr-probe <name>` both read it.

- **Declare it in the component that owns what it provisions.** One that depends on nothing lives in `common`'s
  `simulation` package (`design-demo`, `impact-demo`, `listing-demo`); one over a component's own clients or data lives in that component and uses
  its constants (`sample`'s `report-demo`). The declaration is the registration: a node without the component does
  not offer it.
- **Provision with `Simulations`.** `provisionConfig` writes, **publishes**, reloads **and announces**, so the config
  reaches every node and is left with no draft -- the Clients page's editors and Design View refuse a config with
  unpublished changes (#1026). Never `writeConfig` plus `reloadClient` alone, which reaches only this node and leaves
  one. A client of several bundles takes `provisionConfigs`, which judges them together and reloads once (#1947): one
  at a time, each reloads the client with only part of its configuration. `provisionUser` finds or
  creates a user without signing in as them; `createForm` creates a form owned by one.
- **Keep the work in a plain function** the handler calls (`provisionDesignDemo`), so a test calls it in-process.
- **Say in the description** what a rerun does (rewrites config; adds data) and any simulation it could conflict
  with. Simulations may build on each other; nothing guards against a conflict but that sentence.
- A probe scenario that runs a simulation is one `runSimulation(cxt, name, input)` call -- never a second way of
  provisioning the same thing.

## Several nodes at once: the multi-node harness

Some behavior shows only with several backends on one database: which of two nodes' simultaneous claims wins, a
lease lapsing when a node dies, a graceful stop releasing work to a peer. No in-process test sees it, so it lives in
the **multi-node harness** (issue #872), not the unit suite:

```bash
./gradlew :devHarness:multiNode                                   # start 3 backends, run the suites, stop them
./gradlew :devHarness:multiNode -Pattach=http://localhost:7071,http://localhost:7073,http://localhost:7074
```

- **Start mode** (the default) resets the `kdr_multinode` Postgres database, starts backends on **7071, 7073, and
  7074** (never 7070, the developer's own, or 7072, a second checkout's), and stops them afterward. A port already
  in use stops the run before anything starts; it never takes over, or stops, a server it did not start. About 45
  seconds for the jobs suite.
- **Attach mode** runs against nodes you started yourself (in IntelliJ, with breakpoints), on `kdr_multinode`, with
  the `multiNodeTest` component switched on. Scenarios that stop or kill a node are skipped.
- **The database** is managed by `bin/kdr-multinode-db create|reset|drop`, which touches `kdr_multinode` and nothing
  else. Backends read the Postgres password from the workspace's `private/secrets.properties` (`dbPassword`).
- **The fixtures** are the `devHarness` module's `MultiNodeTestComponent`: inert unless
  `multiNodeTest.enabled` is set (in your `customConfig`) or `KDR_MULTI_NODE_TEST=true`, never on a production node,
  and left out of the deployable distribution. Its fast job timings are contributions, so a `jobProfile(...)` in
  your `customConfig` overrides them for a rerun.
- **A scenario judges from the nodes' own surfaces** -- the `/operator/job` status and trace, and the fixture's
  `/operator/multiNode/work`, which reports any two executions of one task that ran at the same time. A node is
  recognized in them by its name (issue #1871), which the harness reads from its `/health`: `node-<port>` unless you
  set `KDR_NODE_NAME` on a node you attach.
- **Run it before a job-related PR.** It is outside `test allTests` (it needs Postgres and starts processes), so
  the gate does not run it for you. Its first run found two real bugs no unit test had: the topic-transaction loop
  retrying a lost lock-row insert instead of taking the lock, and a pooled run's tasks sharing one SQL session.

## The configuration assistant against the real model: trials

The assistant's unit tests drive it with a `ScriptedModel`, so they show its tools work, never what the real model makes
of a request. That is the **assistant trials** (issue #1859), in the `devHarness` module: named, repeatable runs
that configure a fresh client through prompts alone and report what came of it.

```bash
./gradlew :devHarness:runTrials -Ptrials=list                        # the trials and their variants
./gradlew :devHarness:runTrials -Ptrials=grantsBasics                # its first variant, against the real model
./gradlew :devHarness:runTrials -Ptrials=grantsBasics -Pvariant=all  # every variant, one client each
./gradlew :devHarness:runTrials -Ptrials=grantsBasics -Pprovider=fake  # the plumbing alone: no model, no cost
./gradlew :devHarness:stopTrials                                     # the nodes still running; -Pport=<port>|all
./gradlew :devHarness:restartTrials -Prun=<runId>                    # a run's node again, as the run left it
./gradlew :devHarness:recheckTrials -Prun=<runId>                    # a saved run under the checks as they are now; or all
./gradlew :devHarness:walkTrials -Prun=<runId>                       # use what a run configured again, on its running node
```

- **A run costs money, so ask before starting one** -- name the trials and variants -- unless the person asked for the
  run. `-Pprovider=fake` answers with the built-in demo assistant: free, and enough to check a change to the harness.
- **It starts its own node** on the first free port of **7076 to 7079**, named `trial-<runId>` (its health check must
  answer by that name, so a process already on the port is never taken for it), a test instance with its data in an
  H2 file of its own (`h2Database/trial<runId>`), the assistant on and offered to self-serve clients, and the API key from the
  workspace's `private/secrets.properties` (checked before anything starts). `-Pmodel`, `-Peffort`, and `-Pbudget`
  (a client's monthly allowance in weighted tokens) set the assistant; `-Pattach=<url>` uses a node you started.
- **The node is left running**, so the result can be looked at: become the trial's administrator (the report names
  the address) and look at the sandbox, or go on with a conversation and ask the assistant why it chose what it did.
  Stop it when you are done. It runs from the run's own copy of the project's jars (`lib/` in the run directory), so
  building or testing while it runs leaves it alone, and `restartTrials` brings it back on its port and database after
  anything that stopped it.
- **The report** (`devHarness/build/trialRuns/<runId>/report.md`) never fails a run. Per trial it gives each
  expectation as met, varied, or not met, with what was found; how the assistant worked (dry-ran its changes,
  read `making-changes`, its refusals, its `patch_config` writes); each turn's tool calls and reply; the cost, from the
  weighted tokens; and the client's whole configuration, also written a file per bundle under `config/`. It is written
  again as each variant ends, so a later one's failure loses nothing. `recheckTrials` holds saved runs to the checks as
  they are now, free, writing `recheck.md` beside the report.
- **The walk** (`TrialWalk`, issue #1915) then uses what was configured, at no cost: people made in the sandbox -- an
  applicant, and a reviewer given the review's label and the `editor` role -- make a form through the New form, take it
  through its review from "Waiting on you", and look at Home, and the administrator runs the report. Each step a trial
  names in its `walk` is an expectation, saying what stopped it, and the report gives the people's addresses, to become.
  A review step that only others may save is also tried as the applicant, who must be refused, and then must read what
  it saved (issue #1916).
  `walkTrials` walks a saved run again, as its client is now, writing `walk.md`. A form is filled from the workflow's view
  by the kernel's own form rules, so nothing depends on the names the model chose.
- **A trial** is a Kotlin object (`GrantsBasics` is the first): a goal, its variants -- the same requests phrased
  `explicit`, `loose`, or in the organization's `ownWords` -- and its expectations, which match by meaning (a field
  about an amount, typed as a number) because the model chooses its own names. A variant that names something exactly has
  expectations of its own for it. Add the trial to `Trials.all`. A new capability
  extends one trial or starts another, so each stays small enough to run alone.
- **A trial may start from a configured client** (`start`, issue #1916): a resource under `trialStarts/` of bundles in
  portable form and the settings of the client's definition they need, which the driver writes into the sandbox before
  the first prompt. `grantsPolish` starts from what `grantsBasics`' explicit variant made in a run that met every
  expectation, and asks for changes to it: forms list columns, Design View's words and heading, a trait changed, a
  reviewer's step with its lock, and a counter. Its checks also ask which tool made each change, from the calls of
  that prompt's own turn (`TrialResult.callsOf`).
- **The harness's own test** (`TrialHarnessTest`) runs a trial in-process against a `ScriptedModel`, through the same
  calls, and is in the gate.

## Traveling the clock (`/fixture/clock`)

Anything gated on elapsed time — a session lapsing, a rate-limit window reopening, a device's trust running
out — is otherwise unreachable: the shortest of those horizons is fifteen minutes and the longest is thirty
days. `/fixture/clock` moves the **instance** clock instead, so the expiry fires now. It is `forTestingOnly`, so
it does not exist outside a test instance, nor for a caller there without env auth; there is no way to move a real
deployment's clock.

Five ops, POSTed as `op`: `advance` (with `deltaMs`), `set` (with `atMs`, epoch millis), `freeze`, `unfreeze`,
`reset`. Each returns `instanceNowMs`, the clock's value afterwards.

```bash
# Watch a live session go stale: log in, jump past the thirty-day session, then look again.
JAR=/tmp/cookies.txt
curl -s -c "$JAR" -X POST http://localhost:7071/kda/fixture/becomeUser -H 'Content-Type: application/json' \
  -d '{"email":"alice@example.com"}' > /dev/null
curl -s -X POST http://localhost:7071/kda/fixture/clock -H 'Content-Type: application/json' \
  -d '{"op":"advance","deltaMs":2592100000}' | jq .results
curl -s -b "$JAR" http://localhost:7071/kda/auth/self/info | jq .results   # now anonymous
```

This is the endpoint's real purpose: driving a **browser** session forward to watch the UI react to an expiry
you would otherwise have to wait a month for. `freeze` is the one to reach for when an assertion is
duration-sensitive — it holds the clock so repeated reads are identical instead of racing.

In a **unit test**, skip the endpoint and move the clock directly — `cxt.instanceConfig.clock.advanceBy(…)` — on an
instance of the spec's own, since a shared one refuses. Same clock, one less round trip. Whichever you use, in a flow test the clock only ever moves **forward** (see
the conventions above): `now()` also stamps persisted `createdAt`/`touchedAt`, so a rewind future-dates rows
already written. `AuthFlowTest` and `TimeTravelTest` are the worked examples.

## Driving the frontend (browser)

`:launch:run` serves the webapp at `http://localhost:7071/wa`. Use the in-app browser tools
(`navigate`/`read_page`/`computer`/`find`/`get_page_text`) to drive it, and `read_console_messages`
(`onlyErrors: true`) to confirm a clean run.

- The **auth session cookie (`kdrAuth`) is httpOnly** — you cannot read or clear it from `document.cookie`. To
  simulate a session going invalid, call the logout endpoint directly with `fetch('/kda/logout', {credentials:
  'same-origin'})` (which the app doesn't know about), then navigate to force a refresh and watch the UI redraw.
- Config re-fetches ride the refresh generation, so a **navigation** is usually what makes the app pick up a
  state change — click a menu link rather than expecting an idle page to update.

## Unit tests: booting an instance in-process

`Startup` (in `base/kdn`) boots the whole application without a server and hands back a `KdrCxt`:

- **`Startup.mkTestBootCxt(cxtName, instanceName, overlay)`** — the normal test entry. It forces `env = unit`,
  defaults `inMemoryOnly = true`, and turns on `validateResponseSchema` (so a response that doesn't match its
  output schema fails the test). The **`overlay`** map sets instance-config options for the test — this is how
  you exercise a config-gated path:

  ```kotlin
  val cxt = Startup.mkTestBootCxt("obfOn", "obfTest", mapOf(ACFG.obfuscateSensitiveErrors to true))
  ```

- **`Startup.mkBootCxt(...)`** — the raw boot, no unit-env forcing. Use it to test behavior in a **non-unit**
  environment, e.g. a startup guard: `mkBootCxt("g", "gI", mapOf(ACFG.env to ENV.dev, ACFG.inMemoryOnly to true))`.

- **Boot only as far as a script does (issue #1289).** Both boots take a `stage`: `BootStage.ready` (the default, a
  serving node), `initialized` (every service through `checkInit`, none through `checkReady`, so no scheduler and
  no boot-time provisioning), or `collected` (only the `services` named, and no database). A test of a script boots
  to the stage the script does, e.g. `mkTestBootCxt(n, i, overlay, stage = BootStage.collected, services =
  setOf(FileStoreService.serviceName))` for `CheckFileStore`. An instance name is held to one stage.

- **Share an instance by default; justify a private one (issue #1075).** In `base:kdn`, take the
  `TestInstances` entry whose setup you need -- `TestInstances.default(cxtName)` for the base components, or a
  profile such as `storedConfigWarn`, `envAuth` or `notTestInstance`. Each call returns a **fresh context** on one
  shared instance, so re-binding your context's client or user touches nobody else. Isolate yourself there with
  clients and user addresses of your own (`TestUser.create` *finds* an existing address and keeps its level, so a
  reused address is somebody else's user), and never count or list everything on the instance. Boot an instance
  of your own (`mkTestBootCxt` with a name of your own) only when the test changes something instance-wide, and
  say which in a comment above the boot: the instance clock, the job scheduler, instance configuration set while
  running, a restart against its own database, the boot itself under test, or a setup no entry has. A setup other
  tests could share goes into `TestInstances` instead; within one file, share one instance across its tests rather
  than booting one per test. In the `unit` environment the registry **refuses** a cached name asked for with
  other components or settings, since a cache hit would otherwise ignore them silently.
- **The `sample` module has its own: `SampleTestInstances` (issue #1736).** `default(cxtName)` is a node with the
  sample loaded, `reference(cxtName)` the same under the `reference` flavor. The same rules hold, with one more that
  the sample's fixed clients make easy to break: acme and globex hold every spec's forms, so never list or count a
  whole client -- find your own forms by owner (`EI.user`) or id. A spec that publishes acme's or globex's
  configuration, runs a report over a whole client, or counts a client's forms or users boots its own, saying so.
  Check a spec meant to share with `-Pkdr.concurrentSpecs=4`, which runs specs side by side and so finds a count
  that only held because nothing else was running.
- **Merging spec files keeps each one whole.** Where several small specs on one subject become one file, each keeps
  its body verbatim as a file-private factory under its own KDoc -- `private fun xTests() = stringSpec { ... }` --
  and the merged class `include`s each (`include(xTests())`; `FormStateTest`, `DemoSimulationsTest`). Every test
  keeps its own context, helpers and name, so nothing in a merge can change what a test checks.
  - **A function, not a `val`.** A top-level `val` would run every part's setup -- boots, provisioning -- in the file's
    static initializer, so one part's failure would surface as an `ExceptionInInitializerError` that fails every
    part and hides its cause. Called from the class, a part's setup runs where the spec is built.
  - **The `private` keyword is needed here**, despite the code guide's preference for `@KdrPrivate`: every merged
    file in a package declares its parts at the top level, and only the keyword keeps two files' `xTests` apart.
  - **Running one part's test.** A part is no longer a class `--tests` can name, so filter by test name through
    Kotest's own filter, which matches the test's whole path (spec, then name) as a glob:
    `kotest_filter_tests='*a rerun tops up*' ./gradlew :base:kdn:test --tests '*DemoSimulationsTest'`. Every
    part's setup still runs, since the parts are built with the spec; only the tests are filtered. To reproduce an
    order-dependent failure (above), name the merged spec in `--tests`: its parts run in the order it includes them.

- **An in-memory database is one per instance name, and outlives the instance.** Unless `KDR_DB_NAME` names
  it, an in-memory H2 database takes the instance's name (issue #836), and the URL carries `DB_CLOSE_DELAY=-1`,
  so its rows last for the whole JVM and are found by name. Two consequences. Cases that boot the **same**
  instance name — the common spec-level `val cxt`, and every test on a shared `TestInstances` entry — share every row, so a value one case asserts by content (a
  search for "Ada Lovelace") can match a user an earlier case created. And separate instances meant to share
  data — a restart, a second node — must name one database with `KDR_DB_NAME`, or the second boot finds an
  empty one. Prefixing fixture addresses and names with something specific to the test is still cheap
  insurance: before #836 every spec shared one database, and a plain `chief@example.com` in one test took the
  address another built its administrator from.

- **A malformed Markdown fragment fails the whole suite**, not one test. Tests run in `ENV.unit`, where the
  startup fragment check is `strict` (issue #294), so every `mkTestBootCxt` refuses. That is deliberate — it is
  the same defect a `prod` node would only warn about — but it means a broken `${...}` in a `.md` file reads as
  "everything is broken" rather than as a content error. `KDR_FRAGMENT_CHECK=warn` gets you booting again while
  you chase something else.

- **`ACFG.isTestInstance` in the overlay decides that flag outright** (issue #215), and is the only way to
  test how a **real** node behaves — `forTestingOnly` endpoints absent from the store, test-only debug output
  withheld. Everything else about the flag is inferred through a chain of ORs that can only ever say *yes*: a
  test runs in `ENV.unit` **and** in memory, and either alone re-asserts it, so setting the env var false
  changes nothing.

  ```kotlin
  val cxt = Startup.mkTestBootCxt("prod", "prodShapedTest", mapOf(ACFG.isTestInstance to false))
  cxt.instanceConfig.isTestInstance shouldBe false   // assert the premise, or the test proves nothing
  ```

  That premise assertion is the point, not ceremony: a fence test that silently ran on a test instance would
  pass for the wrong reason, and a fence test that cannot fail is worse than none. Note the consequence —
  `becomeUser` is gone in such an instance, so the caller is anonymous.

- **A public test deployment (issue #1150) is booted with `Startup.mkBootCxt`**, not `mkTestBootCxt`, which forces
  `ENV.unit`: it is a test instance in `dev` with `KDR_PUBLIC_TEST_DEPLOYMENT` on and the header trust stated
  (`ACFG.trustEnvAuthHeader`). Such a node mails a caller without env auth **for real** under some settings, so point
  the provider key at a secret nobody holds (`MAIL.mailgunApiKeySecretKey` to a made-up name) and keep the admin
  domain under `.test` -- a developer's secrets may hold a real key. Ask `MailService.deliveryFor` what would happen to
  a mail rather than sending one. `PublicTestDeploymentTest` is the worked example.

## Documentation-drift checks: keep every one
<!-- Theme: #DOCDR -->

Some tests exist so documentation cannot fall behind the code: each fails the build when a document, a skill or a
generated reference says something the code no longer does. They look like tests of documentation, and they are the
only thing between a renamed endpoint and a guide that still names the old one, so **a cleanup never deletes one or
loosens what it asserts** (issue #1737). Moving one into a merged file is fine. Each is tagged `#DOCDR`, so
`grep -rn DOCDR --exclude-dir=build .` lists them all: on the class's KDoc when the whole file is a drift check, and as
a `// Theme: #DOCDR.` comment in the test block itself when only some of a file's tests are. Tag a new one the same
way, so a cleanup slimming a mixed file sees which block it must keep.

| Kind | Tests | What fails when the docs drift |
| --- | --- | --- |
| Skills | `EndpointSkillExamplesTest`, `SchemaSkillExamplesTest`, `TableCacheSkillExamplesTest`, `FlavorSkillExamplesTest`, `ImagesSkillExamplesTest`, `TestClientSkillExamplesTest` | A skill's example no longer compiles or does what the skill says. |
| Documents run as programs | `ApiGuideTest`, `PublicWalkThroughTest`, `WalkThroughAssistantTest`, `ConfDemoDocsTest`, `GrantsDemoDocsTest`, `ClaimsDemoDocsTest` | A request, field, choice or step a page shows is not the product's, or (the grants demo) a copy key with a place is not reworded by the demo or shown on its pages. |
| Generated references | `ReferenceCopiesTest` for the copies, and a check per page that it lists everything the code declares: `FactsReference` and the facts test in `CFactRegistryEndpointTest`, `RolesReference`, `SchMessageReference`, `SchLayoutReference`, `ConfigReference`, `ReferenceIndex`, `CopyReference`, `ScriptReference`, `ReportPathReference`, the reference tests in `SchMetaSchemaTest` (schema dialect), and the endpoint and environment-variable tests in `ReferenceCopiesTest` | A committed copy differs from what the code generates, or a page leaves out something the code declares. |
| Operator reference | `EnvVarReferenceTest` | The operator view of the variables a node read, which no static file could show, stops saying how each resolved. |
| Tests a document names | `NamedTestsTest` | A test `docs/design/gedra/value-timing.md` (or another document) names by its file and name was renamed or removed, or no longer opens with its story in a comment. |
| Links and wiring | `RepoDocLinksTest`, the reference links in `HomeUiConfigEndpointTest`, `SitePoliciesTest` | A link or a declared document leads nowhere. |
| Registries | `ThemeTagsTest`, `MarkdownRoleStylesTest`, `CopyNotesTest` | A tag is used without being registered (or a registered one marks too few places), a declared Markdown role has no style in `app.css`, or a shipped copy key has no copy note. |

The copy check and the per-page checks are not redundant. `ReferenceCopiesTest` holds a committed copy to what the
generator writes, so an item the generator leaves out is missing from both and passes. Only the page's own check, which
holds the page to what the code declares, catches it, so **every generated page has one**. A new page gets its check in
the same change.

**A change to what one of these covers updates the document in the same edit.** The failing test says which, and for a
generated reference `./gradlew :launch:refDocsDump` rewrites the copy. A test that only pins wording no document depends
on (a hint, a flavor's copy) is not a drift check, and is free to go.

## How much to test

Cover a mechanism **once**, plus the cases where its behavior genuinely diverges: seven tests of the same bounds check
for four types teach a reviewer less than two pointed ones. Set the depth by where a bug would hide, not by how much
code is under test. Simple logic with an obvious shape -- bounds, formatting, a resolver with three branches -- gets
one pass and its divergent case. Code where a mistake fails *silently* -- schema variants, trait composition, cache
coherence, anything that answers plausibly when wrong -- gets the thorough treatment. Likewise, skip a live server or
browser check for a change that only adds to a path already exercised; keep it for a changed traversal, a changed DOM
contract, or a failure a green suite cannot see.

## Two kinds of test: focused, and flow

Most tests are **focused**: limited setup, one behavior, their own instance, as above. But a per-test instance
throws away everything that accumulates — elapsed time, prior logins, prior failures, another user's rows —
and that is exactly where feature-interaction bugs live. It also pays the setup cost again per assertion.

So behavior that depends on *accumulated* state goes in a **flow test** instead (`AuthFlowTest` is the worked
example): one instance declared at spec level, many named blocks running in declaration order as a single
continuous session. Blocks stay separately named so a failure still says what broke; what you trade away is
order-independence, since a block that fails takes the ones after it with it.

Three conventions make a flow test survivable — all of them learned from `AuthFlowTest`:

- **The clock only moves forward.** `cxt.instanceConfig.clock.advanceBy(...)` (issue #160) is a one-way
  ratchet. `now()` also stamps persisted `createdAt`/`touchedAt`, so a rewind future-dates rows already
  written and surfaces later as an unrelated failure.
- **Each block owns its identifiers** — its own contact, username and source IP — so one block's per-contact
  and per-IP rate-limit keys cannot silently throttle the next. Reuse an earlier block's user only on purpose,
  and say so in a comment.
- **Unwrap responses through a helper that reports the error envelope**, not a bare `getValue("results")`.
  Ten steps in, "expected a success but got 400: …" is the difference between a two-minute fix and a hunt.

The hard boundary: a test needing a **different instance-config overlay** can never join a flow — the unit of
sharing is the instance config. Boot it separately, in the same spec if it reads better there.

## Unit tests: TestHttpClient

`TestHttpClient(cxt.instanceConfig)` (in `base/common`, main source — usable from any module's tests) drives
the in-process pipeline. It **carries cookies across calls**, so a login on one call authenticates the next.

- `sendJsonGetRequest(path, args?)`, `sendJsonPostRequest(path, body)`, `sendJsonPutRequest(path, body)`,
  `sendJsonDeleteRequest(path, args?)` → the parsed response envelope map. Paths are the endpoint's own
  (`/auth/self/info`); the client prepends `/kda`.
- `sendGetRequest`/`sendEditRequest(path, args, data, method)`/`sendDeleteRequest(path, args?)` → the
  `RequestHandler`, whose `rptStatusCode` lets you assert an error status (a validation failure is 400, a
  missing resource 404). `method` is an `HttpMethod` (`POST`/`PUT`); a DELETE has its own call because its
  input rides in the query string rather than a body.
- `sendUploadRequest(path, parts)` → the `RequestHandler` of a `multipart/form-data` request: `parts` is the
  input fields, a `ContentData` for the file and any other value for a field travelling with it. There is no
  wire to encode onto, so the parts reach the handler already decoded -- this exercises the endpoint, its
  validation and its handler, **not** Jetty's multipart parsing, which only a real request does (a browser or
  `curl -F` against your own server).
- `sendRawBodyRequest(path, args, body)` → the `RequestHandler` of an `application/octet-stream` request whose body
  is `body` (issue #1836): a part of an upload to a `fileChunkEndpoint`, `args` in the query string. A `contentType`
  other than octet-stream is how a test shows it refused.
- **Range requests** are headers on the client: `setHeader("Range", "bytes=0-99")` (and `If-Range`, `If-None-Match`)
  before a GET of a download returning `StreamedContent`, then `rptStatusCode` (206, 304, 416), `rptResponseBytes`, and
  `rptResponseHeaders["content-range"]`. Take the header off again (`curHeaders.remove("range")`): it rides on every
  later request. Over a real socket, `TestHttpServer` with the JDK's `HttpClient` (`StreamedRangeEndpointTest`).
- `sendGetRequestRaw("/st/…")` → the `RequestHandler` for a path **outside the API root** -- a content server's
  address. Read `rptStatusCode`, `rptResponseBytes` (a binary body; `rptResponseData` is a text one),
  `rptResponseMimeType` and `rptResponseHeaders` (keyed lower-case) from it.
- Pull the payload out of the envelope with the shared conversion helpers, exactly as the existing tests do:

  ```kotlin
  fun results(resp: Map<String, Any?>) = resp.getValue(EP.results)!!.toJsonMap()
  fun Map<String, Any?>.obj(key: String) = getValue(key)!!.toJsonMap()   // a nested object
  fun Map<String, Any?>.list(key: String) = getValue(key) as List<*>      // items
  ```

Worked examples: `SchemaComplexEndpointTest` and `UiConfigEndpointTest` (both in `base/kdn`).

## Unit tests: config-resolution helpers, directly

For a pure config-resolution function (the `something(config): Boolean` shape), skip the boot and build a
config by hand — faster and clearer. `getEnvVar` (and `getEnvBool`, which every boolean variable is read
through) reads **instance-config entries before the real process
environment**, so you can inject an "env var" with `put`:

```kotlin
val c = KdrInstanceConfig("t", ENV.local, ENV.liveSource).apply { put(SomeObj.someEnvVar, "true") }
SomeObj.resolves(c) shouldBe true
```

See `ErrorObfuscationConfigTest` (in `base/common`) for the three-way (config option / env var /
environment) resolution pattern, and `KdrInstanceConfigTest` for the same shape on `isTestInstance`.

## Unit tests: authenticated tests with TestUser
<!-- Themes: #ENVAT, #SECGT -->

`TestUser` (in `base/common`, `user` package) is an authenticated `TestHttpClient` plus the `cxt` it was built
from. `TestUser.create(cxt, email, level)` calls the `forTestingOnly` `/fixture/becomeUser` endpoint through a
fresh client — creating the user if needed and capturing the session cookie — so every call it makes is *as
that user*. `level` is a rung of the privilege ladder (`ROLE.user`, `ROLE.operator` or `ROLE.admin`, each
including the ones below it) and applies only to a user being **created**: becoming an existing user gets you
whoever is already there, roles and all. A created user starts with its `persona`'s default roles (issue #1647),
so `persona = PERSONA.editor` holds `editor` and `persona = PERSONA.admin` with no `level` is an administrator; a
`level` given sets the rung over them, and with neither the user is at `ROLE.user`. `name` (create-only) sets their real-world name
(a person's full name, distinct from the username / `publicName`) — reach for it when the feature under test
reads the owner's name, e.g. a `prefillFromOwner` on the `name` attribute (issue #736). Since the identity split
(issue #747) an address is an **identity** that may have several users, one per client, persona and `personaSuffix`:
`userClient`, `persona` and `personaSuffix` together name *which* of the address's users to become -- found when it
exists, created when it does not, and **recovered** (same user, unregistered again) when it was deleted
recoverably -- and naming none logs in as the identity's default user (the chosen default, else the one most
recently acted as, else its first, among the registered users; a fixture user is registered on creation).
`personaSuffix` is the UAT batch discriminator (`A`, `B`, `1`, `2`).

`example.com` addresses work in `unit` and `local` with no setup. A node booted in another environment (`dev`, say)
lets only an env-authed caller sign in, register, or be sent a code as one (issue #1992,
`AddressRules.requireExampleAllowed`), since an untagged address there is made an administrator. Such a test signs
its example users in through a client carrying env auth, or uses an address on a `.test` domain; `ACFG.exampleNeedsEnvAuth`
overrides the default either way.

A **guest** (issue #1993) is made by signing in, not by the fixture: POST `AEP.guestSignIn` with `AFLD.guestId` from a
`TestHttpClient` on an instance whose overlay sets `GuestAccounts.signInEnvVar.name` to `"true"` -- an instance of the
spec's own, since the setting is instance-wide -- and wrap the client and the answer in a `TestUser`. Give each client an
`X-Forwarded-For` of its own, or the per-address limits (three new guests an hour, unless
`GuestAccounts.newPerAddressMaxEnvVar` is set) count every client as one. `GuestAccountTest` is the example.

```kotlin
val alice = TestUser.create(cxt, "alice@example.com", level = ROLE.admin)
alice.userId shouldBeGreaterThan 0L
alice.getData("/profile/ui/config")   // made as alice; getData/postData unwrap `results`, and fail on an error

// A deployment operator: the operator level plus the `allClients` capability. Since #464 the `operator`
// section requires the capability as well as the level (it is a deployment-wide surface), so the level
// alone -- a client-confined operator -- no longer reaches it. `createFullAdmin` is the admin equivalent.
val opal = TestUser.createOperator(cxt, "opal@example.com")
opal.getData("/operator/system/info")            // the deployment operator section
opal.expectError(EXC.notAuthorized, ADEP.users)  // ...but not an admin one
```

**A call that should succeed fails the test when it does not** (issue #1173). `getData`, `postData`, `getItems`,
`getItem`, `postItem`, `postItems`, and `deleteData` throw an `AssertionError` on an error envelope, naming the
status and message, rather than returning an empty result for a later assertion to trip over. A test that asks
"is there anything?" of an endpoint that answers *nothing* with an error, such as a client with no stored
configuration (a 404), reads the status itself: `expectError`, or `user.client.sendJsonGetRequest(...)[EP.status]`.

**A failure message says what the request logged.** `TestHttpClient` captures every request's log lines, down to
debug (`captureLogs`, on by default). Those failures and a mismatched `expectError` append them, so a 500 in a test
comes back with the lines that led to it. The lines stay out of the response; read them from the returned handler's
`logCapture`. **Do not assert on log text**: wording changes for reasons unrelated to behavior. What a test needs to
assert belongs in a structured `explain*` tag.

**An upload as a user is `TestUser.upload(path, parts)`** -- `sendUploadRequest` on the user's client. Unlike
`getData`/`postData` it returns the **whole envelope**, not `results`, so one call serves a test of a refusal as
well as of a success: read `[EP.results]` from it, or `[EP.status]` and `[EP.errorMessage]`. `ClientWebAssetsTest`
(`base/kdn`) is the worked example, and of reading a content server's answer as a signed-in user
(`user.client.sendGetRequestRaw`).

**A fixture needs test access** (issue #1149): on a test instance, a `forTestingOnly` endpoint exists only for a
caller whose env auth is effective (`KdrCxt.hasTestAccess`); to anyone else it is a real node's 404, absent from the
catalog, and the diagnostic `_debug` tags and the app config's test flags are off for them too. Unit tests
deliberately do **not** assume env auth (`ENV.unit`; it would flip the baseline every test reasons from), so a fixture
call carries it explicitly: `TestUser.create` sends the env-auth header on its own `becomeUser` call only, and
otherwise

```kotlin
admin.withTestAccess { admin.getData(SIM.list) }                       // one block, as this user
val fixtures = TestHttpClient(cxt.instanceConfig).alwaysWithTestAccess() // a client that exists for the fixtures
```

Both send `X-Kdr-Env-Email: fixtures@unit.invalid`, which a test instance trusts by default. A real-HTTP test
(`TestHttpServer` + `KdrHttpClient`) passes that header itself, or boots with `ACFG.assumeEnvAuth` to be shaped like a
developer's local server, as `ProbeSessionTest` does.

**The env gate, simulated (issue #1865).** A deployment behind the env gate (`KDR_ENV_GATE`) needs a Google sign-in for
everything. A local server simulates it on a host label containing `admin` under `.localhost`: open
`admin.kd4.localhost:<port>/wa/...` and you land on that page signed in, with env access, as the JVM's `user.name` at
`KDR_ADMIN_EMAIL_DOMAIN` (which must be set), with no Google screen. The env access is in a cookie of its own
(`kdrEnvGate`), apart from the session, so you may then become or switch to another user and keep it. `kd4.localhost`
stays ungated, so the two views sit side by side, each with its own cookies. Assumed env auth does not count on a gated
request. In a test, boot with
`EGATE.simulate` and `EGATE.simulatedAddress` and send that `Host`; for the real flow, `EGATE.codeExchange` and
`GOOG.googleKeySource` stand in for Google, as `EnvGateTest` does. A component whose endpoints a gated deployment
opens through its allow list (`EGATE.allowList`) holds the node to what it answers without env access with
`EnvGate.requireAnonymousSurface(cxt, listOf("GET /kda/health", ...))`, which throws naming any path that differs.

This works in unit tests because `env == unit` allows test endpoints. Test-only endpoints (marked
`forTestingOnly` on the builder) are dropped from the store unless a deployment allows them
(`KdrInstanceConfig.isTestInstance` — an explicit config entry decides it either way, otherwise inferred as
the `KDR_TEST_INSTANCE` env var, or `ENV.unit`, or `inMemoryOnly`), and a server that claims to be a test
instance outside `local`/`unit` fails startup in `SchemaService.checkInit` — so they can never reach a real environment. Add convenience methods to
`TestUser` as more involved multi-user simulations need them.
