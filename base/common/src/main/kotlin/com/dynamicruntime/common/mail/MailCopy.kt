package com.dynamicruntime.common.mail

import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.user.AFRAG
import com.dynamicruntime.common.user.INVITE
import com.dynamicruntime.common.user.MAILNS
import com.dynamicruntime.common.user.PublicTestDeployment
import com.dynamicruntime.common.util.MDR
import com.dynamicruntime.common.util.MarkdownHooks
import com.dynamicruntime.common.util.escapeMarkdown
import com.dynamicruntime.common.util.evalTemplate
import com.dynamicruntime.common.util.inlineStyleProblem
import com.dynamicruntime.common.util.opensFencedDiv
import com.dynamicruntime.common.util.renderMarkdown
import com.dynamicruntime.common.util.renderMarkdownInline
import com.dynamicruntime.common.util.renderMarkdownText
import com.dynamicruntime.common.util.sanitizeForDisplay

/**
 * The `mail` fragment file's vocabulary (issue #773): one namespace per mail, each holding a [subject] and a
 * [body]; the [common] namespace every mail shares; and the `${...}` param names the bodies read.
 */
@Suppress("ConstPropertyName")
object MCOPY {
    /** The keys every mail's namespace holds. */
    const val subject = "subject"
    const val body = "body"

    /** Shared by every mail: the [footer] each one ends with, and the [htmlStyle] of the HTML part's body. */
    const val common = "common"
    const val footer = "footer"
    const val htmlStyle = "htmlStyle"

    /**
     * The inline styles of the roles a mail realizes from its copy (issue #1800): a [MDR.panel]'s box, and the
     * [MDR.accent] and [MDR.muted] phrases. Client-written CSS, as [htmlStyle] is, and held with it to
     * `inlineStyleProblem` ([styleKeys]).
     */
    const val panelStyle = "panelStyle"
    const val accentStyle = "accentStyle"
    const val mutedStyle = "mutedStyle"

    /** The [common] keys whose values are inline styles (issue #1800): checked when a client saves them, and as a mail is drawn. */
    val styleKeys: List<String> = listOf(htmlStyle, panelStyle, accentStyle, mutedStyle)

    /**
     * Who every mail is from, as the From header names it (issue #1804): plain words, which a client rewords to name
     * itself (`${clientName}` is bound) and a flavor to name its product. The address beside it is the deployment's.
     */
    const val fromName = "fromName"

    /**
     * The line a public test deployment's mails end with, after the [footer] (issue #1150): the deployment is for
     * testing and development only. Its own key rather than part of the footer, so a client that signs its mails
     * with a footer of its own does not drop it.
     */
    const val testDeploymentNote = "testDeploymentNote"

    /**
     * The line naming the deployment a mail came from, after the [footer] and before the [testDeploymentNote]
     * (issue #1276): `Sent from ${siteHost}.` Its own key for the same reason as the note, and left out when the host
     * is unknown (`INVITE.publicHostFor`) or a client overlays it with nothing.
     */
    const val sentFrom = "sentFrom"

    /**
     * What the deployment promises about the address a mail went to (issue #2040), after the [sentFrom] line and before
     * the [testDeploymentNote]. Empty as shipped, so it is left out; the `reference` flavor says its own.
     */
    const val privacyNote = "privacyNote"

    // The mails, one namespace each: the kernel's list (MAILNS), which the copy editor reads too (issue #1799).
    const val verifyCode = MAILNS.verifyCode
    const val verifyCodePassword = MAILNS.verifyCodePassword
    const val invitation = MAILNS.invitation
    const val signInReminder = MAILNS.signInReminder
    const val claimCode = MAILNS.claimCode
    const val claimNoMatch = MAILNS.claimNoMatch
    const val claimNoMatchInClient = MAILNS.claimNoMatchInClient
    const val claimNoMatchNamed = MAILNS.claimNoMatchNamed

    /** Every mail namespace, for a check that each has its subject and body. */
    val mails: List<String> = MAILNS.all

    // The params.
    const val codeParam = "code"

