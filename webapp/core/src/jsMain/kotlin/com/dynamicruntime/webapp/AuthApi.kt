package com.dynamicruntime.webapp

import com.dynamicruntime.common.content.UIC
import com.dynamicruntime.common.context.UserProfile
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.test.TEP
import com.dynamicruntime.common.test.TSE
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.AFEAT
import com.dynamicruntime.common.user.AFLD
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.user.UserChoice
import com.dynamicruntime.common.user.verifyCodeInMail
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptLong

/** Which auth affordances this deployment offers (from the auth UI-config `features`). */
class AuthFeatures(
    val registration: Boolean,
    val codeLogin: Boolean,
    val passwordLogin: Boolean,
    /** Whether Google sign-in is offered (the deployment configured a client id). */
    val googleLogin: Boolean,
    /**
     * Dev only: the code can be read back from `/fixture/simulatedEmails` -- email is simulated and this caller has
     * test access (issue #1149).
     */
    val codeReadBack: Boolean,
    /** Whether a visitor may continue as a guest, with a guest ID and no email (issues #1993, #1995). */
    val guestSignIn: Boolean = false,
)

/**
 * Whether a code just sent may be read back and filled in: as the server says [asked] now, when it could be asked,
 * else as it said [whenOpened], when the page opened. Asked again at the send, because env auth -- which read-back
 * needs (test access, issue #1149) -- may have been turned on or off since in another tab, or on another port of the
 * same host, which shares the cookie; the bar's Env badge follows that on its next poll, and a page's config would
 * not. Pure.
 */
fun codeReadBackNow(asked: Boolean?, whenOpened: Boolean): Boolean = asked ?: whenOpened

/** The auth widget-group's construction manifest: where its copy lives, which features are on, and who (if
 *  anyone) is currently signed in. */
class AuthConfig(
    val fragment: FragmentRef,
    val features: AuthFeatures,
    val user: UserProfile,
    /**
     * The Google OAuth client id, or empty when Google sign-in is off. Public by design -- Google's script has
     * to present it -- so the backend serves it in the config rather than the frontend hardcoding it.
     */
    val googleClientId: String,
)

/**
 * The pure [UiConfig] -> [AuthConfig] mapping, separated from the fetch so it is unit-testable (issue #161):
 * the auth feature flags, the caller's profile (anonymous when signed out), and the public Google client id.
 */
fun authConfigFrom(config: UiConfig): AuthConfig = AuthConfig(
    fragment = config.fragment,
    features = AuthFeatures(
        registration = config.features[AFEAT.registration] == true,
        codeLogin = config.features[AFEAT.codeLogin] == true,
        passwordLogin = config.features[AFEAT.passwordLogin] == true,
        googleLogin = config.features[AFEAT.googleLogin] == true,
        codeReadBack = config.features[AFEAT.codeReadBack] == true,
        guestSignIn = config.features[AFEAT.guestSignIn] == true,
    ),
    user = UserProfile.fromUserInfo(config.state[AFLD.userInfo].toJsonMapOrEmpty()),
    googleClientId = config.state[AFLD.googleClientId] as? String ?: "",
)

/** What an invitation is for (issue #751), as the preview reports it. */
class InvitationInfo(
    val email: String, val client: String, val clientName: String, val persona: String, val personaSuffix: String, val name: String?,
)

/** The pure map -> [InvitationInfo] mapping; the persona and personaSuffix read as the badge labels them. Covered by `jsNodeTest`. */
fun invitationInfoFrom(info: Map<String, Any?>): InvitationInfo = InvitationInfo(
    email = info[AFLD.email] as? String ?: "",
    client = info[AFLD.client] as? String ?: "",
    clientName = info[AFLD.clientName] as? String ?: info[AFLD.client] as? String ?: "",
    persona = info[AFLD.persona] as? String ?: PERSONA.member,
    personaSuffix = info[AFLD.personaSuffix] as? String ?: "",
    name = info[AFLD.name] as? String,
)

/**
 * The auth widget-group's backend calls, keyed off the shared kernel constants ([AEP]/[AFLD]/[AFEAT]/[UIC]) so
 * the frontend never re-hardcodes a path or a JSON key the backend serves. A successful login writes the
 * session cookie server-side (the responses are the caller's [UserProfile]); a failure raises the runtime's
 * error message (e.g., the opaque password-login failure), which the flow shows the user.
 *
 * A returning user is identified by a **login id** -- a username *or* an email -- so the UI can work purely in
 * emails (the backend resolves either way).
 */
@Suppress("ConstPropertyName")
object AuthApi {
    private const val emailContactType = "email"

    suspend fun fetchConfig(): AuthConfig = authConfigFrom(fetchUiConfig(AEP.authUiConfig))

