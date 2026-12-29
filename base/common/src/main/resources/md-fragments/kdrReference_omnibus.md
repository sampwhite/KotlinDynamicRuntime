/- The `reference` deployment flavor's copy from core (issue #1221): a reference deployment says what it is on its
   home page, on its sign-in page that an account here is temporary, on the profile page that the bar switches
   between a person's users too (issue #1330), and where a client or a workflow is made that a new workflow is seen
   by administrators only until it is opened up (issue #1384). The home page's Register card says, to a visitor who
   has not signed in, why to register and what the address is used for (issue #1652), and the Register page says the
   second again where the address is typed (issue #1698), with no business-account checkbox (issue #1699). A link to
   the site says what it is in its preview (issue #1688), and the band a public test deployment draws says it calmly
   (issue #1697). The product is named Gedra throughout, beside the brand mark too (issue #1769). The sign-in line
   holds whichever `KDR_PUBLIC_SIGN_IN` the deployment chose: under `blocked`, the refusal itself says why. A
   deployment rewords any of it with `<flavor dir>/reference.md`, in this same format, naming only the keys it
   changes. -/

# !home
# @home
/- The product a reference deployment shows is Gedra (issue #1769): its name beside the brand mark, in place of the
   runtime's "KDR". A client with a brand of its own, as the demos have, keeps it. -/
# +brand Gedra
/- The title is read by every visitor, signed in or not, and the title and the intro on the home page of every client that
   has not reworded them (issue #1686). The intro is one line, since whoever is signed in has read `visitorIntro` below
   (issue #2154). -/
# +title Try Gedra
# +intro
[Start here](/docs/start-here.md) says what you can do on this site, and what to read for it.

/- The introduction for a visitor who has not signed in: what the product does before what this site is, leaving
   registering to the Register card. It names the product, Gedra, and the open-source engine it is built on once (issue
   #1769), with the page that says more. -/
# @publicHome
# +visitorIntro
**Gedra** runs applications built around forms. People fill in forms, others review and approve them, and the results
end up in reports: a call for talks, a grant program, a vendor's onboarding. Each application's forms, steps, people,
and wording are configuration, which its administrators change while it runs, with no code to write or deploy. It is
built on KotlinDynamicRuntime, which is open source; [About Gedra](/docs/dynamicruntime-org/about-gedra.md) says more.

This site runs it for you to try out. To find your way around, [start here](/docs/start-here.md).

/- The Register card's body (issue #1652), shown only to a visitor who has not signed in: what registering here is for,
   and what the address is used for, which once sat in the intro and so was read by the signed-in too. Its second
   paragraph is the `auth` file's `privacy.promise`, word for word (issue #2040), since a card cannot read another
   file's copy; `SitePoliciesTest` holds the two together. -/
# @registerCard
# +text
To try it, register a user of your own with your email address. Once you are signed in, your home page offers demo
clients to join, a conference's call for talks among them, as one of their people or as the person who runs them, and
a client of your own to build forms and workflows in. [The walk-through](/docs/walk-through.md) takes you through
both, a step at a time.

Your email address is used only to sign you in, with the codes you ask for, and for mail about your account here.
It is never sold, never shared for anyone else's use, and never used for newsletters or marketing. Other visitors
never see it.

If you registered here before, log in instead.

# @home

/- "Start here" leading the row of jump links (issue #1576), before the page's parts that name themselves (issue
   #1794). Register leads it for a visitor who has not signed in, as a button its card puts there (issue #1698). -/
# +jumpLinks
- [Start here](/docs/start-here.md)


# @publicHome
# +demosIntro
Each demo is a small organization already set up, with forms and workflows of its own. Join one as one of its people
or as the person who runs it, with a user of your own, and join again in another role to see the same form from
the other side. Everyone who joins a demo shares it.
# +createClientNote
The two starter workflows are open to your client's people from the start. A workflow you make later from a template
is seen **only by your client's administrators** until you change who sees it: on **My client**, under **Workflows**,
choose **Visibility…** on its row, and add a label to try it with a few people, or choose **Everyone**.


/- What a link to the site shows (issue #1688): the tab's title, and the title and description a link preview draws,
   which name the product, Gedra (issue #1769). -/
# @site
# +title Try Gedra
# +description
Gedra: forms, reviews, and approvals, set up as configuration and changed while they run, with no code to deploy. Join
a demo as one of its people or as the person who runs it, or build forms and workflows of your own.


/- The band a public test deployment draws on every page (issue #1697), in words for a site that invites visitors. It says
   when the data goes, "erased every month, sometimes sooner", in the words used wherever that is said (issue #2154), and
   the home page and the guest page leave it to the band. The sign-in pages say it as well, where a person is about to
   type something about themselves. -/
# @testDeployment
# +band A demonstration site. Don't enter anything real: all of it is erased every month, sometimes sooner.

# !profile
# @users
# +helpExtra You can also switch from your name in the bar at the top of every page.

# !clients
# @workflows
# +newWorkflowNote
Try the workflow before others meet it: put a label such as `pilot` on a few people on the **Users** page, and name it
here. When it is ready, choose **Visibility…** on its row and **Everyone** to make it generally available.

# !auth
# @login
/- The same words as the register page's (issue #2040). -/
# +intro
This is a demonstration site for trying Gedra out. Don't enter anything real: everything here, your account
included, is erased every month, sometimes sooner.
# @register
/- Left off (issue #1699): a business account changes only how its name is labeled, which nobody trying the site
   needs. -/
# +isEntityLabel
/- Above the form (issue #2040): that the site is a demonstration, and so to enter nothing real, which only the privacy
   policy said until then. -/
# +intro
This is a demonstration site for trying Gedra out. Don't enter anything real: everything here, your account
included, is erased every month, sometimes sooner.
/- What the site promises about the address typed (issues #1698, #2040), under the sign-in, register, and claim forms:
   the Register card's second paragraph, word for word. It says only what is true here, and what the privacy policy
   says: kept to sign in, never sold, shared, or used for marketing, and never shown to other visitors (issue #2039).
   When it is erased is the intro's and the band's to say (issue #2154). -/
# @privacy
# +promise
Your email address is used only to sign you in, with the codes you ask for, and for mail about your account here.
It is never sold, never shared for anyone else's use, and never used for newsletters or marketing. Other visitors
never see it.

/- Who every mail is from (issue #1804): the product a reference deployment presents, in place of the runtime's
   name. A client's own wording still wins over it. -/
# !mail
# @common
# +fromName Gedra
/- Under every mail (issue #2040): what the site does with the reader's address, true of every mail it sends -- a code
   someone asked for, an invitation, a reminder. -/
# +privacyNote This site mails only to sign people in. It never sells your address or shares it for anyone else's use, and sends no marketing.
