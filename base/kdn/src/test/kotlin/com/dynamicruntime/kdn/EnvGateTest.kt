package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.flavor.FLV
import com.dynamicruntime.common.flavor.FlavorDef
import com.dynamicruntime.common.flavor.flavor
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.http.request.ContentServer
import com.dynamicruntime.common.http.request.DirectAccess
import com.dynamicruntime.common.http.request.DirectAccessMode
import com.dynamicruntime.common.http.request.HttpUtil
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.mail.MAIL
import com.dynamicruntime.common.node.NodeService
import com.dynamicruntime.common.operator.OPS
import com.dynamicruntime.common.site.SITE
import com.dynamicruntime.common.site.SiteDef
import com.dynamicruntime.common.site.SiteSignIn
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.AFLD
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.AUTHC
import com.dynamicruntime.common.user.EGATE
import com.dynamicruntime.common.user.INVITE
import com.dynamicruntime.common.user.RL
import com.dynamicruntime.common.user.ENVA
import com.dynamicruntime.common.user.EnvAuthRules
import com.dynamicruntime.common.user.EnvGate
import com.dynamicruntime.common.user.GOOG
import com.dynamicruntime.common.user.GoogleCodeExchange
import com.dynamicruntime.common.user.JwtKeySource
import com.dynamicruntime.common.user.LSRC
import com.dynamicruntime.common.user.PTD
import com.dynamicruntime.common.user.REGC
import com.dynamicruntime.common.user.UserAuthCookie
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.base64Encode
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toJsonStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.net.URI
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import kotlin.time.Duration.Companion.hours

/**
 * The env gate (issue #1865): a node behind a Google sign-in. A visit to the web app without env access goes straight
 * to Google and back to the page asked for; that sign-in grants env access and signs the person in; any other request
 * without it is refused with the 401 the web app follows; and the gate is simulated for development on an `admin`
 * host under `.localhost`.
 *
 * Google is never called: the instance verifies tokens against this test's own signing key ([GOOG.googleKeySource]),
 * and its code exchange ([EGATE.codeExchange]) hands back the token a test signed for the code, so everything after the
 * trip to Google runs for real.
 */
