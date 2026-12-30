package com.dynamicruntime.common.util

import com.dynamicruntime.common.annotation.KdrPrivate
import com.dynamicruntime.common.exception.KdrException

/**
 * What a surface tells the renderer (issue #795). The renderer knows the syntax; the surface knows what a link
 * points at from where it is rendered, and what a role looks like there.
 */
class MarkdownHooks(
    /**
     * Applied to each link's and image's raw target *before* [safeUrl], so it can never reintroduce an unsafe
     * scheme. Null uses a target as written -- the default, and what fragment copy wants; a document served to
     * the frontend passes a resolver that retargets its repo-relative links (issue #492). An empty answer says the
     * target has nowhere to go from this surface: the link is drawn as its text, the image as its alt text (issue
     * #1380).
     */
    val resolveUrl: ((String) -> String)? = null,
    /**
     * Realizes a bracketed span's roles (see [MDR]) around its already-rendered inner HTML, or returns null for the
     * default: `<span class="md-role">…</span>`, which the frontend styles by class. A mail passes a hook that
     * emits inline styles instead, since mail clients strip stylesheets. The hook receives rendered, escaped
     * HTML and must return HTML; it never sees raw text, so the escaping rule that protects every fragment
     * holds through it.
     */
    val decorateSpan: ((roles: List<String>, innerHtml: String) -> String?)? = null,
    /**
     * Where the file ref an image names (`![alt](ref:logo)`, [MDR.refScheme]) is drawn from on this surface, given
     * its id, or null when it cannot be drawn here (issue #1186): no such ref, its file missing, or a surface with
     * no refs -- a mail, read outside any session. An image it cannot draw is drawn as its **alt text**, never as
     * an empty `<img>`; null for the hook, the default, draws every ref image so. The address is still guarded by
     * [safeUrl], and [resolveUrl] is never asked about a ref: it rewrites paths, and a ref is no path.
     */
    val refAddress: ((refId: String) -> String?)? = null,
    /**
     * Where the component image an image names (`![alt](img:sample:diagram)`, [MDR.imageScheme]) is drawn from on this
     * surface, given its rooted name, or null when it cannot be drawn here (issue #1339): no component declares it, or
     * a surface with nothing served -- a mail. As with [refAddress], an image it cannot draw is its **alt text**, the
     * address is still guarded by [safeUrl], and [resolveUrl] is never asked. Apart from [refAddress] because a surface
     * drawing another client's refs (the copy editor) still draws the one set of component images.
     */
    val imageAddress: ((name: String) -> String?)? = null,
    /**
     * Decorates a fenced code block for this surface (issue #1233): given the fence's language and the rendered
     * `<pre><code>…</code></pre>`, returns the HTML to emit in its place, or null to emit the block as it is. The
     * webapp wraps a JSON block with a copy button; a mail or a page on GitHub passes nothing, since a control
     * without a script to serve it is dead weight. As with [decorateSpan], the hook receives rendered, escaped HTML
     * and must return HTML, so the escaping rule holds through it.
     */
    val decorateCodeBlock: ((language: String, preHtml: String) -> String?)? = null,
    /**
     * Realizes a fenced div's roles (issue #1800) around its already-rendered blocks, or returns null for the default:
     * `<div class="md-panel">…</div>`, which the frontend styles by class. A mail passes a hook that emits inline
     * styles, as it does for [decorateSpan], and under the same rule: it receives rendered, escaped HTML and must
     * return HTML.
     */
    val decorateDiv: ((roles: List<String>, innerHtml: String) -> String?)? = null,
)

/** The file ref an image's [src] names -- `ref:logo` names `logo` -- or null when it names none ([MDR.refScheme]). */
fun imageRefIdOf(src: String): String? =
    src.trim().takeIf { it.startsWith(MDR.refScheme + ":") }?.substring(MDR.refScheme.length + 1)?.takeIf { it.isNotEmpty() }

/**
 * The component image an image's [src] names -- `img:sample:diagram` names `sample:diagram` -- or null when it names
 * none ([MDR.imageScheme]).
 */
fun componentImageNameOf(src: String): String? =
    src.trim().takeIf { it.startsWith(MDR.imageScheme + ":") }?.substring(MDR.imageScheme.length + 1)?.takeIf { it.isNotEmpty() }

/**
 * Where a rendering goes (issue #795): each callback takes already-rendered children and returns the rendering of
 * the construct around them, so the parser never knows what it is producing. [HtmlSink] and [TextSink] are the
 * two; a third output would be a third sink and no change to the parser.
 */
interface MarkdownSink {
    fun text(raw: String): String
    fun codeSpan(raw: String): String
    fun link(label: String, url: String): String
    fun span(roles: List<String>, inner: String): String
    fun image(alt: String, src: String, attrs: MdAttrs?): String
    fun emphasis(strong: Boolean, inner: String): String
    fun heading(level: Int, raw: String, inner: String): String
    fun paragraph(inner: String): String
    fun list(ordered: Boolean, items: List<String>): String
    fun quote(inner: String): String
    fun code(language: String, body: String): String
    fun rule(): String
    fun table(header: List<String>, aligns: List<String?>, rows: List<List<String>>): String

    /** A fenced div (issue #1800): its [roles] and its blocks, already rendered and joined as a [document]. */
    fun div(roles: List<String>, inner: String): String
    fun document(blocks: List<String>): String

    /**
     * Told the 0-based [line] each block starts on, before it is rendered (issue #909) -- for a sink that reports
     * where things are ([analyzeMarkdown]'s). The renderings themselves ignore it.
     */
    fun block(line: Int) {}

    /**
     * Told of a construct the renderer delivered degraded, at 0-based [line] (issue #909): rendered rather than
     * refused, so the renderings ignore it and only a reporting sink keeps it.
     */
    fun note(code: MarkdownIssue, message: String, line: Int) {}
}

/** The fence language the HTML sink highlights (issue #1227). */
const val jsonLanguage = "json"

