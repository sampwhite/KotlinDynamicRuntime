package com.dynamicruntime.common.site

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** How a page's marked script tags are pinned to this node's `embed.js` (issue #2007), and what is reported about them. */
class EmbedPinTest : StringSpec({

    val script = EmbedScript("/wa/embed.js:abc123", "sha384-XYZ", "abc123")

    "a marked tag names the hashed script and its integrity, and keeps the rest as written" {
        val page = """<head><script defer src="/wa/embed.js" crossorigin="anonymous" data-kdr-site="grants" data-kdr-pin></script></head>"""
        val pinned = EmbedPin.pin(page, script, "grants")
        pinned.problems.shouldBeEmpty()
        pinned.html shouldBe
            """<head><script defer src="/wa/embed.js:abc123" crossorigin="anonymous" data-kdr-site="grants" data-kdr-pin """ +
            """integrity="sha384-XYZ"></script></head>"""
    }

    "an unmarked tag is left alone, and so is every tag when the build has no script" {
        val page = """<script src="site.js"></script><script src="/wa/embed.js" data-kdr-site="grants" data-kdr-pin></script>"""
        EmbedPin.pin(page, script, "grants").html shouldContain """<script src="site.js"></script>"""
        EmbedPin.pin(page, null, "grants").html shouldBe page
    }

    "a tag gains crossorigin when it has none, and a stale integrity is replaced rather than repeated" {
        val pinned = EmbedPin.pin("""<script src='/wa/embed.js' integrity="sha384-OLD" data-kdr-site=grants data-kdr-pin>""", script, "grants")
        pinned.html shouldBe """<script src="/wa/embed.js:abc123" data-kdr-site=grants data-kdr-pin integrity="sha384-XYZ" crossorigin="anonymous">"""
    }

    "a tag with no src gains one, whatever case its name is written in, and a self-closing tag stays closed" {
        EmbedPin.pin("""<SCRIPT data-kdr-site="grants" data-kdr-pin/>""", script, "grants").html shouldBe
            """<SCRIPT src="/wa/embed.js:abc123" data-kdr-site="grants" data-kdr-pin integrity="sha384-XYZ" crossorigin="anonymous"/>"""
    }

    "a marked tag naming no site, or another site than the page is served for, is reported and still pinned" {
        val none = EmbedPin.pin("""<script src="/wa/embed.js" data-kdr-pin></script>""", script, "grants")
        none.problems shouldHaveSize 1
        none.problems[0] shouldContain "names no site"
        none.html shouldContain "integrity=\"sha384-XYZ\""
        val other = EmbedPin.pin("""<script src="/wa/embed.js" data-kdr-site="claims" data-kdr-pin></script>""", script, "grants")
        other.problems[0] shouldContain "'claims'"
        // With no live site serving pages, there is nothing to compare with.
        EmbedPin.pin("""<script src="/wa/embed.js" data-kdr-pin></script>""", script, null).problems.shouldBeEmpty()
    }

    "an attribute that only begins like the marker does not mark a tag" {
        val page = """<script src="/wa/embed.js" data-kdr-pinned></script>"""
        EmbedPin.pin(page, script, null).html shouldBe page
    }
})
