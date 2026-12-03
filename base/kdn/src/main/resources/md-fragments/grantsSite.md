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
# +title Grants for neighborhood projects
# +intro
The **Riverbend Community Fund** gives small grants to neighborhood projects: a garden, a mural, a repair café. Ask for
up to $5,000, say what it pays for, and the fund's reviewers score your application.

Applying takes a few minutes. You sign up with your email address, name your project, and say how much you need.
# +apply Start an application
# +forms See my applications
# +signIn Sign up or sign in
# +demo
This is a demonstration. Everyone who signs up here shares one demo fund, and other visitors who join it as reviewers
see the applications you make. Use a made-up project, never anything private.

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @signIn
# +title Sign up or sign in
# +intro We send a code to your email address. Type it in here, and you are signed in. No password to remember.
# +newHere I am new here
# +returning I have applied before
# +acknowledge I understand this is a shared demo, where other visitors see the applications I make.
# +sendCode Email me a code
# +codeSent We sent a code to your address. It can take a minute to arrive.
# +signUp Sign up
# +signInButton Sign in

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @apply
# +title Start an application
# +intro Name your project and say how much you need. You add the budget, what the grant pays for, once it is started.
# +submit Start the application
# +saved Your application is started. You will find it under your applications.
# +signInFirst Sign in first, so the application is yours.

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @forms
# +title My applications
# +intro Each application you started, the newest first.
# +empty You have not started an application yet.
# +signInFirst Sign in to see your applications.

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @form
# +title Your application
# +back Back to my applications
# +notes Notes from the reviewer
# +next
The fund's reviewers score each application. To add your budget, or to see where your application stands, use
[the fund's application](/wa/), signed in with the same email address.

/-where none: the grants demo's member site, a demo of its own; its words are the fund's already. -/
# @decision
# +heading Decision
# +approved Approved
# +denied Denied
# +pending Under review
