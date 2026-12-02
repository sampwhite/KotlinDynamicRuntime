# Using KDR from your own site: `embed.js`

`embed.js` lets a website built on its own stack use KDR: register a visitor by an emailed code, sign them in, and
create a form from the site's own page, in the site's own look. It is KDR's kernel compiled to JavaScript, so it talks
to the backend exactly as KDR's own web app does.

This page says how to serve KDR beside your site, how to load the script, and the calls your page's code makes.
Picking up a form from your page's own markup, without writing those calls, is coming next (issue #1977).

## Serve KDR under your site's host name

Your site reaches KDR on its own host name: its web server passes KDR's context roots through to the node. The roots a
page using `embed.js` needs are the API root, `/kda`, and the web app's root, `/wa`, which serves the script. Because
the page and KDR then share an origin, a visitor's session is an ordinary first-party cookie, and nothing the script
does is a cross-origin request.

With Caddy in front of a node listening on its own loopback port, that is a line per root:

```
reverse_proxy /kda/* 127.0.0.1:7070
reverse_proxy /wa/* 127.0.0.1:7070
```

The roots are configurable, which is what lets them sit beside a site's own paths. If your deployment changes the API
root, tell the script before it loads:

```html
<script>window.kdrCfg = { contextRoots: { api: "api/kdr" } };</script>
```

A site that cannot serve KDR under its own host name is not supported yet: see
[deferred work](development/deferred-work.md#when-a-site-cannot-serve-kdr-under-its-own-host-name).

## Load the script

`GET /kda/app/embed/script` answers where the script is and its integrity hash:

| Field | What it is |
|---|---|
| `src` | The script's address, with its content hash: `/wa/embed.js:1a2b3c`. |
| `integrity` | The script's Subresource Integrity hash, `sha384-...`, so a browser runs only the script your page was written for. |

Put them in your page's script tag:

```html
<script defer src="/wa/embed.js:1a2b3c" integrity="sha384-..." crossorigin="anonymous"></script>
```

Both change with each build of the script, so update the tag when you update the node. The script defines one global,
`window.kdr`, adds no CSS, and changes nothing on the page until your code calls it.

**On a node behind the env gate,** which sends anyone without env access to a Google sign-in, the gate lets the script
through to everyone. Each endpoint your page calls must be on the deployment's allow list (`envGateAllowList`), since
a visitor to your site has no env access. The calls below use these:

| Call | Endpoints |
|---|---|
| `sendCode` | `GET /auth/form/createToken`, `POST /auth/newContact/sendVerify` |
| `register` | `PUT /auth/user/createInitial`, `PUT /auth/user/setLoginData`, `GET /auth/self/info` |
| `sendSignInCode` | `GET /auth/form/createToken`, `POST /auth/user/sendVerify` |
| `signIn` | `POST /auth/login/byCode`, `GET /auth/self/info` |
| `me` | `GET /auth/self/info` |
| `signOut` | `GET /logout` |
| `createForm` | `POST /gedra/<client>/workflow/save` |

## The calls

Every call returns a Promise. It resolves with plain JavaScript (objects, arrays, strings, numbers, and booleans), and
it rejects with an `Error` whose `message` is fit to show. When the backend refused the request, the error also has its
HTTP `status`, its `errorCode`, and its `traceId`, so your code can tell a mistyped code (a 400) from a dropped
connection (no status), and quote the trace when it asks for help.

| Call | What it does |
|---|---|
| `kdr.sendCode(email)` | Emails a code to an address that is new here, for `register`. |
| `kdr.register(email, code, { name })` | Registers the address with the code `sendCode` mailed, which also signs the visitor in. `name` is optional. Resolves with who is now signed in, as `me` does. The deployment decides which client a new user belongs to. |
| `kdr.sendSignInCode(email)` | Emails a sign-in code to an address already registered here, for `signIn`. |
| `kdr.signIn(email, code)` | Signs the visitor in with the code `sendSignInCode` mailed. Resolves as `me` does. |
| `kdr.me()` | Who is signed in: `authId` (`anonymous` when nobody is), and the `client` and `userId` of whoever is. |
| `kdr.signOut()` | Signs the visitor out. |
| `kdr.createForm({ client, workflow, task, save, traits })` | Creates a form through a client's creation workflow: its id, the task and save that create, and the data of each trait the save collects, by trait id. Resolves with the save's answer: `saved` says whether the form was created, `item` is the form when it was (its id is `item.gedraId`), and, when it was not, `unmetTraits` lists the traits it still needs. |

A visitor's whole journey, from a new address to a form:

```js
await kdr.sendCode(email);
// The visitor types the code they were mailed.
await kdr.register(email, code, { name });
const result = await kdr.createForm({
    client: "acme", workflow: "create", task: "start", save: "create",
    traits: {
        "kdr:name": { name: "Our grant program" },
        "kdr:ftype": { ftype: "interest" },
        inquiry: { useCase: "Grant applications and their reviews." },
    },
});
if (result.saved) console.log("Created", result.item.gedraId);
else console.log("Still needed:", result.unmetTraits);
```

A workflow's ids, and the fields of each trait, are in the client's configuration: its bundle editor shows them, and the
[client configuration reference](reference/client-configuration.md) says what each part holds.