/** The HTML rendering; see [renderMarkdown] for what it guarantees. */
class HtmlSink(val hooks: MarkdownHooks) : MarkdownSink {
    override fun text(raw: String): String = escapeHtml(raw)
    override fun codeSpan(raw: String): String = "<code>" + escapeHtml(raw) + "</code>"
    override fun link(label: String, url: String): String {
        // The resolver (if any) rewrites the target for where this is *rendered*; safeUrl still guards the result,
        // so a resolver can never turn a link into an executable scheme.
        val resolved = hooks.resolveUrl?.invoke(url) ?: url
        // Neither a target that resolves to nothing nor a refused one is a link: `<a href="">` leads to the page itself.
        if ((hooks.resolveUrl != null && resolved.isBlank()) || isRefusedUrl(resolved)) {
            return label
        }
        return "<a href=\"" + escapeHtml(safeUrl(resolved)) + "\">" + label + "</a>"
    }
    override fun span(roles: List<String>, inner: String): String =
        hooks.decorateSpan?.invoke(roles, inner) ?: ("<span class=\"" + roleClasses(roles) + "\">" + inner + "</span>")
    override fun image(alt: String, src: String, attrs: MdAttrs?): String {
        val refId = imageRefIdOf(src)
        val imageName = componentImageNameOf(src)
        val resolved = when {
            refId != null -> hooks.refAddress?.invoke(refId) ?: return escapeHtml(alt)
            imageName != null -> hooks.imageAddress?.invoke(imageName) ?: return escapeHtml(alt)
            else -> hooks.resolveUrl?.let { resolve -> resolve(src).ifBlank { return escapeHtml(alt) } } ?: src
        }
        if (isRefusedUrl(resolved)) {
            return escapeHtml(alt)
        }
        val sb = StringBuilder("<img src=\"").append(escapeHtml(safeUrl(resolved))).append("\" alt=\"").append(escapeHtml(alt)).append('"')
        if (attrs != null) {
            if (attrs.roles.isNotEmpty()) sb.append(" class=\"").append(roleClasses(attrs.roles)).append('"')
            attrs.width?.let { sb.append(" width=\"").append(it).append('"') }
            attrs.height?.let { sb.append(" height=\"").append(it).append('"') }
        }
        return sb.append('>').toString()
    }
    override fun emphasis(strong: Boolean, inner: String): String =
        if (strong) "<strong>$inner</strong>" else "<em>$inner</em>"
    override fun heading(level: Int, raw: String, inner: String): String {
        // An id per heading so a same-document `#anchor` link (a doc's table of contents) has something to target.
        // The slug matches the anchors an authored document already carries, since those were minted from the
        // same headings (issue #492).
        val slug = headingSlug(raw)
        val id = if (slug.isEmpty()) "" else " id=\"" + escapeHtml(slug) + "\""
        return "<h$level$id>$inner</h$level>\n"
    }
    override fun paragraph(inner: String): String = "<p>$inner</p>\n"
    override fun list(ordered: Boolean, items: List<String>): String {
        val tag = if (ordered) "ol" else "ul"
        return "<$tag>\n" + items.joinToString("") { "<li>$it</li>\n" } + "</$tag>\n"
    }
    override fun quote(inner: String): String = "<blockquote>$inner</blockquote>\n"
    override fun code(language: String, body: String): String {
        val cls = if (language.isEmpty()) "" else " class=\"language-" + escapeHtml(language) + "\""
        // A JSON block is highlighted in the HTML itself (issue #1227); one the lexer cannot read is left plain.
        val inner = (if (language == jsonLanguage) highlightJson(body) else null) ?: escapeHtml(body)
        val pre = "<pre><code$cls>$inner</code></pre>"
        return (hooks.decorateCodeBlock?.invoke(language, pre) ?: pre) + "\n"
    }
    override fun rule(): String = "<hr/>\n"
    override fun table(header: List<String>, aligns: List<String?>, rows: List<List<String>>): String {
        // Wrapped in an overflow-x box so a wide table scrolls inside the page rather than pushing it sideways.
        fun cell(tag: String, inner: String, align: String?): String =
            "<$tag" + (if (align != null) " style=\"text-align:$align\"" else "") + ">" + inner + "</$tag>"
        val sb = StringBuilder("<div class=\"md-table-scroll\">\n<table>\n<thead>\n<tr>")
        header.forEachIndexed { c, h -> sb.append(cell("th", h, aligns.getOrNull(c))) }
        sb.append("</tr>\n</thead>\n")
        if (rows.isNotEmpty()) {
            sb.append("<tbody>\n")
            for (row in rows) {
                sb.append("<tr>")
                row.forEachIndexed { c, v -> sb.append(cell("td", v, aligns.getOrNull(c))) }
                sb.append("</tr>\n")
            }
            sb.append("</tbody>\n")
        }
        return sb.append("</table>\n</div>\n").toString()
    }
    override fun div(roles: List<String>, inner: String): String =
        hooks.decorateDiv?.invoke(roles, inner) ?: ("<div class=\"" + roleClasses(roles) + "\">\n" + inner + "</div>\n")
    override fun document(blocks: List<String>): String = blocks.joinToString("")
}

/** The plain-text rendering; see [renderMarkdownText]. */
object TextSink : MarkdownSink {
    override fun text(raw: String): String = raw
    override fun codeSpan(raw: String): String = raw
    /**
     * `text (url)`, or the bare URL when the text is the URL itself -- what a mail's `[url](url)` wants. A refused URL
     * ([isRefusedUrl]) is left out, as the HTML leaves it out: the text alone.
     */
    override fun link(label: String, url: String): String = when {
        isRefusedUrl(url) -> label
        label == url || label.isEmpty() -> url
        else -> "$label ($url)"
    }
    override fun span(roles: List<String>, inner: String): String = inner
    override fun image(alt: String, src: String, attrs: MdAttrs?): String = alt
    override fun emphasis(strong: Boolean, inner: String): String = inner
    override fun heading(level: Int, raw: String, inner: String): String = inner
    override fun paragraph(inner: String): String = inner
    override fun list(ordered: Boolean, items: List<String>): String =
        items.mapIndexed { i, item -> if (ordered) "${i + 1}. $item" else "- $item" }.joinToString("\n")
    override fun quote(inner: String): String = inner
    override fun code(language: String, body: String): String = body
    override fun rule(): String = ""
    override fun table(header: List<String>, aligns: List<String?>, rows: List<List<String>>): String =
        (listOf(header) + rows).joinToString("\n") { it.joinToString(" | ") }
    /** Its blocks, set off by blank lines like any others: a panel has no box in plain text. */
    override fun div(roles: List<String>, inner: String): String = inner
    override fun document(blocks: List<String>): String = blocks.filter { it.isNotEmpty() }.joinToString("\n\n")
}

