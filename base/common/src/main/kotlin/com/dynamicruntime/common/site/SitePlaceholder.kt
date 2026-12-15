package com.dynamicruntime.common.site

import com.dynamicruntime.common.content.ContentResources
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.http.request.ContentData
import com.dynamicruntime.common.http.request.LogRequest
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.http.request.RequestService
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.AFRAG
import com.dynamicruntime.common.util.escapeMarkdown
import com.dynamicruntime.common.util.evalTemplate
import com.dynamicruntime.common.util.renderMarkdown
import com.dynamicruntime.common.util.renderMarkdownText
import com.dynamicruntime.common.util.sanitizeForDisplay
import com.dynamicruntime.common.util.sha256Hex

/** The default placeholder's copy (issue #2023): a namespace of the `auth` file, and the values its words name. */
@Suppress("ConstPropertyName")
object SITEPH {
    const val namespace = "otherClient"

    /** The page's title, in the browser's tab and as its heading. */
    const val title = "title"

    /** What the page says, Markdown, naming [clientParam] and [siteClientParam]. */
    const val body = "body"

    /** The button that signs the visitor out. */
    const val signOut = "signOut"

    /** The link back to the web application. */
    const val back = "back"

    /** What the page says when signing out did not work. */
    const val signOutFailed = "signOutFailed"

    /** The name of the client the visitor is signed in to. */
    const val clientParam = "client"

    /** The name of the site's client, whose site it is. */
    const val siteClientParam = "siteClient"

    /** The longest a name substituted into the words may be. */
    const val maxParamLength = 80
}

/**
 * Who sees a live site's pages (issue #2023): a visitor who is **anonymous**, or whose session's client **is the site's
 * client**, or anyone at all where the site is shown to everyone ([SiteDef.shownToEveryone], issue #2094). On any other
 * site, anyone else, signed in to the application in another client, is shown a placeholder in their place, which
 * says so and offers to sign them out, since the site's pages would offer them what does not work for them, and signing
 * in from one would replace their session. A caller an edge or an env login vouched for is signed in to no user, has
 * no session to sign out of, and is shown the pages.
 *
 * - **Only pages** ([isPage]) are swapped: a site's stylesheets, scripts, and images are served to everyone, so a
 *   placeholder of the site's own can use its look.
 * - **The same address answers by who asks**, so every page says `Vary: Cookie`, and a cache in front of the node never
 *   hands one visitor's answer to another. Each answer has an `ETag` of its own bytes.
 * - **The placeholder** is the site's own page when it names one ([SiteDef.placeholderPage]), and otherwise a plain
 *   page in the words of the site's client ([SITEPH], in the `auth` file), which its administrators reword without
 *   code. Words of theirs that do not evaluate are logged, and the shipped words shown instead.
 *
 * Decided on the server, by [SiteContentService], which every site's pages pass through, so the visitor never sees the
 * real page first.
 */
object SitePlaceholder {
    /** Whether [handler]'s request is for a page, which the rule applies to: a path ending in `/` or `.html`. */
    fun isPage(handler: RequestHandler): Boolean {
        val read = handler.method.equals("GET", ignoreCase = true) || handler.method.equals("HEAD", ignoreCase = true)
        return read && (handler.target.endsWith("/") || handler.appPath.endsWith(".html", ignoreCase = true))
    }

    /**
     * Whether [cxt]'s visitor is shown [site]'s pages: anyone, for a site shown to everyone ([SiteDef.shownToEveryone],
     * issue #2094); otherwise a visitor who is anonymous, signed in to its client, or not signed in to a user at all. The
     * last is a caller an edge or an env login vouched for, who has no session to sign out of, so a placeholder would
     * hold them at it for good.
     */
    fun admits(cxt: KdrCxt, site: SiteDef): Boolean {
        val profile = cxt.userProfile
        return site.shownToEveryone || !profile.isLoggedIn || !profile.isRowBacked || profile.client == site.client
    }

    /**
     * Answers [handler]'s request for a page of [site] with its placeholder: the site's own, when it names one the site
     * has, or the default.
     */
    fun serve(cxt: KdrCxt, handler: RequestHandler, site: SiteDef) {
        site.placeholderPage?.let { page ->
            val pages = site.pages as? SitePages
            if (pages != null && pages.servePage(cxt, handler, page)) return
            LogRequest.warn(cxt, "Member site '${site.name}': its placeholder page '$page' is not one of its pages.")
        }
        val html = defaultPage(cxt, site)
        handler.setResponseHeader(ContentResources.cacheControlHeader, StaticSitePages.revalidate)
        handler.sendContentResponse(ContentData(html, htmlType, hash = html.toByteArray(Charsets.UTF_8).sha256Hex()), EXC.ok)
    }