    /** Issues a fresh form token; the same token is used for the send-verify and the following code call. */
    suspend fun createToken(): String =
        Http.getApi(AEP.createToken)[EP.results].toJsonMapOrEmpty()[AFLD.formAuthToken] as? String
            ?: error("The server did not return a form token.")

    /**
     * Emails a verification code to an [email] contact, for [createInitial] or [loginOrRegister]. A member site's page names
     * its [site] (issue #2120), and the mail is then in its client's words.
     */
    suspend fun sendVerifyNewContact(email: String, token: String, site: String? = null) {
        Http.sendApi(
            "POST", AEP.newContactSendVerify,
            buildMap {
                put(AFLD.contactAddress, email)
                put(AFLD.contactType, emailContactType)
                put(AFLD.formAuthToken, token)
                putSite(site)
            },
        )
    }

    /**
     * Emails a verification code to an existing user (by [loginId] -- email or username). [addPassword] frames
     * the emailed copy for setting a password, so the caller has to decide before the code is sent. A member site's page
     * names its [site] (issue #2120), and the mail is then in its client's words rather than the user's client's.
     */
    suspend fun sendVerifyUser(loginId: String, token: String, addPassword: Boolean = false, site: String? = null) {
        Http.sendApi(
            "POST", AEP.userSendVerify,
            buildMap {
                put(AFLD.loginId, loginId)
                put(AFLD.formAuthToken, token)
                put(AFLD.addPassword, addPassword)
                putSite(site)
            },
        )
    }

    /**
     * Provisions the initial user row from a verified email + code, returning the new userId. [client],
     * [persona] and [personaSuffix] place the new user (issue #751) and are sent only when given -- only an
     * `allClients` caller may name them, and the backend refuses anyone else. A member site's page names its [site]
     * instead (issue #2006), whose client the visitor joins, with [acknowledged] for a shared demo space.
     */
    suspend fun createInitial(
        email: String, token: String, code: String,
        client: String? = null, persona: String? = null, personaSuffix: String? = null,
        site: String? = null, acknowledged: Boolean = false,
    ): Long {
        val results = Http.sendApi(
            "PUT", AEP.createInitial,
            buildMap {
                put(AFLD.contactAddress, email)
                put(AFLD.contactType, emailContactType)
                put(AFLD.formAuthToken, token)
                put(AFLD.verifyCode, code)
                client?.trim()?.takeIf { it.isNotEmpty() }?.let { put(AFLD.client, it) }
                persona?.trim()?.takeIf { it.isNotEmpty() }?.let { put(AFLD.persona, it) }
                personaSuffix?.trim()?.takeIf { it.isNotEmpty() }?.let { put(AFLD.personaSuffix, it) }
                putSite(site, acknowledged)
            },
        )[EP.results].toJsonMapOrEmpty()
        return results[AFLD.userId].toOptLong() ?: error("The server did not return a user id.")
    }

    /**
     * Mails a code for claiming the account [email], [client] and `persona` name (issue #751); [personaTyped]
     * is the persona as typed (`admin`, `member B`), split here by the kernel's rule. Always answers as a
     * success -- the mail says whether anything matched -- so the caller shows the same "code sent" either way.
     */
    suspend fun sendClaimCode(email: String, client: String, personaTyped: String, token: String) {
        val (persona, personaSuffix) = PERSONA.splitTyped(personaTyped)
        Http.sendApi("POST", AEP.claimSendVerify, claimBody(email, client, persona, personaSuffix, token))
    }

    /** Claims the named account with the mailed [code]: registers it if unclaimed, and signs in as it either way. */
    suspend fun claimAccount(email: String, client: String, personaTyped: String, token: String, code: String): UserProfile {
        val (persona, personaSuffix) = PERSONA.splitTyped(personaTyped)
        return userFrom(Http.sendApi("POST", AEP.claimAccount, claimBody(email, client, persona, personaSuffix, token) + (AFLD.verifyCode to code)))
    }

    private fun claimBody(email: String, client: String, persona: String, personaSuffix: String, token: String): Map<String, Any?> = buildMap {
        put(AFLD.contactAddress, email)
        client.trim().takeIf { it.isNotEmpty() }?.let { put(AFLD.client, it) }
        put(AFLD.persona, persona)
        personaSuffix.takeIf { it.isNotEmpty() }?.let { put(AFLD.personaSuffix, it) }
        put(AFLD.formAuthToken, token)
    }

    /** What an invitation link is for (issue #751), without accepting it: the invited address, client, persona. */
    suspend fun previewInvitation(token: String): InvitationInfo =
        invitationInfoFrom(Http.sendApi("POST", AEP.invitationPreview, mapOf(AFLD.invitationToken to token))[EP.results].toJsonMapOrEmpty())

