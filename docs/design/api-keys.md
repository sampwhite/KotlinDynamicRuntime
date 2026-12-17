# API keys

An **API key** lets a program call the API as a particular user, without anyone signing in. The program sends the key
in a header, and the request is answered as the key's user, with that user's roles as they are now. This document says
what a key is, how it is checked, what it may and may not do, how long it lasts, and what is planned on top of it.

**Status:** keys are built (#1402), and so is exchanging a key for a short-lived access token (#1403). What is not
built is listed at the end.

How a program uses a key or a token, with examples, is in [API keys and access tokens](../api-keys-and-tokens.md).

## What a key is

A key looks like this:

```
kdr_<keyId>_<secret>
```

- **`kdr_`** marks it as one of ours, so a log line or a secret scanner can recognize a leaked key.
- **`keyId`** is 12 characters of base64url from 9 random bytes. It is public: it names the key wherever the key is
  shown (`kdr_<keyId>…`), and it is the row's primary key.
- **`secret`** is 43 characters of base64url from 32 random bytes (256 bits) from `SecureRandom`.

A program sends it as:

```
Authorization: Bearer kdr_<keyId>_<secret>
```

A key belongs to one **user**, its owner, and acts as that user and never above them. Whoever made it is recorded
separately (`createdBy`): the owner, or an administrator who made it for them.

## Only a hash is kept

The `AuthApiKeys` table (the `auth` topic, `forUsers()`) stores the SHA-256 of the secret, in hex, and never the secret
itself. So the whole key exists in exactly one place after it is made: the answer to the create, which the page shows
once in a dialog and then forgets. Nobody, the server included, can show it again.

SHA-256 rather than a slow password hash is deliberate. A slow hash protects a secret a person chose, which may be
guessable; a 256-bit random secret is not, and a slow hash on every request would cost time for no gain. The hashes are
compared in constant time (`constantTimeEquals`).

## How a request is authenticated
<!-- Theme: #APIKR -->

`RequestService.extractSessionAuth` looks for a bearer token beginning `kdr_`:

- **Another scheme is ignored**, so a site behind HTTP basic authentication, which sends `Basic` on every request,
  works as before. So is a bearer token that is not ours.
- **A key found replaces the cookie.** The request is authenticated by the key and its cookies are not read: a program
  sends one or the other.
- **The key must be valid.** It must exist, its hash must match, it must be neither revoked nor expired
  (`cxt.now() <= expiresAt`), and its owner must be enabled and in a client this node carries.
- **Anything else is one 401,** "The API key is not valid.", whatever was wrong, since saying which would tell a
  guesser how close they came. The hash is compared before the other checks, so a revoked key answers no faster than
  a wrong one.
- **Failures are rate-limited.** More than 30 from one address in 15 minutes are refused with a 429 until the window
  passes (`AuthRateLimiter`). The address is the one the sign-in limits use, which a caller can claim when no proxy
  sets it, so a second bound does not depend on it: a key the cache does not hold costs a database read, and more than
  600 of those on a node in 15 minutes are refused with a 429. Keys the cache holds go on working meanwhile.

A valid key binds the owner's acting profile (`toActingProfile`) and records the key on the context (`KdrCxt.apiKey`).
Because the profile is row-backed, the section gate re-reads the owner's roles as it does for a session
(`refreshActingRoles`): a role taken from the owner is gone from their keys on the next request, and a disabled owner's
keys stop working.

Every keyed request looks its key up, so the table is held in memory (`kdr-table-cache`). It is small, at most 10 live
keys per user, and read one row at a time by id. A revoked key is disabled, which makes it a tombstone in the cache and
a disabled row to the SQL fallback, so a revocation bites on every node within the cache's state-row throttle.

The last use is recorded to within an hour (`lastUsedAt`): a request answered without an error writes the stamp, only
when the stamp is an hour old, and leaves `updatedAt` alone, since it is bookkeeping rather than a change to the key. A
refused request is not a use. A change to a key reads its row from SQL, not the cache, whose stamp may be behind.

## What a key may do
<!-- Theme: #APIKR -->

- **A key acts as its owner.** It reaches what the owner may reach, and sees what the owner may see.
- **A read-only key** (`access: read`) may make GET requests only. Anything else is refused with a 403 before the
  section gate, so no section can forget to.
- **A full key** (`access: full`) may do what its owner may, except what follows.
- **No key reaches a session-only endpoint.** An endpoint declared `sessionOnly` is refused to any key with a 403.
  These are what a key must not do even when its owner could:
  - make, list, extend, change or revoke keys, so a leaked key cannot mint more, outlast what its maker gave it, or
    widen itself;
  - sign in, register, claim an account, or accept an invitation;
  - switch users or clients, open or leave a sandbox, join a demo, or create a self-serve client;
  - log out, or change a password.
- **A key is shown only what it may call.** The endpoint catalog leaves out what the key would be refused, by the same
  statement the dispatcher refuses with (`ApiKeyAccess.refusal`, asked through `KdrEndpoint.keyRefusal`).
- **A keyed request sets no cookie**: it has no session to start, renew or end, and records no device.
- **A key confers no env auth.** On a public test deployment, env auth comes from an administrator's sign-in, and a
  program holding their key is not them.

## Who makes keys
<!-- Themes: #RDSCP, #VPRIV -->

- **A person, for themselves**, on Profile, through the `user` section: `/user/self/apiKeys` and
  `/user/self/apiKey/{create,extend,access,revoke}`.
- **An administrator, for a user in their scope**, from the Users editor, through the `clientAdmin` section:
  `/clientAdmin/apiKeys` and `/clientAdmin/apiKey/{create,extend,access,revoke}`.
  - A user outside the administrator's scope reads as absent (404).
  - An organization-confined administrator sees and acts on the keys of their organization's users only. The table
    has no organization column, so the scope's organization is applied to each owner after the query, by the same
    per-row predicate a by-id read of a user asks (`ReadScope.admitsUserRow`).
  - **A key may not act above its maker, nor as another administrator.** Making a key for someone is acting as them,
    since the maker sees the secret. So every role the owner holds must be one the administrator holds too, as granting
    a role asks. And an administrator's keys are their own to make: acting as a peer would let an administrator approve
    a form as a reviewer who is not its owner (the second-person rule, #787), since a reviewer is an administrator with
    a label. Users below the administrator level are what an administrator makes keys for.
  - A `public` self-administrator is refused the administrator's surface, and manages their own keys on Profile.
  - **A visitor of a shared demo has no key that acts as another person** (`VisitorPrivacy.requireMayKey`), even when they
    joined as its administrator. The other people there are strangers to them, and a key would work as one of them and read
    the address that is otherwise hidden. So they may not make, extend, or give full access to another person's key. They
    may make one read-only or revoke it, which only takes away.

## Changing a key's access

A key's access is changed in place (`apiKey/access`, `{keyId, access}`), so a program need not be given a new key
when what it does changes. The change bites on the key's next request, on every node within the cache's state-row
throttle, as a revocation does. A revoked key cannot be changed, and no key can change its own access, since the
endpoint is session-only.

- **Making a key read-only** is open to whoever may revoke it: it only takes away.
- **Giving a key full access** hands an existing secret more than it had, so an administrator is held to what making
  a key for its owner is (above). An administrator may therefore narrow the key of a user who holds roles they do
  not, and may not widen it again.

## Keys in a sandbox (#1453)
<!-- Theme: #SBXAU -->

A sandbox's users hold keys as anyone's do, and a key on one stays in the sandbox: it works in the sandbox's own data,
and what it writes to configuration is a draft of the parent's, as a session's write there is.

- **It acts as a session on its user does.** A sandbox user's standing comes from the person's users outside the
  sandbox (`SandboxAccess`), worked out from stored rows on every request. So a key on one acts with exactly what a
  session would, and with nothing once nobody outside stands behind its user.
- **A user somebody opened the sandbox as follows its latest opening.** Such a user acts as the outside user it was
  opened from, and each opening records that user again. Its keys follow, as its sessions do: always the same person,
  never more than one of their users outside.
- **An administrator is held to what the user acts with.** The rules above for a key made for somebody compare the
  roles the user acts with, not the roles on its row. A user opened from an administrator acts as one, so its keys are
  that person's to make.

## Calls made in this process for a user (#1524)
<!-- Theme: #APIKR -->

Work a person asks for can run on after their request ends: the configuration assistant, which configures a client by calling
this application's own endpoints. Such a call goes through the whole request pipeline (`InProcessCaller`), as a key's
request does, and is held to everything a key is held to and less.

- **Who it acts as.** The handler names a user, with the person and client it must still belong to
  (`RequestHandler.inProcessPrincipal`, a field nothing on the wire can set), and the dispatcher binds that user as it
  binds a key's owner (`InProcessCaller.bind`): read afresh, refused once deleted, disabled, no longer that person's or
  in that client, in a client the node does not carry, or -- in a sandbox -- stranded, and acting with what a session
  on the user would, in a sandbox what the sandbox's rules give it at that moment. Nothing carries from one call to
  the next.
- **Never env-authed.** Env auth is a fact about a channel, and an in-process call came through none: `bind` clears
  it, so a node that assumes env auth of requests reaching it directly does not assume it of these, nor give them
  test access or the `_debug` tags.
- **What it may reach.** It is recorded as a key with no row (`ApiKeyAccess`, with an `InProcessScope`): no
  `sessionOnly` endpoint, as for any key, and beyond that only the endpoints its scope lists -- an exact list of
  methods and paths, never a pattern, so a client's own copy of an endpoint is not admitted by naming the shared one. The dispatcher refuses
  the rest and the catalog leaves it out, through the same `refusal`. It reaches no content page and never the token
  exchange, having no key to exchange. No use is recorded, there being no row, and no cookie is set.
- **As the person's sandbox user.** The assistant acts as the person's own user in the client's sandbox
  (`AuthFormHandler.claimOwnSandboxUser`, the claim `openSandbox` makes, without starting a session), so what it
  writes to configuration can only be a draft of the parent's, for the person to try and publish. The claim reads the
  person from their own signed-in request, so it is made there, before any work runs on in the background.

## Service principals (#2033)
<!-- Theme: #APIKR -->

An endpoint built with `actsAs` answers as a **service principal**, whoever calls: a user a component declares beside the
client it defines in code (`ComponentDefinition.servicePrincipals`), at an address on `principal.invalid`, which no mail
reaches, so it never signs in. The boot makes its user, an editor of its client, and refuses a principal in a client not
defined in code, and an `actsAs` that names no declared principal, is not a GET, or sits in a section the principal
cannot pass, or gets a copy per client, as every endpoint of the `gedra` section does (`ServicePrincipals.checkBoot`).

- **Who it acts as.** The dispatcher binds it before the section gate (`ServicePrincipals.bind`): read afresh, refused
  once disabled, deleted, moved to another client, at another address, or holding other roles than a principal's, and
  acting as an editor of its client. The real caller (anonymous, a session, or a key) is kept beside it
  (`KdrCxt.actsAsCall`), for the request log and anything that limits a caller's rate.
- **Never env-authed**, as an in-process call is not, so the endpoint answers the same to every caller.
- **Read-only.** It is recorded as a read-only key with no row (`ApiKeyAccess.servicePrincipal`), so it makes GET
  requests and nothing else, and a handler or workflow hook running under it is refused a form's create, change, state
  change, import, or delete (`ServicePrincipals.refuseWrite`). Other writes are not guarded, so its handler should only
  read. No use is recorded for it, and no cookie is set or renewed; a key the real caller sent is recorded as used.
- **What its endpoints read** (#2034). `SiteForms.ofTypes` lists the forms of some ftypes in the principal's client,
  each with the traits the endpoint names and its approvals, and refuses an ftype that does not say who may set it
  (`setWhen`), since anyone could make their form one of a type anyone may set. `SiteForms.file` serves a file one of
  those forms names in one of those traits, when the endpoint's filter keeps that form, and answers 404 for every
  other. The filter itself stays in the endpoint's code.

## How long a key lasts

- **A new key** lasts `KDR_API_KEY_DAYS` days (365 by default), or fewer if its maker asks.
- **No expiry may be more than** `KDR_API_KEY_MAX_DAYS` days from today (730 by default), when a key is made or
  extended. So no key is made to last indefinitely in one step.
- **An extension** is by days or by calendar months, exactly one. It is added to the key's expiry, or to today once
  that has passed, so an expired key extended by a month works for a month from today.
- **A revoked key** cannot be extended. An expired one can.
- **A user holds at most 10 keys** that are neither revoked nor expired. A create counts again once its key is written,
  and takes it back when two creates at once went over.

The rules are the kernel's (`ApiKeyRules`, with `Instant.addMonths`, calendar months in UTC), so the page previewing an
extension and the server making it land on the same moment.

## In the webapp

- **Profile** has an "API keys" panel with the person's own keys, in a sandbox too.
- **The Users editor** has the same section for the open user, managed as their administrator. It acts at once, unlike
  the editor's fields, which wait for **Save user**.
- **The API keys page** (`/wa/api-keys`, "API keys" in the menu for a client's administrators) lists every key the
  caller administers, soonest to expire first, filtered by status, each owner linked to the Users editor.

Each listing shows a key's name, access, when it was made and by whom, when it expires and was last used, and its status
(works, expires soon, expired, revoked), with **Extend…**, **Make read-only** or **Allow changes**, and **Revoke**
on each key not revoked. A new key opens in a
dialog with a copy button and a `curl` command to try it, saying it is the only time it is shown. The key is held only in
the component's state, never in the address or browser storage.

## Access tokens (#1403)
<!-- Theme: #APIKR -->

A key is a long-lived secret. Another service that verifies callers, such as an identity service, should not hold it or
call back to check it. So a program can exchange its key for a short-lived **access token**, by the OAuth 2.0
**client-credentials** grant (RFC 6749 §4.4), and present that instead.

### The exchange

```
POST /kda/auth/token
Authorization: Bearer kdr_<keyId>_<secret>
Content-Type: application/x-www-form-urlencoded

grant_type=client_credentials
```

- **The answer** is the token answer of RFC 6749 §5.1, as the whole body: `{access_token, token_type: "Bearer",
  expires_in, scope}`, sent with `Cache-Control: no-store`. An error still travels in the runtime's error envelope.
- **The body** may be form-encoded, as an OAuth client library sends it, or JSON. A form-encoded body is read only by
  an endpoint that declares `formBody`, which this one alone does: a browser posts a form to any site without asking
  first, so taking JSON and nothing else is part of what
  keeps a page elsewhere from acting on a signed-in session. The exchange is authenticated by its `Authorization`
  header, which such a form cannot set.
- **Only a key is exchanged.** A signed-in session is refused (401), and so is a token (403), since a token buying the
  next would make a token live forever. A read-only key may exchange itself: asking for a token changes nothing. The
  endpoint says both of these by declaring `keyExchange`, which the read-only gate and the endpoint check both read.
- **Refreshing** is asking again with the key. Refresh tokens belong to user-delegated flows, which are not built.

### The token

A compact JWS signed with **ES256** on the JDK's `java.security` (`Es256`, `JwsParts`), shaped as RFC 9068 says:

- **The header** is `{alg: "ES256", typ: "at+jwt", kid}`, `kid` naming the signing key.
- **The claims** are `iss`, `sub` (the user id), `aud`, `client`, `scope` (`read` or `full`, the key's access), `iat`,
  `exp`, `jti`, and `client_id`, the key's id. In client credentials the key is the OAuth client, which is what RFC
  9068 names that claim for.
- **The issuer, and the audience,** is the deployment's `KDR_PUBLIC_URL` when set, and otherwise a name built from the
  instance's (`urn:kdr:<instance>`), so every node agrees.
- **It lasts** `KDR_ACCESS_TOKEN_HOURS` hours (24 by default, at most 168), and never past its key's expiry.

### Using a token
<!-- Theme: #APIKR -->

A token is sent as the key is, `Authorization: Bearer <token>`, and the same extractor reads it.

- **One naming another issuer is left alone,** as any bearer that is not ours is: the request is not authenticated by
  it. One naming this deployment is verified, and refused with one 401, "The access token is not valid.", whatever was
  wrong. It is counted with failed keys against the address.
- **The checks:**
  - the algorithm and type are pinned, which stops an `alg: none` token and a JWT of another kind;
  - the signature, against the key its `kid` names;
  - the audience, the expiry, and an issue time no more than a minute ahead of this node's clock.
- **On this deployment's own nodes a token is its key.**
  - It is honored only while the key works and the owner is enabled, with the key's read-only and session-only rules.
  - So revoking a key, or disabling its owner, ends its tokens here at once.
  - Its `scope` can only narrow the key's access: a key made read-only since its token was issued is read-only through
    the token too, and one widened since is not widened in its tokens.
- **Elsewhere,** a service verifying with the published keys alone honors a token until it expires, even after its key
  is revoked. That is why common practice keeps access tokens to an hour or less, and why the lifetime is a
  deployment's choice.

### Signing keys

- **Where they are kept:** in the instance config, as the instance encryption key is, shared by every node of the
  instance. The first node to need one makes it, under the row's lock.
- **Published** at `GET /kda/auth/jwks` as a JSON Web Key Set (RFC 7517), the whole body. A service verifies a token
  with it alone.
- **Rotation:** `POST /kda/operator/accessToken/rotateSigningKey` (an operator, from a session) publishes a new key.
  - The new key begins to sign two minutes later. A node rereads the keys every minute, so by then every node holds
    it, and none refuses a token it signs. The old key signs until then.
  - The old key then stays published, and goes on verifying, for the longest a token may last (168 hours), plus five
    minutes for disagreeing clocks. That is measured by the most a deployment may set, not by its setting today, which
    a token issued under a longer one would outlive.
  - The next rotation after that drops it.
- **A token naming a key a node does not hold** makes the node reread the keys at once, no more than every ten
  seconds, so a run of made-up ids costs no run of reads.

## Not built

These are recorded in [`deferred-work.md`](../development/deferred-work.md#when-a-program-or-another-service-needs-more-than-an-api-key-gives-it),
each under the trigger that would make it worth doing:

- token introspection (RFC 7662) and revocation (RFC 7009) endpoints;
- HTTP Basic client authentication and the OAuth error format at the token endpoint, and authorization-server metadata
  (RFC 8414);
- an emergency rotation that drops a signing key at once, a rotation on a schedule, and an audience other than this
  deployment;
- refresh tokens with rotation, the authorization-code flow with PKCE for third-party apps, and token exchange
  (RFC 8693) for delegation between identity services;
- service accounts: keys that belong to no person's user;
- scopes finer than read and full;
- per-key rate limits, IP allowlists, a checksum inside the key, rotation with an overlap window, and a mail before a
  key expires.
