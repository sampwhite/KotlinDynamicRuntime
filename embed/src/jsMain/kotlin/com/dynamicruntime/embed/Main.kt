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

/**
 * `window.kdr` (issue #1977): the embed's only entry point, the calls a site's code makes. Each returns a Promise but
 * `attachForms`, which picks up the forms a page added after the script loaded (`EmbedDom`).
 *
 * ```js
 * await kdr.sendCode("pat@example.com");
 * const me = await kdr.register("pat@example.com", codeTheyTyped, { name: "Pat Lee", acknowledged: true });
 * await kdr.createForm({ client: "acme", workflow: "create", task: "start", save: "create",
 *     traits: { "kdr:name": { name: "Our grant program" }, inquiry: { useCase: "..." } } });
 * ```
 */
private fun facade(): dynamic {
    val kdr: dynamic = js("({})")
    kdr.sendCode = { email: String -> call { EmbedApi.sendCode(email) } }
    kdr.register = { email: String, code: String, options: dynamic ->
        call {
            val opts = EmbedJs.optionsOf(options)
            val name = opts["name"]
            if (name != null && name !is String) error("register's 'name' is text, the visitor's name; it was given $name.")
            EmbedApi.register(email, code, name as String?, acknowledgedIn(opts, "register"))
        }
    }
    kdr.sendSignInCode = { loginId: String -> call { EmbedApi.sendSignInCode(loginId) } }
    kdr.signIn = { loginId: String, code: String, options: dynamic ->
        call { EmbedApi.signIn(loginId, code, acknowledgedIn(EmbedJs.optionsOf(options), "signIn")) }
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
    kdr.checkForm = { form: dynamic ->
        call {
            val element = form as? HTMLFormElement ?: error("checkForm needs a form element.")
            EmbedDom.check(element)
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
