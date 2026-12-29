package com.dynamicruntime.webapp

import com.dynamicruntime.common.annotation.KdrPrivate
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
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.util.evalTemplate
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlin.time.Instant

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
        "Anyone who enters the guest ID gets this account. Guests can't invite people, create API keys, or " +
        "attach files to forms."

/** What a guest is told where an API key would be made (issue #1995). */
const val guestNoApiKeys = "Guest accounts can't have API keys. Register with your email address to make one."

/**
 * What a guest is told where a form would take a file (issue #1995). Not "can't upload files": a guest may upload the
 * images of a client of their own, its icon and brand mark among them (issue #2153).
 */
const val guestNoUploads = "Guest accounts can't attach files to forms. Register with your email address to attach one."

/** The guest polish's numbers (issue #2041). */
@Suppress("ConstPropertyName")
object GUESTK {
    /** From how many days before a guest's account ends, by the calendar, the bar's chip says when it ends. */
    const val endingDays = 3
}

/**
 * The `home` file's guest namespace (issue #2041): the bar's chip, its words in the account's last days, and the question
 * before a guest logs out from the bar. `${days}` and `${guestId}` are filled in ([GUESTW.daysParam], [GUESTW.idParam]).
 */
@Suppress("ConstPropertyName")
object GBAR {
    const val ns = "guest"
    const val chip = "chip"
    const val endsToday = "endsToday"
    const val endsTomorrow = "endsTomorrow"
    const val endsInDays = "endsInDays"
    const val logout = "logout"
}

/** The words a picked guest ID is made of (issue #2041): plain, easy to read and type, none of them unkind. */
val guestIdWords: List<String> = listOf(
    "amber", "brisk", "calm", "clever", "dusty", "eager", "gentle", "glad", "golden", "jolly", "keen", "lucky", "mellow",
    "merry", "misty", "noble", "quiet", "rapid", "rosy", "silver", "sunny", "swift", "tidy", "witty",
)
val guestIdNouns: List<String> = listOf(
    "badger", "beacon", "cedar", "comet", "falcon", "fern", "harbor", "heron", "lantern", "maple", "meadow", "otter",
    "pebble", "pine", "raven", "river", "robin", "sparrow", "thistle", "willow",
)

/**
 * A guest ID picked for the person (issue #2041): a word, a noun, and four digits, `calm-otter-4821` -- readable, and with
 * some four million of them, unlikely to be anyone else's, as a common ID such as `test` is. Made from [random], which a
 * test fixes. It always passes the kernel's rule ([guestIdOf]).
 */
fun pickGuestId(random: kotlin.random.Random = kotlin.random.Random): String =
    "${guestIdWords.random(random)}-${guestIdNouns.random(random)}-${random.nextInt(1000, 10_000)}"

/**
 * What the guest page's field holds as the page opens (issue #2154): an ID picked for a new guest, who then has only to
 * continue, and nothing for one who is [returning], whose ID is theirs to enter -- a new one there would make them another
 * account.
 */
fun openingGuestId(returning: Boolean): String = if (returning) "" else pickGuestId()

/**
 * A guest line from the copy (issue #2041): [template], a copy value, with [data] filled into its `${...}` places --
 * or [dflt], the app's own words, when the copy has none or its template fails (a deployment's overlay naming a value
 * that is not there), as the grid's guide leaves out a group that fails.
 */
fun guestWords(template: String?, data: Map<String, Any?>, dflt: String): String {
    val text = template?.trim()?.ifEmpty { null } ?: return dflt
    return try {
        text.evalTemplate(data)
    } catch (_: KdrException) {
        dflt
    }
}

/**
 * What the page a guest lands on says once, after signing in (issue #2041), in [copy] (the `auth` file's): a new guest's
 * account was made; a returning one is welcomed back -- and told that if they did not use this ID before, it is somebody
 * else's account, since anyone who types an ID gets it.
 */