/**
 * Matches a KDoc symbol reference -- a bare name in square brackets, dotted members allowed -- and not a `[text](url)`
 * link. The closing bracket is escaped: the JVM takes a bare one, but the browser's engine, in the Unicode mode Kotlin/JS
 * compiles a `Regex` to, refuses it. So it stays, though IntelliJ calls it redundant and offers to remove it.
 */
@Suppress("RegExpRedundantEscape")
private val kdocReference = Regex("""\[([A-Za-z][\w.]*)\](?!\()""")

/**
 * [this] KDoc-written prose made ready for a Markdown document: each symbol reference, a name in square brackets --
 * a link in the source, a dangling one in CommonMark -- becomes an inline-code span, so it reads as "a name" rather
 * than a broken link. A real `[text](url)` link is left alone (the negative lookahead).
 *
 * For the operator references that show a declaration's own documentation (issue #1275): the environment-variable
 * reference and the cfacts reference, which had a copy each. Belongs to neither, so either may stop calling it if it
 * ever wants other treatment, without the other noticing.
 */
fun String.kdocRefsAsCode(): String = kdocReference.replace(this) { "`${it.groupValues[1]}`" }

/**
 * Escapes every character that could open or close an inline construct in [this], so it renders as written in
 * either output. What a caller substituting an untrusted *value* into Markdown applies to it (issue #795): the
 * mails do, so an address like `_ops_@acme.test` reaches both parts verbatim.
 */
fun String.escapeMarkdown(): String {
    val sb = StringBuilder(length)
    for (c in this) {
        if (c in markdownSignificant) sb.append('\\')
        sb.append(c)
    }
    return sb.toString()
}

/** The characters an inline construct opens or closes with, each escapable with a backslash. */
private const val markdownSignificant = "\\*_`[]()!{}<>#"

/**
 * Renders Markdown to HTML. Pure, transpile-safe Kotlin (no `java.*`, no reflection) in the kernel, so the
 * Kotlin/JS frontend and the JVM backend render identically -- the frontend needs this for both halves of the
 * content story: the Markdown *values* inside a fragment file (see [parseMarkdownFragments]) and whole
 * Markdown *documents* served as pages.
 *
 * ## Supported
 * ATX headings (`#`..`######`), paragraphs, fenced code blocks (``` ```), flat bullet (`-`/`*`/`+`) and
 * ordered (`1.`) lists, blockquotes (`>`), horizontal rules (`---`/`***`/`___`), GitHub-style pipe tables (a
 * header row, a `| --- |` delimiter row, then body rows -- alignment taken from the delimiter's colons), and
 * the inline constructs: code spans (`` `x` ``), links (`[text](url)`), bold (`**x**`/`__x__`), and italic
 * (`*x*`/`_x_`), and a backslash escape of any ASCII punctuation (`\*` is a literal asterisk) -- and, past
 * standard Markdown, three Pandoc-style **attributed** constructs: a bracketed span `[text]{.role}` and an image
 * `![alt](src){.role width=240}` (issue #795), and a fenced div, `::: {.role}` on a line of its own, the blocks it
 * holds, then `:::` (issue #1800, [renderDiv]). See [parseAttrBlock] for what an attribute block may hold, and
 * [MarkdownHooks.decorateSpan] and [MarkdownHooks.decorateDiv] for how a surface realizes a role. The same source
 * renders to plain text with [renderMarkdownText]: **one parser** ([renderBlocks], [renderInline]) drives both through
 * a [MarkdownSink], so the two renderings cannot disagree about what the source says.
 *
 * Deliberately **not** supported (add when the copy needs it): nested lists, reference links, setext headings,
 * and raw inline HTML -- raw HTML is escaped rather than passed through, so a fragment or document can never
 * inject markup.
 *
 * ## Safety
 * All text is HTML-escaped, and link URLs are restricted to http/https/mailto or a relative path (see [safeUrl]) -- a
 * link to a `javascript:` URL is drawn as its text, and an image from one as its alt text. Content today is our own
 * resources, but it is served to a browser, so it is treated as untrusted. An image naming a file ref (`ref:logo`) is
 * drawn from where [MarkdownHooks.refAddress] says, still guarded, and as its alt text where it says nothing (issue
 * #1186).
 *
 * ## Link resolution
 * [resolveUrl] is an optional hook, applied to each link's raw target *before* [safeUrl] (so it can never
 * reintroduce an unsafe scheme). When null, a link's URL is used as written -- the default, and what fragment
 * copy and other in-app Markdown want. A *document* served to the frontend passes a resolver (see
 * [resolveDocLink]) that rewrites the file's repo-relative interior links to an in-app document or the source
 * repository, since a relative href written for a Git checkout points nowhere from inside the app (issue #492).
 */
fun String.renderMarkdown(resolveUrl: ((String) -> String)? = null): String = renderMarkdown(MarkdownHooks(resolveUrl))

/**
 * [renderMarkdown] with every hook (issue #795): [MarkdownHooks.resolveUrl] for link and image targets, and
 * [MarkdownHooks.decorateSpan] for what a role means on this surface.
 */
fun String.renderMarkdown(hooks: MarkdownHooks): String = renderBlocks(this, HtmlSink(hooks))

/**
 * Renders only the **inline** constructs of [this] -- code spans, links, bold, italic -- with no surrounding
 * block element. The counterpart of [renderMarkdown] for a *phrase* that already sits inside markup the caller
 * owns: a line of copy dropped into an existing paragraph, label, or menu item, where a `<p>` (let alone a
 * `<div>`) would be wrong or invalid.
 *
 * Same safety as [renderMarkdown] -- it shares the renderer -- so all text is escaped and link URLs are
 * restricted. Block syntax is not interpreted: a leading `#` or `-` is simply text.
 */
fun String.renderMarkdownInline(resolveUrl: ((String) -> String)? = null): String = renderInline(this, 0, HtmlSink(MarkdownHooks(resolveUrl)))

/** [renderMarkdownInline] with every hook (issue #795). */
fun String.renderMarkdownInline(hooks: MarkdownHooks): String = renderInline(this, 0, HtmlSink(hooks))

