package com.dynamicruntime.appui

import com.dynamicruntime.common.app.EMBED
import com.dynamicruntime.common.content.ContentResources
import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.http.request.DirectAccess
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.http.request.SectionAccess
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.uiblock.UiPages
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.kdn.Startup
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotBeBlank
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import java.security.MessageDigest
import java.util.Base64

/**
 * End-to-end coverage for the webapp host's content-serving path through the in-process [TestHttpClient]. The
 * webapp lives under the `app`-focus context root (`wa`), so these use the raw (unrouted) client calls (the
 * auto-routed calls go under the API root, `kda`). [AppUiComponent] is registered before boot -- the same
 * ordering the launcher uses -- so the instance includes [AppUiService] as a content server.
 */
class AppUiHttpTest : StringSpec({

    // Register the webapp host with the VM-global registry before any instance is booted, so the instance's
    // service tier includes it. Registration is idempotent, so repeated spec runs are harmless.

    // One shared instance (component/schema/service init is cached by instance name); each test varies only
    // the inexpensive context name.
    fun client(cxtName: String): TestHttpClient =
        TestHttpClient(Startup.mkTestBootCxt(cxtName, "appUiHttpTest", additionalComponents = listOf(AppUiComponent())).instanceConfig)

    // The embedded resource a request should serve, read from the classpath the same way AppUiService does --
    // so a byte comparison against it proves the response path preserved the file exactly.
    fun resourceBytes(path: String): ByteArray =
        AppUiHttpTest::class.java.getResourceAsStream(path).shouldNotBeNull().use { it.readBytes() }

    "GET /wa serves the webapp HTML shell with the injected bootstrap config" {
        val resp = client("appPage").sendGetRequestRaw("/wa")
        resp.rptStatusCode shouldBe 200
        resp.rptResponseMimeType shouldBe "text/html; charset=utf-8"
        val body = resp.rptResponseData!!
        body shouldContain "<div id=\"root\"></div>"
        // The bundle is referenced by an absolute path built from the live app context root, carrying a
        // `:<hash>` cache-busting suffix (issue #137).
        body shouldContain "src=\"/wa/webapp.js:"
        // The frontend bootstrap: context roots by focus, including this new `app` focus.
        body shouldContain "window.kdrCfg"
        body shouldContain "\"app\":\"wa\""
        // The brand mark's content-addressed name rides the bootstrap so the frontend can address it at a
        // hashed URL and have it cached immutably rather than refetched every load (issue #529).
        body shouldContain "\"${EP.brandMarkName}\":\"brand-mark.svg:"
        // The icons and stylesheet, like the bundle, are referenced by absolute, hash-suffixed paths.
        body shouldContain "href=\"/wa/favicon.svg:"
        body shouldContain "href=\"/wa/favicon-32.png:"
        body shouldContain "href=\"/wa/apple-touch-icon.png:"
        body shouldContain "href=\"/wa/app.css:"
        // The shell itself is never cached, so a reload always fetches the current hashed asset URLs. Pinned to
        // the literal deliberately: this is what actually goes on the wire, and `no-cache` must not silently
        // become `no-store` -- the flattening issue #504 called out as an inviting mistake.
        resp.rptResponseHeaders["cache-control"]?.firstOrNull() shouldBe "no-cache"
    }

    "embed.js is served beside the bundle, and its endpoint says where it is and its integrity hash (issue #1977)" {
        val c = client("appEmbed")
        val info = c.sendGetRequest(EMBED.scriptInfoPath).rptResponseData!!.jsonMap()!![EP.results].toJsonMapOrEmpty()
        val src = info[EMBED.src].shouldNotBeNull() as String
        src shouldStartWith "/wa/${EMBED.scriptFile}:"
        // The integrity is the SHA-384 of the very bytes served, so a page naming it loads only this script.
        val bytes = resourceBytes(AUI.embedResource)
        info[EMBED.integrity] shouldBe "sha384-" + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-384").digest(bytes))
        val served = c.sendGetRequestRaw(src)
        served.rptStatusCode shouldBe 200
        served.rptResponseMimeType shouldBe "application/javascript; charset=utf-8"
        served.rptResponseHeaders["cache-control"]?.firstOrNull() shouldBe ContentResources.cacheControl
        served.rptResponseData shouldBe bytes.toString(Charsets.UTF_8)
    }

    "embed.js at its bare address is revalidated by its ETag, for a page whose tag was not pinned (issue #2007)" {
        val c = client("appEmbedBare")
        val bare = c.sendGetRequestRaw("/wa/${EMBED.scriptFile}")
        bare.rptStatusCode shouldBe 200
        bare.rptResponseHeaders["cache-control"]?.firstOrNull() shouldBe "no-cache"
        val etag = bare.rptResponseHeaders["etag"]?.firstOrNull().shouldNotBeNull()
        bare.rptResponseData shouldBe resourceBytes(AUI.embedResource).toString(Charsets.UTF_8)
        // A browser holding the current copy is told so, with no body.
        c.setHeader("If-None-Match", etag)
        c.sendGetRequestRaw("/wa/${EMBED.scriptFile}").rptStatusCode shouldBe 304
    }

    "the embed's test page is served by a test instance, naming this node's script and its integrity hash (issue #1977)" {
        val c = client("appEmbedTest")
        val info = c.sendGetRequest(EMBED.scriptInfoPath).rptResponseData!!.jsonMap()!![EP.results].toJsonMapOrEmpty()
        val page = c.sendGetRequestRaw("/wa${AUI.embedTestPath}")
        page.rptStatusCode shouldBe 200
        page.rptResponseMimeType shouldBe "text/html; charset=utf-8"
        val html = page.rptResponseData!!
        // The page's tag is marked data-kdr-pin, so it is served pinned to this node's script (issue #2007).
        html shouldContain "src=\"${info[EMBED.src]}\""
        html shouldContain "integrity=\"${info[EMBED.integrity]}\""
        html shouldNotContain "src=\"/wa/${EMBED.scriptFile}\""
        html shouldContain "data-kdr-form="
        html shouldNotContain "{{"
        // Not a page a real deployment serves.
        val real = TestHttpClient(
            Startup.mkTestBootCxt(
                "appEmbedTestReal", "appUiHttpTestReal", mapOf(ACFG.isTestInstance to false),
                additionalComponents = listOf(AppUiComponent()),
            ).instanceConfig,
        )
        real.sendGetRequestRaw("/wa${AUI.embedTestPath}").rptStatusCode shouldBe 404
    }

    "an asset is cached immutably only at a URL whose hash matches its bytes (issues #137, #529)" {
        val c = client("appCache")
        // The shell names the versioned bundle URL; pull the exact suffix out and fetch it.
        val shell = c.sendGetRequestRaw("/wa").rptResponseData!!
        val versioned = Regex("src=\"/wa/(webapp\\.js:[0-9a-f]+)\"").find(shell)!!.groupValues[1]

        // A matched content-addressed URL: the permanent header.
        val hashed = c.sendGetRequestRaw("/wa/$versioned")
        hashed.rptStatusCode shouldBe 200
        hashed.rptResponseMimeType shouldBe "application/javascript; charset=utf-8"
        hashed.rptResponseHeaders["cache-control"]?.firstOrNull() shouldBe ContentResources.cacheControl

        // Every URL that does NOT name these exact bytes still serves the resource, but under no-store so a
        // shared cache cannot pin the wrong content to it (issue #529): a bare URL, a wrong hash, and an empty
        // suffix all fail the match. Previously a bare URL got no header at all and a garbage suffix got the
        // permanent one -- the two divergences #529 fixed.
        for (path in listOf("/wa/webapp.js", "/wa/webapp.js:deadbeef", "/wa/webapp.js:")) {
            val r = c.sendGetRequestRaw(path)
            r.rptStatusCode shouldBe 200
            r.rptResponseHeaders["cache-control"]?.firstOrNull() shouldBe ContentResources.noStore
        }

        // A **binary** asset takes the same rule through serveBinaryResource (its own code path, changed by
        // #529): the hashed PNG icon the shell head names is cached immutably, the bare URL is no-store.
        val png = Regex("href=\"/wa/(favicon-32\\.png:[0-9a-f]+)\"").find(shell)!!.groupValues[1]
        val pngHashed = c.sendGetRequestRaw("/wa/$png")
        pngHashed.rptStatusCode shouldBe 200
        pngHashed.rptResponseMimeType shouldBe "image/png"
        pngHashed.rptResponseHeaders["cache-control"]?.firstOrNull() shouldBe ContentResources.cacheControl
        c.sendGetRequestRaw("/wa/favicon-32.png").rptResponseHeaders["cache-control"]?.firstOrNull() shouldBe
            ContentResources.noStore

        // The brand mark reaches the frontend through the bootstrap, not a shell link, so the property the fix
        // actually delivers -- the bootstrap's name resolving to an immutably-cached asset -- needs its own
        // check (issue #529). Pull the exact name the bootstrap published and fetch it.
        val markName = Regex("\"${EP.brandMarkName}\":\"(brand-mark\\.svg:[0-9a-f]+)\"").find(shell)!!.groupValues[1]
        val markHashed = c.sendGetRequestRaw("/wa/$markName")
        markHashed.rptStatusCode shouldBe 200
        markHashed.rptResponseHeaders["cache-control"]?.firstOrNull() shouldBe ContentResources.cacheControl
    }

    "a leading-colon path does not collapse to the shell (issue #529)" {
        // `/wa/:bogus` once reduced to `"/"` (whole-path substringBefore(':')) and served the full 200 shell,
        // so an unbounded set of URLs answered as the app root. A colon marks an asset name (its `:hash`), so it is
        // still a 404 now that route paths get the shell (issue #1370): no route name carries one.
        val c = client("appColon")
        c.sendGetRequestRaw("/wa/:bogus").rptStatusCode shouldBe EXC.notFound
        c.sendGetRequestRaw("/wa/bogus:1234").rptStatusCode shouldBe EXC.notFound
        c.sendGetRequestRaw("/wa").rptStatusCode shouldBe 200
    }

    "every route path gets the shell, which the frontend routes, and the shell never caches permanently (issue #1370)" {
        val c = client("appDeep")
        for (path in listOf("/wa/docs", "/wa/docs/getting-started", "/wa/users/12", "/wa/docs/a.b:c/d", "/wa/")) {
            val resp = c.sendGetRequestRaw(path)
            resp.rptStatusCode shouldBe 200
            resp.rptResponseMimeType shouldBe "text/html; charset=utf-8"
            // Its asset links are absolute, so they resolve the same at any depth.
            resp.rptResponseData!! shouldContain "src=\"/wa/webapp.js:"
            resp.rptResponseHeaders["cache-control"]?.firstOrNull() shouldBe AUI.shellCacheControl
        }
        // Only a GET (or HEAD) is a page fetch: another method on a route path is a 404, not a 200 page.
        val config = Startup.mkTestBootCxt("appDeepPost", "appUiHttpTest", additionalComponents = listOf(AppUiComponent())).instanceConfig
        for (method in listOf("POST", "PUT", "DELETE")) {
            val handler = RequestHandler(config, method, "/wa/docs/x", LinkedHashMap(), LinkedHashMap())
            handler.testPostData = ""
            handler.handleRequest()
            handler.rptStatusCode shouldBe EXC.notFound
        }
    }

    "a page loads signed out though the API has a gated section of its name, and that section still refuses (issue #2187)" {
        val c = client("appSignedOut")
        // As it comes through a proxy, since a direct read of `operator` needs no login (issue #1255).
        c.setHeader(DirectAccess.forwardedHeader, "for=203.0.113.9")
        val gated = SectionAccess.rules.values.filter { it.isGated }.map { it.section }
        // The names a page has shared with a section, so the test covers what it is for.
        gated shouldContainAll listOf("profile", "files", "operator")
        for (path in buildList {
            UiPages.declared.mapTo(this) { it.path }
            addAll(gated)
            gated.mapTo(this) { "$it/x" }
        }.distinct()) {
            withClue("/wa/$path") {
                val page = c.sendGetRequestRaw("/wa/$path")
                page.rptStatusCode shouldBe EXC.ok
                page.rptResponseMimeType shouldBe AUI.htmlMimeType
            }
        }
        for (section in gated) {
            withClue("/kda/$section/x") { c.sendGetRequestRaw("/kda/$section/x").rptStatusCode shouldBe EXC.authNeeded }
        }
    }

    // The two shells (this one and the dev server's index.html) must not carry their own CSS -- that is how
    // they drifted apart before, leaving production largely unstyled while the dev server looked right. Both
    // link the webapp's single app.css instead, so an inline <style> block here is the bug growing back.
    "the shell carries no CSS of its own -- it links the webapp's single stylesheet" {
        val body = client("appNoInlineCss").sendGetRequestRaw("/wa").rptResponseData!!
        body shouldNotContain "<style>"
    }

    "GET /wa/app.css serves the webapp's stylesheet, whole" {
        val resp = client("appCss").sendGetRequestRaw("/wa/app.css")
        resp.rptStatusCode shouldBe 200
        resp.rptResponseMimeType shouldBe "text/css; charset=utf-8"
        val css = resp.rptResponseData!!
        // Production gets the SAME sheet the dev server serves, not a subset. These are the classes the
        // previous hand-copied production sheet was missing -- one per area of the app -- so this fails if
        // production ever regresses to a partial copy.
        css shouldContain ".app-bar"
        css shouldContain ".app-menu"
        css shouldContain ".home-shell"
        css shouldContain ".markdown"
        css shouldContain ".schema-form"
        css shouldContain ".card"
    }

    "GET /wa/favicon.svg serves the embedded app icon" {
        val resp = client("appIcon").sendGetRequestRaw("/wa/favicon.svg")
        resp.rptStatusCode shouldBe 200
        resp.rptResponseMimeType shouldBe "image/svg+xml"
        // The icon the webapp authored, embedded from its distribution rather than duplicated here.
        resp.rptResponseData!! shouldContain "<svg"
    }

    "GET /wa/brand-mark.svg serves the embedded brand mark" {
        val resp = client("appMark").sendGetRequestRaw("/wa/brand-mark.svg")
        resp.rptStatusCode shouldBe 200
        resp.rptResponseMimeType shouldBe "image/svg+xml"
        resp.rptResponseData!! shouldContain "<svg"
    }

    // The frontend builds the brand mark's URL from the app context root in this bootstrap (it cannot hardcode
    // the path: the dev server serves from the origin root, appui from a context root). If the bootstrap ever
    // stops carrying `contextRoots.app`, the mark silently 404s in production only -- so pin the shape here.
    "the shell's bootstrap carries the app context root the frontend builds asset URLs from" {
        val body = client("appBootstrap").sendGetRequestRaw("/wa").rptResponseData!!
        body shouldContain "\"contextRoots\""
        body shouldContain "\"app\":\"wa\""
    }

    // --- the raster icons: binary, so they must survive as bytes ------------------------------------------

    // The point of the binary response path. A PNG's header is 0x89 'P' 'N' 'G' -- 0x89 is not valid UTF-8,
    // so if these bytes ever went out through the text path, they would come back as "U+FFFD" and the image
    // would be silently corrupt. Comparing against the resource on the classpath proves the whole chain
    // (Gradle copy -> classpath -> read -> response) is byte-exact, which is the only thing that matters here.
    "GET /wa/favicon-32.png serves the PNG icon byte-for-byte" {
        val resp = client("appPng").sendGetRequestRaw("/wa/favicon-32.png")
        resp.rptStatusCode shouldBe 200
        resp.rptResponseMimeType shouldBe "image/png"
        val bytes = resp.rptResponseBytes.shouldNotBeNull()
        // A binary response is bytes only -- it is never also offered as a (lossy) String.
        resp.rptResponseData shouldBe null
        bytes.toList() shouldBe resourceBytes("/webapp/favicon-32.png").toList()
        // The PNG magic number, intact: the high bit in 0x89 is exactly what a UTF-8 round trip destroys.
        bytes.take(4) shouldBe listOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
    }

    "GET /wa/apple-touch-icon.png serves the iOS icon byte-for-byte" {
        val resp = client("appTouchIcon").sendGetRequestRaw("/wa/apple-touch-icon.png")
        resp.rptStatusCode shouldBe 200
        resp.rptResponseMimeType shouldBe "image/png"
        resp.rptResponseBytes.shouldNotBeNull().toList() shouldBe
            resourceBytes("/webapp/apple-touch-icon.png").toList()
    }

    "GET /wa/share-image.png serves the link-preview image byte-for-byte (issue #1688)" {
        val resp = client("appShareImage").sendGetRequestRaw("/wa/share-image.png")
        resp.rptStatusCode shouldBe 200
        resp.rptResponseMimeType shouldBe "image/png"
        resp.rptResponseBytes.shouldNotBeNull().toList() shouldBe resourceBytes("/webapp/share-image.png").toList()
    }

    "the shell's title and link-preview tags come from the site copy, its addresses relative with no public URL (issue #1688)" {
        val body = client("appPreview").sendGetRequestRaw("/wa/docs/start-here").rptResponseData!!
        // Core's own `site` copy, as a deployment with no flavor has it.
        body shouldContain "<title>KotlinDynamicRuntime</title>"
        body shouldContain "<meta property=\"og:title\" content=\"KotlinDynamicRuntime\">"
        body shouldContain "<meta name=\"description\" content=\"Applications built around forms,"
        body shouldContain "<meta property=\"og:description\" content=\"Applications built around forms,"
        body shouldContain "<meta name=\"twitter:card\" content=\"summary_large_image\">"
        // No KDR_PUBLIC_URL: the image by the app root's path, at its hashed name, and no og:url, since only that
        // setting gives an address no request can choose.
        body shouldContain "<meta property=\"og:image\" content=\"/wa/share-image.png:"
        body shouldNotContain "og:url"
    }

    "with a public URL the preview's addresses are absolute, the page's being the app root's (issue #1688)" {
        val cxt = Startup.mkTestBootCxt(
            "appPreviewPublic", "appUiHttpTestPublicUrl", mapOf("KDR_PUBLIC_URL" to "https://site.example/"),
            additionalComponents = listOf(AppUiComponent()),
        )
        val body = TestHttpClient(cxt.instanceConfig).sendGetRequestRaw("/wa/docs/start-here").rptResponseData!!
        body shouldContain "<meta property=\"og:url\" content=\"https://site.example/wa\">"
        body shouldContain "<meta property=\"og:image\" content=\"https://site.example/wa/share-image.png:"
    }

    "the shell escapes what the copy says (issue #1688)" {
        val meta = ShellMeta("Tom & Jerry's <site>", "Say \"hi\"", "/wa/share-image.png", null)
        val html = AppUiPage.render("{}", "wa", { it }, meta)
        html shouldContain "<title>Tom &amp; Jerry&#39;s &lt;site&gt;</title>"
        html shouldContain "<meta property=\"og:description\" content=\"Say &quot;hi&quot;\">"
    }

    "GET /wa/favicon.ico serves the ICO byte-for-byte" {
        val resp = client("appIco").sendGetRequestRaw("/wa/favicon.ico")
        resp.rptStatusCode shouldBe 200
        resp.rptResponseMimeType shouldBe "image/x-icon"
        val bytes = resp.rptResponseBytes.shouldNotBeNull()
        bytes.toList() shouldBe resourceBytes("/webapp/favicon.ico").toList()
        // ICO header: reserved 0x0000 then type 0x0001.
        bytes.take(4) shouldBe listOf(0, 0, 1, 0).map { it.toByte() }
    }

    "GET /wa/webapp.js serves the embedded JS bundle" {
        val resp = client("appBundle").sendGetRequestRaw("/wa/webapp.js")
        resp.rptStatusCode shouldBe 200
        resp.rptResponseMimeType shouldBe "application/javascript; charset=utf-8"
        resp.rptResponseData!!.shouldNotBeBlank()
    }

    "an asset-shaped name the app does not have yields a friendly HTML 404 (app root, no match)" {
        // A route-shaped path is the shell now (issue #1370); a missing file is still a 404.
        for (path in listOf("/wa/does-not-exist.js", "/wa/nosuch.css", "/wa/webapp.jsx")) {
            val resp = client("appMiss").sendGetRequestRaw(path)
            resp.rptStatusCode shouldBe 404
            resp.rptResponseMimeType shouldBe "text/html; charset=utf-8"
            resp.rptResponseData!! shouldContain "Not Found"
        }
    }

    "every response carries a Referrer-Policy, so a page's query never leaves the site (issue #1370)" {
        val c = client("appReferrer")
        for (path in listOf("/wa", "/wa/docs/x", "/wa/app.css", "/wa/does-not-exist.js", "/kda/health")) {
            c.sendGetRequestRaw(path).rptResponseHeaders["referrer-policy"]?.firstOrNull() shouldBe RequestHandler.referrerPolicy
        }
    }
})
