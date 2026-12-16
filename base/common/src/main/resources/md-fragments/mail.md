/- The mails the auth flows send (issue #773): a verification code, an invitation, a sign-in reminder, and the claim
   page's answers. A backend file -- never served, read by `MailCopy` for the client of the user the mail is about --
   so a client's overlay can reword a mail and name itself in it. Each mail is one namespace holding its
   `subject` and its `body`; the body is Markdown, rendered once to plain text for the text part and once to
   HTML for the HTML part (issue #795), so it may carry emphasis and neither part shows a mark of syntax. The
   `${...}` params are sanitized before substitution, so a value cannot inject a link or markup. A value a
   reader copies out is marked with a role -- `[${address}]{.value}`, `[${code}]{.code}` -- which the HTML part
   sets in bold (the code large and monospaced) inside an anchor that keeps Gmail from turning an address into
   a mailto link, and the text part shows as the bare value. A param holding a URL becomes a link in the HTML
   part on its own. `clientName` is the client's display name ("Acme"), supplied with `client` (its id)
   whenever a mail is about a client. `forHtml` is bound by every render (true for the HTML part), for a body
   that genuinely wants different words in the two: keep it rare.

   The lists are what a person has to type on the claim page, one value per line, which reads as well in
   plain text as in HTML.

   Every body spells out the address it is about, although it is the `to`: Gmail folds the repeated tail of a
   thread's mails behind an ellipsis, and a tester's plus-addressed variants of one inbox would otherwise all
   read alike.

   Every key has a copy note, its own or its namespace's (issue #1799): a comment opening with the word "where",
   saying where a person sees a key a client is likely to reword, so the assistant and the copy editor can find it by
   its place, or `none` and why not. A new key needs one, or `copyNotesTest` fails; docs/reference/copy.md says how to
   write one. A key with a place is also reworded by the grants demo (docs/grants-demo/), whose test says so. -/

/- Shared by every mail. `footer` closes each one; a client overlays it to sign as itself. `htmlStyle` is the
   inline style of the HTML part's body (inline only: mail clients strip stylesheets), where a client sets its
   colors. `sentFrom` follows the footer whenever the deployment's host is known, so a reader with several
   instances can tell their mails apart (issue #1276); a client overlays it empty to leave it out.
   `testDeploymentNote` follows that on a public test deployment only (issue #1150). `fromName` is who every mail is
   from, the From header's name beside the deployment's address (issue #1804): plain words, Markdown reduced to text;
   a client names itself with `${clientName}`, and empty sends the address alone. The registration code has no client,
   so it is the deployment's, unless it was sent from a member site's page, which has its client's words (issue #2120).
   `panelStyle`, `accentStyle`, and `mutedStyle` (issue #1800) are the inline
   styles of a panel (`::: {.panel}`, the blocks, then `:::`) and of the `[text]{.accent}` and `[text]{.muted}` roles,
   which a client sets beside its body's; a `::: {.center}` block, a centered closing line say, needs no style. All
   four styles are checked when a client saves them: nothing that loads or hides something, so no `url(`, `display`,
   or `position`. -/
# @common
/-where Mail: the name every mail is from, shown in the inbox list and above the subject. -/
# +fromName KotlinDynamicRuntime
/-where Mail: the line closing every mail. -/
# +footer This message was sent automatically. If you were not expecting it, you can ignore it.
/-where Mail: the line after the closing one, naming the site the mail came from. -/
# +sentFrom Sent from ${siteHost}.
/-where Mail: the style of every mail as it is drawn, its font, size, and colors. -/
# +htmlStyle font-family: -apple-system, Helvetica, Arial, sans-serif; font-size: 15px; line-height: 1.5; color: #222222;
/-where Mail: the style of a boxed section of a mail, its background, border, and spacing. -/
# +panelStyle background-color: #f4f4f5; border: 1px solid #e4e4e7; border-radius: 6px; padding: 4px 16px; margin: 16px 0;
/-where Mail: the style of a phrase a mail sets in its accent color, such as a deadline. -/
# +accentStyle color: #4f46e5; font-weight: bold;
/-where Mail: the style of a phrase a mail sets in a quieter gray, such as an aside. -/
# +mutedStyle color: #777777;
/- What the deployment promises about the address a mail went to (issue #2040), after the footer and the deployment's
   line, on every mail. Empty as shipped, so it is left out: it is a deployment's to say, and to keep true -- the
   `reference` flavor says its own. -/
/-where none: the deployment's promise about the reader's address, not a client's to reword. -/
# +privacyNote
/-where none: a public test deployment's own warning. -/
# +testDeploymentNote This deployment is for testing and development only, and its data may be reset at any time.

/- The code is on a line of its own in the body, where a phone looks for a code to offer (issue #1805). It is kept out
   of the subject: a subject is shown on a locked phone and kept in the clear by mail relays and their logs, and NIST
   SP 800-63B-4 says a code SHOULD NOT be shown while the device is locked. A subject that names `${code}` is sent with
   a mask in its place. The frontend's dev autofill and the tests read it out of "verification code is:" and the line
   after -- keep that phrase. -/
# @verifyCode
/-where Mail: the subject of the code sent to one of the client's people signing in by code. A registration's code
   uses the same key: in the client's words when sent from the client's member site, and otherwise in the
   deployment's, since no client is known yet. -/
# +subject Your verification code
/-where Mail: the body of the code sent to one of the client's people signing in by code. A registration's code
   uses the same key: in the client's words when sent from the client's member site, and otherwise in the
   deployment's, since no client is known yet. -/
# +body
Your verification code is:

[${code}]{.code}

Enter it where you asked for it. It expires in fifteen minutes.


# @verifyCodePassword
/-where Mail: the subject of the code sent to one of the client's people setting or changing a password. -/
# +subject Your verification code
/-where Mail: the body of the code sent to one of the client's people setting or changing a password. -/
# +body
Your verification code is:

[${code}]{.code}

Enter it to set or change your password. It expires in fifteen minutes.


/- The link is the proof; the list is the recipe for the login page's "claim" path, since a link is a courtesy
   some mail clients and scanners spoil: what the page asks for. The client is its id, labeled as one (issue #1438),
   since two clients may share a name. The persona is its label, "Admin" or "Member B": the page takes it as typed
   in any case, so the mail need not show `persona`, the stored form ("admin", "member B"). -/
# @invitation
/-where Mail: the subject of the invitation sent to someone an administrator adds to the client. -/
# +subject You have been invited
/-where Mail: the body of the invitation sent to someone an administrator adds to the client. -/
# +body
An account has been created for [${address}]{.value} at [${clientName}]{.value}, as [${personaLabel}]{.value}.

Accept it and sign in here: ${url}

If the link does not work for you, go to the login page, choose "Claim an account created for you", and enter:

- Email: [${address}]{.value}
- Client ID: [${client}]{.value}
- Persona: [${personaLabel}]{.value}

A code will then be sent to [${address}]{.value}.

The link expires in seven days.


/- A reminder to a user who has already claimed their account (issue #1504), sent by an administrator. It carries the
   ordinary sign-in page, never a link that signs in by itself: holding this mail proves nothing. -/
# @signInReminder
/-where Mail: the subject of the reminder of how to sign in that an administrator sends one of the client's people. -/
# +subject Your account at ${clientName}
/-where Mail: the body of the reminder of how to sign in that an administrator sends one of the client's people. -/
# +body
You have an account for [${address}]{.value} at [${clientName}]{.value}, as [${personaLabel}]{.value}.

Sign in here: ${url}

Use this address, with your password if you set one, or a code sent to it. If you have more than one user here, you can
switch to this one after you sign in.


/- The claim page's answers (issue #751). `InvitationTest` reads the code out of "code for claiming the account
   ... is:" and the line after -- keep that phrase. The code is on a line of its own and out of the subject, as the
   verification code's is (issue #1805). The page always reports a code as sent; these say what actually matched,
   as specifically as the inbox's owner is entitled to. -/
# @claimCode
/-where Mail: the subject of the code sent to someone claiming an account the client made for them. -/
# +subject Claiming your account
/-where Mail: the body of the code sent to someone claiming an account the client made for them. -/
# +body
Your verification code for claiming the account [${address}]{.value} at [${clientName}]{.value} as [${personaLabel}]{.value} is:

[${code}]{.code}

Enter it on the page where you asked for it. It expires in fifteen minutes.


/- Nothing typed was even an id, so nothing typed is named. -/
/-where none: the claim page's answer when nothing typed was an id, so it names no client and is in the deployment's
   words. -/
# @claimNoMatch
# +subject Claiming your account
# +body
We could not find an account for [${address}]{.value} matching what was entered on the claim page.

If you were invited, enter the client ID and persona exactly as the invitation gave them; otherwise nothing has been created.


# @claimNoMatchInClient
/-where Mail: the subject of the claim page's answer to one of the client's people, when the persona typed did not
   match. -/
# +subject Claiming your account
/-where Mail: the body of the claim page's answer to one of the client's people, when the persona typed did not
   match. -/
# +body
We could not find an account matching what was entered on the claim page:

- Email: [${address}]{.value}
- Client ID: [${client}]{.value}
- Persona: [${personaLabel}]{.value}

This address does have an account in that client; check the persona (and persona suffix) against what the invitation gave you.


/-where none: the claim page's answer to an address with no user in the client typed, so to someone who is not one
   of its people. -/
# @claimNoMatchNamed
# +subject Claiming your account
# +body
We could not find an account matching what was entered on the claim page:

- Email: [${address}]{.value}
- Client ID: [${client}]{.value}
- Persona: [${personaLabel}]{.value}

If you were invited, check these against the invitation; otherwise nothing has been created.