/**
 * Renders Markdown to clean **plain text** (issue #795) -- the companion of [renderMarkdown], so one source gives
 * a mail its text part as well as its HTML part, and copy may carry emphasis and roles without either reaching
 * a reader as syntax. The same parser as the HTML rendering, through [TextSink].
 *
 * A heading is its text on a line of its own; a paragraph's wrapped lines join into one; a list is one
 * `- item` (or `1. item`) per line; a quote is its lines, unmarked; a fenced code block is its lines verbatim; a
 * table is one row per line with cells joined by ` | `, the delimiter row dropped; a horizontal rule is nothing. Blocks are separated by a
 * blank line. Inline: emphasis marks and role blocks are dropped (a `{.code}` span is its text), a code span is its
 * text, a link is `text (url)` -- or the bare URL when its text is the URL, or the text alone when the URL is one the
 * HTML refuses -- an image is its alt text, and a backslash escape is the character it escapes. Anything unrecognized
 * is kept as written, so a `${...}` block a fragment carries onward for the frontend passes through untouched, as it
 * does in the HTML renderer.
 */
fun String.renderMarkdownText(): String = renderBlocks(this, TextSink)

/** The block walk: [text] split into lines, each block recognized once and handed to [sink] rendered. */
@KdrPrivate
fun renderBlocks(text: String, sink: MarkdownSink): String =
    sink.document(renderLines(text.replace("\r\n", "\n").replace('\r', '\n').split('\n'), sink))

/** The blocks of [lines], each rendered by [sink]: the walk [renderBlocks] runs, and a fenced div runs on its own lines. */
@KdrPrivate
fun renderLines(lines: List<String>, sink: MarkdownSink): List<String> {
    val blocks = mutableListOf<String>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val commentEnd = htmlCommentEnd(lines, i)
        if (commentEnd != null) {
            i = commentEnd
            continue
        }
        if (!isBlankLine(line)) sink.block(i)
        i = when {
            isBlankLine(line) -> i + 1
            divOpening(line) != null -> renderDiv(blocks, lines, i, sink)
            isDivClose(line) -> {
                sink.note(MarkdownIssue.unmatchedFence, "A closing ':::' with no fenced div open, so it shows as written.", i)
                renderParagraph(blocks, lines, i, sink)
            }
            fenceMarker(line) != null -> renderFencedCode(blocks, lines, i, sink)
            headingLevel(line) > 0 -> renderHeading(blocks, line, i, sink)
            isHorizontalRule(line) -> { blocks.add(sink.rule()); i + 1 }
            bulletContent(line) != null -> renderList(blocks, lines, i, ordered = false, sink)
            orderedContent(line) != null -> renderList(blocks, lines, i, ordered = true, sink)
            isQuoteLine(line) -> renderQuote(blocks, lines, i, sink)
            isTableAt(lines, i) -> renderTable(blocks, lines, i, sink)
            else -> renderParagraph(blocks, lines, i, sink)
        }
    }
    return blocks
}

// --- block constructs -------------------------------------------------------------------------------------

/** Whether [line] starts a block that terminates a running paragraph. */
@KdrPrivate
fun startsBlock(line: String): Boolean =
    isBlankLine(line) || fenceMarker(line) != null || headingLevel(line) > 0 || isHorizontalRule(line) ||
        bulletContent(line) != null || orderedContent(line) != null || isQuoteLine(line) || opensHtmlComment(line) ||
        divOpening(line) != null || isDivClose(line)

/**
 * Whether [line] is wholly an HTML comment, `<!-- ... -->` (issue #1137), which the renderers drop as GitHub does: how a
 * document carries a note for its tools -- the demo documentation marks which bundle each JSON block shows -- that no
 * reader sees, in the app or on GitHub. A comment may also span lines ([htmlCommentEnd], issue #1238); one inside a
 * paragraph is text like any other (raw HTML is never passed through).
 */
@KdrPrivate
fun isHtmlCommentLine(line: String): Boolean {
    val t = line.trim()
    return t.length >= 7 && t.startsWith("<!--") && t.endsWith("-->")
}

/** Whether [line] opens an HTML comment: `<!--` first on the line. It starts a block, so a paragraph ends before it. */
@KdrPrivate
fun opensHtmlComment(line: String): Boolean = line.trimStart().startsWith("<!--")

/**
 * The index after the HTML comment that opens at [lines]`[start]`, or null when no comment opens there (issue #1238).
 * The comment is the lines from the one opening with `<!--` through the one ending with `-->`, one line or several,
 * and the renderers drop them all, as GitHub does. A comment that never closes is not a comment: null, so its lines
 * render as text and the author sees what is wrong, rather than the rest of the document vanishing.
 */
@KdrPrivate
fun htmlCommentEnd(lines: List<String>, start: Int): Int? {
    if (!opensHtmlComment(lines[start])) return null
    if (isHtmlCommentLine(lines[start])) return start + 1
    for (i in start until lines.size) {
        if (lines[i].trimEnd().endsWith("-->")) return i + 1
    }
    return null
}

/** The backtick/tilde run opening a fenced code block, or null when [line] is not a fence. */
@KdrPrivate
fun fenceMarker(line: String): String? {
    val t = line.trimStart()
    return when {
        t.startsWith("```") -> "```"
        t.startsWith("~~~") -> "~~~"
        else -> null
    }
}

/** A fenced code block (verbatim, no inline processing); returns the resume index. */
@KdrPrivate
fun renderFencedCode(blocks: MutableList<String>, lines: List<String>, start: Int, sink: MarkdownSink): Int {
    val marker = fenceMarker(lines[start]) ?: return start + 1
    // The text after the fence is the info string; its first word is the language.
    val language = lines[start].trimStart().removePrefix(marker).trim().substringBefore(' ')
    val body = mutableListOf<String>()
    var i = start + 1
    while (i < lines.size && fenceMarker(lines[i]) != marker) {
        body.add(lines[i])
        i++
    }
    blocks.add(sink.code(language, body.joinToString("\n")))
    // Skip the closing fence when there is one; an unterminated block simply ends at the last line.
    return if (i < lines.size) i + 1 else i
}

// --- fenced divs (Pandoc's, issue #1800) ------------------------------------------------------------------

/**
 * The roles a fenced div opens with at [line], or null when it opens none: three or more colons, then an attribute
 * block with at least one role and nothing else, `::: {.panel}`. One with no role opens nothing, so its closing `:::`
 * is reported as having no partner. Its roles are what it means ([MdRolePlace.block]); a width or a height means
 * nothing on a div, so it is ignored.
 */
