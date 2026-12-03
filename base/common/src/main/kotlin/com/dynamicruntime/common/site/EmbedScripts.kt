package com.dynamicruntime.common.site

import com.dynamicruntime.common.app.EMBED
import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.http.request.ContextRoot
import com.dynamicruntime.common.util.crc32Hex
import java.security.MessageDigest
import java.util.Base64

/**
 * `embed.js` as this node serves it (issues #1977, #2007): its address with its content hash ([src]), the Subresource
 * Integrity hash of its bytes ([integrity]), and the content hash alone ([hash]), which its address and its `ETag` name.
 */
class EmbedScript(val src: String, val integrity: String, val hash: String)

/**
 * Where `embed.js` is and what its hashes are, for whatever names it in a page: the endpoint a site's developer asks
 * (`GET /app/embed/script`), the pages the node serves for a member site ([StaticSitePages]), and the embed's test page.
 *
 * In `base/common` rather than beside the web app that serves the script, so a member site's pages, which any component
 * may declare, can name it. The script is the web app's build output on the classpath; a node whose workspace leaves the
 * embed module out has none, and [of] is then null.
 */
object EmbedScripts {
    /** The script's classpath resource, where the web app's build puts it. */
    const val resource = "/webapp/${EMBED.scriptFile}"

    private val bytes: ByteArray? by lazy { EmbedScripts::class.java.getResourceAsStream(resource)?.use { it.readBytes() } }

    /** The script's content hash, as its address names it (`embed.js:<hash>`); a build fixes it, so it is read once. */
    val hash: String? by lazy { bytes?.crc32Hex() }

    /** The script's integrity hash, `sha384-` and the base64 of its SHA-384 digest. */
    private val integrity: String? by lazy {
        bytes?.let { "sha384-" + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-384").digest(it)) }
    }

    /** The script as [cxt]'s node serves it, under its web app's root; null when the build left it out. */
    fun of(cxt: KdrCxt): EmbedScript? {
        val hash = hash ?: return null
        val integrity = integrity ?: return null
        val root = (cxt.instanceConfig.get(ACFG.appContextRoot) as? String) ?: ContextRoot.wa
        return EmbedScript("/$root/${EMBED.scriptFile}:$hash", integrity, hash)
    }
}

/** A page with its pinned script tags ([EmbedPin.pin]), and what was wrong with them, for the log. */
class PinnedPage(val html: String, val problems: List<String>)

/**
 * Pins the script tags a page marks with `data-kdr-pin` (issue #2007) to the script this node serves.
 *
 * A page of a member site loads the script with a tag that works as written, from wherever it is served:
 *
 * ```html
 * <script defer src="/wa/embed.js" crossorigin="anonymous" data-kdr-site="grants" data-kdr-pin></script>
 * ```
 *
 * Served unmodified, as another web server serves it, the tag loads the bare script, which revalidates by its `ETag` and
 * so is always this node's current one. Served by the node, the marked tag has its `src` replaced by the script's hashed
 * address and gains its `integrity`, so the browser keeps the script for good and runs it only while it is the one the
 * page was served with. Everything else on the tag stays as written. The page needs nothing from the pin to work: the pin
 * only upgrades it.
 */
object EmbedPin {
    private val scriptTag = Regex("<script\\b[^>]*>", RegexOption.IGNORE_CASE)

    /** An attribute's value as written: double-quoted, single-quoted, or bare. */
    private const val value = "(?:\"[^\"]*\"|'[^']*'|[^\\s\"'=<>`]+)"

    private fun attribute(name: String) = Regex("\\s$name(?:\\s*=\\s*$value)?(?=[\\s/>])", RegexOption.IGNORE_CASE)

    private val pinAttribute = attribute(EMBED.pinAttribute)
    private val srcAttribute = attribute("src")
    private val integrityAttribute = attribute("integrity")
    private val crossOriginAttribute = attribute("crossorigin")
    private val siteAttribute = Regex("\\s${EMBED.siteAttribute}\\s*=\\s*($value)", RegexOption.IGNORE_CASE)

    /**
     * [html] with each tag marked `data-kdr-pin` naming [script], and the problems found: a marked tag naming no site or
     * another site than [site], the live site the page is served for, whose visitors would then join the wrong client,
     * or none. With no [script], a build that left the embed out, the tags are left as written.
     */
    fun pin(html: String, script: EmbedScript?, site: String?): PinnedPage {
        val problems = mutableListOf<String>()
        val pinned = scriptTag.replace(html) { match ->
            val tag = match.value
            if (!pinAttribute.containsMatchIn(tag)) return@replace tag
            val named = siteAttribute.find(tag)?.groupValues?.get(1)?.trim('"', '\'')
            if (site != null && named != site) {
                problems += if (named == null) {
                    "A script tag marked ${EMBED.pinAttribute} names no site (${EMBED.siteAttribute}), so its visitors " +
                        "would not join '$site', whose page it is."
                } else {
                    "A script tag marked ${EMBED.pinAttribute} names the site '$named', but the page is served for '$site'."
                }
            }
            if (script == null) return@replace tag
            pinTag(tag, script)
        }
        return PinnedPage(pinned, problems)
    }

    /** [tag] naming [script]: its `src` replaced, its `integrity` set, and `crossorigin` added when it has none. */
    private fun pinTag(tag: String, script: EmbedScript): String {
        var out = integrityAttribute.replace(tag, "")
        val src = " src=\"${script.src}\""
        // A tag with no `src` gains one after its name, which is `<script` in whatever case it was written.
        out = if (srcAttribute.containsMatchIn(out)) srcAttribute.replace(out) { src } else out.take(7) + src + out.drop(7)
        val close = if (out.endsWith("/>")) out.length - 2 else out.length - 1
        val added = " integrity=\"${script.integrity}\"" + (if (crossOriginAttribute.containsMatchIn(out)) "" else " crossorigin=\"anonymous\"")
        return out.substring(0, close).trimEnd() + added + out.substring(close)
    }
}
