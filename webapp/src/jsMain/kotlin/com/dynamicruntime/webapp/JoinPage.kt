package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.joinedName
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import react.ChildrenBuilder
import react.FC
import react.Props
import react.dom.html.ReactHTML.a
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.h1
import react.dom.html.ReactHTML.h2
import react.dom.html.ReactHTML.label
import react.dom.html.ReactHTML.li
import react.dom.html.ReactHTML.p
import react.dom.html.ReactHTML.span
import react.dom.html.ReactHTML.strong
import react.dom.html.ReactHTML.ul
import react.useEffect
import react.useState
import web.cssom.ClassName

private val joinScope = MainScope()

/**
 * Joining a demo client (issue #1248), at `/wa/join/<client>`: what the client is, the roles it may be joined as,
 * and -- before any of them -- what joining a shared space means, which the visitor acknowledges before a join is
 * offered, once per client: a visitor who has joined it as one role is not asked again for another (issue #1410).
 * Joining moves the session to the new user and the page home in that client; a role already joined offers to open it
 * instead. The endpoint is the authority: where joining is not offered, or for a caller not in `public`, its refusal
 * is what the page shows.
 */
val JoinPage = FC<Props> {
    val client = routeParams()[HP.client]
    var joinable by useState<List<JoinableView>?>(null)
    var error by useState<DisplayError?>(null)
    var acknowledged by useState(false)
    var busy by useState(false)
    var joinError by useState<DisplayError?>(null)
    // The name the other visitors see (issue #2039): the person's own to start with, read from who is signed in.
    var name by useState<String?>(null)
    val generation = useRefreshGeneration()
    val bump = useRefreshBump()

    // An acknowledgment is of one client's disclosure: another client's page asks again.
    useEffect(client) {
        acknowledged = false
        joinError = null
    }

    useEffect(generation) {
        error = null
        joinScope.launch {
            try {
                joinable = JoinApi.joinable()
                if (name == null) name = apiResult { AuthApi.fetchConfig() }.valueOrNull()?.user?.name?.trim().orEmpty()
            } catch (e: Throwable) {
                error = userFacingError(e)
            }
        }
    }

    fun act(work: suspend () -> Unit) {
        busy = true
        joinError = null
        joinScope.launch {
            try {
                work()
                afterSessionChange(bump)
            } catch (e: Throwable) {
                joinError = userFacingError(e)
                // The caller's standing may have changed since the page read it -- a user of theirs disabled or deleted
                // by an administrator -- and a refusal is the sign: re-read it, so the page offers what the endpoint
                // will now accept (the acknowledgment's checkbox among it, issue #1410).
                runCatching { JoinApi.joinable() }.onSuccess { joinable = it }
            } finally {
                busy = false
            }
        }
    }

    div {
        className = ClassName("card")
        val view = joinable?.firstOrNull { it.client == client }
        when {
            error != null -> {
                h1 { +"Join a demo" }
                errorText("Couldn't read the demo clients.", error!!)
            }
            joinable == null -> p { className = ClassName("subtitle"); +"Loading…" }
            view == null -> {
                h1 { +"Join a demo" }
                p { +(if (client == null) "No demo client was named." else "'$client' is not a demo client you can join here.") }
                val others = joinable.orEmpty()
                if (others.isNotEmpty()) {
                    p { +"These are:" }
                    ul { for (other in others) li { a { href = joinHref(other.client); +other.name } } }
                }
            }
            else -> {
                h1 { +"Join ${view.name}" }
                view.description?.let { p { className = ClassName("subtitle"); +it } }
                div {
                    className = ClassName("join-disclosure")
                    asDynamic()["role"] = "note"
                    h2 { +"Before you join" }
                    for (paragraph in joinDisclosure(view)) p { +paragraph }
                    if (view.joined) {
                        p { className = ClassName("subtitle"); +joinAcknowledgedBefore(view) }
                    } else {
                        label {
                            className = ClassName("join-acknowledge")
                            Checkbox {
                                checked = acknowledged
                                disabled = busy
                                onChange = { e -> acknowledged = e.target.checked == true }
                            }
                            +" $joinAcknowledgment"
                        }
                    }
                }
                // A visitor is shown to the others by a name, never an address (issue #2039): asked for here, kept as
                // the joined user's name. Theme: #VPRIV.
                if (view.roles.any { it.userId == null && !it.removed }) {
                    textField("Your name in ${view.name}", name.orEmpty(), disabled = busy, maxLength = 100) { name = it }
                    p { className = ClassName("type-hint"); +joinNameHint(view) }
                }
                h2 { +"Join as" }
                for (role in view.roles) {
                    div {
                        className = ClassName("join-role")
                        p { roleLine(role) }
                        val joinedAs = role.userId
                        if (role.removed) {
                            p {
                                className = ClassName("subtitle")
                                +"One of ${view.name}'s administrators has disabled your ${role.label} user, so it can't be joined again."
                            }
                        } else if (joinedAs != null) {
                            p { className = ClassName("subtitle"); +"You have joined as ${role.label}." }
                            Button {
                                disabled = busy
                                onClick = { act { AuthApi.switchUser(joinedAs) } }
                                +"Open as ${role.label}"
                            }
                        } else {
                            // The same person may play several roles, so a role may add to the name (issue #2125). Theme: #VPRIV.
                            joinedNameShown(role, name)?.let { shown ->
                                p {
                                    className = ClassName("subtitle")
                                    +"The others will see you as "
                                    strong { +shown }
                                    +"."
                                }
                            }
                            Button {
                                type = "primary"
                                disabled = busy || !canJoin(view, acknowledged) || name.isNullOrBlank()
                                onClick = {
                                    val shownName = joinedName(name, role.nameSuffix).orEmpty()
                                    act { JoinApi.join(view.client, role.name, acknowledged, shownName) }
                                }
                                +"Join as ${role.label}"
                            }
                        }
                    }
                }
                joinError?.let { errorText("Couldn't join.", it) }
            }
        }
    }
}

/** A demo client's [role] as a line: its label, and what it does (issue #1248). The Join page's and the public home's. */
fun ChildrenBuilder.roleLine(role: JoinRoleView) {
    +role.label
    span { className = ClassName("subtitle"); +" \u2014 ${role.summary}" }
}