@KdrPrivate
fun divOpening(line: String): List<String>? {
    val t = line.trim()
    if (!t.startsWith(":::")) return null
    val rest = t.trimStart(':').trim()
    val (attrs, length) = parseAttrBlock(rest, 0) ?: return null
    return if (length == rest.length && attrs.roles.isNotEmpty()) attrs.roles else null
}

/**
 * Whether [this] Markdown opens with a fenced div (issue #1800): its first line that is not blank is one. For a surface
 * that renders a short value as a phrase unless it is written as blocks, as a mail's closing lines are.
 */
fun String.opensFencedDiv(): Boolean = lineSequence().firstOrNull { !isBlankLine(it) }?.let { divOpening(it) != null } == true

/** Whether [line] closes a fenced div: three or more colons and nothing else. */
@KdrPrivate
fun isDivClose(line: String): Boolean {
    val t = line.trim()
    return t.length >= 3 && t.all { it == ':' }
}

/**
 * A fenced div opening at [start] (issue #1800): the lines up to the `:::` that closes it, rendered as blocks of their
 * own and handed to [MarkdownSink.div] with the opening's roles. Divs nest, each closing line closing the innermost, and
 * a code fence or an HTML comment inside is skipped whole, so a `:::` it shows closes nothing. One that never closes is not a div: its
 * opening line is text, so the author sees it, and the lines after it render as they would without it.
 */
@KdrPrivate
fun renderDiv(blocks: MutableList<String>, lines: List<String>, start: Int, sink: MarkdownSink): Int {
    val roles = divOpening(lines[start]) ?: return start + 1
    var depth = 1
    var j = start + 1
    while (j < lines.size) {
        val line = lines[j]
        val marker = fenceMarker(line)
        val commentEnd = htmlCommentEnd(lines, j)
        if (commentEnd != null) {
            j = commentEnd
            continue
        } else if (marker != null) {
            j++
            while (j < lines.size && fenceMarker(lines[j]) != marker) j++
        } else if (divOpening(line) != null) {
            depth++
        } else if (isDivClose(line)) {
            depth--
            if (depth == 0) break
        }
        j++
    }
    if (j >= lines.size) {
        sink.note(MarkdownIssue.unmatchedFence, "The fenced div opened here is never closed with ':::', so it shows as written.", start)
        blocks.add(sink.paragraph(renderInline(lines[start].trim(), 0, sink)))
        return start + 1
    }
    val inner = renderLines(lines.subList(start + 1, j), OffsetSink(sink, start + 1))
    // Told the opening's line again, after the blocks inside moved it on, so a report places the div's roles there.
    sink.block(start)
    blocks.add(sink.div(roles, sink.document(inner)))
    return j + 1
}

/** [sink] for the lines of a fenced div, which start [offset] lines into the document: places what it reports there. */
private class OffsetSink(private val sink: MarkdownSink, private val offset: Int) : MarkdownSink by sink {
    override fun block(line: Int) = sink.block(line + offset)
    override fun note(code: MarkdownIssue, message: String, line: Int) = sink.note(code, message, line + offset)
}

/** The ATX heading level of [line] (1..6), or 0 when it is not a heading. */
@KdrPrivate
fun headingLevel(line: String): Int {
    var n = 0
    while (n < line.length && line[n] == '#') {
        n++
    }
    // A heading is 1..6 hashes followed by a space (`#foo` is ordinary text).
    return if (n in 1..6 && n < line.length && line[n] == ' ') n else 0
}

@KdrPrivate
fun renderHeading(blocks: MutableList<String>, line: String, index: Int, sink: MarkdownSink): Int {
    val level = headingLevel(line)
    // Trailing hashes are a closing sequence in ATX headings; drop them.
    val text = line.substring(level).trim().trimEnd('#').trim()
    blocks.add(sink.heading(level, text, renderInline(text, 0, sink)))
    return index + 1
}

/**
 * A heading's anchor slug, matching the GitHub scheme documents are authored against: lower-cased, every
 * character that is not a letter, digit, hyphen, or underscore dropped (Markdown emphasis/code markers with
 * them), and spaces turned to hyphens. So `## Validation happens` -> `validation-happens`, which lines up with
 * the `#validation-happens` link a table of contents already carries. A heading with unusual inline markup can
 * slug imperfectly; the cost is a link that scrolls nowhere, never one that misbehaves.
 */
@KdrPrivate
fun headingSlug(text: String): String {
    val sb = StringBuilder(text.length)
    for (c in text.lowercase()) {
        when {
            c.isLetterOrDigit() || c == '-' || c == '_' -> sb.append(c)
            c == ' ' -> sb.append('-')
            // else: punctuation and inline-markup characters are dropped
        }
    }
    return sb.toString()
}

/** Whether [line] is a horizontal rule: three or more `-`, `*`, or `_` and nothing else. */
@KdrPrivate
fun isHorizontalRule(line: String): Boolean {
    val t = line.trim()
    if (t.length < 3) {
        return false
    }
    val c = t[0]
    return (c == '-' || c == '*' || c == '_') && t.all { it == c }
}

/** The content of a bullet-list item (`- x`/`* x`/`+ x`), or null when [line] is not one. */
@KdrPrivate
fun bulletContent(line: String): String? {
    val t = line.trimStart()
    if (t.length < 2 || t[1] != ' ') {
        return null
    }
    val c = t[0]
    // A `* * *` rule also starts with "* "; rules win.
    return if ((c == '-' || c == '*' || c == '+') && !isHorizontalRule(line)) t.substring(2).trim() else null
}

/** The content of an ordered-list item (`1. x`), or null when [line] is not one. */
@KdrPrivate
fun orderedContent(line: String): String? {
    val t = line.trimStart()
    val dot = t.indexOf('.')
    if (dot <= 0 || dot + 1 >= t.length || t[dot + 1] != ' ') {
        return null
    }
    val digits = t.substring(0, dot)
    return if (digits.all { it.isDigit() }) t.substring(dot + 2).trim() else null
}