    /** Accepts an invitation: registers the invited user and signs this browser in as it (the session cookie is written). */
    suspend fun acceptInvitation(token: String): UserProfile =
        userFrom(Http.sendApi("POST", AEP.invitationAccept, mapOf(AFLD.invitationToken to token)))

    /**
     * Finishes registration, which logs the user in. No username (the frontend doesn't use them); [password] is
     * optional -- login by code works without one -- and when given, the account has it from the outset.
     */
    suspend fun finishRegistration(
        userId: Long, token: String, code: String, password: String? = null,
        isEntity: Boolean = false, name: String? = null,
    ): UserProfile =
        userFrom(
            Http.sendApi(
                "PUT", AEP.setLoginData,
                buildMap {
                    put(AFLD.userId, userId)
                    put(AFLD.formAuthToken, token)
                    put(AFLD.verifyCode, code)
                    if (!password.isNullOrEmpty()) put(AFLD.password, password)
                    // Only sent when registering a business account, so a personal registration is unchanged.
                    if (isEntity) put(AFLD.isEntity, true)
                    if (!name.isNullOrEmpty()) put(AFLD.name, name)
                },
            ),
        )

    /**
     * Logs a returning user in by verification code. A member site's page names its [site] (issue #2006): the person is
     * signed in as their user in its client, which they get when they have none, with [acknowledged] for a shared demo
     * space, unless the site is for its client's existing users alone (issue #2145).
     */
    suspend fun loginByCode(
        loginId: String, token: String, code: String, site: String? = null, acknowledged: Boolean = false,
    ): UserProfile =
        userFrom(
            Http.sendApi(
                "POST", AEP.loginByCode,
                buildMap {
                    put(AFLD.loginId, loginId)
                    put(AFLD.formAuthToken, token)
                    put(AFLD.verifyCode, code)
                    putSite(site, acknowledged)
                },
            ),
        )

    /**
     * Logs in with [email] and the [code] [sendVerifyNewContact] mailed, registering the address first when it has no account
     * (issue #2120). A person with no name yet takes [name]. A member site's page names its [site], whose client the person lands in
     * either way, with [acknowledged] for a shared demo space.
     */
    suspend fun loginOrRegister(
        email: String, token: String, code: String, name: String? = null, site: String? = null, acknowledged: Boolean = false,
    ): UserProfile =
        userFrom(
            Http.sendApi(
                "POST", AEP.loginOrRegister,
                buildMap {
                    put(AFLD.contactAddress, email)
                    put(AFLD.formAuthToken, token)
                    put(AFLD.verifyCode, code)
                    if (!name.isNullOrEmpty()) put(AFLD.name, name)
                    putSite(site, acknowledged)
                },
            ),
        )

    /** A member site's fields, sent only when a [site] is named. */
    private fun MutableMap<String, Any?>.putSite(site: String?, acknowledged: Boolean = false) {
        val name = site?.trim()?.takeIf { it.isNotEmpty() } ?: return
        put(AFLD.site, name)
        if (acknowledged) put(AFLD.acknowledged, true)
    }

    /**
     * Logs in with the Google ID token Google's sign-in handed the browser. The backend verifies it and links
     * the Google identity to a local account (creating one on a first sign-in), so this one call covers both
     * registering and returning -- there is no separate "register with Google" path.
     */
    suspend fun loginByGoogle(credential: String): UserProfile =
        userFrom(Http.sendApi("POST", AEP.loginByGoogle, mapOf(AFLD.googleCredential to credential)))

    /**
     * Signs in as the guest [guestId] names (issues #1993, #1995): the ID is the whole credential, so this makes the guest
     * the first time and signs back in to it after. Refused where guests are not offered, to a caller already signed in,
     * and for a guest that has ended. Answers whether it made the guest (issue #2041).
     */
    suspend fun signInAsGuest(guestId: String): Boolean {
        val envelope = Http.sendApi("POST", AEP.guestSignIn, mapOf(AFLD.guestId to guestId))
        userFrom(envelope)
        // Whether the sign-in made the guest (issue #2041), so the page can tell a new guest from one signing back in.
        return envelope[EP.results].toJsonMapOrEmpty()[AFLD.guestMade] == true
    }

    /** Logs a returning user in by password (familiar devices only; failure raises the opaque message). */
    suspend fun loginByPassword(loginId: String, password: String): UserProfile =
        userFrom(Http.sendApi("POST", AEP.loginByPassword, mapOf(AFLD.loginId to loginId, AFLD.password to password)))

