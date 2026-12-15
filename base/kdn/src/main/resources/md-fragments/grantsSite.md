/- The words on the grants demo's member site (issue #2007): a few plain pages under `/cp` for the Riverbend Community
   Fund's applicants, which load embed.js and fill each element marked `data-kdr-copy="namespace.key"` from this file,
   in the grants demo client's words (`kdr.fillCopy("grantsSite")`). Every page also writes these words itself, so it
   reads the same before its copy arrives, and when it is served by another web server that cannot reach this one.

   A client administrator of the grants demo rewords them as any of the client's copy, without code. Values are Markdown;
   a heading or a button shows its value as one line, a section as paragraphs. -/

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @site
# +brand Riverbend Community Fund
# +tagline Small grants for neighborhood projects
# +staff
Do you work for the fund, or review applications? Use [the fund's application](/wa/) instead.

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @welcome
# +kicker Neighbors helping neighbors, since the river first flooded
# +title Small grants for the places we share
# +intro
The **Riverbend Community Fund** gives small grants to neighborhood projects: a garden, a mural, a repair café. Ask for
up to $5,000, say what it pays for, and the fund's reviewers score your application.

Applying takes a few minutes. You sign up with your email address, name your project, and say how much you need.
# +apply Start an application
# +forms See my applications
# +formsExample See an example
# +signIn Sign up or sign in
# +missionTitle Why small grants
# +mission
A few hundred dollars buys seed for a whole block, paint for a wall the town walks past every day, or the tools to fix
what would otherwise go to the dump. Big funders rarely bother with sums that small. We think that is exactly where a
neighborhood changes.

The fund is run by neighbors, for neighbors. Reviewers live here too, read every application, and decide within weeks,
not seasons.
# +statProjects 27
# +statProjectsLabel projects funded last year
# +statAverage $1,900
# +statAverageLabel the average grant
# +statWeeks 3 weeks
# +statWeeksLabel from applying to a decision
# +typesTitle What the fund pays for
# +typesIntro Six kinds of project, and room for the one nobody has thought of yet. You choose one when you apply.
# +storiesTitle Funded last spring
# +story1Title The Hollis Flats seed library
# +story1Meta Hollis Flats · $1,200
# +story1
A shelf of seed packets in the laundromat, refilled every fall from the gardens they grew. Forty families borrowed from
it in its first season.
# +story2Title The Mill Lane flood wall
# +story2Meta Mill Lane · $3,400
# +story2
Sixty feet of gray concrete, now the river as the oldest neighbors remember it, painted by the high school's art club
over two weekends.
# +story3Title Second Tuesday Fix-It
# +story3Meta Ferry Point · $850
# +story3
Volunteers with soldering irons and sewing machines, once a month at the library. Three hundred things mended so far,
and one very old toaster.
# +lookForTitle What reviewers look for
# +lookFor
- **Who it serves.** Say who will use it, and roughly how many.
- **A budget that adds up.** Each line something the grant pays for, nothing padded.
- **Neighbors behind it.** A project people asked for beats one dreamed up alone.
- **Something that lasts.** What is still there, or still happening, a year from now.
# +closingTitle Have an idea for your street?
# +demo
This is a demonstration. Everyone who signs up here shares one demo fund, and other visitors who join it as reviewers
see the applications you make. Use a made-up project, never anything private.

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @types
# +garden Gardens and green space
# +gardenAbout Raised beds, street trees, a seed library, a pocket meadow.
# +art Public art
# +artAbout Murals, mosaics, painted crossings, a sculpture by the water.
# +repair Repair and reuse
# +repairAbout Fix-it cafés, tool libraries, swap days, anything kept out of the dump.
# +gathering Gathering spaces
# +gatheringAbout Benches, shade, a stage for the block party, a little free pantry.
# +learning Youth and learning
# +learningAbout After-school clubs, story walks, a kite day, lessons on the river.
# +other Something else
# +otherAbout If it makes Riverbend better to live in, tell us about it.

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @journey
# +title How applying works
# +intro
Four stones across the stream. Each application crosses them in order, and your applications page shows which stone
each one is on.
# +applied Apply
# +appliedAbout Name the project, choose its kind, and make its case.
# +budget Budget
# +budgetAbout List what the grant pays for, line by line.
# +review Under review
# +reviewAbout A reviewer reads it, scores it, and writes you notes.
# +decided Decided
# +decidedAbout The fund commits its decision, and you see it here.

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @signIn
# +title Sign up or sign in
# +intro We send a code to your email address. Type it in here, and you are signed in. No password to remember.
# +newHere I am new here
# +returning I have applied before
# +already You are signed in already.
# +addressHeading Your email address
# +acknowledge I understand this is a shared demo, where other visitors see the applications I make.
# +sendCode Email me a code
# +codeHeading The code we sent
# +forApply Sign up, or sign in, and you go back to your application with what you typed.
# +codeSent We sent a code to your address. It can take a minute to arrive.
# +signUp Sign up
# +signInButton Sign in

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @apply
# +title Start an application
# +intro Tell the fund about your project. You add its budget, what the grant pays for, once it is started.
# +projectHeading The project
# +chooseOne Choose one
# +needsHeading What it needs
# +gauge The fund gives up to $5,000.
# +caseHeading Why it matters
# +caseHint Who will use it, what it changes, and who is behind it. Reviewers read every word.
# +submit Start the application
# +signUpSubmit Sign up and start the application
# +saved Your application is started. You will find it under your applications.
# +seeIt See it
# +signedOut
You are trying this out signed out. Fill it in, and when you start it, you sign up first: what you typed is kept.
# +signInInstead Applied before? Sign in first.
# +restored Welcome back. Your application is filled in as you left it: start it when you are ready.

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @forms
# +title My applications
# +intro Each application you started, the newest first, and the stone it is on.
# +empty You have not started an application yet.
# +signInFirst Sign in to see your applications.
# +sample **A sample.** This is what your applications page shows once you sign in. These applications are made up.
# +sampleSignIn Sign up or sign in to start your own.
# +sampleTag Sample

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @form
# +title Your application
# +standing Where it stands
# +details What you asked for
# +amount Amount requested
# +serves People it serves
# +started Started
# +case Why it matters
# +budget Budget
# +total Total
# +notes Notes from the reviewer
# +next
List what the grant pays for, a line for each thing and what it costs. Once it has a line, your application moves on to
review.
# +budgetLink Add or change the budget
# +back Back to my applications
# +sample
**A sample.** This is what an application's page shows once you sign in and start one. This application is made up.

/- An application's budget page (issue #2029): its lines, which the applicant adds, changes, and removes. -/
/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @budget
# +title Your budget
# +intro A line for each thing the grant pays for, and what it costs.
# +heading What the grant pays for
# +item Item
# +cost Cost (dollars)
# +remove Remove
# +addLine Add a line
# +save Save the budget
# +back Back to the application
# +sample
**A sample.** This is what an application's budget page shows once you sign in and start one. This budget is made up,
and saves nothing.

/- The site's own placeholder (issue #2023): what a visitor signed in to the application in another client sees in place
   of each page. Someone signed in to the deployment's public client, as a guest is, is shown `joinBody` and `join`
   instead of `body` and `signOut` where the demo can be joined (issue #2110): joining is their way to these pages. -/
/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @elsewhere
# +title You are signed in elsewhere
# +body
You are signed in to the fund's application as someone other than an applicant. These pages are for the fund's
applicants, so they are not shown to you while you are signed in that way.

Sign out to apply for a grant, or to follow the applications you have made.


# +signOut Sign out
# +joinBody
You are signed in, but not yet as one of the fund's applicants. These pages are for them, so join the grants demo first,
as an applicant. Then open this website from the demo's home page.

If you have joined it already, the same page opens the demo for you.
# +join Join the grants demo
# +back Back to the application

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @decision
# +approved Approved
# +denied Denied
