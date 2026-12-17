# Deferred work

Things we have deliberately decided **not** to do yet, each grouped under the condition that should make us
revisit it. This is **not** a backlog. The GitHub issue tracker is the action queue — every open issue is
meant to be acted on soon — and deferred work lives here instead, so the tracker never fills with issues
everyone has silently agreed to ignore.

## How this file works

- **Grouped by trigger.** Each `##` section is an observable condition; the items under it are what to do once
  that condition holds. So when a trigger fires you read one section and see everything it unblocks.
- **Triggers, not wishes.** A trigger is something you will *notice* — "when a second deployment exists," "when
  we support clients." "When the app is mature" is not a trigger; it never arrives.
- **Promote and delete.** The moment a trigger fires — or an item simply becomes actionable — move it to a real
  issue and remove it here. This file only ever holds *not-yet-actionable* items; anything ready lives in the
  tracker.
- **Reachable from context.** Link into an item by its section anchor from the code or a closing issue comment,
  e.g. `// deferred: see docs/development/deferred-work.md#when-a-deployment-serves-real-clients`, so it is found while
  working on the relevant code, not only by reading top to bottom.
- **Keep items short.** The trigger, a line or two of what and why, and links back to the source — enough to
  reconstruct the decision, not a design doc.

## When a deployment serves real clients

The point at which untrusted callers and real accounts exist, so production-grade auth and information hygiene
start to matter.