    /**
     * Sets or changes the user's password, verified by an emailed code. This *is* a code login: the backend
     * also logs the user in and makes the device familiar, so the new password is usable from this browser
     * next time. Used both by the login flow (log in and set a password in one step) and by the profile page.
     */
    suspend fun setPassword(loginId: String, password: String, token: String, code: String): UserProfile =
        userFrom(
            Http.sendApi(
                "PUT", AEP.setPassword,
                mapOf(
                    AFLD.loginId to loginId, AFLD.password to password,
                    AFLD.formAuthToken to token, AFLD.verifyCode to code,
                ),
            ),
        )

    /** Clears the session cookie. */
    suspend fun logout() {
        Http.getApi(AEP.logout)
    }

    /**
     * Becomes another of the signed-in person's users (issue #749): the backend issues a fresh session as
     * [userId], so the caller should then reload the app -- a client change re-fetches every per-caller
     * surface, the same way a `becomeUser` does. Refused unless the user is a registered, enabled user of the
     * caller's own identity.
     */
    suspend fun switchUser(userId: Long): UserProfile =
        userFrom(Http.sendApi("POST", AEP.switchUser, mapOf(AFLD.userId to userId)))

    /**
     * Becomes the signed-in person's user in [client] (issue #1110) -- their default there -- completing as
     * [switchUser] does: for a surface that names a client rather than a user, such as the self-serve client a person
     * made (issue #1228). Refused unless the person has a registered, enabled user there.
     */
    suspend fun switchClient(client: String): UserProfile =
        userFrom(Http.sendApi("POST", AEP.switchClient, mapOf(AFLD.client to client)))

    /**
     * Leaves the sandbox the caller is in for [userId], another of their users outside every sandbox (issue #1197),
     * completing as [switchUser] does. Not gated by role, so it works for a sandbox user acting with none.
     */
    suspend fun leaveSandbox(userId: Long): UserProfile =
        userFrom(Http.sendApi("POST", AEP.leaveSandbox, mapOf(AFLD.userId to userId)))

    /**
     * Opens the caller's client's sandbox (issues #929, #931): the backend issues a fresh session as the person's
     * own user there, created on first use -- so, as after [switchUser], the caller then reloads the app.
     */
    suspend fun openSandbox(): UserProfile = userFrom(Http.sendApi("POST", AEP.openSandbox, emptyMap()))

    /** Chooses which of the person's users their address logs in as (issue #749); returns the refreshed list. */
    suspend fun setDefaultUser(userId: Long): List<UserChoice> =
        userChoicesFrom(Http.sendApi("POST", AEP.setDefaultUser, mapOf(AFLD.userId to userId))[EP.results].toJsonMapOrEmpty()[AFLD.users])

    /**
     * Permanently removes [userId], one of the person's own `public` users (issue #752); returns who the
     * session acts as afterward, which is another user when the removed one was the acting user -- the caller
     * then reloads, as after a switch.
     */
    suspend fun removePublicUser(userId: Long): UserProfile =
        userFrom(Http.sendApi("POST", AEP.removePublicUser, mapOf(AFLD.userId to userId)))

    /** The users the signed-in person may act as (issue #749); the shell config carries the same list. */
    suspend fun fetchUsers(): List<UserChoice> =
        userChoicesFrom(Http.getApi(AEP.selfUsers)[EP.results].toJsonMapOrEmpty()[AFLD.users])

    /**
     * Dev convenience: when the config's `codeReadBack` says so, reads the verification code back from the captured
     * email for [email] (much as `AuthFlowTest` does), so a login/registration can be completed locally without real
     * mail. Returns null when the endpoint isn't served (a real deployment, or a caller without test access) or no
     * code is found.
     */
    suspend fun fetchDevCode(email: String): String? {
        val results = Http.getApiResult(TEP.simulatedEmails).valueOrNull() ?: return null
        val emails = results[EP.results].toJsonMapOrEmpty()[TSE.emails].toJsonListOfMaps()
        val text = emails.firstOrNull { it[TSE.to] == email }?.get(TSE.text) as? String
        return text?.let { verifyCodeInMail(it) }
    }

    private fun userFrom(response: Map<String, Any?>): UserProfile =
        UserProfile.fromUserInfo(response[EP.results].toJsonMapOrEmpty())
}

/**
 * The `UserChoice`s in a `users` list as the backend serves it (issue #749), read by the kernel's own
 * `UserChoice.fromInfo` so the two sides cannot disagree about the shape; an entry without an id is dropped.
 * Pure, covered by `jsNodeTest`.
 */
fun userChoicesFrom(raw: Any?): List<UserChoice> = raw.toJsonListOfMaps().mapNotNull { UserChoice.fromInfo(it) }