class EnvGateTest : StringSpec({
    val domain = "gate1865.test"
    val clientId = "kdr-gate-test.apps.googleusercontent.com"
    val testKid = "gate-key-1"
    val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    val keySource = object : JwtKeySource {
        override fun rsaKey(cxt: KdrCxt, kid: String): RSAPublicKey? = if (kid == testKid) keyPair.public as RSAPublicKey else null
    }

    /** The ID token Google would return for each code, as a test arranged it. */
    val tokensByCode = mutableMapOf<String, String>()
    val exchange = object : GoogleCodeExchange {
        override fun idTokenFor(cxt: KdrCxt, code: String, redirectUri: String): String =
            tokensByCode[code] ?: throw KdrException("Google does not know code '$code'.", code = EXC.authNeeded)
    }

    /**
     * A gated node's settings: Google configured against this test's key and exchange. Header trust is left unset,
     * which behind the gate is off even on a test instance.
     */
    fun gateSettings(extra: Map<String, Any?> = emptyMap()): Map<String, Any?> = buildMap {
        put(EGATE.envGate, "googleChallenge")
        put(ACFG.adminEmailDomain, domain)
        put(GOOG.googleClientId, clientId)
        put(GOOG.googleKeySource, keySource)
        put(EGATE.codeExchange, exchange)
        putAll(extra)
    }

    /** The gated instance the file's tests share, each signing in its own address. */
    fun gated(cxtName: String): KdrCxt = Startup.mkTestBootCxt(cxtName, "envGateShared", gateSettings())

    /** A signed ID token, as Google's token endpoint would return it. */
    fun mkIdToken(
        sub: String, email: String, nonce: String?, hd: String? = domain, emailVerified: Boolean = true,
    ): String {
        val header = mapOf(GOOG.alg to GOOG.rs256, GOOG.kid to testKid)
        val claims = buildMap<String, Any?> {
            put(GOOG.sub, sub)
            put(GOOG.aud, clientId)
            put(GOOG.iss, "https://accounts.google.com")
            put(GOOG.exp, (System.currentTimeMillis() / 1000) + 3600)
            put(GOOG.email, email)
            put(GOOG.emailVerified, emailVerified)
            if (hd != null) put(GOOG.hd, hd)
            if (nonce != null) put(GOOG.nonce, nonce)
        }
        val h = header.toJsonStr(compact = true).toByteArray(Charsets.UTF_8).base64Encode()
        val c = claims.toJsonStr(compact = true).toByteArray(Charsets.UTF_8).base64Encode()
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keyPair.private)
        signer.update("$h.$c".toByteArray(Charsets.UTF_8))
        return "$h.$c.${signer.sign().base64Encode()}"
    }

    fun location(handler: RequestHandler): String = handler.rptResponseHeaders["location"]?.firstOrNull().shouldNotBeNull()

    /** The query of a redirect to Google's authorization endpoint. */
    fun googleQuery(handler: RequestHandler): Map<String, Any?> {
        handler.rptStatusCode shouldBe 303
        val to = location(handler)
        to shouldStartWith EGATE.authorizeUri
        return HttpUtil.parseQuery(URI(to).rawQuery)
    }

    /** Google's return to the callback with [code] for the sign-in [query] started. */
    fun callback(client: TestHttpClient, query: Map<String, Any?>, code: String): RequestHandler =
        client.sendGetRequest(EGATE.callbackPath, mapOf(EGATE.codeParam to code, EGATE.stateParam to query[EGATE.stateParam]))

    /** Signs [email] in through the gate on [client], returning where the callback sent the browser. */
    fun signIn(client: TestHttpClient, email: String, page: String = "/wa"): String {
        val query = googleQuery(client.sendGetRequestRaw(page))
        val code = "code-$email"
        tokensByCode[code] = mkIdToken("sub-$email", email, query[EGATE.nonceParam] as String)
        val back = callback(client, query, code)
        back.rptStatusCode shouldBe 303
        return location(back)
    }

    fun envAuthOf(client: TestHttpClient): String? = client.sendGetRequest(AEP.selfInfo).createdCxt?.envAuthEmail

    /** A caller with no session whose requests come from [peer], through no proxy. */
    fun directCaller(cxt: KdrCxt, peer: String = "127.0.0.1"): TestHttpClient =
        TestHttpClient(cxt.instanceConfig).also { it.peerAddress = peer }

    /** Refused by the gate itself, which says where to sign in, rather than by the section behind it. */
    fun shouldBeRefusedByGate(answer: RequestHandler) {
        answer.rptStatusCode shouldBe EXC.authNeeded
        answer.rptResponseData?.jsonMap().shouldNotBeNull()[EP.errorCode] shouldBe EP.envAuthRequiredCode
    }

    "a visit to the web app goes straight to Google, and the sign-in returns to the page asked for, with env access" {
        val cxt = gated("gateRoundTrip")
        val client = TestHttpClient(cxt.instanceConfig)
        val query = googleQuery(client.sendGetRequestRaw("/wa/reports", mapOf("tab" to "2")))
        query[EGATE.clientIdParam] shouldBe clientId
        query[EGATE.hdParam] shouldBe domain
        query[EGATE.responseTypeParam] shouldBe EGATE.codeResponse
        (query[EGATE.redirectUriParam] as String) shouldContain "/kda${EGATE.callbackPath}"
        tokensByCode["c-ada"] = mkIdToken("sub-ada", "ada@$domain", query[EGATE.nonceParam] as String)
        val back = callback(client, query, "c-ada")
        back.rptStatusCode shouldBe 303
        location(back) shouldBe "/wa/reports?tab=2"
        // Signed in, as a user of the deployment's own, with env access the gate's.
        client.cookies[AUTHC.authCookie].shouldNotBeNull()
        envAuthOf(client) shouldBe "ada@$domain"
        val user = UserService.get(cxt).queryLinkedIdentity(cxt, LSRC.google, "sub-ada").shouldNotBeNull()
        user.primaryId shouldBe "ada@$domain"
        // The web app is now served rather than sent to Google.
        client.sendGetRequestRaw("/wa/reports").rptResponseHeaders["location"].shouldBeNull()
    }

    "with a registration client, the sign-in makes its user there, with the auto-admin roles" {
        // Issue #1867: a deployment beside a public website keeps its own people and its visitors in one client.
        val cxt = Startup.mkTestBootCxt(
            "gateRegClient", "envGateRegClient",
            gateSettings(mapOf(REGC.client to RegistrationClientComponent.clientId, REGC.role to "lead")),
            additionalComponents = listOf(RegistrationClientComponent()),
        )
        val email = "staff@$domain"
        signIn(TestHttpClient(cxt.instanceConfig), email)
        val user = UserService.get(cxt).queryByPrimaryId(cxt, email).shouldNotBeNull()
        user.client shouldBe RegistrationClientComponent.clientId
        user.roles.toSet() shouldBe setOf(ROLE.user, ROLE.admin, ROLE.allClients)
    }

    "a request other than a web app visit is refused with the 401 the web app follows, and health still answers" {
        val cxt = gated("gateRefuses")
        val client = TestHttpClient(cxt.instanceConfig)
        val refused = client.sendGetRequest(AEP.selfInfo)
        refused.rptStatusCode shouldBe EXC.authNeeded
        val envelope = refused.rptResponseData?.jsonMap().shouldNotBeNull()
        envelope[EP.errorCode] shouldBe EP.envAuthRequiredCode
        envelope[EP.extraData].toJsonMapOrEmpty()[EP.envAuthLoginUrl] shouldBe "/kda${EGATE.startPath}"
        client.sendGetRequest("/health").rptStatusCode shouldBe EXC.ok
        // A test instance does not trust the env-auth header behind the gate: the header is no way past it.
        EnvAuthRules.isTrusted(cxt.instanceConfig) shouldBe false
        client.setHeader(ENVA.header, "header@$domain")
        client.sendGetRequest(AEP.selfInfo).rptStatusCode shouldBe EXC.authNeeded
    }

    "a direct read of the operator surface passes the gate, and no other direct request does (issue #2202)" {
        val cxt = gated("gateDirectRead")
        val onNode = directCaller(cxt)
        // What `kdr-node status` reads.
        for (path in listOf(OPS.systemInfoPath, OPS.bootChecksPath, FLV.operatorPath)) {
            val answer = onNode.sendGetRequest(path)
            answer.rptStatusCode shouldBe EXC.ok
            // It is let in as nobody: no env access comes of it.
            answer.createdCxt.shouldNotBeNull().envAuthEmail.shouldBeNull()
        }
        val view = onNode.sendGetRequest(EGATE.surfacePath).rptResponseData?.jsonMap().shouldNotBeNull()
        view[EP.results].toJsonMapOrEmpty()[EGATE.directAccess] shouldBe DirectAccessMode.loopback.name

        shouldBeRefusedByGate(onNode.sendEditRequest(OPS.cacheReloadPath, null, emptyMap(), HttpMethod.POST))
        shouldBeRefusedByGate(onNode.sendGetRequest(AEP.selfInfo))
        onNode.sendGetRequestRaw("/wa").rptStatusCode shouldBe 303
        // Another machine's, and a visitor's, which the proxy names either way.
        shouldBeRefusedByGate(directCaller(cxt, "203.0.113.7").sendGetRequest(OPS.systemInfoPath))
        for ((header, value) in listOf("X-Forwarded-For" to "203.0.113.7", DirectAccess.forwardedHeader to "for=203.0.113.7")) {
            val visitor = directCaller(cxt).also { it.setHeader(header, value) }
            shouldBeRefusedByGate(visitor.sendGetRequest(OPS.systemInfoPath))
        }

        val off = Startup.mkTestBootCxt(
            "gateDirectOff", "envGateDirectOff",
            gateSettings(mapOf(DirectAccess.directAccessEnvVar.name to DirectAccessMode.off.name)),
        )
        shouldBeRefusedByGate(directCaller(off).sendGetRequest(OPS.systemInfoPath))
    }

    "the start path returns to the page the browser names, fragment included, and never to another site" {
        val cxt = gated("gateStart")
        val client = TestHttpClient(cxt.instanceConfig)
        val query = googleQuery(client.sendGetRequest(EGATE.startPath, mapOf(EP.envAuthNextParam to "/wa/forms?g=1#top")))
        tokensByCode["c-bo"] = mkIdToken("sub-bo", "bo@$domain", query[EGATE.nonceParam] as String)
        location(callback(client, query, "c-bo")) shouldBe "/wa/forms?g=1#top"
        // Somewhere else, or off the web app, is replaced by the web app's root.
        EnvGate.returnPath(cxt.instanceConfig, "https://evil.example/") shouldBe "/wa"
        EnvGate.returnPath(cxt.instanceConfig, "//evil.example/wa") shouldBe "/wa"
        EnvGate.returnPath(cxt.instanceConfig, "/kda/admin/user/list") shouldBe "/wa"
        EnvGate.returnPath(cxt.instanceConfig, "/wasteland") shouldBe "/wa"
        // The content root's pages are visits too.
        EnvGate.returnPath(cxt.instanceConfig, "/cp/welcome?x=1") shouldBe "/cp/welcome?x=1"
    }

    "sign-ins started together in one browser each return to their own page" {
        val cxt = gated("gateTabs")
        val client = TestHttpClient(cxt.instanceConfig)
        // Two tabs whose env access lapsed together each start a sign-in before either comes back.
        val first = googleQuery(client.sendGetRequestRaw("/wa/one"))
        val second = googleQuery(client.sendGetRequestRaw("/wa/two"))
        tokensByCode["c-tab1"] = mkIdToken("sub-tabs", "tabs@$domain", first[EGATE.nonceParam] as String)
        tokensByCode["c-tab2"] = mkIdToken("sub-tabs", "tabs@$domain", second[EGATE.nonceParam] as String)
        location(callback(client, second, "c-tab2")) shouldBe "/wa/two"
        location(callback(client, first, "c-tab1")) shouldBe "/wa/one"
        envAuthOf(client) shouldBe "tabs@$domain"
    }

    "a content root page and a HEAD request go to Google as a web app visit does; a static resource is refused" {
        val cxt = gated("gatePages")
        val client = TestHttpClient(cxt.instanceConfig)
        val query = googleQuery(client.sendGetRequestRaw("/cp/welcome"))
        tokensByCode["c-content"] = mkIdToken("sub-content", "content@$domain", query[EGATE.nonceParam] as String)
        location(callback(client, query, "c-content")) shouldBe "/cp/welcome"
        val head = RequestHandler(cxt.instanceConfig, "HEAD", "/wa/forms", emptyMap(), mutableMapOf())
        head.handleRequest()
        googleQuery(head)
        TestHttpClient(cxt.instanceConfig).sendGetRequestRaw("/st/anything.js").rptStatusCode shouldBe EXC.authNeeded
    }

    "the callback is held to the Google sign-in's per-IP ceiling" {
        val cxt = Startup.mkTestBootCxt("gateLimited", "envGateLimited", gateSettings())
        val client = TestHttpClient(cxt.instanceConfig).also { it.peerAddress = "198.51.100.7" }
        val statuses = (1..RL.pwPerIpMax + 1).map {
            val query = googleQuery(client.sendGetRequestRaw("/wa"))
            callback(client, query, "no-such-code-$it").rptStatusCode
        }
        // Google refuses every made-up code; the last attempt is not sent to Google at all.
        statuses.dropLast(1).toSet() shouldBe setOf(EXC.authNeeded)
        statuses.last() shouldBe EXC.tooManyRequests
    }

    "a bad state, a wrong nonce, and an account that is not the deployment's own are each refused before any user is made" {
        val cxt = gated("gateRefusals")
        val users = UserService.get(cxt)

        // A state that is not the one this browser was sent with.
        val stranger = TestHttpClient(cxt.instanceConfig)
        val query = googleQuery(stranger.sendGetRequestRaw("/wa"))
        tokensByCode["c-state"] = mkIdToken("sub-state", "state@$domain", query[EGATE.nonceParam] as String)
        stranger.sendGetRequest(EGATE.callbackPath, mapOf(EGATE.codeParam to "c-state", EGATE.stateParam to "forged"))
            .rptStatusCode shouldBe EXC.badInput
        // The state is spent by a return, good or not: one that failed at Google cannot be used again.
        callback(stranger, query, "c-no-such-code").rptStatusCode shouldBe EXC.authNeeded
        callback(stranger, query, "c-state").rptStatusCode shouldBe EXC.badInput

        fun refusedWith(email: String, status: Int, token: (nonce: String) -> String) {
            val client = TestHttpClient(cxt.instanceConfig)
            val q = googleQuery(client.sendGetRequestRaw("/wa"))
            val code = "c-refuse-$email-${q[EGATE.nonceParam]}"
            tokensByCode[code] = token(q[EGATE.nonceParam] as String)
            val back = callback(client, q, code)
            back.rptStatusCode shouldBe status
            client.cookies[AUTHC.authCookie].shouldBeNull()
        }
        refusedWith("nonce@$domain", EXC.authNeeded) { mkIdToken("sub-nonce", "nonce@$domain", "not-the-nonce") }
        refusedWith("hd@$domain", EXC.notAuthorized) { mkIdToken("sub-hd", "hd@$domain", it, hd = "other.test") }
        refusedWith("nohd@$domain", EXC.notAuthorized) { mkIdToken("sub-nohd", "nohd@$domain", it, hd = null) }
        refusedWith("unverified@$domain", EXC.notAuthorized) { mkIdToken("sub-unv", "unverified@$domain", it, emailVerified = false) }
        refusedWith("outsider@other.test", EXC.notAuthorized) { mkIdToken("sub-out", "outsider@other.test", it, hd = "other.test") }
        val refused = listOf("state@$domain", "nonce@$domain", "hd@$domain", "nohd@$domain", "unverified@$domain", "outsider@other.test")
        for (address in refused) {
            users.queryIdentityByAddress(cxt, address).shouldBeNull()
        }
    }

    "an outside account is offered Google's chooser, to pick another" {
        val cxt = gated("gateChooser")
        val client = TestHttpClient(cxt.instanceConfig)
        val q = googleQuery(client.sendGetRequestRaw("/wa/home"))
        tokensByCode["c-chooser"] = mkIdToken("sub-chooser", "someone@other.test", q[EGATE.nonceParam] as String, hd = "other.test")
        val refused = callback(client, q, "c-chooser")
        refused.rptResponseData.shouldNotBeNull() shouldContain "Use another Google account"
        val another = client.sendGetRequest(
            EGATE.startPath, mapOf(EP.envAuthNextParam to "/wa/home", EGATE.promptParam to EGATE.selectAccount),
        )
        googleQuery(another)[EGATE.promptParam] shouldBe EGATE.selectAccount
    }

    "env access is the gate's own cookie, whoever the session acts as, and lasts only its lifetime" {
        val cxt = gated("gateAccess")
        val client = TestHttpClient(cxt.instanceConfig)
        signIn(client, "cy@$domain")
        envAuthOf(client) shouldBe "cy@$domain"
        val session = client.cookies[AUTHC.authCookie].shouldNotBeNull()
        val access = client.cookies[EGATE.accessCookie].shouldNotBeNull()

        // The session alone -- as a code sign-in to the same address would leave -- has no env access.
        val sessionOnly = TestHttpClient(cxt.instanceConfig).also { it.cookies[AUTHC.authCookie] = session }
        sessionOnly.sendGetRequest(AEP.selfInfo).rptStatusCode shouldBe EXC.authNeeded
        // The env access alone gets through, with nobody signed in.
        val accessOnly = TestHttpClient(cxt.instanceConfig).also { it.cookies[EGATE.accessCookie] = access }
        val anonymous = accessOnly.sendGetRequest(AEP.selfInfo)
        anonymous.rptStatusCode shouldBe EXC.ok
        anonymous.createdCxt?.envAuthEmail shouldBe "cy@$domain"
        anonymous.createdCxt?.userProfile?.isLoggedIn shouldBe false
        // A lapsed one is no access; the next visit goes back through Google.
        val node = NodeService.get(cxt)
        val lapsed = TestHttpClient(cxt.instanceConfig).also {
            it.cookies[EGATE.accessCookie] = EnvGate.EnvGateAccess("cy@$domain", System.currentTimeMillis() - 1000).encode(node)
        }
        lapsed.sendGetRequest(AEP.selfInfo).rptStatusCode shouldBe EXC.authNeeded
        googleQuery(lapsed.sendGetRequestRaw("/wa"))
    }

    "a person keeps env access as another user, and a sign-in keeps whoever is signed in" {
        val cxt = gated("gateApart")
        val ada = TestHttpClient(cxt.instanceConfig)
        signIn(ada, "ada.apart@$domain")
        val adaId = ada.sendGetRequest(AEP.selfInfo).createdCxt?.userProfile?.userId.shouldNotBeNull()
        val bo = TestHttpClient(cxt.instanceConfig)
        signIn(bo, "bo.apart@$domain")

        // Bo's browser comes to act as Ada (a switch, or a sign-in as her): Bo's env access stays, and nothing loops.
        bo.cookies[AUTHC.authCookie] = ada.cookies[AUTHC.authCookie]!!
        val asAda = bo.sendGetRequest(AEP.selfInfo)
        asAda.rptStatusCode shouldBe EXC.ok
        asAda.createdCxt?.userProfile?.userId shouldBe adaId
        asAda.createdCxt?.envAuthEmail shouldBe "bo.apart@$domain"
        bo.sendGetRequestRaw("/wa").rptResponseHeaders["location"].shouldBeNull()

        // Signed in as Ada with no env access, Bo signs in to Google: the session stays Ada's.
        val adaSession = TestHttpClient(cxt.instanceConfig).also { it.cookies[AUTHC.authCookie] = ada.cookies[AUTHC.authCookie]!! }
        signIn(adaSession, "bo.apart@$domain")
        val after = adaSession.sendGetRequest(AEP.selfInfo)
        after.createdCxt?.userProfile?.userId shouldBe adaId
        after.createdCxt?.envAuthEmail shouldBe "bo.apart@$domain"
    }

    // --- The allow list and the anonymous surface (issue #1866) ---

    "the allow list opens the endpoints it names to a caller without env access, and nothing beside them" {
        val cxt = Startup.mkTestBootCxt(
            "gateAllow", "envGateAllow",
            gateSettings(mapOf(EGATE.allowList to listOf("GET /auth/ui/config", "get  /gedra/acme/formDoc"))),
        )
        val client = TestHttpClient(cxt.instanceConfig)
        client.sendGetRequest(AEP.authUiConfig).rptStatusCode shouldBe EXC.ok
        // Its neighbor in the same section is not on the list.
        client.sendGetRequest(AEP.selfInfo).rptStatusCode shouldBe EXC.authNeeded
        // An entry is normalized: the method upper-cased, one space.
        EnvGate.allowList(cxt.instanceConfig) shouldBe setOf("GET /auth/ui/config", "GET /gedra/acme/formDoc")
    }

    "embed.js passes the gate without env access, and nothing else under the web app's root does" {
        // Issue #1977: a site's visitor loads the script without ever signing in to KDR, and it is public code. This
        // instance serves no web app, so what passes is answered by no one (a 404) -- the gate let it through.
        val visitor = TestHttpClient(gated("gateEmbed").instanceConfig)
        visitor.sendGetRequestRaw("/wa/embed.js").rptStatusCode shouldBe EXC.notFound
        visitor.sendGetRequestRaw("/wa/embed.js:1a2b3c").rptStatusCode shouldBe EXC.notFound
        // A page beside it still goes to Google.
        visitor.sendGetRequestRaw("/wa/embed.jsx").rptStatusCode shouldBe 303
        visitor.sendGetRequestRaw("/wa/forms").rptStatusCode shouldBe 303
    }

    "the anonymous surface is the gate's paths, health, and the allow list, and a test can hold a node to it" {
        val cxt = Startup.mkTestBootCxt(
            "gateSurface", "envGateSurface",
            gateSettings(mapOf(EGATE.allowList to "GET /auth/ui/config, POST /auth/newContact/sendVerify")),
        )
        val expected = listOf(
            "GET /kda/auth/envGate/callback", "GET /kda/auth/envGate/start", "POST /kda/auth/newContact/sendVerify",
            "GET /kda/auth/ui/config", "GET /kda/health", "GET /wa/embed.js",
        )
        val surface = EnvGate.anonymousSurface(cxt)
        surface.map { it.toString() } shouldBe expected
        surface.first { it.path == "/kda/health" }.source shouldBe EGATE.sourceHealth
        // The one resource outside the API the gate passes (issue #1977), its own like its two endpoints.
        surface.first { it.path == "/wa/embed.js" }.source shouldBe EGATE.sourceGate
        surface.first { it.path == "/kda/auth/ui/config" }.source shouldBe EGATE.sourceAllowList
        EnvGate.requireAnonymousSurface(cxt, expected)
        shouldThrow<IllegalStateException> { EnvGate.requireAnonymousSurface(cxt, expected - "GET /kda/auth/ui/config") }
            .message.orEmpty() shouldContain "unexpectedly: GET /kda/auth/ui/config"
    }

    "components add their own entries to a flavor's allow list, and the surface names who added each" {
        class SiteComponent(
            override val providerName: String,
            private val defines: Boolean,
            private val entry: String,
        ) : ComponentDefinition {
            override fun flavorDefs(cxt: KdrCxt) =
                if (defines) listOf(FlavorDef("gateSite", "A site beside a gated node.")) else emptyList()
            override fun flavors(cxt: KdrCxt) = listOf(flavor("gateSite") { add(EGATE.allowList, entry) })
        }
        val cxt = Startup.mkTestBootCxt(
            "gateAdded", "envGateAdded", gateSettings(mapOf(FLV.deployFlavorsEnvVar.name to "gateSite")),
            additionalComponents = listOf(
                SiteComponent("siteLeads", defines = true, entry = "POST /auth/newContact/sendVerify"),
                SiteComponent("siteVideos", defines = false, entry = "GET /auth/ui/config"),
                // Two components may add one entry; the surface names both.
                SiteComponent("siteLeads2", defines = false, entry = "GET /auth/ui/config"),
            ),
        )
        EnvGate.allowList(cxt.instanceConfig) shouldBe setOf("POST /auth/newContact/sendVerify", "GET /auth/ui/config")
        val byPath = EnvGate.anonymousSurface(cxt).associateBy { it.path }
        byPath.getValue("/kda/auth/newContact/sendVerify").component shouldBe "siteLeads"
        byPath.getValue("/kda/auth/ui/config").component shouldBe "siteVideos, siteLeads2"
        byPath.getValue("/kda/health").component.shouldBeNull()
        TestHttpClient(cxt.instanceConfig).sendGetRequest(AEP.authUiConfig).rptStatusCode shouldBe EXC.ok
    }

    "a live member site's calls and pages pass the gate, and nothing beside them does (issue #2006)" {
        val pages = object : ContentServer {
            override fun serve(cxt: KdrCxt, handler: RequestHandler): Boolean {
                handler.sendStringResponse("<p>Member page</p>", EXC.ok, "text/html; charset=utf-8")
                return true
            }
        }
        val site = SiteDef("gateMembers", "gatemembers2006", "A member site beside a gated node.",
            publicCalls = listOf("GET /auth/ui/config"), pages = pages)
        val cxt = Startup.mkTestBootCxt(
            "gateMemberSite", "envGateMemberSite", gateSettings(mapOf(SITE.liveEnvVar.name to site.name)),
            additionalComponents = listOf(SiteFixture(listOf(site))),
        )
        val visitor = TestHttpClient(cxt.instanceConfig)
        // What a site's pages call to register and sign a visitor in, and the site's own call.
        visitor.sendGetRequest(AEP.createToken).rptStatusCode shouldBe EXC.ok
        visitor.sendGetRequest(AEP.selfInfo).rptStatusCode shouldBe EXC.ok
        visitor.sendGetRequest(AEP.authUiConfig).rptStatusCode shouldBe EXC.ok
        // The site's pages under the content root, without a trip to Google.
        visitor.sendGetRequestRaw("/cp/apply").rptStatusCode shouldBe EXC.ok
        // Anything else still needs env access: an endpoint the site does not call, and the web app's pages -- one named as
        // a section among them, whose roles it is not held to (issue #2187).
        visitor.sendGetRequest(EGATE.surfacePath).rptStatusCode shouldBe EXC.authNeeded
        visitor.sendGetRequestRaw("/wa/forms").rptStatusCode shouldBe 303
        visitor.sendGetRequestRaw("/wa/profile").rptStatusCode shouldBe 303
        val surface = EnvGate.anonymousSurface(cxt)
        surface.first { it.path == "/kda/auth/ui/config" }.source shouldBe EGATE.sourceSite
        surface.first { it.path == "/kda/auth/ui/config" }.component shouldBe site.name
        surface.first { it.path == "/cp/*" }.source shouldBe EGATE.sourceSite
    }

    // What `kdr.deleteForm` asks (issue #2199), of two sites whose pages read their visitors' forms, one of which lets
    // them delete.
    "a live site's page deletes its visitor's form only where the site declares the call (issue #2199)" {
        val opens = "gatedelete2199"
        val keeps = "gatekeep2199"
        fun site(client: String, vararg more: String) = SiteDef(
            client, client, "A site whose visitors have forms.",
            publicCalls = listOf(
                "POST ${clientPath(GEP.formDocCreate, client)}", "GET ${clientPath(GEP.formDocs, client)}", *more,
            ),
        )
        val cxt = Startup.mkTestBootCxt(
            "gateDeletes", "envGateDeletes", gateSettings(mapOf(SITE.liveEnvVar.name to "$opens,$keeps")),
            additionalComponents = listOf(
                SiteFixture(listOf(site(opens, "DELETE ${clientPath(GEP.formDoc, opens)}"), site(keeps))), KeepSentComponent(),
            ),
        )
        for (client in listOf(opens, keeps)) {
            val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
                defineClient(
                    ClientDef(
                        clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                        enabledEnvironments = setOf(ENV.unit, ENV.local),
                    ),
                )
                trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.") { property("text", "What it says.") }
            }
            GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client), config)
            GedraConfigReload.reloadClient(cxt, client)
        }
        // Registered as the site's own page does it, since a gated node takes no caller's word for who they are.
        fun visitor(client: String, name: String): TestUser {
            val browser = TestHttpClient(cxt.instanceConfig)
            val address = "$name@$client.test"
            val token = browser.sendJsonGetRequest(AEP.createToken)[EP.results].toJsonMapOrEmpty()[AFLD.formAuthToken]
            browser.sendJsonPostRequest(
                AEP.newContactSendVerify,
                mapOf(AFLD.contactAddress to address, AFLD.contactType to "email", AFLD.formAuthToken to token, AFLD.site to client),
            )
            val code = NodeService.get(cxt).computeVerifyCode(token as String, address)
            browser.sendJsonPostRequest(
                AEP.loginOrRegister,
                mapOf(AFLD.contactAddress to address, AFLD.formAuthToken to token, AFLD.verifyCode to code, AFLD.site to client),
            )
            return TestUser(browser, cxt, browser.sendJsonGetRequest(AEP.selfInfo)[EP.results].toJsonMapOrEmpty())
                .also { it.selfClient() shouldBe client }
        }
        fun TestUser.make(client: String, text: String): String = postItem(
            clientPath(GEP.formDocCreate, client),
            mapOf(GDF.entries to listOf(mapOf(GE.traitId to "note", GE.data to mapOf("text" to text)))),
        )[GDF.gedraId].toOptStr().shouldNotBeNull()
        fun TestUser.forms(client: String) = getItems(clientPath(GEP.formDocs, client)).map { it[GDF.gedraId] }
        fun TestUser.refusal(client: String, id: String, status: Int): String = expectError(
            status, clientPath(GEP.formDoc, client), args = mapOf(GDF.gedraId to id), method = HttpMethod.DELETE,
        )[EP.errorMessage].toString()

        val pat = visitor(opens, "pat")
        val mistake = pat.make(opens, "a mistake")
        val sent = pat.make(opens, KeepSentComponent.sent)
        pat.deleteData(clientPath(GEP.formDoc, opens), mapOf(GDF.gedraId to mistake))[GDF.gedraId] shouldBe mistake
        pat.forms(opens) shouldBe listOf(sent)

        // Gone already, never there, and another visitor's all read alike, and change nothing.
        val theirs = visitor(opens, "kim").let { it to it.make(opens, "Kim's") }
        for (id in listOf(mistake, "gd.fd.$opens.uNoSuchForm", theirs.second)) {
            pat.refusal(opens, id, EXC.notFound) shouldBe "No form document '$id'."
        }
        theirs.first.forms(opens) shouldBe listOf(theirs.second)
        // One a component's write guard keeps is refused in the guard's words.
        pat.refusal(opens, sent, EXC.notAuthorized) shouldBe KeepSentComponent.refusal
        pat.forms(opens) shouldBe listOf(sent)

        // The other site's visitor is stopped by the gate, though the form is theirs.
        val lee = visitor(keeps, "lee")
        val kept = lee.make(keeps, "Lee's")
        lee.expectError(
            EXC.authNeeded, clientPath(GEP.formDoc, keeps), args = mapOf(GDF.gedraId to kept), method = HttpMethod.DELETE,
        )[EP.errorCode] shouldBe EP.envAuthRequiredCode
        lee.forms(keeps) shouldBe listOf(kept)
    }

    // A site signs a person in with a mailed code, which the gate does not take for its own sign-in.
    "a site's calls without env access act as an ordinary user, whatever roles the person's user holds" {
        val client = "gateordinary"
        val formDoc = clientPath(GEP.formDoc, client)
        val site = SiteDef(
            client, client, "A site for people with an account, some of whom administer it.", signIn = SiteSignIn.existingUsers,
            publicCalls = listOf(
                "POST ${clientPath(GEP.formDocCreate, client)}", "GET ${clientPath(GEP.formDocs, client)}", "GET $formDoc", "DELETE $formDoc",
            ),
        )
        val cxt = Startup.mkTestBootCxt(
            "gateOrdinary", "envGateOrdinary", gateSettings(mapOf(SITE.liveEnvVar.name to client)),
            additionalComponents = listOf(SiteFixture(listOf(site))),
        )
        val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.") { property("text", "What it says.") }
        }
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client), config)
        GedraConfigReload.reloadClient(cxt, client)

        /** Signs [address] in through the site on [browser], with a mailed code. */
        fun throughSite(address: String, browser: TestHttpClient = TestHttpClient(cxt.instanceConfig)): TestUser {
            val token = browser.sendJsonGetRequest(AEP.createToken)[EP.results].toJsonMapOrEmpty()[AFLD.formAuthToken] as String
            browser.sendJsonPostRequest(
                AEP.loginByCode,
                mapOf(
                    AFLD.loginId to address, AFLD.formAuthToken to token, AFLD.site to client,
                    AFLD.verifyCode to NodeService.get(cxt).computeVerifyCode(token, address),
                ),
            )
            return TestUser(browser, cxt, browser.sendJsonGetRequest(AEP.selfInfo)[EP.results].toJsonMapOrEmpty())
        }
        fun TestUser.make(text: String): String = postItem(
            clientPath(GEP.formDocCreate, client),
            mapOf(GDF.entries to listOf(mapOf(GE.traitId to "note", GE.data to mapOf("text" to text)))),
        )[GDF.gedraId].toOptStr().shouldNotBeNull()
        fun TestUser.forms() = getItems(clientPath(GEP.formDocs, client)).map { it[GDF.gedraId] }.toSet()

        val people = mapOf(
            "member" to listOf(ROLE.user), "editor" to listOf(ROLE.user, ROLE.editor), "admin" to listOf(ROLE.user, ROLE.admin),
            "global" to listOf(ROLE.user, ROLE.admin, ROLE.allClients),
        )
        val users = UserService.get(cxt)
        for ((name, roles) in people) users.provisionUser(cxt, "$name@$client.test", client, roles, createdAt = cxt.now())
        val member = throughSite("member@$client.test")
        val theirs = member.make("the member's")
        for (name in people.keys - "member") {
            val person = throughSite("$name@$client.test")
            // Still who they are, with the roles they have.
            person.selfRoles().toSet() shouldBe people.getValue(name).toSet()
            val own = person.make("their own")
            person.forms() shouldBe setOf(own)
            for (method in listOf(HttpMethod.GET, HttpMethod.DELETE)) {
                person.expectError(EXC.notFound, formDoc, args = mapOf(GDF.gedraId to theirs), method = method)
            }
            person.deleteData(formDoc, mapOf(GDF.gedraId to own))[GDF.gedraId] shouldBe own
        }
        member.forms() shouldBe setOf(theirs)

        // The same person, let in by Google first, has the reach their roles give.
        val browser = TestHttpClient(cxt.instanceConfig)
        signIn(browser, "staff@$domain")
        val vouched = throughSite("admin@$client.test", browser)
        vouched.forms() shouldBe setOf(theirs)
        vouched.deleteData(formDoc, mapOf(GDF.gedraId to theirs))[GDF.gedraId] shouldBe theirs

        // Past half the session's lifetime a site's call renews it, with the roles the user has and not those it acted with.
        val admin = throughSite("admin@$client.test")
        fun cookie(user: TestUser) = UserAuthCookie.decode(NodeService.get(cxt), user.client.cookies[AUTHC.authCookie].orEmpty()).shouldNotBeNull()
        val issued = cookie(admin).issuedEpochMs
        cxt.instanceConfig.clock.advanceBy(30.hours)
        admin.forms() shouldBe emptySet()
        cookie(admin).let {
            (it.issuedEpochMs > issued) shouldBe true
            it.roles.toSet() shouldBe people.getValue("admin").toSet()
        }
    }

    "each live site's pages pass the gate, listed under their own address (issue #2144)" {
        val pages = object : ContentServer {
            override fun serve(cxt: KdrCxt, handler: RequestHandler): Boolean {
                handler.sendStringResponse("<p>Page ${handler.appPath}</p>", EXC.ok, "text/html; charset=utf-8")
                return true
            }
        }
        val sites = listOf("gateFirst", "gateSecond").map {
            SiteDef(it, "${it.lowercase()}2144", "A site beside a gated node.", pages = pages)
        }
        val cxt = Startup.mkTestBootCxt(
            "gateTwoSites", "envGateTwoSites", gateSettings(mapOf(SITE.liveEnvVar.name to "gateFirst,gateSecond")),
            additionalComponents = listOf(SiteFixture(sites)),
        )
        val visitor = TestHttpClient(cxt.instanceConfig)
        visitor.sendGetRequestRaw("/cp/apply").rptResponseData.orEmpty() shouldContain "Page /apply"
        visitor.sendGetRequestRaw("/cp/gateSecond/apply").rptResponseData.orEmpty() shouldContain "Page /apply"
        visitor.sendGetRequest(AEP.createToken).rptStatusCode shouldBe EXC.ok
        visitor.sendGetRequestRaw("/wa/forms").rptStatusCode shouldBe 303
        val surface = EnvGate.anonymousSurface(cxt).filter { it.path.startsWith("/cp") }
        surface.map { it.path to it.component }.toSet() shouldBe setOf("/cp/*" to "gateFirst", "/cp/gateSecond/*" to "gateSecond")
    }

    "a site for its client's existing users opens the calls that sign in, and none that registers (issue #2145)" {
        val site = SiteDef("gateStaff", "gatestaff2145", "A site for people with an account.", signIn = SiteSignIn.existingUsers)
        val cxt = Startup.mkTestBootCxt(
            "gateStaffSite", "envGateStaffSite", gateSettings(mapOf(SITE.liveEnvVar.name to site.name)),
            additionalComponents = listOf(SiteFixture(listOf(site))),
        )
        val visitor = TestHttpClient(cxt.instanceConfig)
        visitor.sendGetRequest(AEP.createToken).rptStatusCode shouldBe EXC.ok
        visitor.sendGetRequest(AEP.selfInfo).rptStatusCode shouldBe EXC.ok
        // Refused by the gate itself, before the call is read.
        for (call in SITE.registerCalls) {
            val (method, path) = call.split(' ')
            visitor.sendEditRequest(path, null, emptyMap(), HttpMethod.valueOf(method)).rptStatusCode shouldBe EXC.authNeeded
        }
        val fromSite = EnvGate.anonymousSurface(cxt).filter { it.source == EGATE.sourceSite }.map { "${it.method} ${it.path}" }
        fromSite.toSet() shouldBe (SITE.signInCalls + SITE.copyCall).map { it.replaceFirst(" ", " /kda") }.toSet()
    }

    "the operator view shows the anonymous surface, and no gate means no surface" {
        val cxt = TestInstances.default("gateSurfaceView")
        val admin = TestUser.createFullAdmin(cxt, "surface.admin@example.com")
        val view = admin.getData(EGATE.surfacePath)
        view[EGATE.gate] shouldBe "none"
        view[EGATE.entries] shouldBe emptyList<Any?>()
    }

    "the boot refuses an allow list with the gate off, one that does not parse, and one that names no endpoint" {
        fun refusal(name: String, settings: Map<String, Any?>): String =
            shouldThrow<KdrException> { Startup.mkTestBootCxt(name, "${name}Inst", settings) }.message.orEmpty()

        refusal("allowGateOff", mapOf(EGATE.allowList to listOf("GET /auth/ui/config"))) shouldContain "gate is off"
        refusal("allowShape", gateSettings(mapOf(EGATE.allowList to listOf("/auth/ui/config")))) shouldContain "is not '<METHOD> <path>'"
        refusal("allowUnknown", gateSettings(mapOf(EGATE.allowList to listOf("GET /auth/no/such")))) shouldContain "'GET /auth/no/such'"
        // A wrong method is no endpoint either, nor a client path over a section that has no copies.
        refusal("allowMethod", gateSettings(mapOf(EGATE.allowList to listOf("POST /auth/ui/config")))) shouldContain "names no endpoint"
        refusal("allowNotCopied", gateSettings(mapOf(EGATE.allowList to listOf("GET /auth/acme/ui/config")))) shouldContain
            "names no endpoint"
        // A misordered path that would read as a client's copy is refused, not taken for a client named 'locks'.
        refusal("allowMisordered", gateSettings(mapOf(EGATE.allowList to listOf("GET /gedra/locks/formDoc")))) shouldContain
            "a segment of the 'gedra' section's own paths"
    }

    "a simulated sign-in on an admin host under localhost lands as the simulated user, with no trip to Google" {
        val cxt = Startup.mkTestBootCxt(
            "gateSimulated", "envGateSimulated",
            mapOf(
                ACFG.adminEmailDomain to domain, EGATE.simulate to true, EGATE.simulatedAddress to "dev@$domain",
            ),
        )
        // The gate is off on this node: only the admin host is gated.
        val plain = TestHttpClient(cxt.instanceConfig).also { it.setHeader("Host", "kd9.localhost:7099") }
        plain.sendGetRequest(AEP.selfInfo).rptStatusCode shouldBe EXC.ok

        val admin = TestHttpClient(cxt.instanceConfig).also { it.setHeader("Host", "admin.kd9.localhost:7099") }
        admin.sendGetRequest(AEP.selfInfo).rptStatusCode shouldBe EXC.authNeeded
        // This test instance trusts the env-auth header, being ungated, but on a gated request the header does not count.
        EnvAuthRules.isTrusted(cxt.instanceConfig) shouldBe true
        val headered = TestHttpClient(cxt.instanceConfig).also {
            it.setHeader("Host", "admin.kd9.localhost:7099")
            it.setHeader(ENVA.header, "header@$domain")
        }
        headered.sendGetRequest(AEP.selfInfo).rptStatusCode shouldBe EXC.authNeeded
        // A simulated visitor's browser is on this machine, with no proxy between, yet reads nothing a visitor would not
        // (issue #2202). On the plain host the same request is the direct read it looks like.
        val browser = directCaller(cxt).also { it.setHeader("Host", "admin.kd9.localhost:7099") }
        shouldBeRefusedByGate(browser.sendGetRequest(OPS.systemInfoPath))
        directCaller(cxt).sendGetRequest(OPS.systemInfoPath).rptStatusCode shouldBe EXC.ok
        val visit = admin.sendGetRequestRaw("/wa/clients", mapOf("c" to "acme"))
        visit.rptStatusCode shouldBe 303
        location(visit) shouldBe "/wa/clients?c=acme"
        envAuthOf(admin) shouldBe "dev@$domain"
        // Signed in by the address alone: no Google account is linked for a made-up subject.
        val users = UserService.get(cxt)
        users.queryIdentityByAddress(cxt, "dev@$domain").shouldNotBeNull()
        users.queryLinkedIdentity(cxt, LSRC.google, "simulated:dev@$domain").shouldBeNull()

        // Through a proxy, the host is no trigger.
        val proxied = TestHttpClient(cxt.instanceConfig).also {
            it.setHeader("Host", "admin.kd9.localhost:7099")
            it.setHeader("X-Forwarded-For", "203.0.113.9")
        }
        proxied.sendGetRequest(AEP.selfInfo).rptStatusCode shouldBe EXC.ok
        // Nor is a host outside localhost.
        val outside = TestHttpClient(cxt.instanceConfig).also { it.setHeader("Host", "admin.example.com") }
        outside.sendGetRequest(AEP.selfInfo).rptStatusCode shouldBe EXC.ok
    }

    "the simulated address defaults to the machine's login name at the admin domain" {
        val cxt = Startup.mkTestBootCxt("gateSimDefault", "envGateSimDefault", mapOf(ACFG.adminEmailDomain to domain))
        val config = cxt.instanceConfig
        val expected = System.getProperty("user.name").lowercase().filter { it.isLetterOrDigit() || it in "._-" }
        EnvGate.simulatedAddress(config) shouldBe "$expected@$domain"
    }

    "the boot refuses a gate it cannot honor, and a simulation outside its fence" {
        fun refusal(name: String, settings: Map<String, Any?>): String =
            shouldThrow<KdrException> { Startup.mkTestBootCxt(name, "${name}Inst", settings) }.message.orEmpty()

        refusal("gateNoDomain", gateSettings(mapOf(ACFG.adminEmailDomain to ""))) shouldContain "no admin domain"
        refusal("gateNoClient", gateSettings(mapOf(GOOG.googleClientId to ""))) shouldContain "Google sign-in is not configured"
        refusal(
            "gateNoSecret",
            gateSettings(mapOf(EGATE.codeExchange to null, EGATE.clientSecretKey to "noSuchSecretForEnvGateTest")),
        ) shouldContain "client secret"
        refusal("gateTrusts", gateSettings(mapOf(ACFG.trustEnvAuthHeader to true))) shouldContain "is set on"
        refusal("gateBadMode", gateSettings(mapOf(EGATE.envGate to "always"))) shouldContain "takes one of"

        // A real deployment must say where Google returns; a test instance may build it from the request.
        fun realNode(publicUrl: String?) = KdrInstanceConfig("gateReal", ENV.prod).apply {
            put(ACFG.isTestInstance, false)
            for ((k, v) in gateSettings()) put(k, v)
            if (publicUrl != null) put(INVITE.publicUrl.name, publicUrl)
        }
        shouldThrow<KdrException> { EnvGate.checkBoot(realNode(null), emptyList()) }.message.orEmpty() shouldContain INVITE.publicUrl.name
        EnvGate.checkBoot(realNode("https://gate.example"), emptyList())

        // On a public test deployment (a test instance the public can reach, in `dev`), which passes its own checks.
        fun publicRefusal(name: String, settings: Map<String, Any?>): String = shouldThrow<KdrException> {
            Startup.mkBootCxt(
                name, "${name}Inst",
                buildMap {
                    put(ACFG.env, ENV.dev)
                    put(ACFG.inMemoryOnly, true)
                    put(MAIL.mailgunApiKeySecretKey, "noSuchSecretForEnvGateTest")
                    put(PTD.publicTestDeploymentEnvVar.name, "true")
                    put(ACFG.trustEnvAuthHeader, false)
                    put(ACFG.adminEmailDomain, domain)
                    putAll(settings)
                },
            )
        }.message.orEmpty()
        publicRefusal("gateAdminLogin", gateSettings(mapOf(PTD.envAuthFromAdminLoginEnvVar.name to "true"))) shouldContain "must be off"
        // A simulation is never for a deployment the public can reach.
        publicRefusal("gateSimPublic", mapOf(EGATE.simulate to true)) shouldContain "simulated Google sign-in"
    }
})

/** A write guard that keeps a form whose note says it was sent (issue #2199), for the page that asks to delete it. */
private class KeepSentComponent : ComponentDefinition {
    override val providerName: String = "keepSent"
    override val ownerRoot: String = "kpst"
    override fun isLoaded(cxt: KdrCxt): Boolean = true
    override fun addSchema(cxt: KdrCxt, collector: SchemaCollector) {
        collector.addWriteGuard { _, write ->
            val isSent = write.row.entries.any { it[GE.data].toJsonMapOrEmpty()["text"] == sent }
            if (write.deletesGedra && isSent) throw KdrException(refusal, code = EXC.notAuthorized)
            null
        }
    }

    @Suppress("ConstPropertyName")
    companion object {
        const val sent = "sent"
        const val refusal = "A form that was sent is kept."
    }
}