- **5xx wire redaction** *(from #97 §6).* Redact internal 5xx message bodies server-side, not only at the
  `sensitive` flag. Today `RequestHandler.handleException` obfuscates only errors explicitly flagged
  `sensitive`, and only when the deployment obfuscates; a generic 500 (e.g. a database failure) still carries
  its cause chain in the response body. The frontend hides it from the user (#111), but it is on the wire. Add
  a status/config-driven redaction policy on top of the existing `obfuscateSensitiveErrors` resolver.

- **Single-use auth-form / verification tokens** *(from #155).* Persist generated auth-form tokens in the
  database, recording whether each may be used to set a password when its verification token is generated. Add
  logic so a verification token can be consumed only once.

- **Server-side session store + invalidation** *(from #155).* Persist a hash of the auth cookie plus the
  relevant session information into a data store at the time the cookie is generated — and the same for any
  other mechanism that grants temporary login state. Every potentially-authenticated request loads this session
  information. On logout the session is marked invalid, and every session sharing the same auth credentials can
  no longer act as that user. Add an admin endpoint that lists all active sessions, including their creation and
  expiration dates. Design it with what sessions already do without one: each request holds a session to its
  client's lifetime, measured from the sign-in the cookie carries (#1308), and #1372 plans renewal past half that
  lifetime under a hard cap. None of that ends a session at logout or when a credential is revoked, which is what
  the store is for; a store would also record each renewal.

- **Google sign-in: bind the ID token with a `nonce`** *(#157 review).* The ID token is verified by
  signature / audience / issuer / expiry, but is not bound to a single sign-in, so a captured token can be
  replayed within its (~1h) validity to log in as that user. Generate a nonce in the frontend, pass it to
  Google (which embeds it in the token), and check it in `GoogleIdTokenVerifier.verify` against what the browser
  sent. Defense-in-depth on top of the audience binding, and Google's own recommendation for the ID-token flow.

- **Auto-admin's scope should narrow before production** *(from #225, revised by #352).* The rule grants `admin`
  (which ranks above `operator` on the role ladder) and `allClients` to a no-`+` address on a controlled domain —
  the configured `KDR_ADMIN_EMAIL_DOMAIN`, or `example.com` outside production. #352 settled two thirds of the
  original item and left this third. It **no longer re-applies on every login**, so the grant is a statement about
  how an account was provisioned rather than a standing property of an address; and it keeps `allClients`, because
  dropping it would leave a fresh deployment unable to reach its own admin surface by any route but the `GrantRole`
  script. What remains is production: the design has `example.com` not working there at all — which holds, since it
  is a controlled domain only outside production — and only a subset of admin-domain addresses holding
  `allClients`. That is not built, and cannot be tested against anything real until there is a production
  deployment to narrow. Every deployment already has more than one client (`hub`, `public`, and the sample's), so
  what this waits on is production, not a second client.

- **Cookie consent, and a `deviceId` minted before login** *(cedar lesson).* Logging a `deviceId` that traces one
  browser across anonymous browsing and repeated login/logout was a high-value search key in cedar. It requires
  minting the `deviceId` cookie on the first (anonymous) request, and cedar found the cookie-privacy/consent question
  a big enough deal to reshape how cookies were set. Today `deviceId` is deliberately **login-gated** (minted only at
  login, in `RequestService.checkAddAuthCookies`), and no consent is asked for. Settle how consent is asked and
  recorded first; only then consider the early `deviceId`. If revived: split minting (unconditional, early) from
  `recordDevice`/auth-cookie writing (login-gated), and never `Set-Cookie` on the immutable-cached static assets
  (#137). The cookie already has its own lifetime, 60 days apart from the session's (`AUTHC.deviceCookieMillis`,
  #1308).

## When an organization has to hide content, not just narrow it
<!-- Theme: #RDSCP -->

The point at which someone expects an organization to be a confidentiality boundary rather than a convenience
filter — two orgs in one client whose content must not cross.

- **The organization filter is lenient by design, and so cannot hide anything** *(from #225).*
  `ReadScope.admitsOrg` admits a row whose own org is null, so content belonging to the client as a whole stays
  visible to every organization inside it. That is deliberate and worth keeping by default: strict matching
  would make everything a client wrote before adopting organizations vanish the moment somebody was given one
  — an adoption cliff indistinguishable from data loss. The cost is that an org narrows a view without ever
  sealing it, and nothing today says so to whoever assigns one. Revisit as a per-client choice (lenient while
  adopting, strict once migrated) rather than a global flip, and expect a backfill: making it strict is only
  safe once every row that should belong to an organization actually carries one.

## When frontend errors are shipped to a third-party logger

The point at which a render failure in production is *recorded somewhere* rather than only sitting in one
user's console — which is what makes it worth interrupting them about.

- **Show the user a designed apology, not the current panel** *(from #223).* The error boundary added in #223
  keeps the app alive and shows a deliberately plain "this section could not be displayed" card, with the
  detail withheld unless `showErrorDetail` (the backend's `isTestInstance`) says otherwise. That is the right
  behavior while a failure goes unreported: there is nothing to promise the user, so promising nothing is
  honest. Once errors reach a logger, the trade changes — the failure is now known to us and being acted on,
  so the page can be taken over with a proper "We are sorry…" treatment that says so. The seam already exists:
  `ErrorFallback` in `webapp/.../ErrorBoundary.kt` is a plain component the boundary swaps in, and
  `installGlobalErrorHandlers` is where the non-render failures already arrive and currently only report.

## When schema is exported for third-party tooling

The point at which somebody outside this codebase needs the API in a form their own tools read — most likely
a YAML file to point Swagger at, which is what penetration testers and clients building integrations ask for
first. Noticeable because someone asks for it by name.

- **Project a derived field out of a `$ref`'d type, not just the top level** *(from #254).* An endpoint's
  published input schema drops its `g-derived` fields, but only the flat top-level ones. A derived field
  *inside* a referenced type stays visible, because the catalog ships one `$defs` bag that the input and the
  output both resolve against — removing it there would take it out of the response schema too. Fixing that
  means the input and the output carry separately projected defs, which is a change to the shape of the
  catalog and is only worth making once something consumes an export. Until then the keyword travels and each
  surface honors it, which is why the form draws no control for such a field. The same projection would let
  the input schema state resolved defaults, such as the input trim, that the catalog leaves out today (#772).

- **Strip the default branch from a strictly-read union** *(from #301).* A manufactured entry union always
  declares a default branch, so an unrecognized `traitId` can pass through where that is the right answer.
  Whether a *reader* uses it is a policy the reader applies — `SchOpts.allowUnknownVariant` — and a strictly
  read endpoint therefore honors less than the document it publishes says. Its exported schema has to have
  the `discriminator.defaultMapping` and the default branch removed, or we publish a schema we do not honor
  and a client's own tooling calls a payload valid that we return a 400 for. It is a second projection at the
  boundary that already has to project `g-derived` out of input shapes, not a new mechanism.

- **The rest of the export contract is already written down**, in two places. The `SCH.gPrefix` KDoc in
  `SchemaConstants.kt` holds the rule itself: `g-` keywords stripped by default, a small transformer table for the
  few with a standard equivalent, and the governing rule that an inexact conversion must be *stricter* than us
  rather than looser. [`docs/design/gedra/entry.md`](../design/gedra/entry.md) adds `discriminator.mapping`,
  synthesized at export from the branches' `const` values, and the one known gap: `g-primaryKey` has no standard
  equivalent, so stripping it makes the export looser, which is accepted because the constraint governs our own
  stored entries rather than anything a third party validates. Read both before starting: the decisions are made,
  only the code is missing.

## When public API documentation is written

The point at which we publish documentation for people calling the API from outside — a page, not only the
catalog. Noticeable because somebody sits down to write it.

- **A general page on how the API works** *(from #772).* The catalog's per-field schema does not tell the
  whole story: it is JSON Schema (draft 2020-12) plus our `g-` keywords, and some of its behavior comes from
  defaults that never appear on a field — plain string input is trimmed, a blank scalar counts as absent,
  and numeric, boolean and date fields coerce from strings. The page states those as global rules, so a
  field's schema only has to show where it departs from them (`g-outerWhitespace: "keep"`,
  `g-allowCoerce: false`). The rules are in `docs/development/code-guide.md`'s "Relaxed validation and coercion is the
  default" section.

## When an endpoint the documentation names turns out not to be published

Noticeable when a reader, or an AI following the walk-through, cannot find an endpoint in the catalog that a page
told them to call: a caller without env auth is shown only `publicApi` endpoints.

- **A check that every endpoint the documentation tells a caller to use is `publicApi`** *(from #1483).* #1483
  publishes what an AI needs to configure one client and its users, decided endpoint by endpoint, and a page naming
  an endpoint is a prompt to decide rather than the decision (the reference describes `bundle/publish`, which stays
  unpublished). A test could read the documents `RepoDocLinksTest` already reads, find each endpoint path, and fail
  on one that is neither marked nor on a short list of endpoints deliberately left unpublished, so a page that
  starts telling readers to call something unpublished is caught rather than found by a reader.

## When fragment copy computes with its data

Today a fragment *substitutes* values. The trigger fires the first time one **compares or calculates** with
them — `${minutes > 5}`, `${count * price}` — because that is when a value of the wrong type becomes possible.
Until then every substitution is "print this", which no type can get wrong.

- **Type-aware fragment checking** *(from #305; the half #314 left undone).* `/operator/fragments/check`
  reports the paths an entry requires and which ones a supplied map lacks, but it is a **presence** check: it
  never evaluates, so `${minutes > 5}` against a `"lots"` passes it and still fails at render, since that is not
  a number (a cleanly-numeric string like `"15"` now coerces, #608; a non-numeric one still throws, #293).
  Catching that means evaluating against realistic values, which means first deciding
  where those come from — supplied by the caller at the endpoint, or declared beside the fragment so a boot
  check can run with nobody present. Deferred because none of the paths the shipped copy reads compute, so a
  check with nothing to find would be tested against invented cases only.

## When a customer wants detailed provenance, including "where used", in the configuration UI

Today the copy editor (#1062) says *who set* a key -- the config, source or stored, or the template it came from --
and, per file, where the application shows it (`shownOn`). It does not say what *uses* a key. The trigger is a
customer asking for that: which workflow, layout or mail a piece of copy appears in, before they change it.

- **"Used by" rows for backend keys** *(from #1062's follow-ups).* The boot checks already find every layout and
  workflow-label `%{@t("file.ns.key")}` pull (`layoutPullProblems`, `LayoutCheckService`, `WorkflowRegistry`) and
  the pulls between fragment files (`MarkdownFragmentService.checkFragments`, kept as edges for cycle detection).
  Inverted into an index, they would give a key a "used by: workflow X's label for field Y" row. Covers backend
  files only (mail, the workflow help files); which page reads a *frontend* key is a string literal in the webapp
  (`copy.t("home", "brand", …)`) and would need usage tracking, which this deliberately does not add.
- **Author notes as key documentation** *(from #1062's follow-ups).* The `/- … -/` comment written just above a
  key in a `.md` file often says what it is for, and the parser strips it (`stripFragmentComments`). Kept as the
  key's note and shown in the copy editor, it is authored documentation rather than tracking. Sparse today
  (auth.md: 7 comments for 62 keys), so it would come with a pass writing the missing ones.

## When a frontend change breaks a page its author did not open

Today the practice is that whoever changes the front end drives it in a browser and looks. That holds while
one person can see the whole surface. The trigger fires the first time a change breaks a page its author had
no reason to open — which is also the first time the practice has demonstrably failed rather than merely
looked fragile.

- **A DOM/React test suite** *(the half of #161 that was not built).* `jsTest` covers pure logic — plain
  `Map`/`String` in, typed value out — and `jsBrowserTest` is **disabled** in `webapp/build.gradle.kts` so
  `check` never needs a headless Chrome; that disable line is the re-enable point. Nothing automated renders a
  component, drives a form, or exercises `fetch`. The coupling that makes this matter is already here: the app
  bar and the profile page both render `UserProfile.displayName`, so a change to one *is* a change to the
  other, and no existing test would notice. Deferred because it needs a harness decision first, and picking one
  is most of the work. There are three candidates:
  - **jsdom under the existing Node tests** (or happy-dom, a faster alternative). It is a DOM implemented in
    JavaScript, which React renders into as it would a browser, usually driven through React Testing Library.
    antd's own tests run this way. It needs a dev dependency and Kotlin `external` declarations, not a new
    runner, and is probably the cheapest of the three. It covers behavior — state, events, and the text and
    errors that appear — but not looks: there is no layout (so antd Select's virtual option list renders
    nothing unless the test turns it off or picks by keyboard), no real CSS, and stand-in animation frames.
    #1407 is the kind of bug it catches: a commit-time check that saw the value from before a pick, a React
    state-timing fault that behaves the same in jsdom as in Chrome.
  - **An in-browser DOM suite** through the disabled task, which adds what jsdom lacks at the cost of a
    headless Chrome in `check`.
  - **Playwright driving a booted instance**, the only one of the three that exercises the real backend and
    `fetch`.

  Note #161 itself is closed: it delivered the pure-logic layer, so nothing currently tracks this.


## When a listener that outlives its page starts costing something

`onRouteChange` (in `Routing.kt`) adds a page's handler to the list the one app-wide `hashchange` listener calls
(#700), and nothing ever removes it. Five pages now do this — `EndpointCatalog`, `Users` (since #324),
`FormsPage`, `EditFormPage` and `CoreDetailsEditPage` — and every one of them mounts and
unmounts on each navigation to and from it, so what accumulates over a session is one live closure per visit,
each still running on every later hash change.

- **Cleanup for the `hashchange` listeners.** It is currently a leak rather than a defect: the handlers call
  state setters of unmounted components, which React ignores, so nothing observable happens. The trigger fires
  when something does — a handler with an effect beyond `setState`, a page whose re-derivation is expensive
  enough to feel N times over, or a heap that grows across a long session. Deferred because the fix is not the
  usual one-liner: this wrapper version's effect body is a **cancellable coroutine**
  (`useEffectOnce { … }` takes `suspend CoroutineScope.() -> Unit`), so cleanup means `try`/`finally` around
  `awaitCancellation()` rather than a `cleanup { }` block. The idiom is no longer new to `webapp` —
  `useIdleBump` uses it — but applying it still means changing five working effects for a leak with no symptom.
  `App`'s listener is deliberately exempt either way — the root never unmounts.

## When listings get long enough that losing your place in one costs somebody

A listing page is unmounted when it is left and mounted with no rows when it is come back to, so returning to it
(Back, or the menu) lands at the top: the browser's own scroll restoration runs on `popstate` before the rows have
arrived, and the page it left was shorter than the one it returns to. Measured on the Users page with 62 rows: a
scroll of 2000 came back as 0 (#1313). A refresh while on the page keeps its place, since a re-read replaces the
rows in place. The trigger fires when somebody works down a long list a form at a time -- opening a form from the
forms listing, then going back to carry on from where they were -- and has to find their place again on every
return.

- **Restore a listing's scroll position once its rows render.** The rows a listing showed already come back: the
  count shown rides the hash (`shown`, issue #1315), so the listing asks for the same rows again. What is missing
  is the position within them. Keep it per history entry (`history.state`, or a map keyed by the hash) and restore
  it once the page's rows have rendered, not on navigation -- which is per page: each has to say when its content
  is in, which a shared hook can ask for but not decide.

## When many people edit the same forms or users at once

Today a page learns that forms or users changed only by reading them again. A listing re-reads when it is reached
by an explicit navigation, such as a menu choice or a link, and restores from its hash on Back and Forward without
asking whether anything changed (#1315). Nor does a page sitting open re-read its rows: the idle poll re-reads only
the shell's polled configs (#1372), so a session is not kept alive by a tab nobody is at, and a long-open listing
stays as it was until the reader navigates or changes something. That is enough while a client's forms and users
are edited by a few people who rarely overlap. The trigger is a client whose people edit the same set of forms or
users concurrently, so a restored or long-open listing is stale often enough to mislead.

- **Tell the frontend when content changed.** The config UI calls the shell already makes on every refresh
  generation and idle poll would carry a latest-modified date for each kind of content (form documents, users), so a
  page knows its rows are out of date without fetching them. Those calls are polled endpoints, so carrying the dates
  there keeps a page that is only watching from renewing the session.
- **Offer the reload; do not force it.** When a page is reached through history, or when the reader is sitting on a
  page and the date moves, show a bar at the top, like the one offered when the web app itself changes, asking
  whether to reload the page's content. An explicit navigation reloads without asking, as it does now.

## When a site cannot serve KDR under its own host name

`embed.js` (issue #1977) assumes the site using it passes KDR's context roots through under its own host name, so the
page and KDR share an origin and the session is an ordinary first-party cookie (`docs/embed-guide.md`). A customer in
this position is encouraged to host the backend themselves, which makes the proxy theirs to configure. When a site
cannot:

- **Sign-in on KDR's own pages, with a redirect back to the site**, styled with the client's web assets, as hosted
  sign-in pages elsewhere work. The session stays first-party to KDR's host, and credentials never touch the site's
  page.
- **CORS with an allow list of origins per client**, for the API calls the script makes from the site's origin.
- **A token the script holds**, only if a site can use neither: a script injected into the site could read it, so it
  needs a security review of its own.

## When a customer wants to use `embed.js` inside their own front-end application

`embed.js` (issue #1977) is a script a page loads from the node, pinned by its integrity hash, so the rules a page
checks with are always the node's own. A customer building their own application (React, say, with npm and a bundler
such as Vite) would rather treat it as a library. Options, not a design; a component that builds and delivers the
application is only one of them:

- **A thin npm package**: TypeScript types for `window.kdr`, a loader that adds the script's tag, and perhaps React hooks
  over the calls. The loader names the bare `/wa/embed.js`, which revalidates (issue #2007), or the hashed address and
  integrity hash the application's build recorded from `GET /app/embed/script`. Asking the node for the hash at run time
  would protect nothing: whoever could change the script could change the hash served beside it. The Kotlin code stays served
  by the node rather than bundled into the application, so the two cannot drift apart. The types could later be
  generated from the facade (`@JsExport`).
- **Development against a local node** through the dev server's proxy for KDR's context roots, so the application and
  the API share an origin and the session cookie works as it does in production.
- **Delivering the built application**, from least to most KDR involvement: the customer's own proxy serves it beside
  KDR's context roots; the node serves the built files under `/cp`, as it serves a member site's static pages
  (`StaticSitePages`, issue #2007), but falling back to `index.html` for the application's own routes; or a component packages the build on its classpath, with a Gradle task running the npm
  build.

## When another page using `embed.js` shows a form to visitors who are not signed in

`embed.js` shows a save the server refuses in the server's own words (`EmbedDom.submit`), so a visitor who is not
signed in reads "Request requires the 'user' role and no user is logged in." The grants demo's apply page never lets it
come to that: it keeps what was typed and sends the visitor to sign up first, and the form is checked once they are
back (issue #2022). For a page that does not:

- **A plain message** for that refusal, such as "Sign in first to save this.", in place of the server's.
- **A reason on `kdr:failed`** (say, `signedOut: true`), so a page can act on it, as the grants site does, without
  matching the message.
- **Checking before sign-in.** `kdr.checkForm` is refused in the same words, since the workflow's form view it asks
  for is not shown to a visitor who is not signed in. A page could check what was typed before sending the visitor to
  sign up if it were.

## When one node must serve more than one member site

A member site (issue #2006) is declared apart from where its pages are served, and a node serves one of them under
`/cp`, the one a setting chooses. That is for local development and small deployments; a large one puts each member
app behind its edge. When one node must serve several sites' pages at once:

- **Sites under `/cp` by name** (`/cp/<site>/`), with the chosen one still at `/cp`. One content root, not a root per
  site: the dispatcher, the env gate, and the deploy docs each know the roots, and an edge already maps host names to
  paths.

## When a client wants its members kept out of the full application

A member who finds `/wa` gets the full application's view of their own forms, with an ordinary user's access. A member
site (issue #2006) is a simpler face, not a fence. When a client wants its member site to be the only way in:

- **A client setting that sends its plain users from `/wa` to its site**, leaving administrators and reviewers the full
  application.

## When a customer needs to keep someone out

Disabling a user (the Enabled box on the Users page) and deleting one recoverably are the same state, and registering
recovers it (`AuthFormHandler.createInitialUser`): a person who registers again at the address gets the same user back, in
the client it was in, with the roles a registration gives. A first Google sign-in can bring one back too
(`UserService.claimUser`). A permanent delete does not keep a person out either: it frees the address, so they may
register a new user. All of that is deliberate for a delete. Signing in by code and `kdr.signInOrRegister` do refuse a
person whose only user is disabled (issue #2120), and a member site refuses one disabled in its own client. But registering
through a site (`kdr.register`) admits a person whose only user is disabled in another client, as a new user in the site's.
When a customer needs somebody to stay out, such as a person who has left:

- **A blocked state beside disabled**, which registering and Google do not undo, only an administrator. It says who
  blocked the user and when, and the Enabled box's hint then says what disabling alone does not prevent.
- **Decide what is blocked**: the user in one client, whose administrator it is for, or the address across the
  deployment, which is the operator's. Blocking the one must not stop the person signing in to their users elsewhere.

## When an edge fronts a backend that allows anonymous access

Today an edge challenges **every** proxied request (#419), which is right while it fronts internal
deployments: everything behind it is for operators, and a caller who is not signed in has no business there.
That stops being right the moment a public-facing application sits behind one — a visitor who is *supposed* to
be anonymous is redirected to a Google sign-in they cannot complete and will not want.

The trigger is observable: the first route added for a backend whose application serves the public. A client's
member site behind an edge (issue #2006, whose pages and calls are public by their declaration) is exactly that.

- **Per-route anonymous access.** `EdgeProxyHandler` decides to challenge from the context root alone, so the
  answer is the same for every backend. The route entry of `kdr-deployment/thoughts-edge-server.md` §7 already
  anticipates this with an `allowNoEnvAuth` flag — a root not carrying it is challenged, one carrying it is
  forwarded as-is. Needs the route table, so it lands with that rather than before it.

- **Static assets should not be challenged at all** *(Sam, during the #419 discussion).* A page's CSS, JS and
  icons are not a place to make a login decision: an unauthenticated asset request either belongs to a page the
  caller was already allowed to load, or to one they were not, and the page itself is where that was decided.
  Challenging them means a signed-out visitor gets a sign-in page where a stylesheet belonged. This is
  *survivable* today rather than fixed — since #419 a background request is refused with a 401 the frontend
  acts on, instead of a redirect it tried to parse as JSON — so the symptom is a clean refusal rather than a
  broken page, and that is the whole of why it can wait.

- **A caller without env auth sees only the published API** *(Sam, during the #433 review; since #1128 with one
  exception, the endpoints generated for a client the caller oversees -- `SchemaService.shownWithoutEnvAuth`).* The endpoint
  catalog is curated by the section model today: an anonymous caller sees every anonymous section, which is 30
  endpoints and correct, since a login page needs `/auth/...` and a shell needs `/app/ui/config`. The intended
  end state is narrower — no env auth means the catalog shows only endpoints marked `publicApi`, so an
  outsider is shown the surface we document and support rather than everything they happen to be allowed to
  reach.

  Env auth is the right discriminator because it already means "arrived through our perimeter", so it
  separates the people who operate a deployment from the people who use it, without either becoming a role.
  The mechanism is in place after #433: the tag exists, the catalog carries it, and it already filters on it.

  **The precondition is what makes this deferred rather than a small change.** Only a first set is marked
  `publicApi` (#489: the gedra endpoints and `selfInfo`), so switching the default over today would show an
  outsider a catalog without the endpoints that let them log in — worse than the current behavior, and precisely
  for the people it is meant to serve. It needs the published set curated first, which is a product decision about
  what we will support rather than a code task. Note also that the anonymous sections are anonymous for a reason:
  whatever the rule becomes, an unauthenticated client still has to be able to find the endpoints that let it log
  in.

  The acceptance test already exists: the env-auth toggle from #360 was built partly so this filter could be
  exercised by hand.

## When a client wants to publish part of a bundle separately

A bundle -- one row of the stored-config table -- is the unit of write, publish, revert and the publish impact check.
So two workflows in one bundle are published together, always, and a client that wants to publish one without the
other has to have put them in separate bundles when it was written. Nothing moves an entry between bundles afterwards:
by hand it is a delete from one and a write to the other, two writes with no safe order on the latest tier (the trial
refuses the client holding a workflow id twice, and deleting first leaves the client without it). The conference demo
(#1134) keeps one workflow per bundle for this reason, and its README says so.

The trigger is a client asking to split a bundle, or to publish one workflow of several. When one does:

- **The atomic half is already there.** Every config write runs under the client's lock on `GedraConfigClientTran`
  (`underClientLock`, #843), and `writeConfigs` writes several bundles of one client in one transaction, judged by
  one trial that runs inside it. A "move these entries to that bundle" operation is one such block: read the source,
  drop the entries, write both bundles, trial the pair. The import is the one caller of `writeConfigs` today.
- **Publishing wants the same treatment.** `publish` is per bundle and per call. A split on a published-only client
  needs "publish these together", with the impact report (#935) run over the pair.
- **Stored references are the real question.** A form's state names a workflow by `WfRef`, bundle id plus workflow id
  (`gc.cd.acme.base~2#review`), pinning the revision on purpose. After a move, every engaged form's
  `computedAgainstRef` and its eligibility-failure records point at the old bundle. Either rewrite them in the same
  transaction, or let resolution follow a moved workflow by id within the client when the named bundle no longer
  holds it -- the forgiving choice, which keeps history readable. Decide this before building the operation.

## When a client wants a value that changes with time rather than with the data

`g-onWrite` (issue #1501) computes a value when the data is written, and stores it. A value that changes from day to
day while the data does not -- a price shown with today's discount -- cannot be stored that way, and nothing computes
one. When a client wants one, add **`g-onRead`**: one more `SchEventType` member and its executor, run where a read
surface presents entries, never stored. It would bring back an on-read computation as data, where #712's
`GedraDataDeriver` was Kotlin bound to one trait id.

## When a client wants to edit one item of a keyed array without restating the list

An array whose item type declares `g-primaryKey` refuses two items with one key (issue #1521), but an edit still
replaces the whole list. A merge that matches items by key -- change the 2024 item, leave the rest -- would have to
decide what a removal looks like (a `null` item? an item naming only its key and an action?), which no caller has asked
for. When one does, build it on the keyed-list merge rules (`MergeRule.Keyed` in `OverlayMerge.kt`), keyed by the item
type's key.

## When an API or form caller needs to send one item where a list is expected

A list-valued keyword or field takes a list, even of one (`g-onWrite` was settled that way, issue #1501): config is
written by developers and by code, and one explainable shape is worth more than two brackets. If casual callers need
the shorthand, make it an **input-only coercion** -- `allowCoerce` on an array wrapping a lone item into a one-element
list -- never a `oneOf` over unlike shapes: the value stays a list, a form always draws the list and never asks which
shape is meant, and an export needs no `oneOf`.

## When a client wants a field whose choices depend on another field

A schema's `if`/`then`/`else` is deliberately one shape (`SchCondition`, issue #253): a property is **required or
forbidden** depending on what another property holds. It cannot change a field's `g-options`, and the form rules say
so (`offeredChoices`: "the schema's choices are fixed per field today"). So "the session format offers *workshop*
only when the speaker has spoken before" is not expressible, and the conference demo (#1139) shows the required-when
conditional instead of it.

The trigger is a client asking for it; none has. When one does:

- **Let a `then`/`else` carry a property's `g-options`**, merged over the base list by the validator for the data's
  current state, and by `offeredChoices` for the form -- the one place the form's list meets the schema's, which
  its KDoc already names as where this would land.
- **Keep the closed-list promise at both ends** (see the section below): a value valid under the branch that held
  when it was written must still read back after the deciding field changes, or a stored answer becomes unreadable.
- **Design View's ghost for a conditional field** (#972) shows a field that is absent; a choice that is absent needs a
  marking of its own.

## When a client wants every word its people read in its own terms

A client rewords copy key by key, and the grants demo (`docs/grants-demo/`) rewords every key a client is likely to.
Some words a client's people read are still the webapp's own, with no key: the forms list's **New form** and **Create a
form** buttons, its count of forms, and an empty list's "You haven't created any forms yet." So a client that calls its
forms applications still shows "form" there.

- **Move them into copy** *(found with #1799, deferred here 2026-11-11).* Each becomes a key of the `home` file with a
  copy note, which `copyNotesTest` then asks the grants demo to reword, as the page-by-page move the "What is this?"
  files began (issue #1337). Left out because no client has asked to rename its forms, and the menu's names already
  change on the **Menu** panel.

## When a client's forms list has more columns than its users want to see

The forms list shows every column a client declares in `kdr:usageDef`, after the application's own, for everyone. The
conference demo dropped a column (#1612) because the table had grown wide, which is the cost the fixed set has.

- **Columns a user chooses** *(#1612, deferred here 2026-11-04).* Each user picks which of the client's columns they
  see, and in what order, remembered per user. The client's list stays the set to choose from and the default. Left
  out because a client can still keep its own list short, and no client yet has more columns than fit.
- **A minimum and a preferred width per column** *(from #1682).* The list runs a fixed table layout, where antd's
  column `minWidth` does nothing, so each column has one width and only Contains gives way. Measure the table and fit
  each column between its minimum and its preferred width, scrolling only below the minimums -- at 1100 pixels the
  display columns, To review, Workflows, and Status would then all be in view. The same model resizable columns
  (#1666) needs: a dragged width is the preferred, the minimum the floor. Worth it once the reordered list has been
  tried in a demo and Status still out of view is felt. A column's named size (`width`: narrow, normal, or wide, issue
  #1855) is the first step: it is the preferred width, and where a dragged width would start. Phones are a reason too:
  the conference demo is visited on them, and keeps to three columns, its id's narrow.
- **Columns a person resizes** *(#1666, deferred here 2026-11-17).* A person drags a column's edge to widen or narrow
  it, and double-clicks it for the default, and the list remembers it. Built with columns a user chooses: widths are
  the same person's preference for the listing, so they belong where those are stored, not in the browser now and per
  user later. It takes:
  - a header cell given through antd's `components.header.cell` (antd 6.5 has no resizing of its own), which passes on
    antd's own props, sorting and pinning among them, and adds a grip like Design View's inspector's
    (`InspectorResize.kt`);
  - a width per column applied as the columns are assembled, which `minTableWidth` already sums.

  Two things to settle then. A drag redraws a table of up to 500 rows, so measure it and redraw each frame or only when
  the drag ends. And Contains, which takes the room the others leave, needs a width once dragged, after which antd
  spreads spare room over every column.

## When a customer wants choices or a picker on a computed column

A listing column whose `display` is a lone `${field}` is searched as the field's schema says: its choices with their
labels, a yes-or-no for a boolean, or a range for a number or a date (issues #1500, #1508). A computed
`display` -- `${city}, ${state}`, or `${upper(code)}` -- deduces nothing: a declared `kind` gives it a range, but its
filter suggests only the values the forms hold.

- **A schema declared on the usage** *(#1500, deferred here 2026-10-30).* An optional schema on the column, a `$ref`
  to a type the client sees (its own, a global one, or a JSON Schema built-in) or an inline one, read for the same
  choices, labels, and picker the deduction gives. A declared schema would win over a deduced one. Left out because a
  computed value with a closed set of values is rare, and a declared schema over a single field could disagree with
  the trait's own.
- **A multi-choice field as a column** *(#1508, deferred here 2026-10-30).* A lone `${field}` over an array of choices
  (the conference demo's Topics) has no search shape, so it is searched as text. A "holds this choice" search, with
  the item's choices offered, would serve it.
- **A fallback over one field** *(#1508, deferred here 2026-10-30).* `${level ?: "unknown"}` is computed, though both
  sides could be judged the same field and given its shape.

## When a client wants a report's stored values on screen

A report's table shows a choice by its label, with the stored value as the cell's tooltip, and the downloaded file
holds the stored values (issue #1438). An administrator writing report paths or checking configuration may want the
values in the table itself.

- **A per-client setting** *(#1438, deferred here 2026-11-02).* A choice on the client, or on one report, to show the
  stored values on screen. Left out because the tooltip and the file already give the values, and no client has
  asked for them in the table.

## When a client wants a report from code withdrawn

A client can turn off a workflow it does not want, its code's included, with the `enabled` workflow parameter (issue
#1635), and so stop using the configuration that workflow binds to. A report is not bound to a workflow, so a report its
code or its template declares stays listed for the client.

- **An `enabled` switch on reports** *(from #1635, deferred here 2026-11-06).* The same rule as a workflow's: default
  on, set per client over the code's default, and turned off the report is not listed or run while its stored history
  is kept. See the code guide's [disable rather than delete](code-guide.md#disable-rather-than-delete). Left out until a
  client asks, since no client has wanted a code report gone.

## When an administrator wants a report's chart without opening Reports

A report may declare the chart its grouped run opens on, a bar or a pie of its groups (issue #1771), drawn in the
Reports page's Grouped view (issue #1772). Nothing shows that chart anywhere else.

- **A report's chart on Home** *(from #1771, deferred here 2026-11-10).* A home card (the `homeCards` block) drawing
  one report's chart for the client's administrators, the report named by the card. Left out until an administrator
  asks to see a figure without opening Reports.
- **A chart as an image or in an export** *(from #1771, deferred here 2026-11-10).* A chart saved as an image, or
  carried in the downloaded file, for a slide or a mail. Left out because the table and the file hold every number.

## When a client wants another kind of chart

A grouped run draws as a bar or a pie (issue #1771), and History draws a report's snapshots as bars over days (issue
#1037).

- **More kinds, and a pie of a History day** *(from #1771, deferred here 2026-11-10).* A line over days, stacked bars,
  or a pie of one snapshot's groups. `ReportChartKind` is a closed set the page draws, so each is a new entry and its
  drawing. Left out until a client asks for one.

## When long notes crowd a listing or a report

A field the schema marks long text (`g-longText`, issue #1550) holds free text over several lines. A report cell
holding such text keeps its lines and wraps within a bounded width (issue #1591). A forms listing cell does not: it
runs the lines together on one line. The listing's free-text search (`q`) matches a long text column like any other
text column.

- **Keep the lines, and shorten a long cell** *(#1592, deferred here 2026-11-04).* Let a listing cell keep its lines
  as a report cell does (the report's rule reads only the text, `reportTextHasLines`), and show only the first lines
  of long text in either, with the whole text on hover or a click. Shortening needs a long-text flag on a listing
  column (from `columnField`, `ListingColumns.kt`) and on a report column (`ReportBind.kt`). The downloaded file stays
  whole. Left out because the demo and sample notes are short, and no client has a listing or report crowded by them.
- **Leave long text out of the free-text search** *(#1592, deferred here 2026-11-04).* Skip a long text column in
  `textSearchColumns` (`GedraSearch.kt`), through a flag on the column's search shape, while its own `...Contains`
  filter still searches it. Left out because a client shows a column on purpose, and a match in a note is usually
  what the person searching wants.

## When a client wants an explanation behind a "?", or one for each value

A form being read (an approval showing traits, a form's info page, a task with no save) shows a field's layout
`readDescription` under its value, words for whoever reads the data rather than enters it (issue #1876). Two richer
displays are left for the rich display work:

- **Behind a "?"** rather than under the value, so a form of many fields stays compact. A presentation choice over the
  same words: the `readDescription` is what the popover would show.
- **For each value of a choice**, saying what that answer means to whoever reads it. A layout's `choices` entries already
  take a `description`, shown where the choice is made; a reading counterpart would sit on the same entry.

## When someone wants to see a form's whole data in one place

A form's info page is drawn from its client's core details workflow, so it shows only the core details, and a line
under its title says they are not all of the form's data (issue #1571). The traits the form holds from its workflows
are reached through **View raw**, or shown where the client's core details lists them: with `onlyWithValue: true` a
trait appears there, read-only, once a workflow has collected it (issue #2071).

- **List a form's workflow traits on its info page** *(#1571, deferred here 2026-11-03).* Read-only, each under the
  workflow that collects it, with nothing to configure. Left out because **View raw** already shows them, a client can
  list the ones it wants seen (above), and nobody has asked for all of them beside the core details.

## When a client wants a trait hidden until it has a value, then editable

A task's trait entry with `onlyWithValue: true` (issue #2071) leaves the trait off the task until the form has a value
for it, then shows it **read-only**. That is the case it was built for: a trait another workflow collects first, which
core details should show once it has been, without anyone filling it in there ahead of time. An author who wants the
trait edited in core details has the ordinary entry, shown and editable from the start.

- **An option to make it editable once shown** *(#2071, deferred here 2026-12-10).* Hidden until another workflow gives it
  a value, then corrected in core details like any other trait. Left out because nobody has asked for it, and the
  read-only form keeps the rule simple: a value that appears in core details is the one the other workflow gave.

## When a client wants a gated trait from the traits editor

A **gated trait** opens with a yes/no question -- "Do you do X?" -- that the data requires, and its other fields are
filled in only when the answer is yes. It is the most common reason for a field required in the data rather than on
one form, and the traits editor (#1118) can already make the gate: a yes/no field marked required. What it cannot
make is the rest: the other fields applying only on yes.

The schema can say it today (`SchCondition`, issue #253: a property required or forbidden depending on another), so
this is editor work, not schema work. The trigger is a client asking to design one in the editor rather than by hand.
When one does:

- **Offer the shape directly**: a trait whose first field is its gate, and fields marked "only when yes", written as
  an `if`/`then` forbidding them on no (and, where asked, requiring them on yes).
- **Say it in the preview**: the form hides a forbidden field already (`fieldHiddenReason`), so the preview shows the
  gate working as the person designs it.
- **Read it back**: `traitDesignOf` refuses a trait with an `if`/`then` today, as a field not of the editor's kinds;
  the gated shape would be the one conditional it reads.

## When a form needs a field shown only in some state of the form

`g-visibleWhen` tests the **caller**: it sees only the request's facts, and a write that would change the field it
hides is refused, so the page and the API agree (issues #545, #830). A fact about the **form** -- one of a client's own,
such as the demo's `isWorkshop` or `talkAccepted`, or a workflow's -- cannot gate a field: the schema check judges
`g-visibleWhen` against the platform's facts alone, and a client's `toFrontend` therefore does nothing yet (#1561,
deferred here 2026-11-03). A page's widget conditions do not use it either: they see only the facts about the request
that are sent to the browser, and the shell config sends only those (#1793). The trigger is a client wanting a field on
a form only while the form is in some state.
When one does:

- **A `visibleWhen` on a `g-layout` field entry**, a test over the facts the surface has: on a workflow's task, the set
  `saveWhen` sees (the request's, the task's, the viewer's, the form's, and the workflow's own). The layout is where a
  workflow may vary a type, and where a form's own requirements live (#1022), so a test of the form's state belongs
  there rather than in the schema every surface shares.
- **Presentation only.** A field left out keeps its stored value, and a write is not refused: the layout narrows what
  the schema shows and never overrules it.
- **`required` follows the test.** A layout-required field whose test fails is not required, in the save check and the
  task's status alike, as the schema's conditionals filter requirements today.
- **Worked out on the server** as the layout is delivered: form facts change only on a save, so the view assembled
  after it is current, and no client fact needs to reach the browser.
- **Not for an answer on the same page.** A field that follows another field as the person types is the gated trait
  above, which the schema's `if`/`then` already says when the data must follow, and the
  [next section](#when-a-form-wants-to-change-how-part-of-it-behaves-from-what-is-entered-in-it-without-changing-the-schema)
  when only the form should.

## When a form wants to change how part of it behaves from what is entered in it, without changing the schema

The schema's `if`/`then`/`else` (`presentWhen`) makes one field follow another, but it says what the **data** may hold,
so it binds every writer: the server's own write functions, a step taken from its pool, and a program. Some forms want
only the **form** to follow an answer. The general case is a "use the defaults" choice that turns the part of the form
it covers read-only, while the stored data keeps whatever the server, or an earlier save, put there. Add other such
needs here as they come up.

- **The claims demo's routing** (#2050). With **Assign automatically** set to **Yes**, nobody should choose an
  **Adjuster**, but the field holds the server's pick (`assignUser`), which the form should still show. A schema rule
  forbidding `adjuster` beside `autoAssign` would refuse that pick, a **Take it** on a claim nobody qualified for, and a
  re-sent routing alike. For now, the field's description says to leave it empty unless a specific adjuster is wanted.

When one is wanted:

- **A test on a `g-layout` field entry over the form's own entered data**, such as `readOnlyWhen: "autoAssign"`, in the
  expression language, judged in the browser as the person types, since the data is on the page.
- **Presentation only**, as in the section above: the stored value stays, a write is not refused for it, and the schema
  remains the one rule for the data.
- **Other behaviors as needs gather** (hidden, collapsed, a note shown), each a key taking the same kind of test, so the
  list grows without a new mechanism.
- **Apart from the section above**, whose tests are over facts (the caller, the form's state) rather than values typed
  on the page. One key could take either once both exist.

## When a closed choice list has to change

A closed `g-options` list is a promise that nothing else is valid, and the promise is made at **both** ends:
a value is refused on the way in, and refused again on the way out. The second half is the problem. Change a
list — globally, or by a client narrowing one (`SchNarrowing` rule 2, and since #418 by closing an open list
too) — and rows written under the old list stop validating. What that costs is not a rejected write, which
would be fair, but a **read that fails**: data already stored becomes unreadable, and a schema edit turns into
an outage over content nobody is touching.

The trigger is observable and has not happened yet: the first time a deployment carrying real data changes a
closed list's values. Nothing is deployed, so nothing is stranded; that is the whole of why this can wait.

- **Drop option validation on the response side** *(Sam, reviewing #418)*. Ingest strictly, emit leniently. The
  option list exists to stop a bad value *entering*; once it is stored, refusing to hand it back helps nobody.
  Cedar built request/response variance into its schema for a family of problems like this one.

- **The direction already exists**, which is what makes this a small change rather than a design. `SchOpts`
  carries `forInput` (#254), and `g-derived` is the precedent: a property meaningful only in a **response**,
  neither asked for nor accepted on the way in. This is its mirror — a *constraint* meaningful only in a
  **request**. Same flag, opposite side, and the symmetry is worth preserving in whatever keyword or default
  it lands as.

- **Decide whether it is a default or a declaration.** Making it unconditional says every closed list is
  lenient outbound, which is probably right and is a behavior change to make deliberately. A per-property
  keyword says which lists expect to shift, which is more honest and is another keyword to carry. Note that
  `validateResponseSchema` is on in tests, so whichever is chosen shows up there first rather than in
  production.

- **This is not the whole of the stranded-data question**, only the half that keeps a node serving. A value
  that no longer validates is still *wrong* by the current schema, and something eventually has to reconcile
  it — a migration, a report, or a refusal at config-load time when stored data would fail the definition
  being loaded. Reading it back is what buys the time to do that.

## When the people who can reach an edge stop being a small trusted group
<!-- Theme: #ENVAT -->

A diverse employee and consulting base, with active customers behind the deployment. Today everyone who can
clear an edge's Google gate is staff, and the gate is the whole of the decision.

- **Restrict what env auth grants** *(Sam, during the #434 review).* `UserProfile.envAuthed` grants
  `ROLE.admin`, so anyone who signs in at the perimeter on a permitted domain is an admin of it, with
  `operator` and `user` implied by the ladder. That is right while the permitted domain means "us": the Google
  gate already established who they are, and withholding the top rung after it buys nothing.

  It stops being right when the domain admits contractors, or when customer data sits behind the deployment
  and "reached the perimeter" no longer implies "may do anything at it". The likely shape is that env auth
  establishes *identity and channel* while the level comes from somewhere that can differ per person -- which
  is a user store, and an edge deliberately has none, so this is a real design question rather than a
  narrowing of one constant.

  Deliberately not pre-solved. Guessing at it now would build a mechanism against an imagined threat, and the
  cost of waiting is one line plus whatever the answer turns out to need. Note that `allClients` is already
  withheld — it is a capability rather than a rung, so the full-scope admin sections stay closed to an
  env-authed caller, which is the natural first thing to revisit rather than the last.

## When an administrator has to see on the Clients page what an approval does to a form

- **Say on the Workflows panel what an approval reverses on and removes** *(from #2067).* The panel lists an approval with
  what it shows (`workflowTaskSummary`), and not that an edit reverses it (`reverseOnEdit`) or which traits go with it
  (`removesTraits`). Both stay in the stored definition, which is where they are read today.

## When the workflow designer is greatly expanded in scope and functionality

The point at which the workflow designer is grown to let a client author workflows well beyond rewording shipped
copy. Two things a client cannot do today would then matter: **declare copy files of its own** (new file ids, not
overlays of a component's), and have a workflow **select among** that copy **by reference** (choosing which fragment
to show by a key rather than inlining the text). The first makes a client-owned fragment file worth building, the
second a declarative selector. Until then a client overlays existing component copy, and that is enough. Design and
full rationale live in the fragment design doc, `kdr-design/thoughts-on-fragments.md` (private `sampwhite/Actions`).

- **Client-defined template (fragment) files** *(from the "client-declared fragments" iteration in the design
  doc).* Let a client declare its own **base** fragment files -- new fileIds, not just overlays of
  component-shipped ones -- via a `GedraConfigBuilder.fragmentFile(...)` beside the existing `fragmentOverlay`.
  New fileIds are clientId-namespaced so they cannot collide with component ids (separator sub-decision: only
  `-`/`_` pass `isSafeFileId` today and both already occur in ids, while `.`/`:`/`/` are each reserved
  elsewhere -- so this needs either a widened `isSafeFileId` with one dedicated char or a structural clientId
  field). The audience boot checks already resolve a pull's target audience in the variant's client
  (`declaredAudience` takes the client, #505), so a client's own backend pulls are checked as they should be. No
  cross-client references; reuse across clients is an in-source **clone-and-own** "include", never a live lookup.

  *What #974 added (deferred here 2026-10-08).* Where it stands: a client's stored `fragmentDef` entry is always
  read as an overlay. A new key in a shipped file is an orphan (refused at write). An overlay of a file **no
  component ships** is accepted and its keys resolve when pulled, but by accident -- the fragment check reports the
  file as declared-but-absent, its content is never checked (`checkFragments` builds a client row only over a
  base), its audience defaults to frontend, and, read from the code but not run, the startup fragment check is strict
  outside `prod`, so a non-prod node loading such a config at boot would likely refuse to start. The proposal: a
  `fragmentDef` entry for a file no component declares **is that client's base** (`mergeFragmentLayers` already
  admits a client-scoped base), declaring its audience -- backend the safer default for copy pulled by layouts and
  workflow labels -- and checked like any base, so a malformed template is refused at write and dropped at load; an
  entry for a shipped file stays an overlay under the orphan rule. Open, besides the file-id namespacing above: whether
  `fragmentDef` says base-or-overlay explicitly or leaves it implied, and widening the copy editor's
  `requireShippedKey` (#918) to "a key some base declares, shipped or the client's" -- which would also give Design
  View's shared wording (#1010, #1070) copy of the client's own to edit.

- **Structured descriptor content form** *(Phase 5 of #505).* A `{template, by, default}` alternative to a
  bare string in a content field -- a schema `String | descriptor` union that normalizes to the *same* resolved
  outcome as the string form. It buys two things the string form cannot: a **statically knowable pull-set**
  (`by` enumerates the choices, so they can be validated and preloaded, where a computed `${@t(chosenKey)}` is
  opaque), and a **declarative shape** friendlier to content authored or generated as data than embedded
  `@t`/`?:` syntax -- which is exactly the select-by-reference case this trigger describes. Deferred because it
  duplicates the proven string/`@t` form (Phases 1-4) and is **purely additive** -- widening a field to accept
  a second shape breaks no existing string content and needs no migration -- so it costs nothing to add when a
  consumer exists, and building it now would be a second way to do a solved thing. Ripples into `SchType`, the
  UiBlock merge, and both render paths when built. Revisit sooner if component content (not just a client's) is
  ever authored as data, or a preload/bundling path needs the static pull-set.

## When a client adds a step to a template's workflow while the template is still changing

A workflow made from a template (#1120) stores an overlay that may change labels, which traits each step collects, and
layouts. Every other change is refused, adding a step included. A client wanting a step the template lacks writes the
workflow whole, without `fromTemplate`, through the bundle editor or a patch. It then gives up later fixes to the
template. An overlay of a client's code (#1657) has the same edge: a task can be changed but not added, removed, or
moved, and the editor offers to detach the workflow from the code, storing it whole. With few templates and few
clients, that and a programmatic patch across similar workflows (the bundle patch
endpoint with a dry run) are enough. Overlays that place a new entry earn their machinery only when two owners'
changes have to keep meeting.

- **Anchors and siblings in an overlay** *(from the grants design discussion, 2026-10-30).*
  - An overlay entry with no id to match is placed `before` or `after` a named entry, or `into` an anchor: an
    entry with only an id, which the template puts where it expects additions and which renders as nothing.
  - An anchor declares its kind, so it validates against its own branch of the list's schema rather than a real
    entry's required fields. Anchors survive every overlay layer and are removed in one final step, so nothing
    downstream sees one.
  - Removal is a tombstone. A lost anchor is refused at write, forgiven at load, and reported in the client's issue
    list.
  - The merge rules for each list (its key, and whether it merges, is restated, or allows removal) are declared in the
    definition's meta-schema, so one engine (#985's) serves workflows, traits, reports, and client definitions.

  Nothing stored has to change to add it: the workflow's lists already carry stable keys (tasks, saves, eligibility
  tests, trait references, locks, and form-fact rules). The design discussion is in Sam's private design notes.

## When a public template wants a part of its workflows its clients cannot change

An overlay of a client's code (#1657) is open: it may change any part of a code workflow or type, since the client's own
code makes no promise to anyone else, and a template's copies are the client's code too. A template meant for public
use, such as the starter kit, may one day want to fix a part -- a save's kind, an approval -- so a fix it ships is not
undone by a client's change. Nothing needs it yet.

- **Fixed by declaration** *(the grants note's "open by default, fixed by declaration", deferred in #1657,
  2026-11-07).* The code workflow names the parts it fixes, and the overlay's merge and diff treat them as
  `MergeRule.Fixed`: restated as they are, refused when changed, at write and in the editor. A global template keeps its
  own, stricter rules (`templateOverlayProblems`).

## When a deployment wants self-serve clients to start from a template it ships

A person creating a self-serve client may start from a code-defined **template** client, which the new client extends
(`extendsFromClientId`). A template is offered when it is marked for public use (`publicTemplate`) and enabled in the
deployment's environment. Only the sample component declares one today (`starterkit`), enabled in `unit` and `local` only, so a
deployment offers none until it declares its own in a component of its own.

- **A template in core.** When most deployments want the same starting point -- a New form and a first workflow
  around a common need -- core could ship one, off by default and switched on by a flavor.
  Deferred until a second deployment asks for the same one: what a starting point should hold is a deployment's
  product decision.
- **A template's own description for the public.** The card offers a template by its name alone, since a client
  definition's description is an internal note. A public-facing line (copy keyed by the template's id) is the
  first thing to add when the names stop being enough to choose by.

## When a client's branding has to reach somebody who has not signed in

A client's own favicon and brand mark (issue #1130) are served to the client of whoever is asking, and somebody
who has not signed in is in the default client. So a client's login page, and the first paint of every page,
show the deployment's.

- **Resolve the client from the request's domain** *(#1130, deferred here 2026-10-12).* `ClientDef.domainPrefix`
  and `customDomain` are declared, checked for clashes between clients, and shown on the Clients page, but not yet
  used to resolve a request's client. Once a request's host names a client, an anonymous visitor to
  `acme.example.com` has one, and both the static address (`ClientWebAssetService.serve`) and the fragment server,
  which has had this limit since #456, follow without a change of their own: each already asks the context whose
  client it is. It is a new trust level rather than a new lookup -- the host is the caller's to choose -- which is
  why it was not folded into either.
- **Write the client's icon into the shell's `<head>`** *(#1130, deferred here 2026-10-12).* `AppUiPage` renders
  the deployment's icon links for everybody, and the frontend swaps them once the shell config is read, so a tab
  shows the deployment's icon for a moment on each load. With the client known at render -- from the session
  today, from the domain later -- the shell could link the client's own. Left out because the shell is rendered
  before anything about the caller is consulted, and that is a property worth a decision of its own.

## When a client links a document from its own copy

The repository's links are checked by the build: its documents, and the copy each module ships
(`RepoDocLinksTest`, issues #1294 and #1809). A client's own copy, stored in its configuration, is not: a link there
to a document that does not exist, or to a section it lacks, goes to the source repository or shows as text, and
nothing says so.

- **Check a document link when a client's copy is saved or loaded** *(#1809, deferred here 2026-11-16).* Beside the
  check that copy names only images the client has (`FileRefService.reportCopyProblems`), and judged as it is: a link
  to a document path no component declares, or to a heading it lacks, is a problem of the copy, refused by the write
  that brings it and kept, with a warning, at a load. Not done now, since no client links a document from its own
  copy yet.
- **Broken links are a larger topic than this.** Once form data can link web content published from other form data,
  a link may name something that is unpublished, removed, or another client's. That wants a design of its own, which
  this check should not grow into piecemeal.

## When a configuration holding file refs is imported for another client, or into another deployment

A file ref (issue #1153) is an entry in a client's stored configuration that names bytes in the file store by their
hash, kept under that client. (One that names a local file, issue #1154, names nothing in the store: it travels
whole, and resolves wherever the same root holds the same file -- or, for a client's own ref, issue #1164,
wherever the root holds that file in the *target* client's directory.) An export carries the entry and not the bytes, so an import is refused, naming the refs
whose files are not there, wherever the bytes are not under the *target* client: another deployment's store, or a
clone to another client id in this one.

- **Carry a configuration's files with it** *(#1153, deferred here 2026-10-13).* An export that lists, or bundles,
  the objects its file refs name, and an import that stores them before it writes the entries -- under the target
  client's prefix. Until then the files are copied by hand, key for key (`clients/<client>/refs/<hash>`), before the
  import. Left out because no client holds file refs yet, so no import meets the refusal; the first clone or restore
  of one that does is the trigger, and the refusal says exactly what is missing.

## When a person reloads the page in the middle of a large upload

A form's file field (issue #1840) resumes an upload the network stopped while the page stays open: it keeps the
file's id and the browser's `File` in the component, and Resume asks the server where the upload reached. A reload
loses both, and the upload starts again from its first byte; the sweep (#1839) removes the one left behind.

- **Resume an upload across a reload** *(#1840, deferred here 2026-11-18).* Keep each upload under way in the
  browser's storage (its file id, the file's name, size, and last-modified time), and when the person picks the same
  file again for the same field, offer to resume rather than begin. A page cannot reopen a file by itself, so the
  pick stays; what it saves is the bytes already sent. Trigger: a client uploading videos large enough, or over a
  connection poor enough, that starting over costs its people real time.

## When uploads finish slowly enough to starve a node's other uploads

The chunk that completes a data file finishes its upload in the same request (issue #1840): the parts are put together,
checked, and, on S3, copied to the file's hash. That request holds one of the node's `KDR_RAW_BODY_PERMITS` (8) and its
chunk's bytes until it answers, since the dispatcher holds both for the whole request.

- **Let the finish give back its permit and its chunk** *(#1840 review, deferred here 2026-11-18).* Release the raw-body
  permit and the chunk's bytes once the chunk is stored, before the finish: the dispatcher would need a way to drop the
  body it read (it is held in the request's input map, immutably), and the permit guards memory, so releasing it while
  the bytes are still held would only move the problem. Or finish in the background and have the sender ask the status
  for the result, which brings back a call the last chunk removed. Trigger: a node whose uploads see 429s while large
  files finish, which `KDR_RAW_BODY_PERMITS` cannot be raised far enough to absorb.

## When a trait holds a map of files

A list of files uploads from its field, each file an entry once it is uploaded (issue #1938); a map of files (a
free-form object whose values are files) is edited as raw JSON, ids and all, though the server links and checks it as it
does any file field, and a read-only form shows each file under its key (issue #1840).

- **Edit a map of files with a file control per key** *(#1840 review, deferred here 2026-11-18).* A key-and-control row
  per entry, with a way to add and remove keys. Not built because no trait holds one outside a test
  (`DataFileLinkTest`'s `rooms`). Trigger: a client whose trait does.

## When a client wants files dropped onto a list of files

A list of files takes files from its **Upload…** button, several at once (issue #1938), and from nothing else.

- **Take files dropped onto the list** *(#1938, deferred here 2026-12-08).* The list's area accepts files dragged from
  the desktop, taken as a pick is: judged, held to the list's maximum, and each uploaded with its own progress
  (`DataFileListField`). Trigger: a client whose people ask to drag photographs in.

## When a client wants a list's Add button worded apart from its entries' headings

A list's Add button names the next entry by the layout's `entryLabel`, "Add Co-speaker 3", and says "+ Add" without one
(issue #1938), so the button's words follow the entries' headings.

- **A layout key for the Add button's words** *(#1938, deferred here 2026-12-08).* A field entry's own words for the
  button, such as "Invite another speaker", apart from `entryLabel`. Trigger: a client wanting wording `entryLabel`
  cannot give.

## When a deleted form can be restored

Nothing restores a deleted form today, so the nightly sweep of data files (issue #1839) treats a file that only deleted
forms link as unused, and removes it a grace after the last of them was deleted. The deleted form keeps its link rows
(issue #1838), which is what dates that deletion.

- **Keep a restorable form's files** *(#1839, deferred here 2026-11-19).* When forms can be restored, a restore must find
  its files: either a restore within the grace, which already works, or the sweep keeping a deleted form's files for as
  long as it may be restored, as its own setting. Trigger: a restore of deleted forms is built.

## When a client's file links grow too many to read for each listing

The Files page's listing (issue #1863) says how many live forms use each file. It reads all of the client's link rows
(`GedraFileLinks`, by its `client` index) and their forms from the cache on each request -- a page opened, grown, or
filtered -- since its `linked` filter must know every file's count before it pages.

- **Keep each file's count of live forms** *(#1863 review, deferred here 2026-11-19).* A table cache of the links, or a
  count kept on the file's record by the link hook and a form's removal, so a listing reads one number a file. A count
  kept on the record must also follow a form deleted or restored, which today only the link rows' holders tell. Trigger:
  a client whose listing of files is slow, from links in the hundreds of thousands.

## When a client's people upload video their browsers cannot play

A data file's MP4 or QuickTime movie is held to H.264 when its upload finishes (issue #1837), and HEVC -- what a phone
records by default -- is refused with a message asking for H.264, as are ProRes and the rest. Nothing converts one.
The record already has what a conversion would need: the statuses `pending` and `failed` (`DFSTAT`), served as uploaded
meanwhile, and `renditions`, an empty list.

- **Convert video to H.264 in a worker job** *(#1841, deferred here 2026-11-19).* First the finish changes: today it
  removes a video that is not H.264, so a job would never see one. It would instead keep such a video, mark it
  `pending`, and leave it to a batch job that runs ffmpeg on nodes with the CPU for it, confined by `KDR_TAGS` and a
  job's presence; a
  lightweight node has one CPU, `-Xmx384m`, and no ffmpeg, so it never runs one. The H.264 rendition goes into
  `renditions`, content-addressed as the original is, and the record serves it once it is `ready`; a conversion that
  fails is `failed`, and the original stays. To decide first: whether the original is kept beside its rendition, and
  how a conversion counts against a plan. Trigger: a client whose people's videos are refused often enough to ask.

## When uploads are large enough that relaying them costs the nodes

Every upload's bytes pass through a node (issues #1837, #1840): a chunk is read whole, under one of the node's raw-body
permits, and written to the store; a file is read back from the store a range at a time to be served.

- **Presigned uploads and downloads straight to S3** *(#1841, deferred here 2026-11-19).* Hand the browser a presigned
  `UploadPart` URL for each chunk, and a presigned `GetObject` for content, so the bytes never cross a node. The cost is
  the server's own hash of what it stores: a chunk no node reads cannot be checked against the hash the browser sends,
  so the finish would read the file back to hash it, or take the browser's word. A local store keeps relaying. Trigger:
  a deployment whose nodes' bandwidth or raw-body permits are the limit on its uploads.
- **Upload chunks in parallel** *(#1841, deferred here 2026-11-19).* A chunk is taken only at the offset the upload has
  reached, because the hash of the whole is advanced a chunk at a time and saved between them (the kernel's resumable
  `Sha256`). Several at once would need parts stored as they come and the whole hashed once at the finish, read back
  from the store. Trigger: uploads over fast connections that one chunk at a time leaves idle.

## When a file is larger than a single copy can move

The finish moves an upload to the key its hash names, which on S3 is a `CopyObject`: one copy moves at most 5 GB. The
largest file kind, video, is 2 GB (`FileKinds`), so no file reaches the limit today.

- **Copy a large file in parts** *(#1841, deferred here 2026-11-19).* `UploadPartCopy` moves an object of any size in
  parts of up to 5 GB each, the same multipart protocol an upload's parts use. Trigger: a file kind whose largest size
  is raised past 5 GB.

## When a player or a client asks for several ranges of a file at once

A request for several ranges of a file is answered with the whole of it, a 200 (`ByteRanges.resolve`, issue #1836),
which RFC 9110 allows. Chromium's player, the one the app was tried with, asked for one range at a time, and nothing
else in the app reads a file in ranges: a PDF is served as a download, not shown in place.

- **Answer several ranges with `multipart/byteranges`** *(#1841, deferred here 2026-11-19).* Each range a part with its
  own `Content-Range`, the parts written in order from the store's ranged reads. Trigger: a reader that asks for
  several ranges at once and is slowed by the whole file -- an API client, say, or a PDF shown in place once that is
  built.

## When forms holding files are moved to another deployment

Nothing exports forms as such: an import (`/gedra/formDoc/import`, issue #545) takes forms as a search returns them, and
strips their file fields (issue #1838), counting them under the category `dataFile`. A file's id names a record and bytes
in the deployment it was uploaded to; in another it names nothing.

- **Carry data files with the forms that name them** *(#1841, deferred here 2026-11-19).* A way to take forms out with
  their files -- each file a form links, its record and its bytes, beside the search's output -- and an import that
  uploads those first and puts the new ids where the old ones were. Trigger: a client moving forms with files between
  deployments, or restoring them from a copy taken that way.

## When a client's people browse many images and videos

The Files page and a form show an image at its own size, at most 480 by 360, and a video with `preload="metadata"`
(issues #1840, #1863), which reads the video's index and, in some browsers, draws its first frame -- in others a blank
box until it is played. A 20 MB photograph is read whole to be shown small.

- **Posters and thumbnails** *(#1841, deferred here 2026-11-19).* A small rendition of each image, and a still of each
  video, made when its upload finishes and kept in `renditions` beside the conversions above; a listing draws them, and
  only a click opens the file. Making a video's still needs ffmpeg, so it runs where conversions would. Trigger: a client
  whose forms or listings draw many files at once, slowly.

## When a client takes files from people outside it

A data file is checked to be the kind it says by its bytes, and an MP4's video to be H.264 (issues #1834, #1837): HTML,
script, and SVG are never data kinds, a file is served with `nosniff`, a PDF as a download, and anything inline that is
not media under a sandboxing `Content-Security-Policy`. Nothing looks inside a file for malware: a PDF can carry script
that a reader on someone's own machine may run.

- **Scan uploads for malware** *(#1841, deferred here 2026-11-19).* A scanner run when an upload finishes, the file
  held until it passes and removed with a reason when it does not, as a file of the wrong kind is. Held means a status
  of its own, neither served nor linkable, as `uploading` is: not `pending`, the conversion's status, which is served as
  uploaded and may be linked (issue #1838). To decide first: which scanner, run where, and what a client pays for it.
  Trigger: a client whose forms take files from the public, or from people its own staff do not know.

## When something must ask about a streamed file with HEAD

A file sent a range at a time (`StreamedContent`, issue #1836) answers GET only: a request is matched to its endpoint
by method, and a video player seeks with ranged GETs, never HEAD.

- **Answer HEAD for a streamed download** *(#1836, deferred here 2026-11-17).* Match a HEAD to the GET endpoint of the
  same path when that endpoint returns a `StreamedContent`, run it, and send the headers the GET would (length,
  `ETag`, `Accept-Ranges`) without opening the content. To decide: whether a section's rules treat it as the GET they
  stand in for (`isDirectRead` reads the method), and whether any other endpoint answers HEAD. Trigger: a client that
  needs it -- a download manager sizing a file before it fetches, a CDN revalidating.

## When a deployment keeps its files on S3

The `s3` file store (issue #1129) has been run against Linode's S3-compatible Object Storage (issue #1271), and never
against AWS itself. Do this **before** the first start of an AWS deployment whose credentials come from a web identity
or an assumed role, not after: the boot check is where the store first signs in, and there it can come up as an
identity nobody chose without saying so.

- **Add the SDK's `sts` module, for web-identity and assumed-role credentials** *(#1145, deferred here
  2026-10-19).* Only `s3` and its URL-connection client are on the classpath, so EKS's IAM roles for service
  accounts, and a profile that assumes a role, cannot be read. Worse than a refusal: the default chain moves on,
  and on an EKS node can end at the *node's* role, so the store comes up as an identity nobody chose. Add `sts`
  with the same HTTP-client exclusions, a test that the web-identity provider can be built, and a startup line
  naming the kind of source that supplied the credentials. Static keys, an instance profile, ECS task roles and EKS
  Pod Identity are unaffected. Trigger: the deployment's credentials come from a web identity or an assumed role.

## When a client must keep its files somewhere other than its deployment's store

A deployment keeps every file in one store (issue #1129): its directory, its S3 buckets, or memory. A client whose
files must be elsewhere -- data residency, a customer's own cloud account -- is today given a deployment of its own
(`docs/deploy/lightweight-node.md`), which keeps the store per deployment and simple to run. What would let one
deployment keep different clients' files in different stores is designed and part-built, and was set aside as more
than anybody needs yet (2026-10-20).

- **What is in place** *(#1282).* Every client's file is reached through `FileStoreService.forOwner(cxt, owner)`, a
  view that takes only that client's folder, `clients/<owner>/`, while the service's own calls refuse a key in any
  client's folder. So which client a file is for is said, and checked, wherever it is stored or read, and *routing* a
  client's files to another store is decided in `forOwner` alone -- the stores, the assignment and its checks below
  are the rest of the work.
- **Several named stores in a deployment** *(#1282, removed again 2026-10-20).* A `KDR_FILE_STORES` variable
  (`aws.type=s3,aws.region=…,aws.profile=…,disk.type=local,disk.dir=…`) parsed without a service
  (`FileStoreSpecs`), every store held to every bucket at boot, a credentials `profile` per S3 store, and
  `CheckFileStore --store`. Built, tested and merged in fd42265d, then taken out in the change that wrote this, because
  without a client assigned to a store it was a setting that looked like it did something and did not. Bring it
  back from there.
- **A client assigned to one of them** *(#1283, deferred here 2026-10-20).* A platform-only `ClientDef.fileStore`
  that `forOwner` routes by (a sandbox by its parent), checked at load (`ClientCheck`: a store the node lacks is a
  configuration problem, never a fallback to the default), and a change of store refused in the config trial while
  the old store holds a file the new one lacks. Its costs are why it waits: that check reads the client's files
  inside a configuration write, and every node must declare the same stores.
- **The Clients page** *(#1284, deferred here 2026-10-20).* A "File store" row in the definition summary, and a
  choice of the node's stores in the definition editor for an administrator of every client.
- **Moving a client's files to another store** *(#1285, deferred here 2026-10-20).* A `kdr-run` script copying a
  client's folder between stores, keeping each file's metadata and checking each copy's hash.

Trigger: a client that must share a deployment with others **and** keep its files apart from theirs. One that can have
a deployment of its own needs none of this.

## When a bucket holds tens of thousands of objects

The operator's file-store browser (issue #1297) derives a folder's contents from every object name beneath it,
however deep, since no provider keeps folders: the top of a bucket names the whole bucket to show its first folders.

- **A delimiter listing for the browser** *(#1297, deferred here 2026-10-20).* S3's `delimiter` answers the folders
  under a prefix as `CommonPrefixes` in one request; a directory store reads one directory. A `FileStore.folders(cxt,
  bucket, prefix)` each provider answers its own way would let `FileStoreBrowse` name only what is directly under
  the prefix. Trigger: a bucket past tens of thousands of objects, where the top of it costs more than a few list
  requests.

## When a deployment keeps local files for its clients

Local file refs (issues #1154, #1164) are built and tested, but no deployment declares a root of local files yet,
and none has opened one to clients. These are what a deployment that does will want.

- **Remember what a served file is, by its hash** *(#1172, deferred here 2026-10-19).* Serving a local ref reads,
  hashes and sniffs the file on every request -- for an SVG, a new `SAXParserFactory` and a full parse
  (`WebAssetCheck.svgProblem`). The right address is cached by the browser; a wrong or bare one is `no-store` and
  parsed each time, so a signed-in user of a client with local SVG refs can make a node do that on demand. A
  bounded `hash -> kind` memo in `LocalFileSource`, consulted after hashing and before sniffing (so the hash must be
  taken first), is exact, since the same bytes always sniff the same; and one factory configured once, if it is
  safe to share. The listing's half was done in #1175. Must not move: a file rewritten in place within the same size
  and date is served as its new bytes (`LocalFileRootsTest`). Trigger: a client with local SVG refs on a node with
  real traffic.
- **Let a client's administrator list their own directory of an open root** *(#1177, deferred here 2026-10-19).*
  Today they must be told a path and type it, and a wrong one is answered with one deliberately vague sentence.
  `GET /clientAdmin/client/files/roots/list {client?, root}` would list `<root>/<clientId>/` and below, held to every
  rule a read is (no links, no hidden names, regular files, the size limit), bounded in depth and count, each entry
  saying whether a ref already names it -- and become a picker in the Files section's two kept-file editors. To
  decide: whether a listed file is sniffed (the `lookedAt` memo makes a second listing cheap), and whether an
  administrator of every client may list a root that is not open. Trigger: a deployment opens a root to clients
  (`KDR_LOCAL_FILE_CLIENT_ROOTS`).
- **Show a node's roots on the operator's report, and flag an opened name that is no root** *(#1178, deferred here
  2026-10-19).* What a node resolved is one startup line and nowhere else, so `KDR_LOCAL_FILE_CLIENT_ROOTS=aproved`
  opens nothing without a sign, and a node started without the variable refuses its clients' local refs, which
  looks like an intermittent fault. An `operator` endpoint beside `/operator/cache/state` (`LocalFileRoots.describe()`
  is most of it), with how many refs name each root, and a boot-check warning -- never a refusal -- for an opened
  name that matches no root and a placed root that is absent. Trigger: the first deployment that declares roots.
- **Fence the deployment's data where its configuration puts it** *(#1167, deferred here 2026-10-19).* A root may
  not be inside, or contain, the places holding the deployment's own data -- but only the file store's directory
  follows configuration; `private/`, `h2Database/` and `logs/` are fenced at their defaults, so an H2 file placed by
  `fileH2(filePath = …)` or logs written elsewhere are not. (The image sniff still stands between a path and a
  file, so this is the fence saying less than it might, not a way to read a database.) Ask each owner where its data
  is -- the SQL layer for every file-backed database, the logging setup for its directory -- in
  `LocalFileRoots.reservedPlaces`. Trigger: a deployment that declares roots and moves its database or its logs.

## When a client wants to try its branding before it goes live

A client's favicon and brand mark (issue #1130) are web assets: not configuration, so live for everybody the moment
they are uploaded, with no draft and nothing a sandbox can show.

- **Name a file ref as a slot** *(#1187, deferred here 2026-10-19).* The client's definition names which of its
  file refs is its favicon and which its brand mark, so branding is drafted in the sandbox and published with the
  copy beside it, and a template's can be inherited. First decide whether it is wanted at all -- two slots that take
  effect at once are simple -- and then whether the slots stay as a fallback or are migrated and the Web assets
  section goes; two mechanisms for one thing is the worse end state. A slot's tighter limit (a favicon is 256 KB, a
  ref 2 MB) is held when a ref is named as one. Trigger: a client asks to preview a new logo, or to change its
  branding with its copy.

## When a client needs to show its people a file that is not an image

A file ref (issues #1153, #1154) is an image, told by its bytes, and that rule is what makes a ref safe to serve
from the app's own origin under a root that asks for no sign-in -- and, for a local file, what keeps a path from
being pointed at a key or a database.

- **File types other than images, PDF first** *(#1166, deferred here 2026-10-19).* A declared list of kinds, an
  extension of `WebImageKind`: how each is recognised, the type it is served as, inline or download, its own size
  limit. A PDF served only as a download under a policy that lets it run nothing. Decided per source: the store's
  list may grow while local files stay images only, since there the question is what a path may be made to
  disclose. Tests against files dressed as each kind that are not. Not HTML or anything scripted. Trigger: a client
  wants its copy to link to a document (a form, a policy, a brochure).

## When a client's images have to move into the file store in bulk

An image becomes a client's ref one upload at a time, or by configuration naming it where it is on a node's disk,
which every node must then hold.

- **Import a directory of images as a client's refs** *(#1165, deferred here 2026-10-19).* A `kdr-run` script in
  `com.dynamicruntime.script` taking a client, a directory and a naming rule: each image goes the upload's way
  (`ClientFileRefEdit.upload`, the image check, the size limit), with a dry run by default, and a mode that
  **promotes** a client's local refs into the store, rewriting `{source: local, root, path}` to `{source: store,
  hash}` (a stored override, for a ref in source configuration). To decide: one revision through one trial or
  resumable; refusing a batch that would take the client past its 200 refs before a byte is stored; live or draft
  for a client with a sandbox. Trigger: a client moved off local files, or a batch of pictures prepared outside the
  app.

## When an env-authed administrator on a public test deployment needs an invitation to reach the person invited

On a public test deployment (issue #1150) mail follows the **caller**: an env-authed caller's mail is captured for
read-back, so an administrator's invitation to an outside address is never delivered, and they pass the link on.

- **Capture by recipient domain** *(#1150, deferred here 2026-10-13).* Cedar's answer: designated domains are
  internal capture, so an env-authed caller's mail to anyone else is delivered for real while test users can still
  be made quickly at a test domain. The domains would be the reserved names only -- `example.com`, `example.org`,
  `example.net`, and anything under `.test` or `.invalid` (RFC 2606) -- never `test.com`, which Cedar used and
  is a real, registered domain. The decision is `MailService.deliveryFor`, which is where it would change.

## When a deployment wants a flavor on because of its environment rather than by name

Deployment flavors (#1218) are active only when `KDR_DEPLOY_FLAVORS` names them.

- **Default rules on a flavor's declaration** *(from #1218).* `FlavorDef` gains a rule over the instance config
  (environment, instance name, another setting), asked once while flavors resolve and only when
  `KDR_DEPLOY_FLAVORS` is unset, with each flavor it turns on logged with its reason. The rule belongs on the
  declaration rather than in each contributing component, so every component agrees on whether the flavor is on.
  Design: `kdr-design/thoughts-on-flavors.md` (private `sampwhite/Actions`), "Default Variations of Config".

## When the product is internationalized

The deployment's official day start, `serverTimeZone` (the kernel's `DateUtil.kt`), is a hardwired UTC-8. It is a
fixed offset on purpose: it never moves for daylight saving, so a day is always 24 hours and a contract written
against it is unambiguous. Since #1115 a client may name its own IANA zone, and `KDR_DISPLAY_TIME_ZONE` sets where a
client naming none is shown; neither moves the day start.

- **Make the day start configurable** *(from #1115).* An environment variable naming the offset (still a fixed
  offset, never an IANA zone), defaulting to `-08:00`. The kernel's date helpers read it as a top-level value with
  no context, so it would be set once at boot. The webapp works out its fallback zone from the same kernel value
  (`deploymentZone`), and would be told it by the shell config instead -- as would the report history, whose days
  are the day start's (`ReportHistory.dayOf`, `ReportSnapshot.day` in the webapp).
- **Numbers and amounts in the reader's locale** *(from #1322).* A template's `formatNumber` and `currency` write one
  convention, `1,234.50` and `$1,234.50`, from the kernel's own table of currency symbols (`ScriptNumbers.kt`), so the
  backend and the browser agree. A locale would ride the script environment beside the zone (`ScriptEnv`, #1321), and
  supply the separators and where a currency's symbol goes (`1.234,50 €`).

## When mail volume from a public sign-in becomes a cost or a reputation problem

A public test deployment with `KDR_PUBLIC_SIGN_IN=realMail` (#1150), such as the reference instance (#1242), mails a
code to any address typed into its sign-in form. `AuthRateLimiter` bounds it per source address (20 per 15 minutes)
and per mail address (5 per hour), but nothing bounds the total.

- **A ceiling on sends across all callers** *(from #1242).* A per-node cap on codes mailed per hour or day, refusing
  further sign-ins with a plain "try again later" once reached, so a distributed flood costs a bounded amount and
  cannot damage the sending domain's reputation. In memory like the existing limiter, since a lightweight node is
  one node.

## When the deploy commands need a dependency the server should not carry

`kdr-deploy` (#1243), and `kdr-node` beside it (#1244), live in the `config` module's `com.dynamicruntime.script.deploy`
package, beside the other workspace commands, because they shell out to the system `ssh` and `rsync` and so add
nothing to the server's classpath.

- **A module of their own** *(from #1243).* Split them out the day they need a library the application has no use for
  (an SSH client, a cloud provider's SDK), so it stays out of every release. That module also needs its own way onto
  `kdr-run`'s classpath, since `kdr-run` launches from the `launch` project's pathing jar.

## When a deployment that is not a test instance needs smoke tests

A smoke test has to sign in without a person reading a mailed code. On the reference instance it already can: a
request made on the node over SSH carries env auth (`KDR_ASSUME_ENV_AUTH`, see "Env auth on the node itself" in
[`lightweight-node.md`](../deploy/lightweight-node.md)), so `/fixture/becomeUser` called there returns a session that
works through the public URL as an ordinary user. A deployment without `KDR_TEST_INSTANCE` has no fixtures, and a
request made on its node may only read (#1255). Cedar's answer was to turn off the familiar-device check for the test
accounts and sign in with a password, which weakens sign-in for those accounts everywhere.

- **A sign-in code for a smoke account, from the node only.** An operator endpoint that only a request made on the
  node can call, making a verification code for an account marked as a smoke account without mailing it. It is the
  one write such a request may make, named as an exception where #1255's rule is stated, and every code it makes is
  logged with its account. A versioned command (`bin/kdr-smoke-code <target> <account>`, reading the host and port
  from `deploy/targets/`, as `kdr-deploy` does) runs it over SSH and prints the code.
  - **The test signs in through the public URL** with the ordinary code sign-in, so it covers the real sign-in path,
    the cookies, and the proxy. The node is used only to get the code. Cedar's runner could reach nodes directly and
    drifted into privileged calls, which tests a path no user takes.
  - **Smoke accounts are pre-provisioned** by a narrow versioned command, never any user. They belong to a client
    of their own, so their data never sits beside a customer's and reports can leave them out.
  - **The code must work on whichever node the sign-in reaches:** computed from a shared secret, as the claim codes
    are, or stored where every node can read it.
  - **It depends on two items under "When a deployment serves real clients".** Until verification tokens are
    single-use, the code is short-lived but can be reused. Until the server-side session store exists, each run
    leaves a session valid until it expires, unless the run disables its user at the end.

## When a client wants to start its sandbox over

A client's sandbox ([`docs/design/sandboxes.md`](../design/sandboxes.md)) keeps users and data of its own, under the
sandbox's client id. Removing the sandbox keeps them, and they come back when it is added again
(`ClientSandboxEdit`); nothing clears them.

- **Clear a sandbox's data** *(from #925).* An operator or client administrator action that removes a sandbox's
  users and forms, or resets the sandbox to empty, so a client that has finished one round of trying a change can
  begin the next with nothing left over. #925 deferred it until somebody wants it.

## When batch editing of form documents becomes common

`POST /gedra/patch` admits every target before it writes, then applies one transaction per target. A refusal in the
apply phase (a trait lock, a visibility gate, a stale `entryId`, a failed `underLock` check, or validation) leaves the
earlier targets committed; #1307 makes such a refusal say which target it was and what landed. Today only direct API
callers send more than one target: the webapp's form editor (`GedraForms.kt`) and workflow save (`WorkflowSave.kt`)
each send one.

- **Refuse a multi-target patch whole, in the common case** *(beside #1307, deferred here 2026-10-20).* Run the
  apply-phase checks, everything that can fail, once before the first transaction as well as again inside each
  target's transaction, so a patch that would be refused is refused with nothing written. It is Cedar's practice:
  there, atomicity was to avoid confusing the user, not to prevent bad data. One form's traits being locked and
  another's not was common, and failing the whole edit was cleaner than a partial one. The guarantee is best-effort,
  since data can change between the pre-check and the transaction, which is acceptable because a batch edit is a
  convenience and the user can retry.

## When a client wants a status message reworded that Design View cannot reach

From #1122, closed for now. A task's display is often a selector that picks one of several branches: an approval step
shows "approved by …", "waiting on earlier work", the approve button, or "a reviewer approves". Design View edits only
the branch showing on the form in front of it, so a message such as "approved by …" can be reached only once a reviewer
has approved a real form.

What covers it today:

- **Wording pulled from a fragment key** (`%{@t("file.ns.key")}`) is reworded on the Clients page's copy editor, every
  branch, whether or not it is showing. So the convention for what we ship -- templates, demos, the sample -- is to
  write display text as pulls.
- **Literal text in a stored workflow** is changed in its bundle, or by an AI assistant, which is where a branch's
  condition and the selector's structure belong anyway.

The trigger is a client needing one workflow's wording to differ from another's, or administrators asking how to
reword a message they cannot get to show. Then:

- **List every branch in the inspector**, with its condition in plain words, and make its text editable as #1070's
  labels are: as the workflow's own, or at its fragment key when it pulls one. Conditions and structure are shown, not
  edited.
- **Expect these costs**: plain words for a cfact expression (`~kdr:isCta`); branches have no ids, so an edit
  addresses one by position; and for a workflow made from a template, `display` would have to join what an overlay may
  change, with a merge rule for a list whose entries have no ids.

## When several anonymous endpoints exist, or one whose filter the caller can shape
<!-- Theme: #SVCPR -->

From #2033, which built service principals: an `actsAs` endpoint reads its client as an editor does, and what it returns
is narrowed only by its own filter, fixed in its code. With one such endpoint that is easy to review; with several, or
with one whose filter takes the caller's input, one slip shows a form nobody meant to show. `SiteForms` (#2034) narrows
it to forms of ftypes that say who may set them, and to the traits an endpoint names, but the rest of the filter is
still the endpoint's.

- **A read scope that names the form types and traits a principal may read**, applied where the read scope becomes SQL,
  declared with the principal. The guarantee then sits in the read path, not in each endpoint's filter.

## When a program or another service needs more than an API key gives it
<!-- Theme: #APIKR -->

From #1402, which built API keys, and #1403, which exchanges a key for a signed access token (both in
[`docs/design/api-keys.md`](../design/api-keys.md)). Each item waits on its own trigger:

- **A service wants a revocation to bite before a token expires.** Add token introspection (RFC 7662) and revocation
  (RFC 7009) endpoints, or shorten `KDR_ACCESS_TOKEN_HOURS`.
- **A third-party app acts for a person who signs in to it.** That is the authorization-code flow with PKCE, with
  refresh tokens rotated on use. The client-credentials grant #1403 builds has no refresh token because the program
  holds its key.
- **Identity passes between services.** Token exchange (RFC 8693), so a service trades a token it was given for one
  aimed at the next.
- **A key must not belong to a person.** Service accounts: a user that is not anybody's, for a key that outlives the
  person who made it. Today a key dies with its owner's user, which is what makes a key no more than its owner.
- **A key needs less than everything its owner may read, or write.** Scopes per section, beyond read and full.
- **One key's traffic needs limiting, or a key leaks.** Per-key rate limits; an allowlist of addresses a key works
  from; a checksum in the key, so a scanner or a typo is caught without a lookup; rotation with a window in which old
  and new both work; and a mail to the owner before a key expires.
- **A standard OAuth client cannot talk to the token endpoint.** The exchange takes the key as `Authorization: Bearer`
  and refuses in the runtime's error envelope. A client library that authenticates with HTTP Basic (`client_id` and
  `client_secret`, RFC 6749 §2.3.1), or that reads errors as `{error, error_description}` (§5.2), needs both added.
  One that finds the endpoints by discovery needs authorization-server metadata (RFC 8414) at
  `/.well-known/oauth-authorization-server`, which is not under any context root today.
- **A signing key may have leaked.** Today a rotation keeps the old key published until its tokens expire. Dropping it
  at once, ending every token it signed, is an emergency rotation, and so is rotating on a schedule rather than when an
  operator asks.
- **A token is meant for some other service.** Its audience is this deployment's API, the issuer itself. A token aimed
  elsewhere needs the audience to be the caller's to name, or a deployment's to set.

## When a client holds more forms than its page may recalculate

A client's page recalculates its forms' state synchronously, as a client launch of the nightly recompute job, and only
for a client holding no more forms than the `gedraState` job profile's synchronous cap, 2000 (issue #1412). A larger
client waits for the nightly run.

- **Raise the cap** *(#1412, deferred here 2026-10-27).* A setting, not code: `jobProfiles.gedraState.syncTaskCap`
  and `syncHardCap`, read by both the page's offer and the refusal. On file-backed H2 on a MacBook, every form out of
  date took about 1 ms a form (2000 in 2.0 s); time a larger count with `kdr-probe form-states-timing` on the
  deployment's own database before raising it.
- **An asynchronous launch from the page.** The same client launch with `JobRunMode.async`, answering at once, and
  the page following the launch row's progress until it ends.

## When a customer with more forms than the automatic limit wants a change applied without waiting

A saved configuration change brings the client's forms up to date in the same request only while the client holds no
more forms than the deployment's `formStatesAutoRecalcLimit` limit, 200 by default (issue #1741). A larger client's forms
wait for the nightly run, or for Recalculate on its page.

- **A background recalculation after a run of edits** *(#1741, deferred here 2026-11-09).* An edit to a larger client
  schedules an asynchronous client launch a short while after the change, and every further edit in that while pushes
  it back, so a run of edits is recalculated once. The save's note says it is scheduled rather than "tonight".

## When the node table exists

The endpoints that accept a large request body are collected at boot and read from `GET /operator/request/largeBodies`
(issue #1446), which a job keeping a firewall's rules in step can poll.

- **Publish the large-body list in the node table** *(#1446, deferred here 2026-10-28).* Each node writes the
  endpoints it accepts large bodies on, with the large-body maximum, so the Edge server and the other nodes can read
  them without asking every node. The Edge server needs it once it enforces body limits of its own, which it does not
  today.

## When a deployment offers the configuration assistant at more than one price

A client's assistant budget is the deployment's default (`KDR_ASSISTANT_MONTHLY_BUDGET`) unless an operator sets the
client's own ([`configuration-assistant.md`](../design/configuration-assistant.md)). Nothing ties it to what the client pays for.

- **Default budgets per plan** *(from #1525, #1527).* A budget the client's plan names, so an operator sets a plan once rather
  than each client's number. Waits for plans to exist as something the deployment records.

## When a trial's checks cannot tell whether a request was understood

The assistant trials ([the `kdr-testing` skill](../../.claude/skills/kdr-testing/SKILL.md)) judge the end state by
structure: a field about an amount, typed as a number. Some questions are not structural: whether a reply explained the
assistant's choice well, or whether a loosely worded request was taken as meant.

- **A model as judge** *(from #1859).* A second model reads the transcript and the configuration against a rubric and
  says met, varied, or not met, with why. It costs more, and is itself not deterministic, so it waits until structural
  checks are found wanting on a real run.

## When a past trial run needs looking at again

A trial run leaves its node running, its data in an H2 file of its own (`h2Database/trial<runId>`), and a copy of the
project's jars in its run directory, and `restartTrials` starts the node again on its own port. The files pile up.

- **Clearing old runs** *(from #1859).* `stopTrials` offering to remove a stopped run's database and jars, once there
  are enough to notice.
- **Restarting on another port** *(from #1859).* When a run's port is taken by a newer run, `restartTrials` refuses;
  once that happens often enough, it takes the first free trial port instead.

## When a trial run takes too long to wait for

A run's trials go one after another on its node, each a fresh client, so a run of several trials or every variant
takes the sum of their times.

- **Trials at once** *(from #1859).* Run a run's trials concurrently behind an option. Several conversations then
  meet the per-client turn limits and the API's rate limits together, which is why it is not the default.

## When the Anthropic SDK's dependencies cost something

The configuration assistant calls Claude through the official Anthropic Java SDK
([`configuration-assistant.md`](../design/configuration-assistant.md)), which is the first thing to bring Jackson, OkHttp, and Okio
onto the classpath, along with the victools schema generator, `swagger-annotations`, `opentelemetry-api`, and others
(the dependency report in #1535). All of it ships in the distribution. The trigger is any of: a version conflict with a
library we take on, a security advisory against one of its transitive jars, or the distribution's size starting to
matter.

- **Call the API without the SDK** *(from #1525).* Replace `AnthropicModel`'s SDK calls with `OutboundHttpService` and
  our own `JsonUtil`: one file, since `AssistantModel` already speaks the Messages API's wire shape as our own maps.
  The request needs the `anthropic-version` and beta headers, retries, and timeouts the SDK supplies today.

## When an assistant answer needs more than one call can write

The configuration assistant calls the model without streaming, each call timing out after ten minutes, so
`KDR_ASSISTANT_MAX_TOKENS` is held to 16,000 ([`configuration-assistant.md`](../design/configuration-assistant.md)). A call that
times out is billed but returns no usage, so it is not counted against the client's budget.

- **Stream the model's answers** *(from #1526, #1527).* With streaming, a long answer cannot time out part way, its
  usage arrives as it is spent, and the token cap can rise to the model's own. The page, which polls the conversation
  every 1.5 seconds and shows each message once it is whole, could show the answer as it is written.

## When an assistant conversation outgrows what the model reads

A conversation with the configuration assistant is sent whole on every call, and its history is never changed
([`configuration-assistant.md`](../design/configuration-assistant.md)). A long one -- many turns, each reading whole bundles --
costs more each call, and at the model's context limit it would be refused.

- **Compaction** *(from #1527).* Replace the older part of a long conversation with a summary the model writes, once it
  passes a size, keeping the newest turns as they were. Today the page's answer is "Start a new conversation", which
  keeps nothing.

## When clients ask the assistant for more than workflows

The assistant's tools reach a client's configuration, workflows, traits, and cfacts, and write only bundles and the
included traits ([`configuration-assistant.md`](../design/configuration-assistant.md)).

- **Tools for form data, copy, and the menu** *(from #1527).* Reading a client's forms (to answer "how many RSVPs
  are open?") reaches people's data, so it needs its own decision about what is sent to Anthropic. Copy and the menu
  are configuration like the rest, through their own endpoints (`/clientAdmin/copy/...`, the menu editor's), each a
  draft from the sandbox as a bundle is.

## When the assistant is tried on what clients actually ask it

The system prompt, the tools' descriptions, and the effort (`KDR_ASSISTANT_EFFORT`, `medium`) were written and tested
against a scripted model, not tuned against the real one.

- **Tune the prompt and effort against the real model** *(from #1527).* Collect a handful of real requests, run them
  at each effort, and compare the drafts and what each cost. Every run sends real requests to the Anthropic API, which
  cost money, so it waits for an operator's approval of the spending.

## When the assistant's spending across clients needs a ceiling of its own

Each client's use of the configuration assistant stops at its own monthly budget, and nothing limits the total: an operator
may give any client any budget ([`configuration-assistant.md`](../design/configuration-assistant.md)). Today the bill's hard
limit is the spend limit on the deployment's Anthropic organization, outside the application.

- **A deployment-wide monthly ceiling** *(from #1526).* A `KDR_ASSISTANT_MONTHLY_CEILING`, in dollars or weighted
  tokens, on all clients' use together: checked where a client's budget is, at a turn's start and before every model
  call, and shown in the operator's listing beside the month's total. Worth it once several clients are on, or one
  operator's mistyped budget could cost more than the deployment means to spend.

## When a deployment keeps its assistant conversations for good

A person deletes their own configuration assistant conversations (issue #1755): the transcript and what they wrote go, and
the turn records stay, with what each used, since the month's allowance is reckoned from them
([`configuration-assistant.md`](../design/configuration-assistant.md)). Nothing removes either by age. A reference deployment
clears all its data monthly, so this waits for a deployment that keeps its data.

- **Retention by age** *(from #1755).* A daily job that deletes a conversation nobody has written in for a period a
  deployment sets (a year, say), as a person's delete does, and turn records once they are older than the usage
  reports read (13 months, as first proposed). Worth it once a deployment keeps its data for good, or its privacy
  policy names a period.

## When several administrators change a client's configuration independently

A client's configuration is mostly changed by one administrator at a time, so two of them working at once is not guarded
against beyond what each write already checks: a write based on an older version of a bundle is refused (`basedOn`,
`expectUpdatedAt`), not laid over the newer one. Two configuration assistant turns may run in one client at once, each
working from what it read a few steps before. Other administrators can read a client's conversations once #1941 is done.
The trigger is a client whose administrators change its configuration separately and are surprised by each other's work.

- **Say what changed recently.** Show each administrator the configuration changed since they last looked, by whom, and
  with which conversation where the assistant made it (the Clients page, and the assistant's Drafts panel), so work
  just done by someone else is seen before it is built on.
- **One assistant turn at a time per client.** Refuse to start a turn while another is running in the client, saying
  whose it is, so no turn works from configuration another is changing under it.

## When a client wants to change its home cards without writing configuration

Home's cards are a registered UiBlock (`homeCardsBlock`, issue #1636), so a client hides or rewords one with an overlay
in its configuration (`kdr:uiBlockDef`), but the Clients page offers no editor for them, as it does for the menu
(`ClientMenuEdit`, which is written for the menu's one array and its audiences).

- **A cards editor on the Clients page** *(from #1636).* Hide, show, and reword a card, as the menu editor renames and
  hides an item, generalizing `ClientMenuEdit` over a block's keyed array rather than copying it. Worth it once a
  client asks to change what its Home offers and has no one to write configuration.
- **Card words as fragment copy** *(from #1636).* A card's title and text are literal, as the menu's labels are. They
  move to the `home` fragment file when a UiBlock can name a fragment key (`ui-block.md`'s open item), so a client's
  copy overlay rewords them with the rest of its copy.

## When a reviewer is neither an administrator nor an editor
<!-- Theme: #RDSCP -->

The forms listing's "waiting on you" (`needsMe`, issue #1637), a keyword search's `mine` (`review=mine`, issue #1597),
and the Workflows page's Yours counts (issue #1600) judge the forms the caller may already list, so a reviewer who reads
only their own forms -- a member given the `reviewer` label -- is never shown the reviews that wait on them, and cannot
open those forms either.

- **A read that admits a form for its current step** *(from #1637).* Widen what such a caller may read -- the listing's
  `needsMe` and `review=mine`, the Workflows page's counts, and the form's workflow page -- to forms whose stored current
  task names them (an approval they may give, a save naming them). Worth it once a client gives reviewing to people it
  does not make editors.


## When a client wants its forms list's workflows drawn another way

The forms list draws each row's workflows in one of two layouts (`workflowLayout`, issue #1599): `combined`, one
Workflows cell, or `split`, a Your turn column beside it. The setting is the client's `kdr:listingDef`, an enum so that
another layout needs no rename. Whatever is added changes the drawing, never the classification of what is the
caller's turn.

- **One column per workflow** *(from #1599).* A third layout: a spreadsheet of where each form stands in each workflow.
  Worth it once a client with a handful of workflows wants to see them side by side rather than as links.
- **Other display options** *(from #1599).* Each its own `listingDef` field, admitted when a client asks for it: the
  Your turn column's words beyond its keyword's header, whether the Workflows cell folds its finished and not-eligible
  links, a column per search keyword.


## When someone asks how long reviews take

A report reads where each form's call to action stands now -- its search keyword (`workflow.<id>.ctaKeyword`), its task,
and whom it waits on (issue #1600) -- and the Workflows page counts the forms awaiting each keyword. Neither can say how
long a form has waited, because a form's state keeps its current call to action and not when it became the current one.

- **When the call to action became the current one** *(from #1600).* Stamp the state's call to action with the moment it
  last changed -- its task, its keyword, or whom it waits on -- carried forward while it stays the same, and read it as a
  report path (`workflow.<id>.ctaSince`, a date) whose age a column can show. Time in review is then a report grouped by
  workflow with an average of that age. Worth it once a client asks how long reviews take, or which have waited longest.

## When a client wants a reviewer to send a form back

An approval in steps (issue #1702) has no refusal, as a single approval has none: a person who will not give a step
leaves it, and the form waits. Refusing a step, and what that does to the steps before it (kept, or given again), waits
for a client that wants a form sent back to its owner or to an earlier step.

## When a client wants two-person approval

Nothing stops one person giving two steps of an approval when both steps' rules admit them (issue #1702); each step's
`approveWhen` decides alone. Separation of duties would need a fact about the row, `kdr:gaveEarlierStep`, read from the
form's approval records as `kdr:isOwner` is read from its owner, so a step could say `~kdr:gaveEarlierStep`.

## When a step has to be signed rather than approved

An approval step (issue #1702) is a button and a record. A signature would be a step of another kind (`kind: sign`),
kept on the same record under the same key, with whatever a signature adds (what was signed, how the signer was
proven). Built when a client needs a signature.

## When a client wants a mail sent as a step is approved

An approval changes nothing outside the form: giving one records it, and may finish the workflow, but sends nothing. A
process often has a side effect at that moment, such as the applicant mailed a committed decision (the grants demo's
commit, issue #2007, which the applicant learns of only by looking), or the next person told that a form waits on them.
Sending from inside the approval's transaction would mail a decision whose write then rolls back, and would lose a mail
the server could not send. So it goes through an outbox: the approval writes, in its own transaction, a row saying what
to send, and a job sends it once that transaction has committed, marks it sent, and retries one that fails. The gedra
transaction root (`GedraTables.kt`) and `GedraWriteHook` already name an outbox as where such work belongs. An approval
task would then name the mail to send (a fragment of the client's copy) and to whom (the form's owner, say), and the
same outbox would serve a save that needs a side effect.

## When a task's text has to name the person who gave an earlier step

A display's text reads the approval's view (issue #1702): `${approvedByName}` is whoever gave the last step, and `steps`
lists each step, but a template has no way to index a list, so "Accepted by `<first step's approver>`" cannot be
written. Either give templates list indexing or give the view each step by its id (`given.committee.approvedByName`).
The default rendering already lists each step given, by its label, so this waits for a client whose text needs it.

## When people report Chrome filling the verification code

When someone accepts Chrome's offer to fill a remembered password on a form that also asks for a verification code --
registration, sign-in's "Email me a code and set a password", Profile's password change -- Chrome fills the remembered
username into the code field too, though it is marked `autocomplete="one-time-code"`. Clearing the field is the
workaround. A hidden username field, a read-only address with named fields, and a nonstandard `autocomplete` value were
each tried and failed, and `autocomplete="off"` is ignored by Chrome's password manager (issue #1790; the note at the
code field in `AuthFlow.kt`).

- **The code and the password on separate steps** *(#1790, deferred here 2026-11-11).* Check the code first, then
  show the password, so Chrome never sees a code field beside a password field. It changes the registration and
  set-password flows and the backend steps behind them.

## When a mail client or password manager reads the `OTP-Token` header

A mailed code is offered for the field that asks for it when the phone finds it in the body, on its line after
"verification code is:" (#1805). It stays out of the subject, which a locked phone shows. `draft-goto-otp-token`, an
individual Internet-Draft from September 2026 that no working group had adopted, adds an `OTP-Token` header naming the
code and the site it is for, so a client fills it in on that site and nowhere else.

- **Send the header with every code mail** *(#1805, deferred here 2026-11-16).* `MailService.sendFragmentMail` would add
  it beside the body, with the deployment's public URL as the origin. Worth doing once Apple Mail, Gmail, or a common
  password manager reads it.

## When an administrator wants to see a form's whole workflow history

Every act on a form's workflow leaves an event on its engagement's trail -- engaged, disengaged, approved, a lock
overridden, an approval reversed with its reason (issue #1787) -- but no page draws the trail. The form shows only where
each approval stands now, and the latest reversal of a step not given again. A history panel would read the trail
(`GET /gedra/formDoc/states`), name each actor as the view names an approver (`shownName`), and say what each event did.
Built when someone asks what happened to a form, rather than where it stands.

## When someone wants the forms listing to show or sort by workflow activity

A form's `updatedAt` moves only when its data is saved; approving, reversing, engaging, and overriding a lock write the
form's workflow state instead, so none of them moves it, and that is deliberate (#1787): the date and its `updatedBy` say
who changed the form's contents. When anyone last acted on the form in a workflow is a report attribute,
`workflow.<id>.lastActivityAt` (the kernel's `newestWorkflowStamp`). The forms listing has no such column or sort: its
sorts are SQL over the data row, and the stamp lives in the state row's entries. A listing that wanted it would sort by
the state row's own `updatedAt` -- close, but a recompute after a save or a configuration change moves it too -- or by a
stamp written beside the engagement as each act is taken. Built when a reviewer or administrator asks to see the forms
most recently approved or reversed first.

## When an operator wants to make a new customer from the New client form

The Clients page's New client form (issue #1820) files a client under an existing customer or none. The platform's
create already takes `newCustomer` (a name and a note), which makes a customer whose id is the client's and whose root
the client is (issue #1107), so the form could offer "a new customer, with this client as its root" beside the existing
ones. Built when an operator asks to set up a customer from the page rather than through configuration.

## When a client wants an id on each item of a list

A client's counters (issue #1849) number a field of a trait's own data, one id a form entry. A field naming a counter
inside a nested object or a list's items is reported when the configuration loads, and is given no id.

- **An id for each row of an array** *(#1849, deferred here 2026-11-17).* A row asks the counter for an id as it is
  added, as a create page asks for a field's, and on save the hook checks and claims each new row's id with its token,
  the row matched by its key. The id is then a natural `g-primaryKey` of the row's type, which `g-counter` is already
  allowed to be, since a counter's field is not `g-derived`.

## When a client wants its counters kept per store or register

A counter (issue #1849) counts per client, and per day when it resets daily. A chain of stores would want one count
each, so that ids say where they were issued and two stores never wait on each other's lock.

- **A counter's scope filled from the caller** *(#1849, deferred here 2026-11-17).* The tables already key a count and
  a claim by a `scopeKey`, always `-` today. A counter would name where its scope comes from -- the caller's
  organization attribute is the likely first -- and the issue endpoint fill it, the token carrying it to the claim.
  Which attribute, and what a caller with none is given, are the questions to settle then.

## When a new client wants its forms numbered from the start

A client's creation workflow asks for a form's name (`kdr:name`), as the starter templates make it (issue #1346). A
client that numbers its forms with a counter (issue #1849) defines the counter, a trait with a field naming it, and
a creation workflow that collects that trait in place of the name, and lists the field in its forms listing.

- **A numbered starter** *(#1849, deferred here 2026-11-17).* A choice on the New client form -- forms are named, or
  numbered with a prefix, digits, and a reset -- that makes the counter, a numbering trait, a creation workflow
  collecting it rather than the name, and the forms list's first column from it. Built when a client is set up that
  wants its forms numbered.

## When the nightly recompute spends its time reading tables

A table's summaries (issue #1883) are derived values, so the nightly `StateRecomputeJob` asks each form whether they
are current (`computedDataCurrent`) by running its write functions again -- which reads the table each one names: the
file's bytes through `DataTables` (cached by hash on each node, 32 of them), and for the system a SQL read of the
file's links (`DataFileLinks.linkState`). A summary changes only when its table does, and only a write changes that,
so the reading finds nothing to do.

- **An inputs fingerprint beside the target** *(#1883, deferred here 2026-11-24).* Store, beside each summary, the
  file id and the function's settings it was computed from, and have the recompute skip a function whose inputs match
  -- recomputing only when the settings changed (a published combine) or the stored value was written by an older
  rule. Trigger: a recompute run whose time goes mostly to reading table files, or a client with thousands of forms
  holding tables.

  Where the fingerprint lives -- a sibling key in the entry's data, which would need a place in the schema, or the
  gedra row's own metadata -- is the question to settle then.

## When a customer needs gapless numbering

A counter (issue #1849) leaves a gap wherever an issued id is never stored. One that issues at save (`issue: onSave`,
issue #1852) leaves fewer -- none for a page opened and left, or a create its check refuses -- but still one where a
create is refused inside its write, or the node stops mid-write. Invoices are the likely asker: some jurisdictions
require their numbers to run without a gap.

- **A third `issue` value that issues inside the write** *(#1852, deferred here 2026-11-24).* The count's row is then
  locked until the form is stored, so every create using the counter waits for the one before it (why `onSave` issues
  before the transaction). Acceptable for a low-volume counter; say so where it is chosen.
- **No deleting a form that holds such an id** *(#1852).* Today's delete (`GedraDataService.deleteGedra`) keeps the row
  but disables it, which every read treats as absent, so the id still looks like a gap to an auditor. A write guard
  (#857, `deletesGedra = true`) refuses the delete, as a trait lock refuses one today.
- **A form is voided instead, by a platform trait** *(#1852).* `void`, global as `kdr:name` is, so the delete guard,
  the forms listing, and workflows all recognize it: a required reason, who voided it, and when. A voided form stays
  readable and listed, marked voided, and is closed to further edits for good (not a trait lock, which is a running
  workflow's temporary hold). Voided by an administrator.
- **"Void", not "reversed."** A reversal (a credit note, for an invoice) is a new numbered document that cancels the
  original, which stays as it was, and some jurisdictions allow only that for an issued invoice. It is a later
  workflow on top of the trait: create the credit note, link it to the original, and void the original where the
  rules allow.

## When a table needs a column the grid cannot hold

A table field's columns are its row type's properties, held to a string (with choices or without), an integer, a number,
a boolean, a day, or a date and time (`tableRowsProblem`, issues #1882, #1886, and #1958); `docs/design/data-tables.md`
says why.

- **A CSV with no declared columns** *(#1886, deferred here 2026-11-24).* A file field of kind `csv` with no
  `g-fileRows`, holding whatever table is uploaded -- the grid drawing its header's columns as text, nothing checked but
  the codec's rules, and no summaries, since no column has a kind. Trigger: a client that collects spreadsheets whose
  shape it does not know ahead.

## When a list of objects edited as a grid needs what a table's grid has

A trait field that is a list of objects with plain fields is edited as the data grid when its form layout asks
(`listAs: grid`), its rows the form's own data (issue #1953, `docs/design/data-tables.md`). It does not have everything a
table field's grid has.

- **Computed fields in a list's items** *(#1953, deferred here 2026-11-30).* `g-computed` works out a column of a table's
  row type and is refused on any other type (`misplacedComputedProblems`). Counting a grid list's item type as a row
  type would need its computed fields worked out on a save of the form's data (where a table's are worked out on each
  read of its file), and refused as input, since a form's data is stored as sent. Trigger: a client whose list items
  need an amount worked out across the row, in the form's own data rather than a file.
- **A form layout's field labels in the grid** *(#1953, deferred here 2026-11-30).* A list drawn as sections takes its
  layout's relabeling of an item's fields; the grid takes the item type's titles. Reading the layout's field labels into
  the columns' headers would carry the relabeling over. Trigger: a client that relabels an item's fields in a layout and
  sees the schema's titles in the grid.

## When people bring their tables in from elsewhere

The grid takes a spreadsheet's paste (tab-separated, a header row skipped), a typed cell, and a CSV file loaded into it
(issue #1955); a table field outside a form surface takes an uploaded CSV whole (issues #1885 and #1886). A number pasted
or typed in the browser's locale's spelling is read as the number it is (issue #1959).

- **A client's own locale** *(#1959, deferred here 2026-12-01).* Numbers are read in the browser's locale
  (`navigator.language`), since a client has no locale of its own. A `locale` on the client definition, which the
  grid's number marks would prefer, would let a client set one for its people whatever their browsers say. Trigger: a
  client whose people's browsers are set otherwise than the spreadsheets they paste from.
- **A locale's grouping other than in threes** *(#1959, deferred here 2026-12-01).* `localeNumberText` takes a whole
  part grouped in threes; an Indian `12,34,567` (lakh grouping) is refused as not a number. Trigger: a client whose
  people paste numbers grouped otherwise.

## When people edit long tables in the grid

The grid draws every row, a memoized row component each (about 10 ms a commit at 1,000 rows) (issue #1885).

- **Drawing only the rows in view** *(#1886, deferred here 2026-11-24).* Virtualizing the rows past about 1,000, the
  box's scroll deciding which are drawn, and the cursor scrolling them into view. Trigger: a field whose
  `g-fileMaxRows` is raised toward 5,000, or a grid that feels slow.

## When a table's summaries must show or slice before a save

A table's summaries are shown live in the grid's footer, by a function picked for each column, stored in the trait's
derived fields when the form is saved (`summarizeTable`, issue #1883), shown in those fields following the grid while
the form is edited (issue #1956), and may be grouped by a column into a map or taken of the rows a condition picks (issue
#1957).

- **A report column reading a grouped summary** *(#1957, deferred here 2026-12-01).* A report's path cannot step into a
  map: `form.expenseClaim.totalByCategory.travel` is refused ("has no field"), since the path walk reads declared
  properties only (`ReportBind`). Stepping into a map's value type by key -- and `[*]` for every entry -- would let a
  report show one category's total, or sum them across forms. A listing column's template can read one today. Trigger:
  a client asking for a report of a grouped summary.
- **A breakdown in the grid's footer** *(#1957, deferred here 2026-12-01).* The footer sums up each column whole; a
  per-group footer (a total per category under the grid) would show what a grouped summary will store. Trigger: a
  client that wants the breakdown while editing, beside the grid rather than in the stored field.
- **A grouped summary's keys by their labels** *(#1957, deferred here 2026-12-01).* A map read on a form shows its keys
  as stored -- a choice's value, `travel` -- since a map field does not know the column it was grouped by. Carrying the
  group column's choices to the map's display would show `Travel`. Trigger: a client whose choice values read poorly.

## When a client wants a value unique beyond one owner's forms

A field marked `g-unique: "owner"` (issue #1851) is held for the forms of one owner, on a trait with one entry a form.

- **Unique in a client, or in an organization** *(#1851, deferred here 2026-11-24).* A SKU, say, no two of a client's forms
  may share. Another value of `g-unique`, and another scope key on its claims (`VCL.scopeKey`); the claims are already
  found by key, so nothing walks the client's forms. What a refusal may say of a form its reader cannot see is the
  question to settle then.
- **A keyed trait's entries** *(#1851).* An entry of a keyed trait could hold a value another entry of the same form
  holds, so a claim would name the entry as well as the form.
- **Symbols told apart** *(#1851).* A character outside the basic plane counts as a letter, so "Budget 🎉" and "Budget" are
  two values, while a symbol in it, such as ★, is punctuation and makes none. Telling them alike needs Unicode's categories
  for every character, which Kotlin's common code lacks. Trigger: a person reports two names that look the same, or a name
  of symbols they cannot use.

## When someone has to fix an import that left entries out

An import's messages are for whoever runs it, and say less than the validator knows (issue #1918).

- **What a forgiving import left out, by field** *(#1918, deferred here 2026-11-25).* Its counts are by trait and category
  (`GedraImportDiscard`). The validator says which field and why, as the impact report's findings do; adding them changes
  the shape of the endpoint's answer.
- **Which document a refused import stopped at** *(#1918, deferred here 2026-11-25).* A refusal names the trait and the field
  and not the document's place in the import ("document 3").

## When people lose unsaved edits to a reload or a closed tab

A page of editors keeps their unsaved edits in a register (`PendingEdits`, issue #1922), marks and lists them, and asks
before the page is left -- a reload and a closed tab included, through the browser's own prompt. An edit lives only in
its editor's state, so leaving anyway loses it.

- **Keeping drafts across a reload** *(#1922, deferred here 2026-11-25).* Each editor's draft kept in browser storage
  under its client and what it edits, and offered back when the editor opens again. The rules to settle first: when a
  kept draft is stale -- the configuration it was made against has changed since, by this person or another -- and
  whether it is offered, merged, or dropped then; and how long one is kept. Trigger: a person who loses work to a crash
  or a forced reload, which the prompt cannot stop.

## When a test suite outgrows its heap again

Each instance a test boots stays in `InstanceRegistry` for the life of the test JVM, so a suite's heap only grows with
the specs it runs. `:base:kdn:test` was given 3g so that every spec fits in one JVM, as under IntelliJ's debugger (issue
#1983).

- **Releasing a spec's private instance when the spec ends** *(#1983, deferred here 2026-12-01).* A spec that boots its
  own instance (`mkTestBootCxt`) would remove it from the registry and stop it once its tests are done, which bounds the
  heap by the largest spec rather than by their sum. The shared ones (`TestInstances`) stay for the JVM. Trigger: a test
  task that runs out of the heap it has again.

## When a node sustains hundreds of writes a second

What the create harness (`./gradlew :devHarness:perfCreate`, issue #1990) found in a create, left alone because each fix
either costs complexity or narrows the tolerance for nodes whose clocks disagree. On Postgres a create with a unique name
and a counter makes about 23 round trips: 4 for the counter, 14 for the write, and 5 for the table caches' bookkeeping.
Run the harness again first, since a stressed node calls for a whole new look rather than these items alone.

- **A table cache re-reads half a second of rows on each refresh** *(#1990, deferred here 2026-12-02).* Every row
  stamped within `TCH.expectedMaxDriftMs` is read whole and then skipped, so a write's cost grows with the write rate.
  The window is the drift budget, the multi-node tolerance.
- **A reload reaches back two minutes** *(#1990, deferred here 2026-12-02).* The shared row's `@since` keeps the earliest
  stamp of the last two minutes (issue #1256), and a reload reaches back to it every `stateReadThrottleMs`, its own node's
  stamps included: about 1% of requests took 100 to 140 ms re-reading 20,000 rows. Skipping stamps a cache has already
  covered would need it to know which they are.
- **Each change rebuilds a cache's whole snapshot** *(#1990, deferred here 2026-12-02).* `SqlTableCache.publish` rebuilds
  every index from every row: O(the rows cached), 1.5 ms at 20,000 forms. CPU, so more nodes absorb it.
- **The writes that look redundant but are not, cheaply** *(#1990, deferred here 2026-12-02).* A claim's read before its
  insert names the holder in the refusal, since on Postgres a failed insert aborts the transaction; dropping it needs an
  `on conflict` insert the SQL layer does not have. The counter's own transaction keeps its lock row from being held for
  the whole create. And coalescing the per-write merge into the shared cache-state row would delay other nodes.

## When a query needs a prefix range on Postgres

- **A byte-ordered string column** *(#1990, deferred here 2026-12-02).* A column option that `SqlTypeUtil.toDbType`
  writes as `collate "C"` on Postgres (H2 already compares strings by code unit), so a B-tree answers "starts with" as a
  range, which the default locale collation cannot. It needs a guard too: on a column that does not sort by bytes, the
  range silently skips rows, so the boot or the drift check would confirm the collation. The uniqueness check that first
  wanted it took an equality key instead (issue #1998).

## When a client wants to add a user field without writing its definition

A trait field may name a user of the client (`gedra-user`, issue #1937): written in a trait's definition, or by the DSL's
`user(...)`. The trait designer (`TraitDesign.kt`) offers no such kind, as it offers no file field.

- **A user field in the trait designer** *(#1937, deferred here 2026-11-30).* A kind beside text, number, and choice,
  with the labels whoever is named must hold picked from the client's suggested labels. Trigger: a client administrator
  who wants one and does not write definitions.

## When a guest wants to keep their account
<!-- Theme: #GUEST -->

A guest (issue #1993) signs in with a guest ID and no email, and expires some days after it was made
(`KDR_GUEST_DAYS`). A person who wants to stay registers with their email and starts again.

- **Upgrade a guest to a real account** *(#1993, deferred here 2026-12-07).* Verify an email address with a code, then
  move the guest's identity to that address: its users, forms, and files kept, the guest flags and the expiry
  dropped. Refused when the address already has an identity, since merging two people's users is its own design.
  Trigger: a guest asks to keep what they made.

## When guests run on a deployment that isn't reset
<!-- Theme: #GUEST -->

A guest (issue #1993) expires `KDR_GUEST_DAYS` after it was made: its sign-in is refused and its sessions end, but
nothing is deleted. The account, the forms and files it made, and its guest ID stay until the deployment is reset,
which suits the one deployment offering guests, the reference instance, reset every month. A sweep was built and
reviewed (issue #1994, closed pull request #2026, branch `issue-1994-guest-sweep`) and left unmerged for that reason.

- **A nightly guest sweep** *(#1994, deferred here 2026-12-07).* A daily `JobDef` with one task per guest identity on
  the `guest.invalid` domain whose date has passed (or whose own user is gone). Each task asks again before it deletes,
  then, for every user of the identity in any client: deletes the forms it owns and then its data files, with no write
  guard (no person asked), hooks still running; checks nothing is left and fails if something is, so a retry finishes;
  erases the deleted gedra rows and their link, upload, state, and transaction rows from the database; and deletes the
  users permanently, the user guest sign-in made last, which retires the identity and frees the ID. A dry run only
  notes what it would delete. A client the guest created outlives it, since nothing deletes a client; retiring that
  client is the next step after the sweep. Trigger: a deployment offering guests that is not reset on a schedule, or
  expired guests' IDs and data piling up between resets.

## When guests flood past the per-address limit
<!-- Theme: #GUEST -->

Guest sign-in (issue #1993) is bounded by the in-memory `AuthRateLimiter`: 20 attempts in 15 minutes and 3 new guests an
hour per source address, unless the deployment sets others (issue #2147), and `KDR_GUEST_DAILY_MAX` new guests a day on
each node. All of it is per node and forgotten at a restart, which is enough for one lightweight node.

- **A shared, durable ceiling, and a challenge** *(#1993, deferred here 2026-12-07).* Count new guests in the database,
  so several nodes and a restart share one count, and put a challenge such as Cloudflare Turnstile in front of making a
  guest. Trigger: guests made by a script, from many addresses, or a deployment of more than one node offering guests.

## When a deployment wants guests whose accounts can't be guessed
<!-- Theme: #GUEST -->

A guest's ID is the whole credential (issue #1993), chosen by the guest, so anyone who types it gets the account. That
is accepted where accounts are disposable, and the refusals (no mail to others, no API keys, no uploads) keep a guessed
account from being worth much.

- **A server-made guest key** *(#1993, deferred here 2026-12-07).* Make the key on the server, show it once, and store
  only its hash, as an API key is kept; the guest ID becomes a display name. Trigger: a deployment that wants guests and
  holds something a guessed account would expose.

## When a client wants the forms list narrowed to the forms a user field names one person in

A listing column over a user field (the claims demo's Adjuster, issue #1937) shows the user by name and sorts by it, and
no search looks in it, since its value is an id nobody types (`ColumnSearchShape.user`).

- **A search by person** *(#1937, deferred here 2026-12-04).* A parameter taking a user id, with a filter that picks the
  person by name from the users the field may name (the candidates endpoint the field's picker asks), and a chip naming
  them. Trigger: a client who wants "Ash's claims" as a filter rather than a sort.

## When a public list is large or polled often
<!-- Theme: #SVCPR -->

A `svcp` list a public website reads (issue #2080), such as its released videos, is an ordinary list endpoint: it is
answered in full on every request, with no `ETag`, since only file content (`ContentData` with a hash) gets one and a
304. For a short list built from cached forms that costs little.

- **An `ETag` on JSON responses** *(#2080, deferred here 2026-12-11).* Every JSON envelope already holds a
  `contentHash` of its payload, so a response could send it as a strong `ETag` and answer a matching `If-None-Match`
  with a 304, as `sendContentResponse` does for files. Trigger: a public list long enough, or polled often enough, that
  sending it whole each time shows up in a node's load or a page's speed.