/** A flat list from consecutive items at [start]; returns the resume index. */
@KdrPrivate
fun renderList(blocks: MutableList<String>, lines: List<String>, start: Int, ordered: Boolean, sink: MarkdownSink): Int {
    val items = mutableListOf<String>()
    var i = start
    while (i < lines.size) {
        val content = if (ordered) orderedContent(lines[i]) else bulletContent(lines[i])
        if (content == null) {
            break
        }
        // An item's text may wrap onto following plain lines (a "lazy continuation").
        val parts = mutableListOf(content)
        var j = i + 1
        while (j < lines.size && !startsBlock(lines[j]) && !isTableAt(lines, j)) {
            parts.add(lines[j].trim())
            j++
        }
        items.add(renderInline(parts.joinToString(" "), 0, sink))
        i = j
    }
    blocks.add(sink.list(ordered, items))
    return i
}

@KdrPrivate
fun isQuoteLine(line: String): Boolean = line.trimStart().startsWith(">")

/** A blockquote from consecutive `>` lines; returns the resume index. */
@KdrPrivate
fun renderQuote(blocks: MutableList<String>, lines: List<String>, start: Int, sink: MarkdownSink): Int {
    val parts = mutableListOf<String>()
    var i = start
    while (i < lines.size && isQuoteLine(lines[i])) {
        parts.add(lines[i].trimStart().removePrefix(">").trim())
        i++
    }
    blocks.add(sink.quote(renderInline(parts.joinToString(" "), 0, sink)))
    return i
}

/** A paragraph: consecutive lines until a blank line or the start of another block. */
@KdrPrivate
fun renderParagraph(blocks: MutableList<String>, lines: List<String>, start: Int, sink: MarkdownSink): Int {
    val parts = mutableListOf(lines[start].trim())
    var i = start + 1
    while (i < lines.size && !startsBlock(lines[i]) && !isTableAt(lines, i)) {
        parts.add(lines[i].trim())
        i++
    }
    blocks.add(sink.paragraph(renderInline(parts.joinToString(" "), 0, sink)))
    return i
}

// --- tables (GitHub-style pipe tables, issue #547) --------------------------------------------------------

/**
 * Whether a table begins at [i]: a header row (any non-blank line carrying a `|`) immediately followed by a
 * delimiter row ([isDelimiterRow]). The two-line requirement is the whole point -- a header row *without* a
 * following delimiter is ordinary prose, so a paragraph that merely contains a `|` is never mistaken for a
 * table. Needs the lookahead, which is why table detection lives here and not in the single-line [startsBlock];
 * the paragraph and list loops consult it directly so a table can still interrupt them.
 */
@KdrPrivate
fun isTableAt(lines: List<String>, i: Int): Boolean =
    i + 1 < lines.size && !isBlankLine(lines[i]) && lines[i].contains('|') && isDelimiterRow(lines[i + 1])

/**
 * Whether [line] is a table delimiter row: `|`-separated cells, each an optional leading colon, one or more
 * dashes, and an optional trailing colon (`---`, `:--`, `--:`, `:-:`). A `|` is required, which is what keeps a
 * bare `---`/`***` horizontal rule from reading as a one-column delimiter.
 */
@KdrPrivate
fun isDelimiterRow(line: String): Boolean {
    if (!line.contains('|')) {
        return false
    }
    val cells = splitTableRow(line)
    return cells.isNotEmpty() && cells.all { isDelimiterCell(it) }
}

@KdrPrivate
fun isDelimiterCell(cell: String): Boolean {
    val c = cell.trim()
    var start = 0
    var end = c.length
    if (end > start && c[start] == ':') start++
    if (end > start && c[end - 1] == ':') end--
    if (end <= start) {
        return false
    }
    for (k in start until end) {
        if (c[k] != '-') return false
    }
    return true
}

/**
 * Splits a table row into cell texts. One optional leading pipe and one optional *unescaped* trailing pipe are
 * dropped (leading/trailing pipes are optional in the grammar), the remaining unescaped `|` characters are the
 * separators, and `\|` becomes a literal `|` in a cell. Each cell is trimmed; other escapes are left for
 * [renderInline] to handle.
 */
@KdrPrivate
fun splitTableRow(line: String): List<String> {
    val t = line.trim()
    val from = if (t.startsWith("|")) 1 else 0
    val to = if (t.endsWith("|") && !t.endsWith("\\|")) t.length - 1 else t.length
    val inner = if (from <= to) t.substring(from, to) else ""
    val cells = mutableListOf<String>()
    val cur = StringBuilder()
    var i = 0
    while (i < inner.length) {
        when (val c = inner[i]) {
            '\\' if i + 1 < inner.length && inner[i + 1] == '|' -> {
                cur.append('|'); i += 2
            }
            '|' -> {
                cells.add(cur.toString().trim()); cur.clear(); i++
            }
            else -> {
                cur.append(c); i++
            }
        }
    }
    cells.add(cur.toString().trim())
    return cells
}

/** The CSS text-align for a delimiter cell's colons: `:-:` center, `--:` right, `:--` left, plain `---` none. */
@KdrPrivate
fun cellAlign(delimiterCell: String): String? {
    val c = delimiterCell.trim()
    val left = c.startsWith(":")
    val right = c.endsWith(":")
    return when {
        left && right -> "center"
        right -> "right"
        left -> "left"
        else -> null
    }
}

/**
 * A table from the header row at [start], the delimiter row at `start + 1`, and the body rows that follow
 * (consecutive lines carrying a `|`, stopping at a blank line or another block). The header decides the column
 * count; a body row with fewer cells is padded and one with more is truncated, so a ragged row renders rather
 * than throwing. Column alignment comes from the delimiter and is applied to every cell in the column. Each
 * cell goes through [renderInline], so links, code spans, and emphasis work inside a cell and everything else is
 * escaped. Returns the resume index.
 */
@KdrPrivate
fun renderTable(blocks: MutableList<String>, lines: List<String>, start: Int, sink: MarkdownSink): Int {
    val headers = splitTableRow(lines[start]).map { renderInline(it, 0, sink) }
    val aligns = splitTableRow(lines[start + 1]).map { cellAlign(it) }
    val cols = headers.size
    val rows = mutableListOf<List<String>>()
    var i = start + 2
    while (i < lines.size && lines[i].contains('|') && !startsBlock(lines[i])) {
        val cells = splitTableRow(lines[i])
        if (cells.size != cols) {
            sink.note(
                MarkdownIssue.raggedRow,
                "A table row has ${cells.size} cell(s) where the header has $cols; it is " +
                    (if (cells.size < cols) "padded" else "cut") + " to fit.",
                i,
            )
        }
        rows.add((0 until cols).map { c -> renderInline(cells.getOrElse(c) { "" }, 0, sink) })
        i++
    }
    blocks.add(sink.table(headers, aligns, rows))
    return i
}