fun guestWelcomeText(made: Boolean, guestId: String, copy: Copy = Copy.empty): String =
    guestWords(
        copy.opt(GUESTW.ns, if (made) GUESTW.made else GUESTW.back), mapOf(GUESTW.idParam to guestId),
        if (made) {
            "New guest account made: $guestId. Enter this guest ID again to come back."
        } else {
            "Welcome back, $guestId. If you have not used this guest ID before, this is somebody else's account: anyone " +
                "who enters an ID gets it. Log out, and choose another."
        },
    )

/**
 * The line a guest's sign-in leaves for the page it lands on (issue #2041), the word that closes it, and the guest it is
 * for: shown only while the shell describes that guest ([isFor]), so logging out takes it away.
 */
data class GuestWelcomeNote(val text: String, val dismiss: String, val guestId: String) {
    /**
     * Whether the line is for the caller the shell describes as guest [guestNow] (null for one who is no guest, and until
     * the shell has been told): only the guest it was written for. Home is not drawn afresh when a guest logs out from
     * it, so without this the line would stay on screen for whoever is there next.
     */
    fun isFor(guestNow: String?): Boolean = guestNow == guestId
}

/** The one line a guest's sign-in leaves for the page it lands on (issue #2041), taken once by [Home]. */
object GuestWelcome {
    @KdrPrivate
    var pending: GuestWelcomeNote? = null

    fun leave(note: GuestWelcomeNote) {
        pending = note
    }

    /** The line, once: a second take, or a later visit to the page, finds none. */
    fun take(): GuestWelcomeNote? = pending.also { pending = null }
}

/**
 * What a guest is asked before logging out (issue #2041): that the guest ID is how they come back. [template] is the
 * copy's words, the bar's (`home` file, [GBAR.logout]) or Profile's (`profile.logoutGuest`).
 */
fun guestLogoutText(guestId: String, template: String? = null): String =
    guestWords(
        template, mapOf(GUESTW.idParam to guestId),
        "You'll need your guest ID, $guestId, to come back: it is the only way in. Log out?",
    )

/**
 * How many days are left before a guest's account ends (issue #2041), by the calendar in [zone] -- 0 on its last day,
 * 1 the day before -- when that is at most [GUESTK.endingDays]; null before then, or with no end. The bar's chip says
 * when it ends in those days ([guestChipLabel]), and takes its warning look from them.
 */
fun guestEndingDays(endsAt: Instant?, now: Instant, zone: String = DisplayZone.current): Int? {
    endsAt ?: return null
    val days = LocalDate.parse(zonedDay(now, zone)).daysUntil(LocalDate.parse(zonedDay(endsAt, zone)))
    return if (days > GUESTK.endingDays) null else days.coerceAtLeast(0)
}

/**
 * The bar's guest chip's words (issue #2041) in [copy] (the `home` file's): "Guest", and in the account's last days
 * ([guestEndingDays]) when it ends -- "Guest · ends in 3 days", "Guest · ends tomorrow", "Guest · ends today" -- so a
 * guest sees it coming with no mail to warn them.
 */
fun guestChipLabel(endingDays: Int?, copy: Copy = Copy.empty): String {
    val data = mapOf(GUESTW.daysParam to endingDays)
    return when (endingDays) {
        null -> copy.t(GBAR.ns, GBAR.chip, "Guest")
        0 -> guestWords(copy.opt(GBAR.ns, GBAR.endsToday), data, "Guest · ends today")
        1 -> guestWords(copy.opt(GBAR.ns, GBAR.endsTomorrow), data, "Guest · ends tomorrow")
        else -> guestWords(copy.opt(GBAR.ns, GBAR.endsInDays), data, "Guest · ends in $endingDays days")
    }
}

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
 * The hint under the guest ID's field while nothing is wrong with what is [typed] ([guestIdProblem]): the [rule] while the
 * ID is too short to continue with, so a disabled Continue is explained, and [help] otherwise.
 */
fun guestIdHint(typed: String, help: String, rule: String = guestIdRule): String =
    if (typed.isNotBlank() && guestIdOf(typed) == null) rule else help

