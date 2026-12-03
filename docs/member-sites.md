# Member sites

A member site is a face of the application for one client's members. It is simpler than the web application, written
in the business's own words, and usually part of the business's own website: an applicant to a grants program, a
customer filing a claim, or a member of an association reaches it, rather than the web application the business's staff
use. Its pages use [`embed.js`](embed-guide.md) to register and sign in their visitors and to create their forms.

A component declares a site, and a deployment makes it live. This page says how to do both, and what a live site
changes.

## Declaring a site

A component returns its sites from `sites`:

```kotlin
override fun sites(cxt: KdrCxt): List<SiteDef> = listOf(
    SiteDef(
        name = "grants",
        client = "grantsdemo",
        description = "Applicants to the grants program.",
        member = SiteMember(userLabels = listOf("applicant")),
        publicCalls = listOf("GET /gedra/grantsdemo/workflow/view"),
        pages = GrantsSitePages(),
    ),
)
```

| Key | What it means |
|---|---|
| `name` | The name a page gives the site by (`data-kdr-site`) and a deployment makes it live by. One word, starting with a lowercase letter, and unique among the sites the deployment's components declare. |
| `client` | The client the site's visitors join. Never `public`, `hub`, or a sandbox. |
| `description` | What the site is for, for whoever runs the deployment. |
| `member` | The user a visitor gets in the client: its `persona` (`member` unless you say otherwise), `personaSuffix`, the `userLabels` it has, and one `role` beside the persona's own. |
| `publicCalls` | The calls the site's pages make, beyond registering and signing in, that a node behind the env gate lets a visitor make. Each is a method and a path under the API root. |
| `pages` | What the node serves under its content root, `/cp`, while the site is live. Leave it out when the site's pages are served elsewhere. |

**A site's visitor is never more than an ordinary user.** The boot refuses a site whose persona or role goes past
`user`, such as `admin`, `editor`, or `allClients`: anybody with an email address can register through a site, so a site
cannot give them more than that.

## Making a site live

`KDR_SITES` names the live sites, comma-separated. A flavor may set it, and the deployment's own setting wins over the
flavor's. A site that is declared but not named is not live: a page naming it is refused, and the node opens nothing for
it.

The boot refuses a live name no loaded component declares. At most one live site may serve its pages under `/cp`,
since the node has one content root; the others' pages are served elsewhere.

Whether the site's client is on the node is checked when a visitor uses the site, not at boot, because a demo's client
may be made after the node starts. A visitor to a site whose client is missing is told so.

## What a live site changes

- **Registering through it.** A visitor whose page names the site registers into its client, as the site's member. The
  deployment's default client and its rule for administrators' addresses play no part: the site decides.
- **Signing in through it.** A person who signs in from the site's page is signed in as their user in its client. One
  who has no user there yet gets one, named as the user they signed in as. A user that one of the client's
  administrators disabled stays disabled, and the sign-in is refused.
- **A shared demo space.** When the client lets visitors join it as a demo, where other visitors see what they do, the
  visitor must acknowledge that the first time they join it, as the web application's Join page asks.
- **The env gate.** On a node behind the env gate, a visitor needs no env access for the site's registering and signing
  in calls, its `publicCalls`, or its pages under `/cp`. The operator's view of what a gated node answers without env
  access lists each of them with the site it is for.
- **The content root.** With a live site serving its pages, `/cp` and everything under it are the site's. With none,
  `/cp` opens the web application.

## Where its pages are served

Serving a site's pages from the node under `/cp` is for local development and small deployments, where one server is
all there is. A large deployment usually serves them from the business's own web server, or behind its edge, and passes
KDR's API root and the web application's root through to the node ([embed guide](embed-guide.md#serve-kdr-under-your-sites-host-name)).
The site is declared and made live all the same, for the client its visitors join and the calls its pages make.