    /** What `${code}` reads as in a subject (issue #1805): never the code itself, which a locked phone would show. */
    const val codeInSubject = "••••••"
    const val addressParam = "address"
    const val clientParam = "client"
    /** The persona as the claim page wants it typed: `admin`, `member B`. */
    const val personaParam = "persona"
    /** The persona as displayed: `Admin`, `Member B`. */
    const val personaLabelParam = "personaLabel"
    const val urlParam = "url"
    /** The client's display name (`Acme`), supplied by `MailCopy.render` beside [clientParam] whenever a mail has a client. */
    const val clientNameParam = "clientName"
    /** The deployment's host (`dynamicruntime.org`), supplied by `MailCopy.render` whenever it is known (issue #1276). */
    const val siteHostParam = "siteHost"

    /**
     * Bound by every render (issue #795): `true` for the HTML part, `false` for the text part, so a body that
     * genuinely wants different *words* in the two -- "click the button below" against "open this link" -- can
     * branch with `${forHtml ? "…" : "…"}`. Kept rare: the text renderer covers styling, so a `forHtml` in a mail
     * marks a real divergence.
     */
    const val forHtmlParam = "forHtml"

    /**
     * The most a string param may be after sanitizing. Well above the UI default (an invitation link runs to
     * a few hundred characters) and still a bound: a param is a value, never a document.
     */
    const val maxParamLength = 2000
}

/**
 * A mail rendered from its fragment copy: the subject, the `text/plain` part and the `text/html` part, and the name it
 * is from (issue #1804), plain words for the From header, empty when the copy gives none.
 */
class RenderedMail(val subject: String, val text: String, val html: String, val fromName: String = "")

/**
 * Renders a mail from the `mail` fragment file (issue #773), so the copy is authored like every other
 * user-facing sentence -- in Markdown, overlayable per client -- and goes out as one message with a text part
 * and an HTML part from that one source.
 *
 * **Whose copy.** The file is resolved for the [client][render] the mail is *about* -- an invitation's user,
 * a claim's key -- never the caller's, since the sender may be an `allClients` administrator in another
 * client. A client that overlays the file rewords its mails and signs them as itself (the `common.footer`);
 * one that does not gets the shared copy, which names nobody.
 *
 * **Two parts from one source.** The body with its params substituted is rendered twice by the kernel's Markdown
 * renderer, which the frontend shares: [renderMarkdown] gives the HTML part -- paragraphs, inline styles only,
 * no stylesheet, so it survives every mail client -- and [renderMarkdownText] the text part, so the copy may
 * carry emphasis and roles and neither part shows a mark of syntax (issue #795). A param whose value is an
 * `http(s)` URL becomes a link in the HTML part on its own, and stays the bare URL in the text part, where
 * mail clients linkify it.
 *
 * **A substituted value is marked in the copy, and realized here.** The copy sets a value a reader copies out
 * -- the address, the client, the persona, the code -- in a bracketed span with a role: `[${address}]{.value}`,
 * `[${code}]{.code}`. In the HTML part the role is realized through the renderer's span hook as bold (the
 * code large and monospaced), inside an anchor with no `href` and `color: inherit; text-decoration: none`:
 * Gmail's web client turns any address it finds into a `mailto:` link (and a run of digits into a phone number)
 * and offers no opt-out, which makes copying the value fiddly -- but it does not re-linkify inside an existing
 * anchor, so the value renders as styled text and selects normally. Partial by nature (Gmail sometimes rewrites
 * inline styles), and harmless where no linkifier runs. In the text part the span is simply its text, so the
 * phrase the code is read out of stays exactly as written.
 *
 * **The client's name** is supplied as a param beside its id whenever a mail has a client, so the copy can
 * say "at Acme" where the recipe has to say `acme`.
 *
 * **Params are sanitized** before substitution, exactly as an error message's are (`RequestHandler.renderMsg`):
 * the characters that structure a Markdown link or code span are removed and whitespace is collapsed, so a
 * request-supplied value cannot inject a link or markup into a message sent from the deployment's domain.
 * The HTML renderer escapes all text besides, so the two defenses stack.
 */
