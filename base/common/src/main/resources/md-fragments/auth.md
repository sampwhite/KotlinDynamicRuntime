/- Copy for the auth widget-group (issues #70, #81): the register/login flow and the account menu.
   Fetched via /st/<appId>/md/auth:<buildId>. The frontend resolves ${...} placeholders at render time;
   ${user.*} values are supplied from live state (the account name in the menu, the email in the code note). -/

/-where none: the account menu, the same for every client. -/
# @menu
# +signedInAs Signed in as **${user.publicName}**
# +profile Profile
# +logout Log out
# +login Log in
# +register Register

/-where none: seen before signing in, so in the deployment's words. -/
# @login
# +title Log in
/- Above the sign-in form, and empty as shipped, so nothing shows (issue #1221): a word about this deployment's
   accounts -- that they are temporary, on a reference deployment. Markdown. -/
# +intro

# +emailLabel Email address
# +passwordLabel Password
# +codeLabel Verification code
# +submit Log in
# +sendCode Email me a code to use for login
# +sendCodeSetPassword Email me a code and set a password
/- Hedged on purpose (issues #275, #565): the backend answers an unknown address exactly as a known one so that
   asking for a code is not a membership oracle, so this cannot say a code *was* sent. Vague by design: it says
   to check the address, never that the address has no account. An address past its limit is mailed nothing either, and the
   page is not told (issue #2157), so it says to wait when none arrives. -/
# +codeSent If `${user.email}` has an account, a code is on its way. Check that the address is correct. If none arrives in a few minutes, wait a while before asking for another.
# +newPasswordLabel New password
# +newPasswordHelp You can use it to sign in from this browser next time.
# +orDivider or

/-where none: seen before signing in, so in the deployment's words. -/
# @register
# +title Create your account
/- Above the registration form, and empty as shipped, so nothing shows (issue #1698): a word about what the address is
   used for, where it is typed -- a reference deployment's promise that it is used for nothing else. Markdown. -/
# +intro

# +emailLabel Email address
/- What kind of account it is, and its name (issue #1699). The checkbox changes only how the account's name is read
   and labeled -- the business's, not a person's -- so a deployment whose visitors are all people empties
   `isEntityLabel`, which leaves the checkbox and its help off the form. -/
# +isEntityLabel This is a business account
# +isEntityHelp Check this when the account is for a business or other organization rather than a person. Its name is then the business's name.
# +nameLabel Full name
# +businessNameLabel Business name
# +nameHelp The name shown for your account. It need not be unique.
/- For an allClients administrator only (issue #751): the client, persona and personaSuffix the new user takes. -/
# +clientLabel Client ID
# +personaLabel Persona
# +personaSuffixLabel Persona suffix
# +provisionHelp As an administrator across clients, you may place the new account: which client, which persona (it names which of the person's users this is and starts its access), and a short id for a further user of the same persona. Leave them alone for an ordinary registration.
# +sendCode Send verification code
/- Promises no mail (issue #2157): past its limit an address is mailed nothing, and the page is not told. -/
# +codeSent Enter the code we email to `${user.email}`. If none arrives in a few minutes, wait a while before asking for another.
# +codeLabel Verification code
# +passwordLabel Password (optional)
# +passwordHelp Optional -- you can sign in with an emailed code, and add a password later from your profile.
# +finish Create account
# +orDivider or

/- Claiming an account created for you (issue #751): the third mode of the auth flow. No choice lists -- the
   client and persona are typed from the invitation, so an anonymous caller learns nothing about a client's
   configuration -- and the page reports the code as sent whatever the backend found: the mail says the rest. -/
/-where none: seen before signing in, so in the deployment's words. -/
# @claim
# +title Claim an account created for you
# +intro Somebody created an account for you and told you the client ID and the persona. Enter them with your email address, and a code will be sent to that address.
# +emailLabel Email address
# +clientLabel Client ID
# +personaLabel Persona
# +personaHelp As the invitation gave it: Admin, or Member B when it named a persona suffix. Leave blank for Member.
# +sendCode Send verification code
# +codeSent If `${user.email}` has that account, a code is on its way. Check the address, the client ID, and the persona. If none arrives in a few minutes, wait a while before asking for another.
# +codeLabel Verification code
# +finish Claim and sign in
# +loginLink Claim an account created for you

/- Continuing as a guest (issue #1995): the auth flow's guest mode, where the deployment offers guest accounts (issue
   #1993). A guest ID and nothing else, which makes the account the first time and signs back in to it after, so the
   warning says plainly that the ID is the whole credential. `link` is the way to it from the login and register
   pages. -/
/-where none: seen before signing in, so in the deployment's words. -/
# @guest
# +title Continue as a guest
/- A word about this deployment above the guest page's words, as `login.intro` is above the sign-in form (issue #2040).
   Empty as shipped, so nothing shows. Markdown. -/
# +notice
/- The page opens with an ID filled in (issue #2154), and `pick` fills in another. Under the field, `idHelp` says what else
   may be entered there, and `idHelpReturning` says it instead for somebody who came to sign back in, for whom none is
   filled in. An ID the rule refuses shows the rule there (`error.guestIdInvalid`). -/
# +idLabel Guest ID
# +pick Pick another
# +idHelp Or type one of your own. To come back to an account you had before, enter its ID.
# +idHelpReturning Enter the guest ID you used before.
/- The page's two notes (issue #2154), true wherever guests are offered: under the title, what a guest gives and can't do,
   and above Continue, that the ID is the whole credential, which somebody signing back in already knows and is not told. -/
# +keep Save this ID. It is the only way back to this account, and anyone who enters it gets the account too.
# +limits We ask for no email and no name. Guests can't invite people, create API keys, or attach files to forms.
/- On the login page, above the email field (issue #2041): a returning guest's way in, since a guest has no email to
   log in with. `returningLink` opens the guest page. -/
# +returning Have a guest ID?
# +returningLink Sign in with it
/- `copyLabel` names the Copy button under the ID, for whoever does not see the button (issue #2041). -/
# +copyLabel Copy the guest ID
/- The line the page a guest lands on shows once after signing in (issue #2041): `made` for a new guest, `back` for one
   signing back in -- which, for somebody who never used the ID, is another person's account. `${guestId}` is the
   guest ID. `dismiss` closes the line. -/
/-where none: seen only by a guest, in the deployment's words, as the guest page is. -/
# +made New guest account made: ${guestId}. Enter this guest ID again to come back.
/-where none: seen only by a guest, in the deployment's words, as the guest page is. -/
# +back Welcome back, ${guestId}. If you have not used this guest ID before, this is somebody else's account: anyone who enters an ID gets it. Log out, and choose another.
/-where none: seen only by a guest, in the deployment's words, as the guest page is. -/
# +dismiss Dismiss
# +submit Continue
# +link Continue as a guest

/- What the deployment promises about the addresses people give it (issue #2040), under the sign-in, register, and
   claim forms: every place an address is typed. Empty as shipped, so nothing shows: it is a deployment's to say, and to
   keep true -- the `reference` flavor says its own. Markdown. -/
/-where none: seen before signing in, so in the deployment's words. -/
# @privacy
# +promise

/-where none: seen before signing in, so in the deployment's words. -/
# @verify
# +expiresNote The code expires in fifteen minutes.

/- The invitation page (issue #751): reached from a mailed link. Nothing happens until the person accepts,
   so a mail scanner that opens the link accepts nothing on their behalf. -/
/-where none: seen before signing in, so in the deployment's words. -/
# @invite
# +title You have been invited
# +summary An account has been created for **${invite.email}** at **${invite.clientName}**, as **${invite.persona}**.
# +explain Accepting proves you can read mail at that address, makes the account yours, and signs you in.
# +accept Accept and sign in
# +accepted You are signed in. The account is now yours; it appears in the account menu when you have others.
/- Shown with no token in the address: a reload, since the page clears the token on opening (issue #1371). A token
   the backend refuses is error.invitationInvalid instead. -/
# +noToken To see your invitation, open the link in your invitation mail again. This page does not keep the link, so a reload loses it.
/- The way back as well as a resend (issue #565): it unlocks the address. -/
# +resend Change the address or send a new code

/- A member site's stand-in for its pages (issue #2023), for a visitor signed in to the application in another client:
   rendered by the server, in the site's client's words, with ${client} the name of the visitor's client and
   ${siteClient} the name of the site's. A site with a look of its own shows its own page instead. -/
/-where none: shown only to a visitor of another client, on a member site that has no placeholder page of its own. -/
# @otherClient
# +title You are signed in elsewhere
# +body
You are signed in to the application in **${client}**. This site is for the members of **${siteClient}**, so its pages
are not shown to you while you are signed in there.

Sign out to use this site, or go back to the application.


# +signOut Sign out
# +back Back to the application
# +signOutFailed Signing out did not work. Please try again.

/- Error messages (issue #108). The backend renders these server-side from KdrException's KdrMsg and marks the
   response errorFromFragment=true. Markdown is allowed here (unlike the earlier note): it is safe because the
   substituted ${...} params are run through sanitizeForDisplay, so a param cannot inject a link. The frontend
   still shows these as plain text today, so Markdown would render literally until it renders them as Markdown
   (a later frontend change) – author with that in mind. Keys match AERR. -/
/-where none: the sign-in flow's error messages. -/
# @error
# +codeIncorrect The verification code is incorrect.
# +tokenExpired The sign-in form has expired. Please request a new code and try again.
# +emailInvalid That does not look like an email address. Please check it and try again.
# +loginFailed Password login failed, either because the password was incorrect or because you need to log in by verification code to activate password logins.
# +tooManyVerifyAttempts Too many verification attempts. Please request a new code and try again.
# +tooManyVerifyRequests Too many verification requests. Please wait a while before requesting another code.
# +tooManyLoginAttempts Too many failed login attempts. Please wait and try again, or log in by verification code.
# +testDeploymentSignIn This deployment is for testing and development only, and does not accept sign-ins or registrations from the public.
# +exampleNeedsEnvAuth Addresses at example.com are reserved for this deployment's developers. Please use your own email address.
# +guestSignInOff Guest accounts are not offered here. Please register with your email address.
# +guestIdInvalid A guest ID is 3 to 40 letters, digits, hyphens, or underscores.
# +guestSignedIn You are already signed in. Log out first to continue as a guest.
# +guestExpired The guest account ${guestId} has expired. Please choose another guest ID.
# +tooManyGuestAttempts There have been too many guest sign-ins from the network you are on just now. Please try again in 15 minutes, or register with your email address.
# +tooManyGuestsHere No more guest accounts can be made from the network you are on just now, such as a shared Wi-Fi. Please register with your email address, or try again in an hour.
# +tooManyGuests No more guest accounts can be made just now. Please try again later, or register with your email address.
# +guestAddress That is a guest account's address. A guest signs in with its guest ID.
# +guestRefused Guest accounts can't ${action}. Register with your email address to do that.
# +googleNotConfigured Google sign-in is not available on this deployment.
# +googleTokenInvalid Google sign-in could not be verified. Please try again.
# +googleEmailUnverified Google has not verified the email address on that account, so it cannot be used to sign in here.
# +emailNotAvailable The email *${email}* is not available for creating a new account.
# +userKeyTaken A user for ${email} already exists in client ${client} with persona ${persona}${personaSuffixNote}.
# +invitationInvalid This invitation link is not valid, or has expired. Ask the person who invited you to send a new one.
# +invitationUsed This invitation has already been accepted. Log in with the address it was sent to.
