package com.dynamicruntime.embed

import com.dynamicruntime.common.app.EMBED
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.promise
import org.w3c.dom.HTMLFormElement
import kotlin.js.Promise

/** The scope every call runs in: the page's, for as long as it is open. */
internal val embedScope = MainScope()

/** Runs [block] as a Promise a site's code awaits: its value as plain JavaScript, or a rejection with an `Error`. */
private fun call(block: suspend () -> Any?): Promise<dynamic> = Promise { resolve, reject ->
    embedScope.promise { block() }.then(
        { resolve(EmbedJs.toPlain(it)) },
        { reject(EmbedJs.errorOf(it).unsafeCast<Throwable>()) },
    )
}

/** The `acknowledged` option of [call]'s options (issue #2006): true only when given as true. */
private fun acknowledgedIn(options: Map<String, Any?>, call: String): Boolean {
    val value = options[EMBED.acknowledgedOption] ?: return false
    return value as? Boolean ?: error("$call's '${EMBED.acknowledgedOption}' is true or false; it was given $value.")
}

/** The `name` option of [call]'s options, the visitor's name, or null when not given. */
private fun nameIn(options: Map<String, Any?>, call: String): String? {
    val value = options["name"] ?: return null
    return value as? String ?: error("$call's 'name' is text, the visitor's name; it was given $value.")
}

/** The whole number option [key] of [call]'s options, or null when not given. */
private fun countIn(options: Map<String, Any?>, key: String, call: String): Int? {
    val value = options[key] ?: return null
    val n = value as? Number ?: error("$call's '$key' is a number; it was given $value.")
    return n.toInt().takeIf { it >= 0 && it.toDouble() == n.toDouble() } ?: error("$call's '$key' is a whole number of 0 or more; it was given $value.")
}

/**
 * `window.kdr` (issue #1977): the embed's only entry point, the calls a site's code makes. Each returns a Promise but
 * `attachForms`, which picks up the forms a page added after the script loaded (`EmbedDom`).
 *
 * ```js
 * await kdr.sendCode("pat@example.com");
 * const me = await kdr.signInOrRegister("pat@example.com", codeTheyTyped, { name: "Pat Lee", acknowledged: true });
 * await kdr.createForm({ client: "acme", workflow: "create", task: "start", save: "create",
 *     traits: { "kdr:name": { name: "Our grant program" }, inquiry: { useCase: "..." } } });
 * const page = await kdr.myForms({ client: "acme" });
 * const form = await kdr.getForm({ client: "acme", id: page.forms[0].id });
 * budgetForm.setAttribute("data-kdr-id", form.id); // a form that edits this one (issue #2029)
 * const data = await kdr.loadForm(budgetForm);     // its controls filled from the form's data
 * await kdr.loadChoices(budgetForm);               // the server's choices in its controls, asked for afresh (issue #2198)
 * await kdr.deleteForm({ client: "acme", id: form.id }); // gone, with no question asked: that is the page's (issue #2199)
 * await kdr.fillCopy("grantsSite"); // a member site's page: its client's words into each data-kdr-copy element
 * ```
 */
private fun facade(): dynamic {
    val kdr: dynamic = js("({})")
    kdr.sendCode = { email: String -> call { EmbedApi.sendCode(email) } }
    kdr.register = { email: String, code: String, options: dynamic ->
        call {
            val opts = EmbedJs.optionsOf(options)
            EmbedApi.register(email, code, nameIn(opts, "register"), acknowledgedIn(opts, "register")).also { EmbedDom.drawForVisitor() }
        }
    }
    kdr.signInOrRegister = { email: String, code: String, options: dynamic ->
        call {
            val opts = EmbedJs.optionsOf(options)
            EmbedApi.signInOrRegister(email, code, nameIn(opts, "signInOrRegister"), acknowledgedIn(opts, "signInOrRegister"))
                .also { EmbedDom.drawForVisitor() }
        }
    }
    kdr.sendSignInCode = { loginId: String -> call { EmbedApi.sendSignInCode(loginId) } }
    kdr.signIn = { loginId: String, code: String, options: dynamic ->
        call { EmbedApi.signIn(loginId, code, acknowledgedIn(EmbedJs.optionsOf(options), "signIn")).also { EmbedDom.drawForVisitor() } }
    }
    kdr.me = { call { EmbedApi.me() } }
    kdr.signOut = { call { EmbedApi.signOut() } }
    kdr.createForm = { request: dynamic ->
        call {
            val r = EmbedJs.optionsOf(request)
            fun named(key: String): String = r[key] as? String ?: error("createForm needs '$key'.")
            // The named parts first, in the order a reader of the call sees them.
            val client = named("client")
            val workflow = named("workflow")
            val task = named("task")
            val save = named("save")
            @Suppress("UNCHECKED_CAST")
            val traits = r["traits"] as? Map<String, Any?> ?: error("createForm needs 'traits': each trait's id to its data.")
            EmbedApi.createForm(client, workflow, task, save, traits)
        }
    }
    kdr.myForms = { request: dynamic ->
        call {
            val r = EmbedJs.optionsOf(request)
            val client = r["client"] as? String ?: error("myForms needs 'client'.")
            EmbedApi.myForms(client, countIn(r, "limit", "myForms"), countIn(r, "offset", "myForms"), r["withApprovals"] == true)
        }
    }
    kdr.getForm = { request: dynamic ->
        call {
            val r = EmbedJs.optionsOf(request)
            val client = r["client"] as? String ?: error("getForm needs 'client'.")
            val id = r["id"] as? String ?: error("getForm needs 'id', the form's id as myForms gives it.")
            EmbedApi.getForm(client, id, r["withApprovals"] == true)
        }
    }
    kdr.deleteForm = { request: dynamic ->
        call {
            val r = EmbedJs.optionsOf(request)
            val client = r["client"] as? String ?: error("deleteForm needs 'client'.")
            val id = r["id"] as? String ?: error("deleteForm needs 'id', the form's id as myForms gives it.")
            EmbedApi.deleteForm(client, id)
        }
    }
    kdr.copy = { file: String -> call { EmbedApi.copy(file) } }
    kdr.fillCopy = { file: String -> call { EmbedCopy.fill(EmbedApi.copy(file)) } }
    kdr.checkForm = { form: dynamic ->
        call {
            val element = form as? HTMLFormElement ?: error("checkForm needs a form element.")
            EmbedDom.check(element)
        }
    }
    kdr.loadForm = { form: dynamic ->
        call {
            val element = form as? HTMLFormElement ?: error("loadForm needs a form element.")
            EmbedDom.load(element)
        }
    }
    kdr.loadChoices = { form: dynamic ->
        call {
            val element = form as? HTMLFormElement ?: error("loadChoices needs a form element.")
            EmbedDom.loadChoices(element)
            null
        }
    }
    kdr.attachForms = { EmbedDom.attachAll() }
    return kdr
}

/**
 * The embed's entry point (issue #1977): defines `window.kdr` for a site's code, and picks up the page's forms marked
 * `data-kdr-form` once the page has been read. The member site the page belongs to, if its script element names one
 * (issue #2006), is read now: `document.currentScript` is the element only while the script first runs.
 */
fun main() {
    EmbedApi.site = document.currentScript?.asDynamic()?.getAttribute(EMBED.siteAttribute)?.unsafeCast<String?>()?.trim()?.ifEmpty { null }
    window.asDynamic()[EMBED.globalName] = facade()
    EmbedDom.attachWhenReady()
}