@Suppress("ConstPropertyName")
object MailCopy {
    /**
     * The mail [mail] (one of `MCOPY.mails`) as [client] reads it, with [params] substituted. Throws when the
     * copy is missing: a mail with no copy is a defect, not a message to send empty.
     */
    fun render(cxt: KdrCxt, client: String?, mail: String, params: Map<String, Any?>): RenderedMail {
        val content = MarkdownFragmentService.get(cxt).effectiveFragmentsFor(cxt, AFRAG.mail, client)?.content
            ?: throw KdrException("The mail fragment file '${AFRAG.mail}' is not declared on this node.")
        fun copy(namespace: String, key: String): String = content[namespace]?.get(key)
            ?: throw KdrException("No mail copy '$namespace.$key' in the fragment file '${AFRAG.mail}'.")

        val withClient = if (client == null || MCOPY.clientNameParam in params) params else {
            params + (MCOPY.clientNameParam to (ClientService.get(cxt).known(client)?.name ?: client))
        }
        // Which deployment sent it (issue #1276): supplied beside the client's name, for the line beneath the footer.
        val siteHost = INVITE.publicHostFor(cxt)
        val named = if (siteHost == null || MCOPY.siteHostParam in withClient) withClient else {
            withClient + (MCOPY.siteHostParam to siteHost)
        }
        // Sanitized, then Markdown-escaped (issue #795): a value is substituted into copy the renderer then reads,
        // so an address like `_ops_@acme.test` must reach both parts verbatim rather than as emphasis. The two
        // defenses stack -- the sanitizer removes what would structure a link, the escape neutralizes the rest.
        val sanitized = named.mapValues { (_, v) -> if (v is String) v.sanitizeForDisplay(MCOPY.maxParamLength) else v }
        val safe = sanitized.mapValues { (_, v) -> if (v is String) v.escapeMarkdown() else v }
        // The mail's dates read in the zone of the client it is about, at the moment it is rendered (issue #1321).
        val env = client?.let { ClientService.get(cxt).scriptEnvOf(cxt, it) }
        // A subject never shows the code, which a locked phone would show (issue #1805): a client's wording that names
        // `${code}` there gets the mask, so the mail still sends and says a code is inside.
        val subjectParams = if (MCOPY.codeParam in sanitized) sanitized + (MCOPY.codeParam to MCOPY.codeInSubject) else sanitized
        val subject = copy(mail, MCOPY.subject).evalTemplate(subjectParams, env = env)
        val body = copy(mail, MCOPY.body)
        // On a public test deployment every mail says so, beneath whatever footer the client signs with (issue #1150).
        val note = if (PublicTestDeployment.isOn(cxt.instanceConfig)) copy(MCOPY.common, MCOPY.testDeploymentNote) else null
        val footer = copy(MCOPY.common, MCOPY.footer)
        // The deployment's line (issue #1276), beneath the footer: only with a host to name, and a client may empty it.
        val sentFrom = copy(MCOPY.common, MCOPY.sentFrom).takeIf { MCOPY.siteHostParam in named && it.isNotBlank() }
        // The deployment's promise about the reader's address (issue #2040), when it makes one.
        val privacy = copy(MCOPY.common, MCOPY.privacyNote).takeIf { it.isNotBlank() }
        // Each closing line after the body, in order: the footer always, then whichever of the others apply.
        val closing = listOfNotNull(footer, sentFrom, privacy, note)

        // The text part: the same source, rendered to plain text (issue #795).
        val forText = safe + (MCOPY.forHtmlParam to false)
        val text = (listOf(body.evalTemplate(forText, env = env)) + closing.map { it.evalTemplate(forText, env = env) })
            .joinToString("\n\n").renderMarkdownText()

        // The HTML part: a URL-valued param written as a Markdown link so the renderer makes it an anchor (the
        // text part keeps the bare URL) -- the label escaped like any value, the target the URL itself; a role a
        // span carries realized as the value styles below.
        val forHtml = sanitized.mapValues { (name, v) ->
            if (v is String && isHttpUrl(v)) "[${v.escapeMarkdown()}]($v)" else safe[name]
        } + (MCOPY.forHtmlParam to true)
        // The client's styles (issue #1800), each one that fails the check left out, so a style a client saved before
        // the check, or loaded forgiven, never reaches a mail.
        fun style(key: String): String = copy(MCOPY.common, key).takeIf { inlineStyleProblem(it) == null }.orEmpty()
        val styles = MailStyles(panel = style(MCOPY.panelStyle), accent = style(MCOPY.accentStyle), muted = style(MCOPY.mutedStyle))
        val hooks = MarkdownHooks(
            decorateSpan = { roles, inner -> decorateSpan(roles, inner, styles) },
            decorateDiv = { roles, inner -> decorateDiv(roles, inner, styles) },
        )
        // A closing line is a phrase, as it always was, unless it opens a fenced div (issue #1800): then it is blocks,
        // so a client can center its footer, and a footer that merely starts with "- " or "# " keeps reading as it did.
        val rendered = body.evalTemplate(forHtml, env = env).renderMarkdown(hooks) +
            closing.joinToString("") {
                val line = it.evalTemplate(forHtml, env = env)
                if (line.opensFencedDiv()) {
                    "<div style=\"$footerStyle\">\n" + line.renderMarkdown(hooks) + "</div>\n"
                } else {
                    "<p style=\"$footerStyle\">" + line.renderMarkdownInline(hooks) + "</p>"
                }
            }
        // Who it is from (issue #1804), as plain words: Markdown reduced to its text, as the subject reads.
        val fromName = copy(MCOPY.common, MCOPY.fromName).evalTemplate(sanitized, env = env).renderMarkdownText().trim()
        return RenderedMail(subject, text, wrapHtml(rendered, style(MCOPY.htmlStyle)), fromName)
    }

