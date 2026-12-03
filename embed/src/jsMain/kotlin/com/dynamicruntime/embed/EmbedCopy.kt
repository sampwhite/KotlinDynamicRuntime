package com.dynamicruntime.embed

import com.dynamicruntime.common.app.EMBED
import com.dynamicruntime.common.util.renderMarkdown
import com.dynamicruntime.common.util.renderMarkdownInline
import com.dynamicruntime.common.util.renderMarkdownText
import kotlinx.browser.document
import org.w3c.dom.Element
import org.w3c.dom.asList

/** How an element shows a piece of copy: as plain text, as inline Markdown, or as Markdown blocks. */
enum class CopyMode { Text, Inline, Block }

/**
 * A member site's copy on its page (issue #2007): each element marked `data-kdr-copy="namespace.key"` shows that key of
 * the copy the page asked for, in the site's client's words, rendered from Markdown. An element whose key has no words
 * keeps what the page wrote, so a page reads well before its copy arrives, and when it does not.
 */
object EmbedCopy {
    /** Elements that hold blocks: their copy is rendered as paragraphs, lists, and headings. */
    private val blockTags = setOf("DIV", "SECTION", "ARTICLE", "MAIN", "ASIDE", "HEADER", "FOOTER", "LI", "TD", "BLOCKQUOTE")

    /** Elements that hold text alone. */
    private val textTags = setOf("TITLE", "OPTION", "TEXTAREA")

    /** The namespace and key [address] names (`namespace.key`), or null when it names none. */
    fun keyOf(address: String): Pair<String, String>? {
        val dot = address.indexOf('.')
        if (dot <= 0 || dot == address.length - 1) return null
        return address.substring(0, dot).trim() to address.substring(dot + 1).trim()
    }

    /** How an element named [tagName] shows its copy. */
    fun modeOf(tagName: String): CopyMode = when (tagName.uppercase()) {
        in textTags -> CopyMode.Text
        in blockTags -> CopyMode.Block
        else -> CopyMode.Inline
    }

    /** The words [address] names in [copy], or null when it names none, or none with words. */
    fun wordsOf(copy: Map<String, Map<String, String>>, address: String): String? {
        val (namespace, key) = keyOf(address) ?: return null
        return copy[namespace]?.get(key)?.takeIf { it.isNotBlank() }
    }

    /** [words] as an element of [mode] shows them: plain text, or HTML rendered from Markdown. */
    fun render(words: String, mode: CopyMode): String = when (mode) {
        CopyMode.Text -> words.renderMarkdownText().trim()
        CopyMode.Inline -> words.trim().renderMarkdownInline()
        CopyMode.Block -> words.renderMarkdown()
    }

    /** Fills every element of the page marked `data-kdr-copy` that [copy] has words for; returns how many it filled. */
    fun fill(copy: Map<String, Map<String, String>>): Int {
        var filled = 0
        for (element in document.querySelectorAll("[${EMBED.copyAttribute}]").asList().filterIsInstance<Element>()) {
            val words = wordsOf(copy, element.getAttribute(EMBED.copyAttribute).orEmpty()) ?: continue
            val mode = modeOf(element.tagName)
            if (mode == CopyMode.Text) element.textContent = render(words, mode) else element.innerHTML = render(words, mode)
            filled++
        }
        return filled
    }
}