// --- inline constructs ------------------------------------------------------------------------------------

/** Guard on inline nesting (emphasis inside links inside emphasis ...) -- Markdown is external data, so the
 *  recursion carries an explicit depth and fails rather than running away. */
private const val maxInlineDepth = 20

/**
 * Renders the inline constructs of [text] through [sink], everything else as text. Code spans are resolved
 * first, so a `*` inside `` `code` `` is never emphasis; a backslash before ASCII punctuation makes that
 * character literal, which is how a substituted value is kept from opening a construct ([escapeMarkdown]).
 * [depth] bounds the nesting of links/emphasis.
 */
@KdrPrivate
fun renderInline(text: String, depth: Int, sink: MarkdownSink): String {
    if (depth > maxInlineDepth) {
        // Thrown from deep in the recursion; `analyzeMarkdown` catches it by its code, once, as the one true error.
        throw KdrException.mkConv("Markdown inline nesting exceeded $maxInlineDepth levels.").also {
            it.extraData[KdrException.errorCodeKey] = MarkdownIssue.tooDeep
        }
    }
    val sb = StringBuilder()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val consumed = when (c) {
            '\\' -> appendEscape(sb, text, i, sink)
            '`' -> appendCodeSpan(sb, text, i, sink)
            '!' -> appendImage(sb, text, i, sink)
            '[' -> appendLink(sb, text, i, depth, sink).takeIf { it > 0 } ?: appendSpan(sb, text, i, depth, sink)
            '*', '_' -> appendEmphasis(sb, text, i, depth, sink)
            else -> 0
        }
        if (consumed > 0) {
            i += consumed
        } else {
            sb.append(sink.text(c.toString()))
            i++
        }
    }
    return sb.toString()
}

/** A backslash escape: the ASCII punctuation after it, as text; a backslash before anything else is a backslash. */
@KdrPrivate
fun appendEscape(sb: StringBuilder, text: String, start: Int, sink: MarkdownSink): Int {
    if (start + 1 >= text.length || !isAsciiPunctuation(text[start + 1])) return 0
    sb.append(sink.text(text[start + 1].toString()))
    return 2
}

@KdrPrivate
fun isAsciiPunctuation(c: Char): Boolean = c in '!'..'/' || c in ':'..'@' || c in '['..'`' || c in '{'..'~'

/** A `` `code` `` span; returns the characters consumed, or 0 when [start] opens no closed span. */
@KdrPrivate
fun appendCodeSpan(sb: StringBuilder, text: String, start: Int, sink: MarkdownSink): Int {
    val end = text.indexOf('`', start + 1)
    if (end < 0) {
        return 0
    }
    sb.append(sink.codeSpan(text.substring(start + 1, end)))
    return end - start + 1
}

/**
 * A `[label](url)` link; returns the characters consumed, or 0 when [start] opens no complete link. A link title
 * (`[t](url "title")`) is accepted and dropped; only the URL is used, read by [parseLinkTarget].
 */
@KdrPrivate
fun appendLink(sb: StringBuilder, text: String, start: Int, depth: Int, sink: MarkdownSink): Int {
    val close = text.indexOf(']', start + 1)
    if (close < 0 || close + 1 >= text.length || text[close + 1] != '(') {
        return 0
    }
    val (url, paren) = parseLinkTarget(text, close + 1) ?: return 0
    sb.append(sink.link(renderInline(text.substring(start + 1, close), depth + 1, sink), url))
    return paren - start + 1
}

/**
 * The target of a link or an image, whose `(` is at [open]: the URL, and the index of the `)` that closes the target.
 * Null when nothing closes it, and the caller then renders the text as literal.
 *
 * The URL runs to the first whitespace or to the closing `)`. As in CommonMark, parentheses inside it are paired, so
 * `[t](https://example.com/a_(b))` links to all of `https://example.com/a_(b)` (issue #2091), and a URL with a `(` that
 * nothing pairs is no target: it is written `%28`. What follows the whitespace, a title, is skipped. Its parentheses are
 * paired too, except inside double quotes, so a target missing its `)` does not take in the text after it.
 */
@KdrPrivate
fun parseLinkTarget(text: String, open: Int): Pair<String, Int>? {
    var from = open + 1
    while (from < text.length && text[from].isWhitespace()) from++
    var urlEnd = -1 // unknown until the whitespace after the URL
    var unpaired = 0
    var i = from
    while (i < text.length) {
        val c = text[i]
        when {
            c == '(' -> unpaired++
            c == ')' && unpaired > 0 -> unpaired--
            c == ')' -> return text.substring(from, if (urlEnd < 0) i else urlEnd) to i
            c.isWhitespace() && urlEnd < 0 -> if (unpaired > 0) return null else urlEnd = i
            // A quoted title: on to its closing quote, when it has one.
            c == '"' && urlEnd >= 0 -> i = text.indexOf('"', i + 1).takeIf { it > 0 } ?: i
        }
        i++
    }
    return null
}

/**
 * What an attribute block `{.role width=240}` holds (issue #795): roles, and the whitelisted numeric attributes.
 * Closed by construction -- see [parseAttrBlock].
 */
class MdAttrs(val roles: List<String>, val width: Int?, val height: Int?)

/**
 * Parses a Pandoc-style attribute block opening at [start] (`text[start] == '{'`): whitespace-separated tokens,
 * each a `.role` (a name matching `[A-Za-z][A-Za-z0-9-]*`) or `key=value` with [MDR.width] / [MDR.height] and a
 * non-negative integer. Returns the attributes and the block's length, or null when [start] opens no
 * well-formed block -- unclosed, spanning a line, empty, or holding a token of any other shape -- in which case
 * the caller renders the text as literal, like every other unrecognized construct.
 *
 * **Closed by construction.** Only role names and two numeric attributes ever come out, so nothing here can
 * carry a style, an event handler, or raw markup into the output: a `{style=...}` is a malformed block and stays
 * text. Whitelisting the attribute *names* while dropping unknown ones would leave `{.role foo=bar}` valid; the
 * rule is stricter than that, since a misspelled `widht=` silently dropped is a placement that silently fails.
 */
