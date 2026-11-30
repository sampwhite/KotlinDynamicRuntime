package com.dynamicruntime.webapp

import react.createContext
import react.use
import react.useRef

/**
 * The app-wide **refresh generation** (issue #115): a counter [App] bumps whenever the user does something that
 * could change how the UI should render -- cross-page navigation, or a state mutation (sign-in, sign-out, a
 * password change). Config-fetching components read [useRefreshGeneration] as a `useEffect` dependency, so a
 * bump re-triggers their UI-config calls, and they pick up any change.
 *
 * This is the one trigger that replaces the ad-hoc ones the app grew: a widget re-fetching its own config on
 * mount, plus hand-rolled re-reads after a mutation (the [AppBar] used to re-fetch the auth config by hand
 * after logout, precisely because navigating home might be a no-op that tells nobody). A
 * state-mutating handler now just calls [useRefreshBump]'s function, and every mounted consumer re-reads --
 * including a mutation that does not navigate, or navigates to the page already shown.
 *
 * The calls are inexpensive by design, so bumping liberally is the point (issue #113): a bump that changed nothing
 * costs a re-fetch, not a visible change.
 */
class RefreshBus(val generation: Int, val revisit: Int = 0, val polls: Int = 0, val bump: () -> Unit)

/**
 * How many times the idle poll has fired (issues #146, #1372): its own count, apart from the [RefreshBus.generation],
 * because a poll re-reads only the shell's **polled** configs (`KdrEndpoint.polled`: the app and home UI-configs) --
 * enough to notice a session that ended or a new deployment, while no page re-reads its rows with nobody there, and
 * a tab left open renews no session. A consumer whose effect reads polled endpoints alone adds it to the effect's
 * keys beside the generation; one that reads anything else must not.
 */
fun useIdlePolls(): Int = use(RefreshContext).polls

/** The idle polls [App] is rendering, for [HomeApi.fetchConfig]'s sharing, as [refreshGenerationNow] is. */
var idlePollsNow: Int = 0
    internal set

/**
 * The generation [App] is rendering, for a fetch helper that is not a component and so cannot read the context
 * (issue #1313). [HomeApi.fetchConfig] shares one request among the consumers that re-read on the same generation;
 * a later generation -- a sign-in, a save -- never joins a request started before it, so it is never handed an
 * answer from before the change. Written by [App] as it renders, which is before any consumer's effect runs.
 */
var refreshGenerationNow: Int = 0
    internal set

/** The context carrying the [RefreshBus]; [App] is the sole provider. The default is inert (generation 0, a
 *  no-op bump) and applies only to a consumer rendered outside the provider, which nothing is. */
val RefreshContext = createContext(RefreshBus(0) {})

/** The current refresh generation. Use it as a `useEffect` dependency on a config fetch so a bump re-runs it. */
fun useRefreshGeneration(): Int = use(RefreshContext).generation

/**
 * How many times the page on screen has been chosen again from the menu (issues #565, #1315): an **explicit**
 * navigation to where the reader already is, which history never produces. A listing reads it as a `useEffect`
 * dependency and starts over on a change -- the first batch, no search, fresh rows -- since the menu's link names
 * the bare page; Back and Forward restore instead, because they never change it. Compare against the value seen at
 * mount ([useRevisitSinceMount]), not against zero.
 */
fun useRevisit(): Int = use(RefreshContext).revisit

/** How many times the menu has re-chosen this page since it mounted: [useRevisit] past its value at mount. */
fun useRevisitSinceMount(): Int {
    val now = useRevisit()
    val atMount = useRef(now)
    return now - (atMount.current ?: now)
}

/** Triggers an app-wide refresh: bumps the generation so every mounted config consumer re-fetches. */
fun useRefreshBump(): () -> Unit = use(RefreshContext).bump

/**
 * After a **same-person session change** (issue #1015) -- a switch to another of the person's users (#749), opening
 * or leaving a sandbox (#931), accepting an invitation, removing the user the session acts as: go to [to] (home when
 * empty) and [bump], the way a login completes. No page reload: every per-caller surface either re-reads on the
 * bump -- the shell, the menu, the users list, the sandbox chip -- or fetches when it mounts, and navigating away
 * unmounts the page that was showing. The bump covers the move that changes no address (already home), which tells
 * nobody. A reload stays for picking up a newly deployed web app, which the next navigation does on its own.
 *
 * **A read that a config decides waits for the new caller's config.** The bump arrives while the page still holds the
 * old caller's config, so a read keyed on the generation is made as the new caller from what the old one was offered:
 * an administrator's drafts read, made as the editor just switched to, is refused. Such a read keys on the generation
 * its config was read at instead -- Home's live cards and the public home's demos ([useCardRead]).
 */
fun afterSessionChange(bump: () -> Unit, to: List<Pair<String, String>> = emptyList()) {
    sessionChangedHere = true
    // What one caller was shown of a user field's users is never another's (issue #1937).
    UserNameCache.clear()
    navigate(to)
    bump()
}

/**
 * Whether this tab changed its own session since the app bar last read the shell config (issue #1547): set by
 * [afterSessionChange], read and cleared by [takeSessionChangedHere]. What tells a user change made here -- which lands
 * where its caller sends it -- from one made in another tab, which sends this tab home ([callerLeft]).
 */
private var sessionChangedHere = false

/** Whether this tab changed its own session since the last call; clears it. */
fun takeSessionChangedHere(): Boolean = sessionChangedHere.also { sessionChangedHere = false }