/**
 * Continuing as a guest (issue #1995): a guest ID and nothing else, which makes the guest the first time and signs back
 * in to it after (issue #1993). The page opens with an ID filled in ([pickGuestId]), so a new guest has only to continue,
 * and says two things (issue #2154): to save the ID, since it is the whole credential, and what a guest can't do. Reached
 * from the login and register pages and the home page's guest card, where the deployment offers guests; elsewhere it says
 * they are not offered, and points to registering.
 *
 * Theme: #GUEST.
 */
val GuestSignIn = FC<Props> {
    var config by useState<AuthConfig?>(null)
    var copy by useState(Copy.empty)
    // Whether the person came to sign back in (issue #2154), from the login page's "Have a guest ID?": theirs to enter, so
    // the page fills none in. Read once, as the page opens.
    val (returning) = useState { routeParams()[HP.returning] != null }
    // Filled in as the page opens (issue #2154), so Continue is the only step for a new guest.
    var guestId by useState { openingGuestId(returning) }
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
                val made = AuthApi.signInAsGuest(guestId.trim())
                // Said once, on the page the guest lands on (issue #2041).
                guestIdOf(guestId)?.let { id ->
                    GuestWelcome.leave(GuestWelcomeNote(guestWelcomeText(made, id, copy), t("dismiss", "Dismiss"), id))
                }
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
                // The deployment's word above it all, as the sign-in pages' intro is (issue #2040). Empty as shipped, and on a
                // reference deployment, whose band says it is a demonstration (issue #2154).
                copy.opt(GUESTW.ns, "notice")?.takeIf { it.isNotBlank() }?.let { notice ->
                    div {
                        className = ClassName("heads-up auth-intro")
                        Markdown { source = notice }
                    }
                }
                p {
                    className = ClassName("subtitle")
                    +t("limits", "We ask for no email and no name. Guests can't invite people, create API keys, or attach files to forms.")
                }
                div {
                    // On a phone the field goes under its label, wide enough to read the whole ID the person is told to save.
                    className = ClassName("guest-id-field")
                    textField(t("idLabel", "Guest ID"), guestId, disabled = busy, maxLength = GUEST.idMaxLength) { guestId = it }
                }
                div {
                    className = ClassName("row")
                    // Another readable ID hard to guess (issue #2041), rather than a common one others share.
                    // Not for whoever is coming back: a picked ID would make them another account.
                    if (!returning) {
                        Button {
                            type = "link"
                            disabled = busy
                            onClick = { guestId = pickGuestId() }
                            +t("pick", "Pick another")
                        }
                    }
                    if (guestIdOf(guestId) != null) {
                        CopyButton {
                            text = guestId.trim()
                            label = t("copyLabel", "Copy the guest ID")
                        }
                    }
                }
                val rule = copy.t(AERR.ns, AERR.guestIdInvalid, guestIdRule)
                val problem = guestIdProblem(guestId, rule)
                if (problem != null) {
                    p { className = ClassName("error-text"); +problem }
                } else {
                    val help = if (returning) {
                        t("idHelpReturning", "Enter the guest ID you used before.")
                    } else {
                        t("idHelp", "Or type one of your own. To come back to an account you had before, enter its ID.")
                    }
                    p { className = ClassName("type-hint"); +guestIdHint(guestId, help, rule) }
                }
                // The one thing to know before going on, so a heads-up (issue #1904): the ID is the whole credential. Whoever
                // is coming back has done it already.
                if (!returning) {
                    p {
                        className = ClassName("heads-up")
                        +t("keep", "Save this ID. It is the only way back to this account, and anyone who enters it gets the account too.")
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

    /** On the login page (issue #2041): the line for a returning guest, and its link to the guest page. */
    const val returning = "returning"
    const val returningLink = "returningLink"

    /** The line a guest lands on (issue #2041): a new guest's, and a returning one's. */
    const val made = "made"
    const val back = "back"

    /** The guest ID, in the guest lines' templates (issue #2041): `${guestId}`. */
    const val idParam = "guestId"

    /** The days left, in the chip's ending words (issue #2041): `${days}`. */
    const val daysParam = "days"
}