@KdrPrivate
fun parseAttrBlock(text: String, start: Int): Pair<MdAttrs, Int>? {
    if (start >= text.length || text[start] != '{') return null
    val end = text.indexOf('}', start + 1)
    if (end < 0 || text.substring(start + 1, end).contains('\n')) return null
    val tokens = text.substring(start + 1, end).trim().split(' ', '\t').filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return null
    val roles = mutableListOf<String>()
    var width: Int? = null
    var height: Int? = null
    for (token in tokens) {
        when {
            token.startsWith(".") && isRoleName(token.substring(1)) -> roles.add(token.substring(1))
            token.startsWith("${MDR.width}=") -> width = token.substringAfter('=').toIntOrNull()?.takeIf { it >= 0 } ?: return null
            token.startsWith("${MDR.height}=") -> height = token.substringAfter('=').toIntOrNull()?.takeIf { it >= 0 } ?: return null
            else -> return null
        }
    }
    return MdAttrs(roles, width, height) to (end - start + 1)
}

/** A role name: `[A-Za-z][A-Za-z0-9-]*`, ASCII on purpose -- a closed vocabulary, not a natural-language word. */
@KdrPrivate
fun isRoleName(name: String): Boolean =
    name.isNotEmpty() && isAsciiLetter(name[0]) && name.all { isAsciiLetter(it) || it in '0'..'9' || it == '-' }

private fun isAsciiLetter(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z'

/**
 * A bracketed span `[text]{.role}` (issue #795); returns the characters consumed, or 0 when [start] opens no
 * span -- no closing bracket, or no well-formed attribute block right after it. Tried after [appendLink], so
 * `[text](url)` is a link and `[text]` alone is literal text, as before. A span with no role at all is literal
 * too: an empty decoration says nothing. Width and height on a span are accepted by the block and dropped: they
 * place an image, not a phrase.
 */
@KdrPrivate
fun appendSpan(sb: StringBuilder, text: String, start: Int, depth: Int, sink: MarkdownSink): Int {
    val close = text.indexOf(']', start + 1)
    if (close < 0 || close + 1 >= text.length || text[close + 1] != '{') return 0
    val (attrs, attrLength) = parseAttrBlock(text, close + 1) ?: return 0
    if (attrs.roles.isEmpty()) return 0
    sb.append(sink.span(attrs.roles, renderInline(text.substring(start + 1, close), depth + 1, sink)))
    return close + 1 + attrLength - start
}

/** The classes a role list renders as by default, each prefixed so it never meets an app class. */
@KdrPrivate
fun roleClasses(roles: List<String>): String = roles.joinToString(" ") { MDR.classPrefix + escapeHtml(it) }

/**
 * An image `![alt](src)`, with an optional attribute block `{.role width=240}` placing and sizing it (issue
 * #795); returns the characters consumed, or 0 when [start] opens no image. The source is read as a link's
 * target is ([parseLinkTarget]), and goes through the same resolution and guarding -- or, naming a file ref, the
 * surface's address for it ([MarkdownHooks.refAddress]); the alt text is escaped. Roles
 * become classes as a span's do, and width and height are emitted as the plain attributes they are --
 * numbers, so nothing else can ride in on them.
 */
@KdrPrivate
fun appendImage(sb: StringBuilder, text: String, start: Int, sink: MarkdownSink): Int {
    if (start + 1 >= text.length || text[start + 1] != '[') return 0
    val close = text.indexOf(']', start + 2)
    if (close < 0 || close + 1 >= text.length || text[close + 1] != '(') return 0
    val (src, paren) = parseLinkTarget(text, close + 1) ?: return 0
    val alt = text.substring(start + 2, close)
    val attrs = parseAttrBlock(text, paren + 1)
    sb.append(sink.image(alt, src, attrs?.first))
    return paren + 1 + (attrs?.second ?: 0) - start
}

/**
 * `**bold**`/`__bold__` or `*italic*`/`_italic_`; returns the characters consumed, or 0 when [start] opens no
 * closed run. An `_` run must start at a word boundary, so `snake_case_names` stays literal.
 */
@KdrPrivate
fun appendEmphasis(sb: StringBuilder, text: String, start: Int, depth: Int, sink: MarkdownSink): Int {
    val c = text[start]
    if (c == '_' && start > 0 && isWordChar(text[start - 1])) {
        return 0 // intra word underscore: not emphasis
    }
    val double = start + 1 < text.length && text[start + 1] == c
    val marker = if (double) "$c$c" else "$c"
    val from = start + marker.length
    if (from >= text.length) {
        return 0
    }
    val end = text.indexOf(marker, from)
    if (end <= from) {
        return 0 // no closing run, or an empty run (`**`)
    }
    if (c == '_' && end + marker.length < text.length && isWordChar(text[end + marker.length])) {
        return 0 // closing underscore is intra word
    }
    sb.append(sink.emphasis(double, renderInline(text.substring(from, end), depth + 1, sink)))
    return end + marker.length - start
}

@KdrPrivate
fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

/**
 * A link URL restricted to schemes that cannot execute a script: http, https, and mailto, plus relative paths
 * and same-page fragments. Anything else (notably `javascript:`) is refused, as an empty string; a sink asks
 * [isRefusedUrl] and draws the link's text, or the image's alt text, in its place.
 */
@KdrPrivate
fun safeUrl(url: String): String {
    val u = url.trim()
    if (u.isEmpty()) {
        return ""
    }
    val colon = u.indexOf(':')
    val slash = u.indexOf('/')
    // No scheme (no colon before the first slash) => relative or fragment; allow it.
    if (colon < 0 || (slash in 0 until colon)) {
        return u
    }
    val scheme = u.substring(0, colon).lowercase()
    return if (scheme == "http" || scheme == "https" || scheme == "mailto") u else ""
}

/** Whether [url] names a target that [safeUrl] refuses. A blank one names none, so it is not refused. */
@KdrPrivate
fun isRefusedUrl(url: String): Boolean = url.isNotBlank() && safeUrl(url).isEmpty()

/** Escapes the characters that could otherwise close or open markup in element text or an attribute value. */
@KdrPrivate
fun escapeHtml(text: String): String {
    val sb = StringBuilder(text.length)
    for (c in text) {
        when (c) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&#39;")
            else -> sb.append(c)
        }
    }
    return sb.toString()
}