    /** The client's styles for the roles a mail realizes (issue #1800), each checked, and empty where it set none. */
    private class MailStyles(val panel: String, val accent: String, val muted: String)

    /**
     * How a span's role is realized in a mail (issue #795): the [MDR.code] role as the code style, [MDR.value] as bold,
     * each an anchor with no `href` so it is never linkified (see the class note); [MDR.accent] and [MDR.muted] in the
     * client's styles (issue #1800); any other role takes the renderer's default. Receives rendered, escaped HTML and
     * wraps it, so nothing here can re-open the escaping, and a client's style is escaped for its attribute.
     */
    private fun decorateSpan(roles: List<String>, innerHtml: String, styles: MailStyles): String? = when {
        MDR.code in roles -> "<a style=\"$codeStyle\">$innerHtml</a>"
        MDR.value in roles -> "<a style=\"$valueStyle\">$innerHtml</a>"
        MDR.accent in roles -> styled("span", styles.accent, innerHtml)
        MDR.muted in roles -> styled("span", styles.muted, innerHtml)
        else -> null
    }

    /**
     * How a fenced div's roles are realized in a mail (issue #1800): a [MDR.panel] as a box in the client's panel style,
     * [MDR.center] as centered, the two together as both; any other role takes the renderer's default.
     */
    private fun decorateDiv(roles: List<String>, innerHtml: String, styles: MailStyles): String? {
        if (MDR.panel !in roles && MDR.center !in roles) return null
        val style = listOfNotNull(styles.panel.takeIf { MDR.panel in roles }, centerStyle.takeIf { MDR.center in roles })
            .joinToString(" ")
        return styled("div", style, "\n" + innerHtml) + "\n"
    }

    /** [innerHtml] in a [tag] with [style], escaped for its attribute; no attribute when the style is empty. */
    private fun styled(tag: String, style: String, innerHtml: String): String =
        if (style.isBlank()) "<$tag>$innerHtml</$tag>" else "<$tag style=\"${escapeHtml(style)}\">$innerHtml</$tag>"

    /** A centered block's style: the one a mail sets itself, since centering needs no client's choice. */
    private const val centerStyle = "text-align: center;"

    /** A value's emphasis, as an anchor with no `href` so it is never linkified (see the class note). */
    private const val valueStyle = "font-weight: bold; color: inherit; text-decoration: none;"

    /** The code: large, monospaced, spaced out, for reading off a phone and typing elsewhere. */
    private const val codeStyle = "font-family: Menlo, Consolas, monospace; font-size: 18px; font-weight: bold; " +
        "letter-spacing: 2px; color: inherit; text-decoration: none;"

    private fun isHttpUrl(v: String): Boolean = v.startsWith("http://") || v.startsWith("https://")

    /** The minimal document around a rendered body: one style on `body`, one bounded column, nothing else. */
    private fun wrapHtml(rendered: String, bodyStyle: String): String =
        "<!DOCTYPE html>\n<html>\n<head>\n<meta charset=\"utf-8\">\n</head>\n" +
            "<body style=\"${escapeHtml(bodyStyle)}\">\n<div style=\"max-width: 600px;\">\n$rendered</div>\n</body>\n</html>\n"

    /** The footer is set off from the message it closes: smaller, and grey. */
    private const val footerStyle = "font-size: 13px; color: #777777;"

    /** Escapes a value for element text or an attribute, as the renderer does: none of it is markup. */
    private fun escapeHtml(value: String): String =
        value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
}
