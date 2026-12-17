package com.dynamicruntime.common.site

import com.dynamicruntime.common.app.DBGK
import com.dynamicruntime.common.content.ContentResources
import com.dynamicruntime.common.context.DebugTagDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.http.request.ContentData
import com.dynamicruntime.common.http.request.LogRequest
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.util.sha256Hex
import java.util.concurrent.ConcurrentHashMap

/** The `_debug` word for a member site's pages (issue #2007). */
object SITEDBG {
    /** Serves a member site's pages as written, so the fallback a page has without the node's pin can be tried. */
    val rawPages = DebugTagDef(
        "rawSitePages",
        "Serves a member site's pages as written, without pinning their embed.js script tags to this node's script.",
        DBGK.alter,
    )
}

/**
 * A member site's pages as a plain static website (issue #2007): the files under [resourceDir] on the classpath, which
 * a component ships, served at the site's address under the node's content root (`/cp`) while the site is live. A
 * component that has a website of plain files declares it as its site's pages with this, and ships the files and nothing
 * else:
 *
 * ```kotlin
 * SiteDef(name = "grants", client = "grantsdemo", description = "...", pages = StaticSitePages("grants-site"))
 * ```
 *
 * - **It may be at either address**, `/cp/` or `/cp/<name>/` (issue #2144), so its pages link to each other, and to their
 *   files, by relative links.
 * - **A path names a file**, `/cp/apply.html`; one ending in `/` names that folder's `index.html`, and a folder named
 *   without its slash is sent to the address with one, as a web server does. A file whose type
 *   is not one of a website's ([mimeTypes]) is not served, nor is a path with an empty, hidden, or parent segment.
 * - **Its pages are pinned** ([EmbedPin]): a script tag marked `data-kdr-pin` names this node's `embed.js` by its hashed
 *   address and integrity hash. `_debug=rawSitePages` ([SITEDBG.rawPages]) serves them as written instead, as another
 *   web server would, so one website can be tried both ways.
 * - **It can serve one of its pages at any address** ([SitePages]), so a site may name one as its placeholder
 *   ([SiteDef.placeholderPage]).
 * - **Every file revalidates**: `Cache-Control: no-cache`, with an `ETag` of the bytes sent, answered with a 304 when
 *   the browser's copy is current. A pinned page must not be kept past a node's upgrade, or it would ask for a script
 *   the node no longer serves under the hash it names, whose new bytes would then fail the page's integrity check.
 *
 * The files and the script are fixed for the node's life, so each response is made once and kept.
 */
class StaticSitePages(private val resourceDir: String) : SitePages {
    /** A response made once: the bytes or text, and their hash. */
    private class Served(val content: ContentData)

    /** Each response made, by path and whether pinned; a missing file is not remembered, since a path is a caller's. */
    private val served = ConcurrentHashMap<String, Served>()

    override fun serve(cxt: KdrCxt, handler: RequestHandler): Boolean {
        if (!handler.isRead) return false
        // A folder named without its slash, `/cp` or `/cp/help`, is sent to the address with it, which its index page's
        // relative links are written against.
        val last = handler.appPath.substringAfterLast('/')
        if (!handler.target.endsWith("/") && '.' !in last) {
            val index = fileOf(handler.appPath.trimEnd('/') + "/") ?: return false
            if (javaClass.getResource(resourceOf(index)) == null) return false
            handler.sendRedirect(handler.target + "/")
            return true
        }
        return servePage(cxt, handler, handler.appPath)
    }

    /** Serves the file [appPath] names, whatever path [handler]'s request asked for: a page, or any other file. */
    override fun servePage(cxt: KdrCxt, handler: RequestHandler, appPath: String): Boolean {
        val file = fileOf(appPath) ?: return false
        val mimeType = mimeTypes[file.substringAfterLast('.').lowercase()] ?: return false
        val raw = cxt.hasDebug(SITEDBG.rawPages)
        val key = (if (raw) "raw:" else "pinned:") + file
        val response = served[key] ?: run {
            val bytes = javaClass.getResourceAsStream(resourceOf(file))?.use { it.readBytes() } ?: return false
            make(cxt, handler, file, bytes, mimeType, raw).also { served[key] = it }
        }
        handler.setResponseHeader(ContentResources.cacheControlHeader, revalidate)
        handler.sendContentResponse(response.content, EXC.ok)
        return true
    }

    override fun hasFolder(name: String): Boolean = javaClass.getResource(resourceOf("$name/")) != null

    /** The classpath resource holding [file] of the site. */
    private fun resourceOf(file: String): String = "/${resourceDir.trim('/')}/$file"

    private fun make(cxt: KdrCxt, handler: RequestHandler, file: String, bytes: ByteArray, mimeType: String, raw: Boolean): Served {
        if (mimeType !in textTypes) return Served(ContentData(bytes, mimeType, hash = bytes.sha256Hex()))
        var text = bytes.toString(Charsets.UTF_8)
        if (mimeType == htmlType && !raw) {
            // The site at the address asked for, which the page's script tag should name.
            val site = MemberSites.pagesSites(cxt.instanceConfig).firstOrNull { it.root == handler.pagesRoot }?.def
            val pinned = EmbedPin.pin(text, EmbedScripts.of(cxt), site?.name)
            for (problem in pinned.problems) LogRequest.warn(cxt, "Member site page '$file': $problem")
            text = pinned.html
        }
        return Served(ContentData(text, mimeType, hash = text.toByteArray(Charsets.UTF_8).sha256Hex()))
    }

    @Suppress("ConstPropertyName")
    companion object {
        private const val htmlType = "text/html; charset=utf-8"

        /** What every file goes out with: kept by the browser, and asked about before each use. */
        const val revalidate = "no-cache"

        /** The types of file a website's pages are made of, by extension. */
        val mimeTypes: Map<String, String> = mapOf(
            "html" to htmlType,
            "css" to "text/css; charset=utf-8",
            "js" to "text/javascript; charset=utf-8",
            "json" to "application/json",
            "txt" to "text/plain; charset=utf-8",
            "svg" to "image/svg+xml",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "webp" to "image/webp",
            "ico" to "image/x-icon",
        )

        /** The types sent as text, the rest as bytes. */
        private val textTypes: Set<String> = mimeTypes.filterKeys { it in setOf("html", "css", "js", "json", "txt", "svg") }.values.toSet()

        /** What one segment of a path may be: a name, never empty, hidden, or a parent. */
        private val segment = Regex("[A-Za-z0-9_][A-Za-z0-9._-]*")

        /** The file [appPath] names under the site's folder, or null for a path that names none it may serve. */
        fun fileOf(appPath: String): String? {
            val path = appPath.removePrefix("/").let { if (it.isEmpty() || it.endsWith("/")) it + "index.html" else it }
            val segments = path.split('/')
            return if (segments.all { segment.matches(it) && it != ".." && !it.endsWith(".") }) path else null
        }
    }
}
