## A public test deployment (issue #1150)

A test instance the public can reach (`KDR_PUBLIC_TEST_DEPLOYMENT`, the backend's `PublicTestDeployment`): env-authed
people get the test surface (#1149); everyone else uses the app as on a real deployment, or by default is refused
every sign-in and registration with the auth copy's `error.testDeploymentSignIn`. The app config's
`publicTestDeployment` feature is served to every caller, and while it is true the shell draws `TestDeploymentBand`
along the bottom edge of every page (`.test-deployment-band`, a deep rose -- apart from the accent, the admin bar, the
sandbox and success) and marks the page root (`data-test-deployment`, `markPageTestDeployment`) so the last of a
page's content clears it: the body is padded by the band's height and `#root`, which fills the window, is that much
shorter, so a page shorter than the window does not scroll (issue #1711). Both are CSS on the attribute alone, never a
change to the React tree, which would remount the page and lose what it had taken from the address (an invitation's
token). Fixed at the bottom, not the top, so it shows at any scroll without competing with the
sticky bar. Every mail says the same beneath its footer (`common.testDeploymentNote`).

The band's words are copy (issue #1697): the `home` file's `testDeployment.band` for the caller's client, as plain text,
which the app config serves as the `testDeploymentBand` setting beside the flag, so the band has them from its first
frame rather than switching words once the page's copy arrives. Blank or absent, it says `APP.defaultTestDeploymentBand`,
since the band is never drawn empty. The `reference` flavor says "A demonstration site. Don't enter anything
real: all of it is erased every month, sometimes sooner." **"Erased every month, sometimes sooner" is the one wording for
it** (issue #2154), in the site's copy and in the documents a visitor starts from. The band says it on every page, and
the Log in and Register pages say it above the form, where somebody is about to type something about themselves. Nothing
else on the home page or the guest page repeats it: not the introduction, the cards, or the promise about an address.
`SitePoliciesTest` holds both.

## The product's name on a reference deployment (issue #1769)

The product is **Gedra**, built on KotlinDynamicRuntime. The `reference` flavor's copy (`kdrReference_omnibus.md`) says
so wherever the site names itself: the wordmark beside the brand mark (`home.brand`, "KDR" as shipped), the tab and
link-preview title and description (`site.title`, `site.description`), the home page's title and intro, which names
the open-source engine once and links the About page, and the sign-in page's line. A client with a brand of its own,
as the demos have, keeps it. Where the deployment offers the configuration assistant to visitors' clients, the
description says that an AI sets up what you describe (below). The link preview's image is Gedra's too: the flavor makes
kdn's web resources package `kdr:gedra` the deployment's default (`WRES.defaultKey`, issue #1779), which supplies only
the share image, rendered from the `share-image.svg` beside it under `web-resources/gedra/`; every other image is the
built-in one.

## That an AI sets it up (issue #2151)

A visitor who has not signed in is told that an AI sets up what they describe, in two places: above the home page's
introduction (the fence `assistantIntro`, whose copy `publicHome.assistantIntro` is empty as shipped and is drawn only
under `kdr:anonymous`), and in the link preview (`site.description`). Both are the assistant module's, contributed to the
`reference` flavor (`assistantReference_omnibus.md`) **only where the deployment offers the assistant to the clients
visitors make** (`AssistantService.willOfferSelfServe`: `KDR_ASSISTANT_SELF_SERVE` and something to answer), so a site
never promises an assistant it does not have. A new claim about the assistant that such a visitor reads goes in that file.
Someone signed in to `public` reads it on the assistant's card and the create card instead, each under the same condition.

## Site policies (issue #1711) and the About page (issue #1769)

A deployment's privacy policy and terms of service are documents it names in the instance config keys
`HCFG.privacyPolicyDoc` and `HCFG.termsOfServiceDoc` (the boot is refused if one names a document no component
declares). The shell config sends their ids to every caller, signed in or out (`HFLD.privacyPolicy`,
`HFLD.termsOfService`), and `sitePolicyLinks` (`SitePolicies.kt`, covered by `SitePoliciesTest`) makes them links to the
documents page, which a signed-out visitor can read. They are drawn in three places, and nowhere on a deployment that
names neither:

- **`SiteFooter`**, under every page, after the page's boundary so a failed page still has it: what Google's sign-in
  verification looks for on the home page.
- **The sign-in page**, under the sign-in choices, in every mode: "Before you sign in: Privacy policy · Terms of
  service".
- **Profile's account panel**: "This site's policies: ...".

The words are the app's (`SITEW`), as a document's name is what a reader looks for. The `reference` flavor names
dynamicruntime.org's (kdn's `SitePolicies`, kept in `docs/dynamicruntime-org/`), which kdn declares only where the keys
name them, so another deployment neither serves nor links them.

Its **About page** is named the same way, in `HCFG.aboutDoc` (held to a declared document too), and sent as its id and
its document's title (`HFLD.about`, `HFLD.aboutTitle`), which is what its link says: "About Gedra" on the `reference`
flavor (`docs/dynamicruntime-org/about-gedra.md`: what Gedra is, where the name comes from, who makes it, and what it
is built on). Only the footer links it, first (`siteFooterLinks`); the sign-in page and Profile list the policies
alone. The reference intro links it as well.

## Joining a demo client (issue #1248)

On a deployment that offers it (`JOIN.offeredKey`, set by the `reference` flavor), a visitor signed in to `public` can
**join** a demo client -- `acme` or `designdemo` as an administrator, `confdemo` as a speaker, organizer or committee
member, `grantsdemo` as an applicant or reviewer (never an administrator, so its words stay the demo's, issue #1799),
`claimsdemo` as a policyholder, an adjuster, or a claims manager (issue #1897) -- getting a user of their own identity
in that **one shared** client. What a client may be joined as is its definition's `joinRoles` (kernel `ClientJoinRole`: a
persona, a suffix telling two roles' users apart, labels, and what the page says of it), held at load by
`ClientCheck.joinRoleFaults` (never on `public`, `hub`, a sandbox or a production client).

- **`JoinPage` (`/wa/join/<client>`, `JoinApi.kt`)** lists the client's roles (`GET /user/self/joinable`) under the
  disclosure (`joinDisclosure`): that the space is shared, that an administrator -- another visitor -- sees the users
  by their names (never their addresses) and can change or disable them, that no visitor can make the site mail
  another, and that it all goes when the site's data is cleared. A join is offered only once the acknowledgement is
  ticked, and `POST /user/self/join` refuses one without it. A join moves the session (`afterSessionChange`); a role
  already joined offers **Open as** instead (a switch).
- **A visitor is shown by a name, never an address** (issue #2039, #VPRIV). The page asks for the name the others see
  (`JOIN.shownName`), filled in from the person's own, and the join is refused when there is none at all. A visitor who
  later clears it is shown as `Visitor <userId>` (`AuthUserRow.publicName`), and a guest by its plain name (below).
- **A role may add to the name** (issue #2125, `ClientJoinRole.nameSuffix`, kernel `joinedName`). One person plays several
  roles, and an approval or a user picker shows the name alone, so `Pat` joins as `Pat (Committee)`. The one name field
  holds the person's own name, and each role not yet joined that adds to it says **The others will see you as Pat
  (Committee)**, as it is typed. A role that fills in forms adds nothing, since its user's name ends up in the forms'
  data (the claims demo's **Your name**), and neither does a demo's only role. A name is kept by a user that has one, and
  a member site's sign-in takes the earlier role's suffix off before it names the new user (`ClientJoin.ownNameOfPerson`).
- **A visitor sees no other person's address and mails nobody** (issue #2039, `VisitorPrivacy`). The shell config's
  `state.demoVisitor` says the caller is one. Another person's user reaches them with no `primaryId` (and no placeholder
  `username`, which holds it) and `addressHidden` set, which the Users page shows as `hiddenAddressText` and names by
  its id (`AdminUser.ref`) wherever a call takes a user. Searches never match a hidden address, nor sort by it, and a
  `user` reference by address names only the visitor's own identity's users. The assistant's conversation list names
  another's author without the address (`authorsOf`, issue #2046). Everything else that names a person leaves out
  the address, and a name that is one, in favor of a username they chose: ask `VisitorPrivacy.shownName` (or the more
  particular ones beside it), never the user's row. What a page says of a person with nothing left to show differs:
  - `User <id>`: the forms list's User column and its scope bar, the Files page, an API key's owner and maker, and who set
    a workflow's parameters.
  - "(name not shown)": a user field (`userNameText`). Its picker leaves the person out.
  - "a reviewer", or no name at all: an approval.
  - Nothing: who set a file ref or uploaded an image (`shownUpload`, since a file's record keeps the uploader's name as it
    was), a form's owner prefill, and a report's columns. The Users page says the name is absent as it does of anyone with none.

  A shared demo's stored report snapshots have no address at all (`VisitorPrivacy.reportAddress`), since visitors read them
  later. Invite, remind, and creating a user at another address are refused, and not offered. So is an API key
  that acts as another person (`VisitorPrivacy.requireMayKey`, `api-keys.md`), which would read their address as they do. A
  further user a visitor makes for themselves in the demo is a visitor's too (`ClientJoin.joinedDemoName` asks the
  person, not only the user), so switching to it is no way out. Profile's name help says a visitor with no name is shown
  as one (`profile.nameHelpVisitor`). A session with env auth is never veiled, even acting as a visitor: it is the
  deployment's own people, who may already become anyone (and the Users page's **Become** sends the address). So to see
  the veil on a local node, browse as an ordinary user (the **ENV** chip in the bar).
- **The "Shared demo" chip** in the bar, while the shell config's `state.sharedDemo` is true, is the standing note on
  every page that what you do there other visitors see; clicked, it says so (`sharedDemoNoteText`).
- **Where joining is not offered**, or for a caller outside `public`, both endpoints answer 404, and the page shows
  that refusal. The demo clients `designdemo`, `confdemo`, `grantsdemo`, and `claimsdemo` are provisioned at boot on a reference
  deployment (test instances only), so there is always one to join. The public home page (#1324) is where visitors meet
  it.
- **A joined user is stamped a visitor's** (issue #1668): `ClientJoin.join` records the role in the user's data
  (`AuthUserRow.joinedAs`), since persona and suffix cannot tell a visitor from the client's own administrator.
- **A joined user is the same person, by name and role** (issue #1689): a join sent no name gives a user with no name
  the name of the user the person joined from, with what the role adds to it, and the switch list carries the role's
  label (`UserChoice.roleLabel`, from the client's `joinRoles` by `joinedAs`), which the bar's bracket says in place of
  the persona: `Pat [Conference demo · Speaker]`, `[Conference demo · Committee member]`. A role the client no longer
  offers falls back to the persona.
- **A demo client's home page is its own** (issue #1692): each demo's configuration overlays the `home` file's `title`
  and `intro` (confdemo in its `base` bundle, `designDemoConfig`, acme's source overlay), saying what the demo is and
  where its joiner starts, in the words of the joiner's own menu (**My forms** for a speaker, **Forms** for an
  administrator or an editor). A client's overlay wins over the `reference` flavor's, whose title and intro say what
  the site is. A new demo client does the same. It points to **Waiting on you** only as a card that appears once
  something waits, since the card is not drawn while nothing does. So a word about the demos on offer goes in
  `publicHome.demosNote`, under **Try a demo**'s introduction (the sample's on Acme), never in the home page's own
  copy, which every client's home page draws. A component's or a flavor's word on Home itself, beside the demos, goes in
  by overlaying the page's document, `page.home` (issue #1795).
- **Whether a visitor may change the demo client's configuration** is the deployment's (`JOIN.visitorsEditConfigKey`,
  off by default, on in the `reference` flavor; `ClientJoin.configEditRefusal`). Off, every configuration write --
  bundles, copy and menu, file refs, workflows' parameters, Design View -- refuses a visitor of a demo client (403),
  and the overview row's `configLocked` says why, so the Clients page, the bundle editor, and Design View show it
  read-only. A client the visitor made for themselves is theirs, untouched by it. Web assets are not configuration,
  and are not covered.

## Guest accounts (issue #1995)
<!-- Theme: #GUEST -->

Where the deployment offers guests (`KDR_GUEST_SIGN_IN`, issue #1993; the auth config's `guestSignIn` feature, the
cfact `kdr:guestSignInOffered`), a visitor may sign in with a **guest ID** and no email. The ID is the whole credential:
anyone who types it gets the account, and that is said wherever the ID is chosen.

- **The guest page** (`/wa/guest`, `HMENU.pageGuest`, `GuestSignIn.kt`) is its own page rather than a fourth mode of
  `AuthFlow`, since it shares only the auth config and copy (the `auth` file's `guest` namespace). **It opens with an ID
  filled in** (issue #2154, `openingGuestId`), so **Continue**, which `POST`s `/auth/guest/signIn`, is the only step. It
  has two notes: what a guest gives and can't do (`guest.limits`), and to save the ID, the only way back, which lets in
  anyone who enters it (`guest.keep`). The ID is checked in the browser by the kernel's `guestIdOf`, the server's rule
  (`guestIdProblem`), and the hint under the field gives that rule while an ID is too short to continue with
  (`guestIdHint`). Coming back is the same page and the same ID. Where guests are not offered, or for a caller already
  signed in, the page says so instead.
- **New or returning, and an ID picked** (issue #2041). The sign-in's answer says whether it made the guest
  (`AFLD.guestMade`, the `GuestSignInInfo` type), and the page leaves one line for Home (`GuestWelcome`, taken once):
  "New guest account made", or "Welcome back" with the warning that an ID not used before is somebody else's account
  (`guestWelcomeText`). **Pick another** (`guest.pick`) fills in another readable ID hard to guess (`pickGuestId`:
  `calm-otter-4821`), and a Copy button shows while the field holds an ID.
- **Log out reminds a guest of the ID** (issue #2041): the bar's and Profile's ask first (`guestLogoutText`, through the
  browser's confirm; the `home` file's `guest.logout`, Profile's `profile.logoutGuest`). **The chip says when the
  account ends** in its last `GUESTK.endingDays` days, counted by the calendar in the client's zone, so "today" and
  "tomorrow" agree with the date its popover gives ("Guest · ends in 3 days", `guestEndingDays`, `guestChipLabel`, the
  `home` file's `guest` namespace, `.guest-chip.ending`). Profile's Remove note and name help have a guest's words
  (`placeholder.helpOnlyGuest`, `profile.nameHelpGuest`), and so does its Your users explanation (`guestUsers`, issue
  #2102), which speaks of the guest ID where a person's speaks of an address and a password.
- **The guest lines are copy** (issue #2041): the welcome lines, Dismiss, and the Copy button's label are the `auth`
  file's `guest.made`, `back`, `dismiss`, and `copyLabel`, each filled with `${guestId}` (`guestWords`, which keeps the
  app's own words when a template fails).
- **The ways to it**: **Continue as a guest** among the links under the login and register pages (`guest.link`), the
  home page's guest card (below), and, since a guest has no email to log in with (issue #2041), **Continue as a guest**
  under Account in the menu beside Log in (`HMENU.guestSignIn`, on `kdr:guestSignInOffered`) and the login page's line
  above the email field for a returning guest, "Have a guest ID? Sign in with it" (`guest.returning`,
  `guest.returningLink`). That link opens `/wa/guest?returning=1` (`HP.returning`), which fills no ID in, since Continue
  would then make a second account, and leaves out **Pick another** and the word about saving it (issue #2154). The two
  are separate pages to `App.kt`'s page key, so the menu's **Continue as a guest** goes from one to the other.
- **The Guest chip** in the bar, while the shell config carries `state.guestId` (`HomeConfig.guest`, `GuestFacts`), says
  the account is temporary; clicked, it says when it ends, as an absolute moment in the client's zone
  (`state.guestExpiresAt`, `formatTimestamp`), and what a guest can't do (`guestNoteText`): invite
  people, have API keys, or attach files to forms. The images of their own client, its icon and brand mark and those its
  copy shows, a guest may upload (issue #2153). **It never says the
  account is deleted**: nothing deletes a guest (#1994 was closed; the reference deploy is reset every month). On its
  date the account's sign-in stops working.
- **The name other people see** (issue #2146) is a plain one made for the guest, `Guest 4821` (`GuestAccounts.newName`): a
  random number, which says nothing else about the account and is no other guest's. It is stored on each of the guest's
  users (`AD.guestName`), and the guest starts with it as its name, so it is what the Join page's name field holds and
  what a joined user is named from, with the role's ending (`Guest 4821 (Committee)`). A guest who clears the name on
  Profile is shown by it again, in a demo too. **Only the guest's own pages show the guest ID**: the guest page, the
  welcome line, the chip's popover, the log-out question, and Profile.
- **Profile** shows a guest by its guest ID and when the account ends, never its placeholder address
  (`guest-<id>@guest.invalid`), in the account facts and the structure line alike (`profileAccountFacts`,
  `profileStructure`, headed "Guest ID calm-otter-4821"), with a heads-up that the ID is how to come back. It offers no password, since the address takes
  no mail (`canSetPassword` is false for a guest), and its API keys panel gives the reason in place of the control.
- **What a guest is refused** is the server's (`GuestRules`): its pages only keep from offering what would be refused --
  an API key (`api-keys.md`) and an upload (a form's file field, `forms-listing.md`). The API keys page's menu entry is
  not offered to a guest administering a client it made (`~kdr:guest`), and its **Getting started** list (below) has no
  step asking it to invite someone.

## Creating your own client from the home page (issue #1228)

For a caller **signed in** to `public` (a visitor who has not signed in acts in `public` too, and sees nothing of
it), Home draws `CreateOwnClientCard` (`CreateOwnClient.kt`) under its copy: a name, an optional note, and a time
zone (`TimeZonePicker`, starting on the browser's), with what creating one means (an id made from the name, the free
plan, the person its administrator). It posts `POST /user/self/createClient`, and a create that moved the session
moves the page with it (`afterSessionChange`): to the configuration assistant when the new client's menu offers it -- read
as its administrator, after the move (`landingAfterCreate`, issue #1569) -- so the person goes on to design its New form
and a workflow, and to the client's home otherwise. One that made the client but did not move -- the person's user there
could not be made (`userFailure`), or this node does not carry it -- says so (`createOwnClientFailureText`) and
re-reads the config. A person creates one, so the card asks the shell config which they made (`state.selfServeClient`,
read off the identity, for `public` callers only) rather than trying the create: once made, the card opens it
(`AuthApi.switchClient`), and a client this node no longer carries is said to be gone
(`state.selfServeClientAbsent`). It comes before the demos on the public home page, below.

**Its administrators have the site mail only themselves**, where the deployment says so (issue #2044,
`SSML.ownAddressOnlyKey`, which the `reference` flavor sets; `SelfServeMail`): anyone may make such a client, so in it --
or its sandbox -- its administrator may still make users at any address, for a team, but a user at somebody else's is
made unclaimed and **nothing is sent** to it; that person gets in by claiming it (the claim page, which mails them a
code only when they ask). Invitations and sign-in reminders go only to the administrator's own mailbox: their address or
a `+` form of it (kernel `isSameMailbox`), which is what the walk-through's invitation uses. The shell config says so
(`state.ownAddressOnly`), and the Users page offers an invitation or a reminder only to such an address
(`mayMailAddress`), saying under a new user's address how its person gets in otherwise (`ownMailboxOnlyHint`). An
administrator of every client, and a session with env auth, are untouched.

**Starting from a template.** Where the deployment declares code-defined clients marked for public use
(`publicTemplate`) and enabled in its environment (`ClientService.publicTemplates`: not retired, extending none), the
shell config lists them to a person who has made no client (`state.selfServeTemplates`, each its id and name -- never
the definition's description, an internal note), and the card offers **Start from**: a blank client, or a template.
Nothing else is ever offered or accepted: the mark is the deployment's statement that anyone may build on it (issue
#1567). A platform operator may build a client on any code-defined client; a customer's administrator only on a
marked one. A choice a re-read of the config no longer lists falls back to a blank client (`effectiveStartFrom`). A
template's client extends it (`extendsFromClientId`): it inherits the template's traits, workflows, and copy, and
starts with no starter workflows, since a template is a whole starting point (the starters' checkbox is hidden). Its
New form is the template's until it writes its own creation workflow, which replaces the inherited one whole. The backend holds the choice to the same list and refuses anything
else before the person's one client is claimed. The sample component ships one, `starterkit`, enabled in `unit` and
`local` only, so a deployment running as `dev` does not show it to the public.

**Setting up the new client's home page as it is made** (issue #1336). Under those fields an optional group, folded
until it is opened (issue #2154), "Your client's home page", takes a wordmark, a title, and an introduction (the
`home.md` keys `brand`, `title`, and `intro`, sent as `CLD.homeBrand` and its neighbors, blanks left out), and a
favicon and a brand mark. An image that can't be sent holds **Create** back, and the reason is said beside the button as
well as under the image, since the group may be folded again (`imagesHoldCreateText`). The copy
rides the create: the backend writes it as the client's `copy` config beside `main`, in the same trial-judged write,
and **publishes both**, so it is live at once although a self-serve client has a sandbox and every later copy edit is
a draft. It lands where the Clients page's copy editor would put it, so editing it there later behaves as for any
client. The images cannot ride the create -- a web asset is a file, uploaded to a client that must already exist --
so once the create has moved the session, the card uploads each through the ordinary
`POST /clientAdmin/client/web/upload` as the new client's administrator. Every image is checked first against its slot
(`imageProblem`, by the kernel's `WebAssetKinds.slotDefs` and kinds, which the backend's checks read too), and Create
waits while one is wrong, so a file the server would refuse never leaves a client half set up. An upload refused
anyway leaves the card in place with a note naming which (`imageUploadsNote`) and **Continue to your client**: the
client exists, and the image is added from My client. The client's own note is labeled "Internal note" here, to keep
it apart from the home page's introduction, which the client's people do see. (A note beneath the introduction was a
field here too, until the home page's document replaced that slot, issue #1795.)

**Home's copy resolves links as a document's do** (issue #1510). Every part of the page is drawn with the shell's
`copyLinkResolver`, which the renderer passes to each (`PageData.copyLinks`), so `[start here](/docs/start-here.md)`
opens the in-app document rather than asking the server for `/docs/...`, which is a 404. Both the shared intro and the
`reference` flavor's point to "Start here" that way.

## Home is a page document (issue #1794)

Home draws nothing of its own between the app bar and the footer: it is the page `home`, a document kept as copy (the
`home` file's `page.home`, `HFRAG.pageNs`/`HFRAG.pageHome`), drawn by the generic renderer (`PageView.kt`), which
knows nothing of Home. The model, its fences, and its checks are the kernel's (`page/`, issue #1792), and the page
widgets reference (`docs/reference/page-widgets.md`) lists every kind and shows Home's document as its worked example,
read from `home.md` as the reference is generated (`pageWidgetsReference`).

- **The order of the page is the order of its document.** As shipped: `testAccess`, `hero`, the title (`pageTitle`,
  whose copy is `home.title`), `jumpLinks`, the cards above the introduction (`cardsBlock` with `ids: ["checklist"]`),
  the intro (two fences with copy alone, of which one is drawn, below), the rest of the cards
  (`except: ["checklist"]`), the walk-through's note, creating your own client (`createOwnClient`), the demos
  (`joinableDemos`), and the inline document links (`docLinks`). A
  client or a flavor rewords the title and the intro by their own keys, as before, and rearranges the page by
  overlaying `page.home`. That is also where a component or a flavor puts a word of its own: the home page once had a
  slot for one under the intro (`home.note`, issue #1221), which the document replaced (issue #1795).
- **Each widget decides from its own data whether it draws** (`AppWidget.shows`), so who sees what needs no
  conditions: the demos only for a public member where joining is offered, the create card only for a public member,
  the test card only with test access, a cards block only with a card to draw. The document's own conditions are for
  fences with copy alone: `kdr:anonymous` for the assistant's line above the intro and for which introduction is
  drawn, and `kdr:publicMember` for the walk-through's note. The shell config sends both (`state.cfacts`, issue #1793).
- **The introduction differs once signed in** (issue #2154): a visitor who has not signed in reads
  `publicHome.visitorIntro`, and everyone else `home.intro`, which a client rewords as before. As shipped the first pulls
  the second, so they are the same words. The `reference` flavor introduces Gedra in the first and says one line, with the
  link to Start here, in the second, which is also what a visitor's own new client shows until its administrator rewords
  it.
- **What is drawn is planned first** (`PagePlan.kt`, pure and covered by `PagePlanTest`). The document is read once per
  copy (`parsePage`, memoized in `PageView`): Markdown between fences, and a fence's copy, get the frontend template
  pass, so a part pulls a key with `${@t("ns.key")}` (`publicHome.demos` pulls the demos' title, intro, and note, so
  their overlays keep working). Copy the pass cannot fill in, such as a literal `${` written before pages were drawn this
  way, is drawn as written, said once in the console. Then, on each render, `selectParts` leaves out a fence whose kind
  the app does not draw, whose condition fails (one that does not parse fails), or whose widget has nothing to show,
  never failing the page; the checks at boot and at a client's write are where it is reported. Last, a widget that reads
  the rest of the page settles on the planned page (`AppWidget.showsOnPage`, through a `PageScene`): the jump row drops
  out with no link to hold, and a card is drawn by the first cards block that names it (`pageCardsByFence`), so a block
  left with none drops out too. The renderer names no kind.
- **Each drawn fence is its own element**, `page.<id>`, which a jump link names, classed `page-part page-part-<id>`
  and `page-widget-<kind>`: the walk-through note's and the demos' spacing is `.page-part-walkThrough` and
  `.page-widget-joinableDemos`.
- **A page's top-level heading is a `pageTitle` fence**, since a line beginning with `#` and a space ends a value in a
  fragment file. A kind that draws its copy itself (`PageWidgetKind.drawsCopy`: the title, the jump row) is passed it
  rather than having it drawn above.
- **Only the home cards reach the page.** `cardsBlock` draws the block the shell config resolves (`HCARD.block`); a
  page naming another draws nothing there until the second page (#1796) needs one resolved.

### A component's list: the `feed` widget (issue #2093)

A `feed` fence draws a list a component supplies, which is how one puts a list on a page with no frontend code. The
component registers a `PageFeedSource` (`SchemaCollector.addFeedSource`), named under its owner root; the fence names it
(`source`), and one endpoint, `/gedra/pageFeed`, answers every feed. The sample's is acme's planned visits, on
`/wa/page/siteVisits` (`plannedVisitsFeed`).

- **The source decides what its caller sees.** Any signed-in caller may ask for any feed by name, whether or not a page
  of theirs names it, so a feed that is one client's answers everybody else with an empty list. Nobody signed out is
  drawn one.
- **Entries have one shape** (`FeedEntry`), drawn alike for every feed (`PageFeed.kt`): a picture, a title, labels, a
  line, further links, and a date, under the headings they are grouped by (`feedGroups`). A `date` that is a day is shown
  as it is, and a moment as a table shows one (`RelativeTime`).
- **An entry may lead to more than one place** (issue #2115): beside its title's link, up to `FEED.maxLinks` (three)
  further links (`FeedLink`, a label and a link), drawn small under its line in the order given (`feedFurtherLinks`), so
  an entry whose title leads to where a thing is may also lead to the form behind it. Each is held to the title's rule;
  one with no label, a link the title could not have, or one too many make the entry unsound. A link leaving the
  application opens in a new tab, as the title's does (`feedLinkLeavesApp`). The sample's Hill Depot leads to the
  forms and, further, to a new one. A link to the page the feed is drawn on takes its reader nowhere: the app follows
  its own links in place.
- **Addresses are `https`, or here**: a link a page under `/wa/` or `/cp/` (`isFeedLink`), a picture any path on the
  host (`isFeedUrl`), since a feed often passes on what another service says. The server leaves out an entry that is not
  sound and logs it, rather than failing the list. An optional field given blank is one not given.
- **An empty feed draws nothing**, its copy and its space included, unless the fence gives `emptyText`: the kind draws
  its own copy, so a heading never stands over nothing. A fence with a `jumpLabel` must give one, since its entries are
  read after the jump row is planned. A feed that cannot be read says so in its own place.
- **A read is shown only to the user it was made for** (`FeedRead.madeFor`), since Home stays open through a switch.

### Pages of a client's own (issue #1796)

Home is one page document among any number: every key of the `home` file's `page` namespace is a page, drawn at
`/wa/page/<key>` (`HMENU.pagePage`, `HP.pageId`, `pageDocumentRoute`) by `PageScreen`, which is what Home is too
(`Home` draws `PageScreen` with the id `home`). A key with no document says there is no such page, with the way home.

- **A client or a flavor adds a page by overlaying a new key there**, the one key an overlay may add to a file. One
  rule says so, `overlayMayAddKeys`, read by the orphan report (`orphanedOverlayKeys`) and by the copy editor's set
  (`ClientCopyEdit`), so the editor edits a client's page as any key; everywhere else a key the file does not have is
  still refused. The page's fences are the client's copy's, checked as Home's are.
- **A menu item opens a page with `openPage`** (`HACT.openPage`, its one argument the key), which navigates in the app;
  `FrontendActions` takes only a name, so an item cannot make it a path. The UiBlock check (`uiBlockFaults`) refuses an
  `openPage` naming what is not a name, or a page its client's `home` file does not have (`pageDocumentIds`, from the
  candidate copy in a trial), so removing a page a menu item opens is refused too. Copy links one at `/wa/page/<key>`.
  `/wa/page/home` and an empty id are Home (`isPageDocumentId`), and `openPage` of `home` goes to Home's own address.
- **A fence may carry a `$comment`** (`PGW.comment`), a fence key every kind takes and the renderer never draws: a note
  on when its widget draws anything, which the widget decides from its own data. Home's shipped fences each say so,
  and the note travels with the copy into a client's copy editor and any overlay restating the page.
- **A page reads live card data only for the cards its document can draw** (`pageDrawableCards`), and only Home draws
  the document-link bars (`PageScreenProps.docBars`): any other page draws only its document.
- **A client's page adds no copy key but its document**, so its words are its Markdown, and its title a `pageTitle`
  fence's literal `text` (`pageTitleOf`: the fence's copy where it has one, else its text).
- **The sample's acme has one**, `siteVisits` (`SF.siteVisitsPage`): a title, a few paragraphs, the sample's
  site-visit diagram, and a cards block drawing the Your client card, which only an administrator is sent. Its menu
  opens it, just after Workflows, and its home page's intro links it.

## Home cards (issue #1636)

Where the page document places them (two `cardsBlock` fences, above), Home draws the **home cards** the
shell config sends this caller (`state.cards`, `HomeCards.kt`): a panel each, with its title, its Markdown text (links
resolved as the intro's are), a row of links, and a primary button. The backend decides which cards a caller gets,
from cfacts, as it decides the menu: the cards are a registered UiBlock (`homeCardsBlock`), so a component adds its own
with an overlay and a client hides or rewords one in its configuration. The page draws the list it is handed and adds
none of its own.

- **Register** (`HCARD.register`, issue #1652), for a visitor who has not signed in, wherever every address may sign in
  (`kdr:signInOpenToEveryone`): anywhere but a public test deployment that refuses the public. Its button goes to
  Register and its link to Log in. Its body is copy, the `home` file's `registerCard.text`, named by the card's
  `textCopy` (`homeCardBody`), so a deployment rewords it as it does the intro: the `reference` flavor's says what
  registering there is for and what the address is used for, which its intro said to everyone until then. The menu's
  Register and Log in are offered more widely (`kdr:signInOpenToSome`), since an administrator on the admin domain
  still signs in, and registers first, on a public test deployment whose login carries env auth. Both facts are
  `PublicTestDeployment`'s, asked of the rule the sign-in flows refuse by, and tested against it.
- **Continue as a guest** (`HCARD.guest`, issue #1995), beside Register, for a visitor who has not signed in where the
  deployment offers guests (`kdr:guestSignInOffered`), which a public test deployment may do while it refuses everyone
  else sign-in, so it stands on its own fact rather than Register's. Its button goes to the guest page, and its body is
  copy, the `home` file's `guestCard.text`. It is not the page's call to action (`actionFirst`), which stays Register's:
  one primary button under Home's title, so the row names it with a link.
- **Register is the page's call to action** (`HCARD.actionFirst`, issue #1698), since on a phone its button sat
  several screens down, under the intro and its own three paragraphs. Such a card draws its button and links first, in
  one row (`home-card-lead`), then its words; and the row under the title draws, in place of a link to it, a primary
  button that does what the card's button does (`homeCardJumpButtons`, `HomeCard.leadsJumpRow`): Register opens the
  Register page. Not a scroll to the card: on a window that shows the whole page, a scroll moves nothing, and a button
  that does nothing reads as broken. `homeCardJumpLinks` adds no link to such a card, and the copy should not write one,
  since the row draws the copy as written. A card with the flag but no page keeps its link; one without the flag draws
  as before.
- **A member site's card** (`grantsSite`, issue #2007), for a visitor who has not signed in, points to the grants
  demo's member site, at `/cp/`, or at `/cp/grants/` where another site is first (`GrantsSite.address`, issue #2144). kdn
  contributes it only on a node where `KDR_SITES` makes that site live (the
  `reference` flavor does), so it needs no cfact of its own. A copy link to `/cp/...` is put under the live content root
  (`docContentRoot` in `HomeApi.docLinkResolver`, `contentRootPrefix()`), like `/wa/...` under the app's, rather than
  read as a repository path and sent to GitHub.
- **The same site, featured to a visitor signed in to `public`** (`grantsSiteFeature`, issue #2110), since the card above
  goes away on signing in, for a guest too, and the demo's own card is fourth of five. It has a picture
  (`kdr:riverbend`, the site's own scene), sits above the walk-through's note, and leads to the demo's **Join page**,
  not to `/cp/`: the site shows a person in another client only its placeholder, so joining is their way in, and the
  demo's home page links on to the site (`grantsSiteOwn`). It is contributed where the site is live *and* joining is
  offered (`GrantsSite.isReachedByJoining`), as is the sentence about the website the demo's description gains, on its
  card under Try a demo. One demo is featured, not several, and there is no "What's new" list: nearly everyone here is
  new to all of it, and a list goes stale.
- **The Register page says what the address is for, where it is typed** (issue #1698): the auth file's `register.intro`,
  empty in core, drawn above the form as the Log in page draws `login.intro`.
- **The deployment's promise about an address** (issue #2040): the auth file's `privacy.promise` (`AUTHP`), empty in
  core, drawn under the form on the Log in, Register, and claim pages alike (`.privacy-promise`), since each takes an
  address. The `reference` flavor's says only what its privacy policy does: the address signs you in and is never sold,
  shared for anyone else's use, or used for marketing, and other visitors never see it (issue #2039). The Register
  card's second paragraph is the same words, since a card reads only the `home` file;
  `SitePoliciesTest` holds the two together. Every mail closes with the deployment's `common.privacyNote`, after the
  footer and the deployment's line, empty in core. The guest page says that it asks for no email and no name
  (`guest.limits`), shipped, since it is true wherever guests are offered, and the guest card leads with it.
- **That it is a demonstration, so to enter nothing real** (issue #2040): the `reference` flavor's `login.intro` and
  `register.intro`, the same words (empty in core), which only its privacy policy said before. The guest page leaves it to
  the band, and `guest.notice` is there for a deployment's own word (issue #2154). A sign-in page's intro and the guest
  notice are drawn as heads-ups (`.heads-up.auth-intro`, issue #1904): a word to take in before typing, never a new color or
  font.
- **The sign-in, Register, and claim fields are typed on phones and filled by password managers** (issues #1785, #1790,
  #1805).
  The address field takes `textField(..., email = true)`: the email keyboard (`inputmode="email"`), no leading capital,
  no autocorrect or spelling marks, with `autocomplete="username"` kept; `inputmode` rather than `type="email"`, which
  validates and would refuse the username sign-in also takes. A code is six digits, and its field shows a phone's
  number pad (`AC.inputModeNumeric`) and keeps `autocomplete="one-time-code"`, so a phone offers a code it finds in a
  mail; the mail puts the code on a line of its own, where a phone looks for it, and never in the subject, which a
  locked phone shows. An iPhone (Apple's Mail app with Safari) was seen offering the six-digit code on
  dynamicruntime.org in November 2026, so the code stays digits; Android (Gmail) has not been tried. The server ignores
  a space or a hyphen typed in it. **Chrome fills the remembered username into
  the code field** when it fills a password beside it (Register, sign-in's "Email me a code and set a password",
  Profile's password change), whatever the code field says, and on other sites too. A hidden username field, a
  read-only address with named fields, and a nonstandard `autocomplete` value were each tried and failed (issue
  #1790); the note at the code field in `AuthFlow.kt` lists them, so they are not tried again. The fix that would work
  is in `deferred-work.md`.
- **Waiting on you** (`HCARD.waiting`, issue #1637), first among a signed-in caller's, for anyone signed in to a client
  with a workflow whose step can wait (`kdr:clientHasWaitingWorkflows`: a normal or core details workflow), since its
  read is a pass over the forms the caller may see: the forms with a step that is the caller's to take, each linked to
  that step (`workflowPageRoute`, in edit mode; for a highlighted Start, issue #1662, engaging the form on arrival) with
  what it asks beside it, and "See all N" to the forms listing
  narrowed to them (`forms-listing.md`'s "Waiting on you"). Home reads it (`useWaitingOnYou`, the listing with `needsMe`
  and a limit of five) -- confined to the caller's own client for one who sees across clients, never the whole
  deployment -- and draws the card, and its link under the title, only once something waits (`visibleHomeCards`).
- **Unpublished drafts** (`HCARD.drafts`, issue #1638), next, for an administrator of a client with a sandbox
  (`kdr:clientHasSandbox`), where an edit is a draft until published: how many configurations have unpublished
  changes, worded as the Clients page's banner is (`draftsCountText`), the first three by name, and **Review and
  publish** to the client's publishing panel -- the sandbox's own page from inside the sandbox (`draftsPublishRoute`),
  as the assistant's drafts link. Home reads `/clientAdmin/config/drafts` (`useUnpublishedDrafts`), which answers for
  the sandbox's parent from inside it and skips the bundle listing's per-row checks, and draws the card only once a
  draft is known (`visibleHomeCards`).
- **Getting started** (`HCARD.checklist`, issue #1639), next, for the administrator of a self-serve client, never
  inside its sandbox (`kdr:inSandbox`), which has users and forms of its own: the steps that make the client useful,
  each checked off from its state by `/clientAdmin/client/checklist` (`ClientChecklist`) -- its New form different, as
  it runs, from the starter (so one changed back is not done; for a client whose base has a New form, one of its own at
  all), a workflow of its own, someone besides its
  founder (left out for a guest, who may not invite anyone), and a first form. The workflows are read as its editors
  change them, drafts included. The webapp leads with
  **Switch on the configuration assistant** where the menu offers the assistant and the person may switch it on
  (`checklistSteps`, from the status Home already reads; core never asks the module), and links each step that is left
  to where it is done: the client page's Forms and data panel (its sandbox's, for a client with one, which the link
  opens first: `CHKL.sandbox`, `ChecklistStep.opensSandbox`, issue #1824), Users, or New form. The steps wait for the assistant's
  status where the menu offers it, so the list never grows a step after it is drawn. The card draws while a step is
  left; once every one is done, or **Hide here** is pressed, it is put away on Home in this browser
  (`checklistHiddenKey`, per client, read once per client) and Home stops reading it. Hiding it is Home's alone (issue
  #1757): the link says the list stays on the client's page (`CHKV.hideNote`), whose Getting started panel shows while
  a step is left and offers **Show on Home again** (`showChecklistOnHome`), which brings the card back. It is drawn above the home page's
  introduction (issue #1723), since a new client lands here after it is made, and until its
  administrator writes their own words the introduction is the site's, which on a phone put the list below the first
  screen. The page document places it there (issue #1794): a `cardsBlock` fence naming it by its id, above the intro,
  where a card flag (`aboveIntro`) once did. The client page opens on the same steps for the same person (issue #1700, the Clients
page's file).
- **Core's other cards** are shortcuts: **Forms** (`HCARD.edit`, issue #2117) for whoever reads every form of a client, an
  administrator or an editor, the callers the menu's **Forms** is offered to, ahead of the administration cards since it
  is the page they open most (its one link is **Forms**: an administrator's **Users** link is on their own card, and an
  editor has the menu's); **Your client** for an administrator of one client (My client, Users,
  Reports), **Clients and customers** for every client's administrator, and **Operating this deployment** for a
  deployment operator. A member has no forms card: their listing is **My forms**, in the menu and the bar.
- **The Forms card says how many forms there are** (`HCARD.kindClientForms`, issue #2131) in the words of its link,
  "Forms (24)" (`formsCountLinks`, `FormsCount.kt`), as the listing's own toggle says what waits. It is the forms listing's
  `numAvailable`, asked with a limit of one, so it counts what the caller may see. One who sees across clients is
  counted in **their own client alone** (`confinedClientOf`, which "Waiting on you" shares), since the listing with no
  client named reads every client's forms from the database. Since the card's **Forms** opens every client's for them,
  the count is a link of its own beside it, "3 forms in Acme", to that client's, in its words for a form.
  The card is drawn whatever the read finds, and only its count is left out: at none, before the read answers, and when
  it fails. Nothing is read when an overlay left the card no link to the listing (`wantsFormsCount`), and the read is keyed
  on the user, so after a switch the earlier user's count is never shown as the new one's.
- **The assistant module's cards** (`ASST.homeCard`, `ASST.createHomeCard`): the configuration assistant, for whoever its
  menu entry is offered to, and "Design your own forms" for a person signed in to `public` where the deployment offers
  the assistant to self-serve clients, until they have made their client (`kdr:madeOwnClient`, issue #1743), when the
  page's **Your own client** section opens it instead. The create card asks whether that card was sent (`ownClientAssistantOffered`)
  and then says the new client's home page starts them on the assistant, an AI that can build their first workflow. A
  new client lands on its home page either way (issue #1723), whose **Getting started** list leads with switching the
  assistant on where it is offered.
- **A card with a `kind`** reads what it needs when it is drawn, never in the polled shell config. The assistant's
  (`ASST.cardKind`) uses the assistant's status, read by Home, and while the person may switch it on its button reads the card's
  `offerLabel` ("Switch on the assistant", `assistantCardActionLabel`) -- in the card, so an overlay rewords it with
  the rest; until the read answers, or if it fails, the card's own words stand. A kind the page does not know draws
  the card's words alone. **A new kind is added in `HomeLiveReads` alone** (`HomeCards.kt`): its read in
  `useHomeLiveReads`, whether it has something to say (`shows`, which `visibleHomeCards` applies), its button's words,
  its links, and its body. Each read goes through `useCardRead`, where only the latest read lands, so a slow answer from
  before a refresh never replaces a newer one, and an answer is shown only for the `key` it was read for. It re-reads
  when Home's config is read again (`decidedAt`, the generation that config was read at), not on the bump itself: a switch of user bumps while Home still holds the old user's cards, and a
  read made then, as the new user, from the old one's cards is refused (an administrator's drafts, read as the editor
  switched to). The public home's demos (`GET /user/self/joinable`, refused outside `public`) key on the same.
- **A card's body may be copy** (`HCARD.textCopy`, issue #1652): `namespace.key` of the shell's `home` file, drawn in
  place of its literal `text`. A blank value draws no body, as blank copy removes anything else. It is how a card's words
  are reworded by a deployment flavor, which can reword copy but cannot overlay a block.
- **A card goes somewhere and never calls**: an action or a link that is not a route is dropped as it is read, and so
  is a link with no words, rather than show a page's internal id (`homeCardsFrom`). Each card's element id is
  `home.card.<id>` (`homeCardElementId`), so an address can name it.
- **A card may be named in the row of links under the title** (`HCARD.jumpLabel`), beside the copy's own jump links
  ("Start here", on the `reference` flavor): Home adds a link to each such card the copy does not link to already
  (`homeCardJumpLinks`), written in the copy's own style -- list items after a list, `·` after a row on one line
  (`jumpRowLinks`) -- for the cards drawn on the page. Core's cards all are, so an administrator,
  an editor, or an operator sees at the top what the page offers further down, as the public home page's sections are
  named there. The assistant's card is one too, since it may sit below a long introduction; its link reads the card's `offerLabel` while the person may switch it on, as its button
  does. Home reads the assistant's status once (`useAssistantCardView`) for both. A client's copy that blanks
  `home.jumpLinks` still leaves the cards' links; an overlay removes a card's by clearing its `jumpLabel`.
- **The shell config resolves the menu and the cards together** (`UiBlockService.resolveAll`), so the caller's cfacts
  are assembled once per read of the polled config, not once per block.
- The cards sit side by side where the page is wide enough (`.home-cards`).

## The public home page (issue #1324)

For a caller **signed in** to `public` (`isPublicHome`, the `kdr:publicMember` fact), Home's document draws what
a person can do next on a teaching site, under its cards, each part worded by `home.md`'s `@publicHome` keys (the `reference`
flavor rewords `demosIntro` for its teaching site):

1. **The walk-through's note** (`publicHome.walkThrough`, issue #1429), a fence with copy alone under the condition
   `kdr:publicMember`. Empty as shipped, so nothing shows; the `reference` flavor links its walk-through.
2. **Your own client** (`createOwnClient`): `CreateOwnClientCard`, before the demos (issue #2154), since it is where the
   assistant is, and once the client is made the card is the way back to it.
3. **Try a demo** (`joinableDemos`, `JoinableDemos` in `PublicHome.kt`), only where the shell config says joining is
   offered (`state.joinOffered`) -- absent rather than empty elsewhere, and the page never asks: under its fence's copy
   (`publicHome.demos`, pulling `demosTitle`, `demosIntro`, and `demosNote`), a card per client `GET /user/self/joinable`
   lists, its roles, an **Open as** switch for each role joined (`joinedRoles`), and **Join…** to the Join page while a
   role remains (`hasRoleToJoin`; one an administrator disabled is neither).

There is no list of the person's other users (issue #1672): the account menu switches between them, and a demo's card
opens each role joined. It was once a section of its own, drawn once a person had a second user, and was
removed because it offered only switches the page and the menu already had.

### Jump links under the title (issues #1576, #1794)

The demos and the create card sit below the hero, title, intro, and cards, so the `jumpLinks` widget draws a row of
links to what the page draws further down, directly under the title (`nav.home-jump-links`, `pageJumpRow`):

- **A button for each card that is the page's call to action** (`homeCardJumpButtons`): Register opens the Register
  page (issue #1698).
- **Its fence's copy, `home.jumpLinks`**, Markdown links that lead the row, drawn as written (`jumpRowLinks`): empty as
  shipped; the `reference` flavor's is **Start here** (`/docs/start-here.md`), so its visitors who have not signed in
  see the Register button and "Start here".
- **A link to each drawn fence with a `jumpLabel`** ("Try a demo", "Your own client", literal in the document), and to
  each drawn card that asks for one (`homeCardJumpLinks`), added in the copy's style (`jumpRowLinks`).

Only what is drawn for this caller is linked, so the copy never needs filtering: a link it writes, it names on purpose,
and it is drawn whoever is looking (issue #1795). The row with no link is left out. The copy was once filtered against
the sections drawn (`jumpLinksFor`, issue #1576), which the page's own links replaced.

The anchors need no routing: a Markdown anchor is the browser's to follow (#1125), `scroll-padding-top` stops it below
the app bar, and Back returns from it. An address that names a part on arrival (a reload after a jump) is scrolled
to by Home once it has drawn the page, since the browser looks for the element before Home has fetched what it draws.
Content that arrives later above the part (the demo cards) is left to the browser's scroll anchoring, which keeps
the part in place in Chrome and Firefox; Safari has none.

A component's props set inside its builder must be qualified when the calling component has state of the same name:
`PageView { this.data = ... }`. A bare `config = current` resolves to Home's own state, sets it during render,
and loops (React #301); a bare `document` is the browser's.
