package com.dynamicruntime.webapp

import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.user.AERR
import com.dynamicruntime.common.user.GUEST
import com.dynamicruntime.common.user.guestIdOf
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import react.FC
import react.Props
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.h1
import react.dom.html.ReactHTML.p
import react.useEffect
import react.useState
import web.cssom.ClassName

/** Coroutine scope for the guest page's backend calls. */
private val guestScope = MainScope()

/**
 * What a guest is (issue #1995): the ID they come back with, and when the account ends, in the client's zone. From the
 * home config ([HomeConfig.guest]); null for anyone who is not a guest's user.
 *
 * Theme: #GUEST.
 */
data class GuestFacts(val guestId: String, val endsAt: String?)

/** The [GuestFacts] in a home config's state (`guestId`, `guestExpiresAt`), or null for a caller who is not a guest. */
fun guestFactsFrom(guestId: Any?, expiresAt: Any?): GuestFacts? =
    (guestId as? String)?.ifBlank { null }?.let { GuestFacts(it, (expiresAt as? String)?.ifBlank { null }) }

/** The guest chip's popover (issue #1995): that the account is temporary, when it ends, and what a guest can't do. */
fun guestNoteText(guest: GuestFacts, ends: (String) -> String = { formatTimestamp(it) }): String =
    "This is a temporary guest account, ${guest.guestId}. " +
        (guest.endsAt?.let { "It ends on ${ends(it)}, when its sign-in stops working. " } ?: "") +
        "Anyone who enters the guest ID gets this account. Guests can't invite people, create API keys, or upload files."

/** What a guest is told where an API key would be made (issue #1995). */
const val guestNoApiKeys = "Guest accounts can't have API keys. Register with your email address to make one."

/** What a guest is told where a file would be uploaded (issue #1995). */
const val guestNoUploads = "Guest accounts can't upload files. Register with your email address to upload one."

/** The guest ID's rule, as the `auth` file's `error.guestIdInvalid` says it until the copy arrives. */
const val guestIdRule = "A guest ID is 3 to 40 letters, digits, hyphens, or underscores."

/**
 * What is wrong with a typed guest ID -- [rule], the copy's words for the rule -- or null when nothing is yet: by the
 * kernel's rule ([guestIdOf]), the one the server applies. An ID still too short is not wrong yet when typing more would
 * make it one, since the person has not finished; Continue waits for it instead. An empty field has nothing to correct.
 */
fun guestIdProblem(typed: String, rule: String = guestIdRule): String? {
    val id = typed.trim()
    if (id.isEmpty() || guestIdOf(id) != null) return null
    val stillTyping = id.length < GUEST.idMinLength && guestIdOf(id.padEnd(GUEST.idMinLength, 'a')) != null
    return if (stillTyping) null else rule
}

/**
 * Continuing as a guest (issue #1995): a guest ID and nothing else, which makes the guest the first time and signs back
 * in to it after (issue #1993). The warning says the ID is the whole credential, since anyone who types it gets the
 * account. Reached from the login and register pages and the home page's guest card, where the deployment offers
 * guests; elsewhere it says they are not offered, and points to registering.
 *
 * Theme: #GUEST.
 */
val GuestSignIn = FC<Props> {
    var config by useState<AuthConfig?>(null)
    var copy by useState(Copy.empty)
    var guestId by useState("")
    var error by useState<DisplayError?>(null)
    var busy by useState(false)

    val generation = useRefreshGeneration()
    useEffect(generation) {
        guestScope.launch {
            try {
                val c = AuthApi.fetchConfig()
                config = c
                copy = fetchCopyWithRetry(c.fragment) { apiResult { AuthApi.fetchConfig().fragment }.valueOrNull() }
            } catch (e: Throwable) {
                error = userFacingError(e)
            }
        }
    }

    fun t(key: String, dflt: String): String = copy.t(GUESTW.ns, key, dflt)

    fun submit() {
        busy = true
        error = null
        guestScope.launch {
            try {
                AuthApi.signInAsGuest(guestId.trim())
                navigate(emptyList())
            } catch (e: Throwable) {
                error = userFacingError(e)
            } finally {
                busy = false
            }
        }
    }

    div {
        className = ClassName("card")
        h1 { +t("title", "Continue as a guest") }
        error?.let { errorText(it) }
        val cfg = config
        when {
            cfg == null -> {}
            !cfg.features.guestSignIn -> p {
                className = ClassName("subtitle")
                // The server's own words for its refusal (the `auth` file's errors), so a deployment rewords both at once.
                +copy.t(AERR.ns, AERR.guestSignInOff, "Guest accounts are not offered here. Please register with your email address.")
            }
            // Signed in already: the server refuses a guest sign-in until they log out, so say so rather than offer it.
            cfg.user.isLoggedIn -> p {
                className = ClassName("subtitle")
                +copy.t(AERR.ns, AERR.guestSignedIn, "You are already signed in. Log out first to continue as a guest.")
            }
            else -> {
                // The deployment's word above it all, as the sign-in pages' intro (issue #2040): that it is a
                // demonstration, on a reference deployment. Empty as shipped.
                copy.opt(GUESTW.ns, "notice")?.takeIf { it.isNotBlank() }?.let { notice ->
                    div {
                        className = ClassName("heads-up auth-intro")
                        Markdown { source = notice }
                    }
                }
                p {
                    className = ClassName("subtitle")
                    +t("intro", "Try this site without an email address. Choose a guest ID, and enter the same ID again to come back.")
                }
                // What a guest gives the site (issue #2040): nothing.
                p {
                    className = ClassName("subtitle privacy-promise")
                    +t("privacy", "We ask for nothing: no email, no name. Your guest ID is all there is.")
                }
                p {
                    // A heads-up (issue #1904): the one thing to know before choosing an ID.
                    className = ClassName("heads-up")
                    +t("warning", "Anyone who enters this ID gets this account. For an account only you can use, register with your email.")
                }
                textField(t("idLabel", "Guest ID"), guestId, disabled = busy, maxLength = GUEST.idMaxLength) { guestId = it }
                val problem = guestIdProblem(guestId, copy.t(AERR.ns, AERR.guestIdInvalid, guestIdRule))
                if (problem != null) {
                    p { className = ClassName("error-text"); +problem }
                } else {
                    p {
                        className = ClassName("type-hint")
                        +t("idHelp", "3 to 40 letters, digits, hyphens, or underscores. Capitals don't matter.")
                    }
                }
                div {
                    className = ClassName("row")
                    Button {
                        type = "primary"
                        loading = busy
                        disabled = guestIdOf(guestId) == null
                        onClick = { submit() }
                        +t("submit", "Continue")
                    }
                }
            }
        }
        div {
            className = ClassName("row")
            Button {
                type = "link"
                onClick = { navigate(listOf("page" to HMENU.pageLogin)) }
                +copy.t("menu", "login", "Log in")
            }
            if (cfg?.features?.registration == true) {
                Button {
                    type = "link"
                    onClick = { navigate(listOf("page" to HMENU.pageRegister)) }
                    +copy.t("menu", "register", "Register")
                }
            }
        }
    }
}

/** The `auth` file's guest namespace (issue #1995), and the key of the way to the guest page from the sign-in pages. */
@Suppress("ConstPropertyName")
object GUESTW {
    const val ns = "guest"
    const val link = "link"
}
