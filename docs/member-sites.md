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
| `client` | The client the site's visitors join, or already have a user in ([below](#who-signs-in-through-it)). Never `public`, `hub`, or a sandbox. |
| `description` | What the site is for, for whoever runs the deployment and for the client's administrators, who see it on the client's page ([below](#what-an-administrator-sees)). |
| `member` | The user a visitor gets in the client: its `persona` (`member` unless you say otherwise), `personaSuffix`, the `userLabels` it has, and one `role` beside the persona's own. Only for a site that `anyone` may sign in through, since no other makes a user. |
| `publicCalls` | The calls the site's pages make, beyond registering and signing in, that a node behind the env gate lets a visitor make. Each is a method and a path under the API root. |
| `pages` | What the node serves at the site's address, `/cp/` or `/cp/<name>/`, while the site is live: usually a folder of plain files ([below](#pages-the-node-serves)). Leave it out when the site's pages are served elsewhere. |
| `placeholderPage` | One of the site's pages, such as `/elsewhere.html`, shown in place of each page to a visitor signed in to another client ([below](#who-is-shown-its-pages)). Leave it out for the default placeholder. |
| `shownToEveryone` | True to show the site's pages to every visitor, whatever client they are signed in to, with no placeholder ([below](#who-is-shown-its-pages)). For plain public pages that read nothing for the visitor. Only with `pages`, and not with `placeholderPage`. |
| `signIn` | Who signs in through the site: `anyone`, its client's `existingUsers`, or `nobody` ([below](#who-signs-in-through-it)). `anyone` when left out. |

**A site gives a visitor no more than an ordinary user's access.** The boot refuses a site whose persona or role goes past
`user`, such as `admin`, `editor`, or `allClients`: anybody with an email address can register through such a site, so it
cannot give them more than that. A person who signs in through a site may already have more, which an administrator gave
them. Behind the env gate, the site's calls still act as an ordinary user for them ([below](#what-a-live-site-changes)).

## Who signs in through it

| `signIn` | Register through it | Sign in through it |
|---|---|---|
| `SiteSignIn.anyone` | Yes, joining the site's client. | Yes, as their user in the client, which they get the first time if they have none. |
| `SiteSignIn.existingUsers` | No. | Yes, as the user they already have in the client. |
| `SiteSignIn.nobody` | No. | No. |

**A site for existing users** suits a client whose people an administrator makes ahead of time, where nobody else should
get in:

```kotlin
SiteDef(
    name = "staff",
    client = "grantsdemo",
    description = "The program's own staff.",
    signIn = SiteSignIn.existingUsers,
)
```

- **Signing in lands on the user the person already has** in the client, whatever its persona, roles, and labels, and
  changes none of them. A person with several there gets one they have claimed before any they have not, and among
  those their chosen default, else the one they last used, else the first. One whose default user is in another client
  lands in the site's all the same.
- **The first sign-in claims the user.** An administrator makes the user on the Users page, naming the site's client,
  since a user made in no named client goes where the deployment puts new ones. The person needs no invitation link: the
  code mailed from the site proves their address. A further user for a person who has claimed one there does need its
  link, since signing in keeps landing on the one they have.
- **Nobody else learns who has an account.** Asking for a code gets the same answer for every address, and one with no
  account anywhere on the deployment is mailed nothing. Only a person who has entered the code mailed to their address is
  told they have no account in the client.
- **Its pages offer no registering.** The calls that register are refused through it, `kdr.signInOrRegister` among them.
  A page that leaves out its site's name is not held to this: a visitor with no account who registers from it joins the
  deployment's default client.

## Making a site live

`KDR_SITES` names the live sites, comma-separated. A flavor may set it, and the deployment's own setting wins over the
flavor's. A site that is declared but not named is not live: a page naming it is refused, and the node opens nothing for
it.

**Each live site with pages has one address** under the node's content root, `/cp`. The first that `KDR_SITES` names is
at `/cp/` itself, and each other one is at `/cp/<name>/`. With `KDR_SITES=grants,staff`, the `grants` site is at `/cp/`
and the `staff` site at `/cp/staff/`. A site whose pages are served elsewhere takes no address, wherever it is named.

**Two flavors that each set `KDR_SITES` are not added up**: the later one's value replaces the other's. A deployment
with both names its sites itself, in the order that gives each the address it should have.

The boot refuses a live name no loaded component declares. It also refuses a site whose address would hide a folder of
the site at `/cp/`: a site named `staff` beside one with a `staff` folder. Pages that are not `StaticSitePages` are
checked only if they can say what folders they have (`SitePages.hasFolder`).

Whether the site's client is on the node is checked when a visitor uses the site, not at boot, because a demo's client
may be made after the node starts. A visitor to a site whose client is missing is told so.

## What a live site changes

- **Registering through it.** A visitor whose page names the site registers into its client, as the site's member. The
  deployment's default client and its rule for administrators' addresses play no part: the site decides.
- **Signing in through it.** A person who signs in from the site's page is signed in as their user in its client. One
  who has no user there yet gets one, named as the user they signed in as, unless the site is for
  [existing users](#who-signs-in-through-it). A user that one of the client's administrators disabled stays disabled,
  and the sign-in is refused. A page may also leave it to the node whether to
  register or sign in a visitor ([embed guide](embed-guide.md#when-your-page-does-not-ask)), and either way they land in
  the site's client.
- **The code's mail.** A code sent from the site's page is mailed in its client's words, for a new address and a known one
  alike. The words are the `verifyCode` namespace of the `mail` copy file and its `common` one, whose `fromName` is the
  sender's name, and the client rewords them as it does any other copy (see the
  [copy reference](reference/copy.md#a-clients-copy-overlay)). Until it gives a `fromName` of its own, such as
  `${clientName}`, its mails are from the deployment's name.
- **A shared demo space.** When the client lets visitors join it as a demo, where other visitors see what they do, the
  visitor must acknowledge that the first time they join it, as the web application's Join page asks.
- **The env gate.** On a node behind the env gate, a visitor needs no env access for the site's registering and signing
  in calls, its `publicCalls`, its [copy](embed-guide.md#the-clients-words-on-the-page), or its pages. The
  operator's view of what a gated node answers without env access lists each of them with the site it is for.
- **An administrator without env access.** A site signs people in with a mailed code, which is less than the env gate asks
  for. So on a gated node, a site's `publicCalls` made without env access act as an ordinary user, whatever roles the
  person's user has: an administrator or editor sees and changes their own forms there, and nobody else's. A role of the
  deployment's own still counts. With env access, or in the web application, they have all their roles.
- **Which of those calls it opens.** Opening the registering calls lets anyone with an email address make a user on a
  gated node, and opening the signing in ones lets them have the node mail a code to an address that has an account. So
  a site opens only what [its `signIn`](#who-signs-in-through-it) has a use for: a site for existing users opens none
  that registers, and one that signs nobody in, since its pages only show things, opens neither kind. A request naming
  the site for what it does not do is refused, on any node. Another live site may open the same calls all the same.
- **The content root.** With one live site serving its pages, `/cp` and everything under it are the site's. With more,
  `/cp/<name>/` and everything under it are that site's, and the rest is the first one's. Each site's pages are shown only
  to its own visitors, unless it is shown to everyone ([below](#who-is-shown-its-pages)). With none, `/cp` opens the web
  application.

## What an administrator sees

The client's page under **Clients** in the web application lists the client's live sites, under **Websites** in its
Definition panel: each one's name, its description, its address on this node, who signs in there, and who is shown its
pages. A client's own administrator sees their own client's, and an administrator of every client sees any client's. An
administrator signed in to another client is told that the site will show them its placeholder
([below](#who-is-shown-its-pages)) until they switch to a user in the site's client.

- **Only live sites are listed.** One that a component declares and `KDR_SITES` does not name is not.
- **It is there to read.** Which sites are live is the deployment's setting, so nothing on the page changes it.
- **A program reads the same** from `GET /clientAdmin/client/definition`, as `memberSites`.

## Pages the node serves

A site whose pages are a plain website, HTML, stylesheets, scripts, and images with no build step, ships them as a
folder on the component's classpath and declares them with `StaticSitePages`, naming the folder. The grants demo's site
is one: its pages are in `base/kdn/src/main/resources/grants-site/`.

- **It works at either address.** A site does not know whether the deployment put it at `/cp/` or `/cp/<name>/`, so write
  the links between its pages, and to its files, as relative ones: `apply.html`, not `/cp/apply.html`. Links to the
  application and to `embed.js` still start at the root: `/wa/`, `/wa/embed.js`.
- **A path names a file.** `/cp/apply.html` is the folder's `apply.html`, and a path ending in `/` is that folder's
  `index.html`. A folder named without its slash, `/cp` and `/cp/<name>` among them, is sent to the address with one, as
  any web server does, so a page's relative links work. A path with an empty, hidden, or parent segment is not found, and so is
  a file that is not one of a website's types.
- **Every file is revalidated.** Each goes out with `Cache-Control: no-cache` and an `ETag` of its bytes, so the
  browser keeps it, asks each time whether it is current, and is answered with a 304 and no body when it is.
- **Its script tags are pinned.** A page loads `embed.js` by its bare address, with the tag marked `data-kdr-pin`:

  ```html
  <script defer src="/wa/embed.js" crossorigin="anonymous" data-kdr-site="grants" data-kdr-pin></script>
  ```

  As the node serves the page, it replaces that `src` with the script's hashed address and adds its integrity hash, so
  the browser keeps the script for good and runs it only while it is the one the page was served with. The rest of the
  tag stays as written. A marked tag that names no site, or another site than the one whose page it is, is pinned all the
  same, and logged as a warning, since its visitors would not join the site's client.

The same folder works from any other web server, unchanged: there the bare tag loads the node's current script, which
the [embed guide](embed-guide.md#load-the-script) describes. To try that on the node itself, add `_debug=rawSitePages` to
a page's address, and the node serves the page as written. Because the pinned page names the script by its hash, it must
not outlive the node that served it, which is why the pages revalidate too.

## Who is shown its pages

Unless a site is [shown to everyone](#a-site-shown-to-everyone), the node shows a page of it only to a visitor who is not
signed in, or who is signed in to the site's client. A visitor signed in to the application in another client, such as
one who works for another business on the deployment, is shown a placeholder in its place: the site's pages would offer
them what does not work for them, and signing in from one would end their session in the application. A visitor an edge
or an env login vouched for, rather than one signed in to a user, has no session to sign out of, and is shown the pages.

- **The default placeholder** is a plain page in the site's client's words. It names the client the visitor is signed
  in to and the site's client, and offers a **Sign out** button and a link back to the application. Its words are the
  `otherClient` namespace of the `auth` copy file, which the site's client rewords as it does any other copy (see the
  [copy reference](reference/copy.md#a-clients-copy-overlay)). Words of the client's that do not evaluate, such as
  ones naming a value the page does not supply, are logged, and the shipped words shown instead.
- **A site's own placeholder** is one of its pages, named by `placeholderPage`. The node serves it at the address the
  visitor asked for, so a sign-out that reloads the address then shows the page itself. Write its links so they work
  from any folder of the site, or keep the site in one folder, as the grants demo's is. The boot refuses a placeholder
  page for pages that cannot serve one: `StaticSitePages` can, and so can another content server that implements
  `SitePages`.
- **Only pages are swapped.** A path ending in `/` or `.html` is a page. Stylesheets, scripts, and images are served to
  every visitor, so a placeholder of the site's own can use its look.
- **A page varies by who asks.** Every page goes out with `Vary: Cookie`, so a cache in front of the node never hands
  one visitor's answer to another, and each answer has an `ETag` of its own bytes.

The rule holds for every page under `/cp`, whatever content server a component serves them with, and goes by the site the
page belongs to: a person signed in to one site's client is shown that site, and another site's placeholder. A site whose pages are
served elsewhere decides for itself: its page can ask `kdr.me()` which client the visitor is signed in to.

### A site shown to everyone

A site whose `shownToEveryone` is true shows its pages to every visitor, whatever client they are signed in to, and never
a placeholder. It suits a site of plain public pages that read nothing for the visitor, such as a business's own pages
and a list they read through a service principal: there a placeholder would only hide pages that work for anyone.

Registering or signing in from one of its pages still joins the site's client, so a page that offers it should ask
`kdr.me()` who is signed in first. A site whose pages do not offer it sets `signIn` to `SiteSignIn.nobody` as well. The boot
refuses a site that is shown to everyone and serves no pages, or also names a `placeholderPage`.

## Where its pages are served

Serving a site's pages from the node under `/cp` is for local development and small deployments, where one server is
all there is. A large deployment usually serves them from the business's own web server, or behind its edge, and passes
KDR's API root and the web application's root through to the node ([embed guide](embed-guide.md#serve-kdr-under-your-sites-host-name)).
The site is declared and made live all the same, for the client its visitors join and the calls its pages make.
