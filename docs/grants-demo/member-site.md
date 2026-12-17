[← The mails](mails.md) · [Contents](README.md#the-pages)

# The member site

The pages before this one reword the application the fund's people use. An applicant, though, needs far less of it than
a reviewer or the fund's administrator does. They start an application and follow it, they are the people least
practiced at using the application, and they usually reach the fund from its own website. So the demo also gives its
applicants a site of their own: a few plain pages in the fund's words, with a link or two where the application has
menus.

A site like this is a [member site](https://github.com/sampwhite/KotlinDynamicRuntime/blob/main/docs/member-sites.md):
its pages are a business's own, and they use
[`embed.js`](https://github.com/sampwhite/KotlinDynamicRuntime/blob/main/docs/embed-guide.md) to sign their visitors in
and to make their forms. A visitor who signs up on one of its pages joins the demo as an applicant, as one who joins
from the application's home page does.

## The pages

The site has seven pages, each plain HTML with no build step:

| Page | What it does |
| --- | --- |
| `index.html` | Welcomes the visitor, says what the fund is for, and links to the other pages. |
| `sign-in.html` | Signs the visitor up, or signs them in, with a code mailed to their address. |
| `apply.html` | Starts an application: its own form, in its own markup, which `embed.js` checks and sends to the demo's `apply` workflow. |
| `forms.html` | Lists the visitor's applications, each with its kind of project, and the steps it has taken toward the fund's decision. |
| `form.html` | Shows one application: where it stands, what it asks for and why, its budget, and the fund's decision with the reviewer's notes once the decision is final. |
| `budget.html` | Adds an application's budget, or changes it: a row for each line, with its item and cost, under a running total ([below](#the-budget)). |
| `elsewhere.html` | Shown in place of every other page to a visitor signed in to the application in another client ([below](#a-visitor-of-another-client)). |

They are in `base/kdn/src/main/resources/grants-site/`, beside `site.css` and `site.js`, which the pages share, and
`samples.js`, the sample applications (below). A node
serves them at `/cp/` when the deployment makes the site live, which a public reference site does, or at `/cp/grants/`
when the deployment puts another site first. The same files work from any other web server, as the [member sites
page](https://github.com/sampwhite/KotlinDynamicRuntime/blob/main/docs/member-sites.md#pages-the-node-serves) explains.

Each page loads the script with one tag, which names the site, so that a visitor who signs up joins the fund:

```html
<script defer src="/wa/embed.js" crossorigin="anonymous" data-kdr-site="grants" data-kdr-pin></script>
```

## Its words

The words on the site's pages are the demo's own, in a copy file of their own, `grantsSite`, rather than a rewording of
the platform's. Each element that shows a piece of it names its key, and keeps what the page wrote until the words
arrive:

```html
<h1 data-kdr-copy="welcome.title">Small grants for the places we share</h1>
```

When a page loads, it calls `kdr.fillCopy("grantsSite")`, which puts the fund's words into each such element. The file
has a namespace for each page (`welcome`, `signIn`, `apply`, `forms`, `form`, `budget`, and `elsewhere`), one, `site`,
for the header and footer every page shares, and three for words more than one page shows: `types`, the kinds of project
the fund pays for; `journey`, the steps an application goes through; and `decision`, the fund's decision. The [embed
guide](https://github.com/sampwhite/KotlinDynamicRuntime/blob/main/docs/embed-guide.md#the-clients-words-on-the-page)
says how much Markdown each kind of element shows.

**The words are the client's, so its administrator can reword them** without touching the pages. On a test instance of
your own, sign in as the demo's administrator, open **My client** from the menu, and choose `grantsSite` in its **Copy**
panel, or type some of the site's words into its **Find** box. The next visitor to the site reads the new words.

**The site links to the application, and the application to the site.** Every page's footer sends the fund's staff and
reviewers to the application at `/wa/`. The application's home page has a card about the site, on a deployment that
serves it, and what the card says depends on who reads it:

| Who sees the card | What it says |
| --- | --- |
| A visitor who is not signed in | **A member site: the grants demo**, with a link to the site, where they can sign up. |
| A visitor who registered, or continued as a guest, and is not signed in to a client | **See an example website: the Riverbend Community Fund**, with a picture of it, and a link to join the demo first, since the site is not shown to them until they do. For this one, the deployment has to offer joining a demo, as a public reference site does. |
| Everyone in the demo itself: its staff, its reviewers, and an applicant who joined through the application | **The applicants' site**, which invites them to see what an applicant sees. |

## The budget

An application's next step is its budget, a list of what the grant pays for. The demo's `budget` workflow collects it,
a `normal` workflow whose one save edits the application, and which needs at least one line. The site's `budget.html`
is that workflow's form, in the site's look: a row for each line, its **Item** and its **Cost (dollars)**, with
**Remove** beside it, **Add a line** below the rows, and the total under them as the applicant types. **Save the
budget** saves it, and goes back to the application's page.

The page reaches it two ways: the application's page has **Add or change the budget** under its budget until the fund
has decided, and while the budget is the step an application is on, its **Budget** stone, on the application's page and
on **My applications**, is a link to it.

The form is the page's own markup, which `embed.js` sends as it sends the apply page's, with the application's id in its
`data-kdr-id`, so it edits that application rather than starting one. The first time, `embed.js` engages the
application with the budget workflow, which a `normal` workflow needs before it saves. It fills the rows from the lines
the application has, after the page adds a row for each. Each new row takes the next number, and a removed one leaves a
gap, so the page never renumbers its rows: `embed.js` sends them closed up, and leaves out a row left blank. The
[embed guide](https://github.com/sampwhite/KotlinDynamicRuntime/blob/main/docs/embed-guide.md#a-form-that-edits-one-that-exists)
says how.

Once the budget has a line, the application's stones move on to **Under review**.

## The fund's decision

A reviewer's score has a **Decision**, approved or denied, beside the score and the notes. The review's last step,
**Commit the decision**, makes it final: it is an approval step, but what it approves is that the decision stands,
whichever it is, so committing a denial is as much a commit as committing an approval. Committing finishes the review.
The reviewer saves the score while it is the review's next step, so once it is saved it cannot change under its commit,
except by the fund's administrator, who overrides the lock on it and says why.

The site shows the decision only once it is committed. Its pages ask for each application with its approvals
(`withApprovals: true`, which the [embed
guide](https://github.com/sampwhite/KotlinDynamicRuntime/blob/main/docs/embed-guide.md#the-calls)
describes), and show the decision when the review's `commit` step is among them. Until then, its last step, **Decided**,
is still ahead.

<!-- Theme: #RDRUL -->
The score itself, with the decision and the notes, is not sent to the applicant until the decision is committed. Its
trait has a read rule, `"readWhen": "isReviewer|decided"`, which lets in a person holding the reviewer label
(`isReviewer` is a fact the bundle gives anyone with that label) and anyone at all once the commit gives the application
the fact `decided`. Until then, the applicant's application has no score: not on the site, not in the forms list, and not
in what a search finds. A reviewer is sent the score from the moment it is saved, so a page of your own that shows a
decision should still wait for its commit, as the site's pages do.

## A visitor who is not signed in

The site is a demo, so a visitor who is not signed in can see everything a signed-in applicant would, made up where it
has to be:

- **The applications page shows samples:** three made-up applications, on different steps, under a note saying they
  are samples. Each opens a sample of an application's own page, one of them approved, with the reviewer's notes. The
  welcome page's button to it says **See an example**.
- **The apply page can be filled in** as usual, under a note saying the visitor signs up first. Its button says **Sign
  up and start the application**, and takes them to sign up, keeping what they typed in the browser. Once they are
  signed up, the apply page opens again with the form filled in as they left it, and they start it.
- **The budget page shows a sample's budget,** under the same kind of note, with lines to add and remove and nothing to
  save. A sample application's **Budget** stone opens the budget of that sample.

The samples are in `samples.js`, the demo's own data rather than the fund's words, so only the notes about them are in
the copy file.

## A visitor of another client

A visitor signed in to the application in another client is not one of the fund's applicants. Whichever of the site's
pages they open, the node shows them `elsewhere.html` in its place, which says **You are signed in elsewhere**, with a
**Sign out** button and a link back to the application. Once they sign out, the page reloads, and shows them the page
they asked for, as it shows anyone not signed in.

<!-- Theme: #GUEST -->
A visitor who registered on a public reference site, or who continued there as a guest, has a better way in than signing
out: they can join the demo. So the page shows them **Join the grants demo** in place of **Sign out**. A guest could not
sign in from the site in any case, since it signs visitors in with a code mailed to them, and a guest has no email
address.

The site names the page as its placeholder when kdn declares it, so it has the site's look and the fund's words (the
copy's `elsewhere` namespace). A site that names none gets a plain page in its client's words, as the [member sites
page](https://github.com/sampwhite/KotlinDynamicRuntime/blob/main/docs/member-sites.md#who-is-shown-its-pages) explains.

## What you see

Open the home page signed out, and choose **Riverbend Community Fund grants** on the card **A member site: the grants
demo**. The site's welcome page opens.

1. Choose **Sign up or sign in**, type your email address and your name, check the box that says you understand the
   demo is shared, and choose **Email me a code**. Type the code you are mailed, and choose **Sign up**.
2. **My applications** opens, empty. Choose **Start an application**, name a project, choose its kind from the cards
   under **Kind of project**, say how much it needs, and say **Why it matters**. Choose **Start the application**. Leave
   out the kind or the case, and the page says that each is required.
3. Choose **See it**. The application's page shows what you typed, and under **Where it stands**, that it is on its
   **Budget** step. **Back to my applications** lists it, with the same steps.
4. Choose the **Budget** stone, or **Add or change the budget**. Type an item and its cost, choose **Add a line** for
   another, and watch the total. Choose **Save the budget**. The application's page opens again, with the lines under
   **Budget** and its stones on **Under review**. The application's form in `/wa/` shows the same lines.

Then join as a reviewer, from the card on the application's home page, and open the forms list there.

1. Choose **Begin** in the application's **To score** column, give a score, choose a **Decision**, and choose **Save
   the score**.
2. The review moves on to its last step, **Commit the decision**, which shows what you saved. Read it, and choose
   **Commit the decision**.
3. Back on the site, signed in as the applicant, **My applications** shows the decision on the application's last
   step, and the application's page shows it with the reviewer's notes.

- **On a public reference site,** the card is on the home page of anyone not signed in. If you already joined the demo
  from the application, choose **I have applied before** on the sign-in page instead.
- **Signed in to a public reference site already, as a guest or with your email address,** choose **Join the grants
  demo** on the card **See an example website: the Riverbend Community Fund**. Join as an applicant, and choose
  **Riverbend Community Fund grants** on the home page that opens. The site opens with you signed in.
- **Signed in to the application in another client,** open the site: its pages say **You are signed in elsewhere**.
  Choose **Sign out**, and the page opens.
- **On a test instance of your own,** start it with `KDR_SITES=grants`, run the **grants-demo** simulation, and log out.
  A test instance sends no mail: open `/kda/fixture/simulatedEmails` in another tab, and the code is in the newest mail
  to your address.

The site's pages are where an applicant starts an application, adds its budget, and follows it to the fund's decision.
The review itself is the reviewers', in the application.