    /** The default placeholder for [site], in its client's words, naming the client [cxt]'s visitor is signed in to. */
    fun defaultPage(cxt: KdrCxt, site: SiteDef): String {
        val fragments = MarkdownFragmentService.get(cxt)
        fun copyFor(client: String?): Map<String, String> =
            fragments.effectiveFragmentsFor(cxt, AFRAG.auth, client)?.content?.get(SITEPH.namespace)
                ?: throw KdrException("The copy '${AFRAG.auth}: ${SITEPH.namespace}' is not on this node.")
        val copy = copyFor(site.client)
        val shipped by lazy { copyFor(null) }
        fun wordsIn(words: Map<String, String>, key: String): String =
            words[key] ?: throw KdrException("No copy '${SITEPH.namespace}.$key' in '${AFRAG.auth}'.")
        val clients = ClientService.get(cxt)
        fun nameOf(client: String): String = clients.known(client)?.name?.ifEmpty { null } ?: client
        // Sanitized, then escaped, as a mail's values are: a client's name is substituted into Markdown the renderer reads.
        val params = mapOf(
            SITEPH.clientParam to nameOf(cxt.userProfile.client),
            SITEPH.siteClientParam to nameOf(site.client),
        ).mapValues { (_, v) -> v.sanitizeForDisplay(SITEPH.maxParamLength).escapeMarkdown() }
        // The client's words with the names in them, or the shipped words where the client's do not evaluate (a value
        // the page does not supply, say), so a rewording cannot take the page down.
        fun words(key: String): String = try {
            wordsIn(copy, key).evalTemplate(params)
        } catch (e: KdrException) {
            LogRequest.warn(
                cxt,
                "Member site '${site.name}': the copy '${SITEPH.namespace}.$key' of '${site.client}' did not evaluate " +
                    "(${e.message}), so its shipped words are shown.",
            )
            wordsIn(shipped, key).evalTemplate(params)
        }
        fun text(key: String): String = escapeText(words(key).renderMarkdownText().trim())

        val requests = RequestService.get(cxt)
        val title = text(SITEPH.title)
        val logout = "/${requests.apiContextRoot}${AEP.logout}"
        return """
            |<!doctype html>
            |<html lang="en">
            |<head>
            |<meta charset="utf-8">
            |<meta name="viewport" content="width=device-width, initial-scale=1">
            |<title>$title</title>
            |<style>
            |body { font: 16px/1.5 system-ui, sans-serif; color: #1c2126; margin: 0; padding: 3rem 1.25rem; }
            |main { max-width: 34rem; margin: 0 auto; }
            |h1 { font-size: 1.5rem; line-height: 1.25; }
            |.actions { display: flex; flex-wrap: wrap; gap: .75rem 1.25rem; align-items: center; margin-top: 1.5rem; }
            |button { font: inherit; padding: .5rem 1.1rem; border-radius: .4rem; border: 1px solid #1c2126; background: #1c2126;
            |  color: #fff; cursor: pointer; }
            |a { color: #1d5fa8; }
            |.failed { color: #a3261b; }
            |</style>
            |</head>
            |<body>
            |<main>
            |<h1>$title</h1>
            |${words(SITEPH.body).renderMarkdown()}
            |<p class="actions"><button type="button" id="signOut">${text(SITEPH.signOut)}</button>
            |<a href="/${requests.appContextRoot}/">${text(SITEPH.back)}</a></p>
            |<p class="failed" id="signOutFailed" role="alert" hidden>${text(SITEPH.signOutFailed)}</p>
            |</main>
            |<script>
            |document.getElementById("signOut").onclick = () =>
            |  fetch("$logout", { credentials: "same-origin" })
            |    .then(answer => { if (!answer.ok) throw new Error(answer.status); location.reload(); })
            |    .catch(() => { document.getElementById("signOutFailed").hidden = false; });
            |</script>
            |</body>
            |</html>
            |""".trimMargin()
    }

    private const val htmlType = "text/html; charset=utf-8"

    /** [text], safe as an element's text. */
    private fun escapeText(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
