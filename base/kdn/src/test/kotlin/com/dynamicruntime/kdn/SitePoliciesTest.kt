package com.dynamicruntime.kdn

import com.dynamicruntime.common.content.ComponentImageService
import com.dynamicruntime.common.content.MarkdownDocDef
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.content.UIC
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.home.HCFG
import com.dynamicruntime.common.home.HEP
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.home.sitePolicyFaults
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.webasset.WAS
import com.dynamicruntime.common.webasset.WRES
import com.dynamicruntime.common.user.AUTHP
import com.dynamicruntime.common.user.AFRAG
import com.dynamicruntime.common.home.HCARD
import com.dynamicruntime.common.mail.MailCopy
import com.dynamicruntime.common.mail.MCOPY
import io.kotest.matchers.string.shouldNotContain
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith

/**
 * A deployment's privacy policy and terms of service (issue #1711), and its About page (issue #1769): the `reference`
 * flavor names dynamicruntime.org's, which kdn then declares as documents; the shell config tells every caller, signed
 * in or out, which documents they are; and a signed-out caller can read them. A deployment that names none has neither
 * the links nor the pages.
 *
 * Theme: #DOCDR.
 */
class SitePoliciesTest : StringSpec({
    val reference = TestInstances.reference("sitePolicies1711")
    val plain = TestInstances.default("sitePoliciesPlain1711")

    /** The shell config's state, as a signed-out caller is given it. */
    fun signedOutState(on: KdrCxt): Map<String, Any?> =
        TestHttpClient(on.instanceConfig).sendJsonGetRequest(HEP.homeUiConfig)[EP.results].toJsonMapOrEmpty()[UIC.state].toJsonMapOrEmpty()

    "the reference deployment names its policies to a signed-out caller, who can read them" {
        val state = signedOutState(reference)
        state[HFLD.privacyPolicy] shouldBe SitePolicies.privacyDocId
        state[HFLD.termsOfService] shouldBe SitePolicies.termsDocId
        // And its About page (issue #1769), by its title, which the footer's link says.
        state[HFLD.about] shouldBe SitePolicies.aboutDocId
        state[HFLD.aboutTitle] shouldBe "About Gedra"
        // Each is a document of the shell's, unlisted, so the documents page opens it; and served to anyone.
        val links = state[HFLD.links].toJsonListOfMaps().associateBy { it[HFLD.docId].toOptStr() }
        val http = TestHttpClient(reference.instanceConfig)
        val pages = listOf(
            SitePolicies.privacyDocId to "# Privacy policy",
            SitePolicies.termsDocId to "# Terms of service",
            SitePolicies.aboutDocId to "# About Gedra",
        )
        for ((docId, title) in pages) {
            val link = links[docId].shouldNotBeNull()
            val served = http.sendGetRequestRaw("/st/app/doc/$docId:${link[HFLD.buildId]}")
            served.rptStatusCode shouldBe EXC.ok
            served.rptResponseData.orEmpty() shouldStartWith title
        }
        // The terms link to the policy by its path in the repository, which the app turns into its page.
        val terms = http.sendGetRequestRaw("/st/app/doc/${SitePolicies.termsDocId}:${links[SitePolicies.termsDocId]?.get(HFLD.buildId)}")
        terms.rptResponseData.orEmpty() shouldContain "[Privacy policy](privacy-policy.md)"
    }

    "the reference deployment presents the product as Gedra, and a plain one keeps the runtime's name" {
        // Issue #1769: the wordmark, the tab and link-preview title, and the home page's title, from the flavor's copy.
        fun copy(on: KdrCxt, ns: String, key: String) = MarkdownFragmentService.get(on).resolveFragment(on, HFRAG.home, ns, key)
        copy(reference, HFRAG.homeNs, HFRAG.brand) shouldBe "Gedra"
        copy(reference, HFRAG.siteNs, HFRAG.title) shouldBe "Try Gedra"
        copy(reference, HFRAG.homeNs, HFRAG.title) shouldBe "Try Gedra"
        copy(plain, HFRAG.homeNs, HFRAG.brand) shouldBe "KDR"
        // The link preview's image is Gedra's, from the web resources package the flavor makes the default (issue #1779);
        // a plain deployment names none.
        reference.instanceConfig.get(WRES.defaultKey) shouldBe GedraBranding.webResources
        ComponentImageService.get(reference).packageFile(GedraBranding.webResources, WAS.shareImage).shouldNotBeNull()
        plain.instanceConfig.get(WRES.defaultKey).shouldBeNull()
    }

    "the reference deployment promises what it does with an address, wherever one is typed and under every mail (issue #2040)" {
        fun auth(on: KdrCxt, ns: String, key: String) = MarkdownFragmentService.get(on).resolveFragment(on, AFRAG.auth, ns, key).orEmpty()
        fun home(on: KdrCxt, ns: String, key: String) = MarkdownFragmentService.get(on).resolveFragment(on, HFRAG.home, ns, key).orEmpty()
        val promise = auth(reference, AUTHP.privacyNs, AUTHP.promise)
        promise shouldContain "never sold"
        promise.replace('\n', ' ') shouldContain "Other visitors never see it"
        // A plain deployment promises nothing it has not said itself.
        auth(plain, AUTHP.privacyNs, AUTHP.promise) shouldBe ""
        // The Register card says it word for word, since a card cannot read the auth file's copy.
        val (cardNs, cardKey) = HCARD.registerCopy.split('.')
        home(reference, cardNs, cardKey) shouldContain promise.trim()
        // Nothing the flavor says tells a visitor that others see their address (issue #2039).
        for (text in listOf(promise, home(reference, cardNs, cardKey), auth(reference, "register", "intro"))) {
            text shouldNotContain "can see the email addresses"
        }
        // Every mail closes with the line, under the flavor only.
        MailCopy.render(reference, null, MCOPY.verifyCode, mapOf(MCOPY.codeParam to "123456")).text shouldContain
            "It never sells your address"
        MailCopy.render(plain, null, MCOPY.verifyCode, mapOf(MCOPY.codeParam to "123456")).text shouldNotContain
            "It never sells your address"
        // The guest page's own words are true anywhere guests are offered, so they ship.
        auth(plain, "guest", "limits") shouldContain "We ask for no email and no name"
        // That it is a demonstration, so to enter nothing real, above the forms that ask who a person is: the flavor's.
        for ((ns, key) in listOf("login" to "intro", "register" to "intro")) {
            auth(reference, ns, key) shouldContain "Don't enter anything real"
            auth(plain, ns, key) shouldBe ""
        }
    }

    "the reference deployment says when its data is erased in one wording, and only where it is needed (issue #2154)" {
        val wording = "erased every month, sometimes sooner"
        fun words(file: String, ns: String, key: String) =
            MarkdownFragmentService.get(reference).resolveFragment(reference, file, ns, key).orEmpty().replace('\n', ' ')
        // On every page, in the band, and above the forms that ask who a person is.
        words(HFRAG.home, "testDeployment", "band") shouldContain wording
        words(AFRAG.auth, "login", "intro") shouldContain wording
        words(AFRAG.auth, "register", "intro") shouldContain wording
        // Not said again a few lines from the band: on the home page, on its cards, or on the guest page.
        val (cardNs, cardKey) = HCARD.registerCopy.split('.')
        val (guestNs, guestKey) = HCARD.guestCopy.split('.')
        val quiet = listOf(
            words(HFRAG.home, HFRAG.homeNs, "intro"), words(HFRAG.home, "publicHome", "visitorIntro"),
            words(HFRAG.home, "publicHome", "demosIntro"), words(HFRAG.home, cardNs, cardKey), words(HFRAG.home, guestNs, guestKey),
            words(AFRAG.auth, AUTHP.privacyNs, AUTHP.promise),
        )
        for (text in quiet) {
            text.isNotBlank() shouldBe true
            for (word in listOf("erased", "cleared", "wiped", "every month")) text shouldNotContain word
        }
        words(AFRAG.auth, "guest", "notice") shouldBe ""
        // The documents a visitor starts from say it in the same words.
        val links = signedOutState(reference)[HFLD.links].toJsonListOfMaps().associateBy { it[HFLD.docId].toOptStr() }
        for (docId in listOf("start-here", "walk-through", SitePolicies.aboutDocId)) {
            val served = TestHttpClient(reference.instanceConfig).sendGetRequestRaw("/st/app/doc/$docId:${links[docId]?.get(HFLD.buildId)}")
            served.rptResponseData.orEmpty().replace('\n', ' ') shouldContain wording
        }
    }

    "a deployment that names none has neither the links nor the pages" {
        val state = signedOutState(plain)
        state[HFLD.privacyPolicy].shouldBeNull()
        state[HFLD.termsOfService].shouldBeNull()
        state[HFLD.about].shouldBeNull()
        state[HFLD.links].toJsonListOfMaps().mapNotNull { it[HFLD.docId].toOptStr() }
            .filter { it.startsWith("dynamicruntime-org-") }.shouldBeEmpty()
    }

    "a policy naming a document no component declares refuses the boot" {
        val doc = MarkdownDocDef("ours", "Ours", "docs/ours.md", "Our policy.", listed = false)
        val config = mapOf(HCFG.privacyPolicyDoc to "ours", HCFG.termsOfServiceDoc to "missing", HCFG.aboutDoc to "gone")
        sitePolicyFaults(config::get, listOf(doc)) shouldContainExactly listOf(
            "'${HCFG.termsOfServiceDoc}' names the document 'missing', which no component declares.",
            "'${HCFG.aboutDoc}' names the document 'gone', which no component declares.",
        )
        sitePolicyFaults(emptyMap<String, Any?>()::get, emptyList()).shouldBeEmpty()
    }
})
