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
        pages = StaticSitePages("grants-site"),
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
| `pages` | What the node serves under its content root, `/cp`, while the site is live: usually a folder of plain files ([below](#pages-the-node-serves)). Leave it out when the site's pages are served elsewhere. |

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
  in calls, its `publicCalls`, its [copy](embed-guide.md#the-clients-words-on-the-page), or its pages under `/cp`. The operator's view of what a gated node answers without env
  access lists each of them with the site it is for.
- **The content root.** With a live site serving its pages, `/cp` and everything under it are the site's. With none,
  `/cp` opens the web application.

## Pages the node serves

A site whose pages are a plain website, HTML, stylesheets, scripts, and images with no build step, ships them as a
folder on the component's classpath and declares them with `StaticSitePages`, naming the folder. The grants demo's site
is one: its pages are in `base/kdn/src/main/resources/grants-site/`.

- **A path names a file.** `/cp/apply.html` is the folder's `apply.html`, and a path ending in `/` is that folder's
  `index.html`. A folder named without its slash, `/cp` itself among them, is sent to the address with one, as any web
  server does, so a page's relative links work. A path with an empty, hidden, or parent segment is not found, and so is
  a file that is not one of a website's types.
- **Every file is revalidated.** Each goes out with `Cache-Control: no-cache` and an `ETag` of its bytes, so the
  browser keeps it, asks each time whether it is current, and is answered with a 304 and no body when it is.
- **Its script tags are pinned.** A page loads `embed.js` by its bare address, with the tag marked `data-kdr-pin`:

  ```html
  <script defer src="/wa/embed.js" crossorigin="anonymous" data-kdr-site="grants" data-kdr-pin></script>
  ```

  As the node serves the page, it replaces that `src` with the script's hashed address and adds its integrity hash, so
  the browser keeps the script for good and runs it only while it is the one the page was served with. The rest of the
  tag stays as written. A marked tag that names no site, or another site than the one serving pages, is pinned all the
  same, and logged as a warning, since its visitors would not join the site's client.

The same folder works from any other web server, unchanged: there the bare tag loads the node's current script, which
the [embed guide](embed-guide.md#load-the-script) describes. To try that on the node itself, add `_debug=rawSitePages` to
a page's address, and the node serves the page as written. Because the pinned page names the script by its hash, it must
not outlive the node that served it, which is why the pages revalidate too.

## Where its pages are served

Serving a site's pages from the node under `/cp` is for local development and small deployments, where one server is
all there is. A large deployment usually serves them from the business's own web server, or behind its edge, and passes
KDR's API root and the web application's root through to the node ([embed guide](embed-guide.md#serve-kdr-under-your-sites-host-name)).
The site is declared and made live all the same, for the client its visitors join and the calls its pages make.
