package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.UserProfile
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientJoinRole
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.http.request.ContentServer
import com.dynamicruntime.common.http.request.ContextFocus
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.mail.MCOPY
import com.dynamicruntime.common.mail.MailService
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.node.NodeService
import com.dynamicruntime.common.site.CSITE
import com.dynamicruntime.common.site.MemberSites
import com.dynamicruntime.common.site.SITE
import com.dynamicruntime.common.site.SITEPH
import com.dynamicruntime.common.site.SiteDef
import com.dynamicruntime.common.site.SiteMember
import com.dynamicruntime.common.site.SitePlaceholder
import com.dynamicruntime.common.site.SiteSignIn
import com.dynamicruntime.common.site.StaticSitePages
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.user.ADEP
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.AFLD
import com.dynamicruntime.common.user.AFRAG
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.user.RL
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.verifyCodeInMail
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMap
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * Member sites (issue #2006): which declared sites a deployment makes live, the boot refusing a site declared badly,
 * the content root serving the live site's pages, only to a visitor who is anonymous or of the site's client, with a
 * placeholder for anyone else (issue #2023), a visitor who registers or signs in through a site joining its client
 * as the site says, or by one call that does either (issue #2120), and a site signing in only the users its client
 * already has (issue #2145). Its sites are a fixture's own, named apart from the grants demo's `grants`, which kdn
 * declares on every boot.
 */
class MemberSitesTest : StringSpec({

    val grantsClient = "msgrants2006"
    val sharedClient = "msshared2006"
    val staffClient = "msstaff2145"
    val applicantLabel = "applicant"
    val applicantRole = "applicant"

    // The content server a site serves its pages with: it says which page it was asked for.
    val pages = object : ContentServer {
        override fun serve(cxt: KdrCxt, handler: RequestHandler): Boolean {
            handler.sendStringResponse("<p>Member page ${handler.appPath}</p>", 200, "text/html; charset=utf-8")
            return true
        }
    }
    val grantsSite = SiteDef(
        "applicants", grantsClient, "Applicants to the grants program.",
        member = SiteMember(userLabels = listOf(applicantLabel), role = applicantRole),
        publicCalls = listOf("GET /gedra/$grantsClient/workflow/view"), pages = pages,
    )
    val sharedSite = SiteDef("shared", sharedClient, "A shared demo space.")
    val idleSite = SiteDef("idle", "msidle2006", "Declared, never made live here.")
    val readingSite = SiteDef("reading", grantsClient, "Pages only to read.", signIn = SiteSignIn.nobody)
    val staffSite = SiteDef("staff", staffClient, "For the client's own people.", pages = pages, signIn = SiteSignIn.existingUsers)

    fun boot(instance: String, sites: List<SiteDef>, live: String?): KdrCxt = Startup.mkTestBootCxt(
        instance, instance, live?.let { mapOf(SITE.liveEnvVar.name to it) } ?: emptyMap(),
        additionalComponents = listOf(SiteFixture(sites)),
    )

    // One instance for the visitor cases, each with its own addresses; the sites' clients are made once, after the boot,
    // as a demo's client is.
    val sites = listOf(grantsSite, sharedSite, idleSite, readingSite, staffSite)
    val cxt = boot("memberSites2006", sites, "applicants, shared, reading, staff")

    fun createClient(
        client: String, joinRoles: List<ClientJoinRole> = emptyList(), copy: Map<String, Map<String, String>>? = null,
        mailCopy: Map<String, Map<String, String>>? = null, on: KdrCxt = cxt,
    ) {
        val config = gedraConfig(on, "${client}cfg", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = "Client $client", usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    userLabels = listOf(applicantLabel), joinRoles = joinRoles,
                ),
            )
            copy?.let { fragmentOverlay(AFRAG.auth, it) }
            mailCopy?.let { fragmentOverlay(AFRAG.mail, it) }
        }
        GedraConfigService.get(on).writeConfig(on.mkSubContext("setup", client), config)
        GedraConfigReload.reloadClient(on, client)
    }
    // The site's client rewords its placeholder's title (issue #2023), which a visitor of another client then reads, and
    // its body with a value the page does not supply, whose shipped words are shown instead.
    val placeholderTitle = "For the program's applicants"
    val placeholderCopy = mapOf(SITEPH.title to placeholderTitle, SITEPH.body to $$"Ask ${nosuch} for help.")
    // And it names itself the sender of its mails, with its own subject for a code's (issue #2120).
    val codeMailCopy = mapOf(
        MCOPY.common to mapOf(MCOPY.fromName to $$"${clientName}"),
        MCOPY.verifyCode to mapOf(MCOPY.subject to "Your code for the grants program"),
    )
    createClient(grantsClient, copy = mapOf(SITEPH.namespace to placeholderCopy), mailCopy = codeMailCopy)
    val guideRole = ClientJoinRole("guide", "Guide", PERSONA.editor, "Show others around.", nameSuffix = "Guide")
    createClient(sharedClient, listOf(ClientJoinRole("visitor", "Visitor", PERSONA.member, "Look around."), guideRole))
    createClient(staffClient)

    fun results(h: RequestHandler): Map<String, Any?> = h.rptResponseData?.jsonMap()?.get(EP.results)?.toJsonMap() ?: emptyMap()
    fun browser(): TestHttpClient = TestHttpClient(cxt.instanceConfig)
    fun tokenOf(client: TestHttpClient): String = results(client.sendGetRequest(AEP.createToken))[AFLD.formAuthToken] as String
    fun codeFor(token: String, address: String): String = NodeService.get(cxt).computeVerifyCode(token, address)
    fun siteFields(site: String?, acknowledged: Boolean): Map<String, Any?> = buildMap {
        if (site != null) put(AFLD.site, site)
        if (acknowledged) put(AFLD.acknowledged, true)
    }

    // Registers [address] as a site's page does, returning the last answer: createInitial's when it was refused.
    fun register(client: TestHttpClient, address: String, site: String?, acknowledged: Boolean = false): RequestHandler {
        val token = tokenOf(client)
        client.sendEditRequest(
            AEP.newContactSendVerify, null,
            mapOf(AFLD.contactAddress to address, AFLD.contactType to "email", AFLD.formAuthToken to token), HttpMethod.POST,
        )
        val code = codeFor(token, address)
        val created = client.sendEditRequest(
            AEP.createInitial, null,
            mapOf(AFLD.contactAddress to address, AFLD.contactType to "email", AFLD.formAuthToken to token, AFLD.verifyCode to code) +
                siteFields(site, acknowledged),
            HttpMethod.PUT,
        )
        if (created.rptStatusCode != 200) return created
        return client.sendEditRequest(
            AEP.setLoginData, null,
            mapOf(AFLD.userId to results(created)[AFLD.userId], AFLD.formAuthToken to token, AFLD.verifyCode to code), HttpMethod.PUT,
        )
    }

    fun signIn(client: TestHttpClient, address: String, site: String?, acknowledged: Boolean = false): RequestHandler {
        val token = tokenOf(client)
        client.sendEditRequest(
            AEP.userSendVerify, null,
            mapOf(AFLD.loginId to address, AFLD.formAuthToken to token) + siteFields(site, false), HttpMethod.POST,
        )
        return client.sendEditRequest(
            AEP.loginByCode, null,
            mapOf(AFLD.loginId to address, AFLD.formAuthToken to token, AFLD.verifyCode to codeFor(token, address)) +
                siteFields(site, acknowledged),
            HttpMethod.POST,
        )
    }

    // A browser at an address of its own, so its sends count against no other case's.
    fun browserAt(ip: String): TestHttpClient = browser().also { it.setHeader("X-Forwarded-For", ip) }

    fun sendCode(client: TestHttpClient, address: String, token: String, site: String?): RequestHandler = client.sendEditRequest(
        AEP.newContactSendVerify, null,
        mapOf(AFLD.contactAddress to address, AFLD.contactType to "email", AFLD.formAuthToken to token) + siteFields(site, false),
        HttpMethod.POST,
    )

    fun loginOrRegister(
        client: TestHttpClient, address: String, token: String, code: String, site: String?, more: Map<String, Any?> = emptyMap(),
    ): RequestHandler = client.sendEditRequest(
        AEP.loginOrRegister, null,
        mapOf(AFLD.contactAddress to address, AFLD.formAuthToken to token, AFLD.verifyCode to code) + siteFields(site, false) + more,
        HttpMethod.POST,
    )

    // The whole of what a page that does not ask does (issue #2120): one address, the code mailed to it, and one call.
    fun enter(client: TestHttpClient, address: String, site: String?, vararg more: Pair<String, Any?>): RequestHandler {
        val token = tokenOf(client)
        sendCode(client, address, token, site).rptStatusCode shouldBe 200
        val code = verifyCodeInMail(MailService.get(cxt).lastEmailTo(address).shouldNotBeNull().text).shouldNotBeNull()
        return loginOrRegister(client, address, token, code, site, more.toMap())
    }

    fun me(client: TestHttpClient): Map<String, Any?> = results(client.sendGetRequest(AEP.selfInfo))
    fun userOf(client: TestHttpClient) = UserService.get(cxt).queryByUserId(cxt, me(client)["userId"] as Long).shouldNotBeNull()
    fun message(h: RequestHandler): String = h.rptResponseData.orEmpty()

    // --- what is live, and the boot's refusals ---------------------------------------------------------------------

    "the live sites are the ones KDR_SITES names, among those the components declare" {
        val live = MemberSites.live(cxt.instanceConfig).map { it.def.name }
        live shouldBe listOf("applicants", "shared", "reading", "staff")
        MemberSites.pagesSites(cxt.instanceConfig).map { it.def.name to it.root } shouldBe listOf("applicants" to "", "staff" to "/staff")
    }

    "a client's definition lists its live sites, for its own administrators and those of every client (issue #2190)" {
        fun TestUser.sitesOf(client: String?, path: String = UADEP.clientDefinition): List<Map<String, Any?>> =
            getItem(path, client?.let { mapOf(CLD.client to it) })[CLD.memberSites].toJsonListOfMaps()

        val full = TestUser.createFullAdmin(cxt, "full@ms2190.test")
        // Two sites may name one client, in `KDR_SITES`' order: one at the content root, and one with no pages here, which has
        // no address and decides for itself who sees it.
        val applicants = mapOf(
            CSITE.name to "applicants", CSITE.description to "Applicants to the grants program.", CSITE.address to "/cp/",
            CSITE.signIn to SiteSignIn.anyone.name, CSITE.shownToEveryone to false,
        )
        val reading = mapOf(
            CSITE.name to "reading", CSITE.description to "Pages only to read.", CSITE.signIn to SiteSignIn.nobody.name,
            CSITE.shownToEveryone to false,
        )
        val staff = mapOf(
            CSITE.name to "staff", CSITE.description to "For the client's own people.", CSITE.address to "/cp/staff/",
            CSITE.signIn to SiteSignIn.existingUsers.name, CSITE.shownToEveryone to false,
        )
        // Signed in to a client of their own, an administrator of every client would get either site's placeholder.
        for (path in listOf(UADEP.clientDefinition, ADEP.clientDefinition)) {
            full.sitesOf(grantsClient, path) shouldBe listOf(applicants + (CSITE.shownToCaller to false), reading)
            full.sitesOf(staffClient, path) shouldBe listOf(staff + (CSITE.shownToCaller to false))
        }

        // A client's own administrator reads their client's, whose pages they are shown, and nobody else's.
        val own = TestUser.create(cxt, "own@ms2190.test", level = ROLE.admin, userClient = staffClient)
        own.sitesOf(null) shouldBe listOf(staff + (CSITE.shownToCaller to true))
        own.expectError(EXC.notAuthorized, UADEP.clientDefinition, args = mapOf(CLD.client to grantsClient))
        own.expectError(EXC.notAuthorized, ADEP.clientDefinition, args = mapOf(CLD.client to staffClient))
        // Nobody else is told of any.
        val member = TestUser.create(cxt, "member@ms2190.test", userClient = staffClient)
        member.expectError(EXC.notAuthorized, UADEP.clientDefinition)
        browser().sendGetRequest(UADEP.clientDefinition).rptStatusCode shouldBe EXC.authNeeded

        // A site declared and not live is not listed, nor is anything for a client that has none.
        createClient(idleSite.client)
        full.sitesOf(idleSite.client).shouldBeEmpty()
    }

    "the boot refuses a site it cannot run" {
        fun refusal(instance: String, sites: List<SiteDef>, live: String? = null): String =
            shouldThrow<KdrException> { boot(instance, sites, live) }.message.orEmpty()

        refusal("msUnknown2006", listOf(grantsSite), "applicants,nosuch") shouldContain "'nosuch'"
        val front = SiteDef("front", "msfront2144", "A site with a 'help' folder.", pages = StaticSitePages("ms2144-front"))
        val help = SiteDef("help", "mshelp2144", "A site whose address would hide it.", pages = pages)
        refusal("msHides2144", listOf(front, help), "front,help") shouldContain "hides the folder of that name in the pages of 'front'"
        refusal("msAdminRole2006", listOf(SiteDef("x", "msx2006", "x", member = SiteMember(role = "admin")))) shouldContain
            "no visitor may give themselves"
        refusal("msAdminPersona2006", listOf(SiteDef("x", "msx2006", "x", member = SiteMember(persona = PERSONA.admin)))) shouldContain
            "more than an ordinary user"
        for (signIn in listOf(SiteSignIn.existingUsers, SiteSignIn.nobody)) {
            val makesNone = SiteDef("x", "msx2006", "x", member = SiteMember(), signIn = signIn)
            refusal("msMakesNone2145$signIn", listOf(makesNone)) shouldContain "makes none"
        }
        refusal("msPublic2006", listOf(SiteDef("x", CL.public, "x"))) shouldContain "never '${CL.public}'"
        refusal("msBadCall2006", listOf(SiteDef("x", "msx2006", "x", publicCalls = listOf("/no/method")))) shouldContain "site 'x'"
        refusal("msBadName2006", listOf(SiteDef("Grants Site", "msx2006", "x"))) shouldContain "one word"
        refusal("msTwice2006", listOf(grantsSite, grantsSite)) shouldContain "declared by both"
        val placeholderOfPlain = SiteDef("x", "msx2006", "x", pages = pages, placeholderPage = "/elsewhere.html")
        refusal("msPlainPlaceholder2023", listOf(placeholderOfPlain)) shouldContain "serves no pages it can name one of"
        val notAPage = SiteDef("x", "msx2006", "x", pages = StaticSitePages("ms2023"), placeholderPage = "elsewhere")
        refusal("msNotAPage2023", listOf(notAPage)) shouldContain "not a page's path"
        val both = SiteDef(
            "x", "msx2006", "x", pages = StaticSitePages("ms2023"), placeholderPage = "/elsewhere.html", shownToEveryone = true,
        )
        refusal("msEveryonePlaceholder2094", listOf(both)) shouldContain "it is shown to everyone, so it never shows its placeholder"
        refusal("msEveryoneNoPages2094", listOf(SiteDef("x", "msx2006", "x", shownToEveryone = true))) shouldContain
            "it is shown to everyone, but serves no pages"
    }

    // --- the content root and the landing ----------------------------------------------------------------------------

    "the content root serves the live site's pages, and the site root lands on the web application" {
        val page = browser().sendGetRequestRaw("/cp/apply")
        page.rptStatusCode shouldBe 200
        page.rptResponseData.orEmpty() shouldContain "Member page /apply"
        browser().sendGetRequestRaw("/").rptResponseHeaders["location"] shouldBe mutableListOf("/wa")
    }

    "with no site serving pages, the content root opens the web application and nothing under it is found" {
        val plain = TestHttpClient(TestInstances.default("memberSitesPlain").instanceConfig)
        plain.sendGetRequestRaw("/").rptResponseHeaders["location"] shouldBe mutableListOf("/wa")
        val root = plain.sendGetRequestRaw("/cp")
        root.rptStatusCode shouldBe 303
        root.rptResponseHeaders["location"] shouldBe mutableListOf("/wa")
        val miss = plain.sendGetRequestRaw("/cp/does-not-exist")
        miss.rptStatusCode shouldBe 404
        miss.rptResponseMimeType shouldBe "text/html; charset=utf-8"
        // Distinct from an unknown context root's terse answer.
        plain.sendGetRequestRaw("/zz/anything").rptResponseMimeType shouldBe "text/plain"
    }

    // --- who sees the site's pages (issue #2023) --------------------------------------------------------------------

    "a visitor who is anonymous, or of the site's client, is shown its pages, and the answer varies by the session" {
        val anonymous = browser().sendGetRequestRaw("/cp/apply.html")
        anonymous.rptStatusCode shouldBe 200
        anonymous.rptResponseData.orEmpty() shouldContain "Member page /apply.html"
        anonymous.rptResponseHeaders["vary"].orEmpty() shouldContain "Cookie"

        val member = browser()
        register(member, "page@ms2023.test", "applicants").rptStatusCode shouldBe 200
        val page = member.sendGetRequestRaw("/cp/")
        page.rptResponseData.orEmpty() shouldContain "Member page /"
        page.rptResponseHeaders["vary"].orEmpty() shouldContain "Cookie"
    }

    "a visitor of another client is shown the placeholder, in the site's client's words, and the site's files as usual" {
        val other = browser()
        register(other, "other@ms2023.test", null).rptStatusCode shouldBe 200
        me(other)["client"] shouldBe CL.public

        val placeholder = other.sendGetRequestRaw("/cp/apply.html")
        placeholder.rptStatusCode shouldBe 200
        placeholder.rptResponseMimeType shouldBe "text/html; charset=utf-8"
        placeholder.rptResponseHeaders["vary"].orEmpty() shouldContain "Cookie"
        placeholder.rptResponseHeaders["etag"].shouldNotBeNull()
        val html = placeholder.rptResponseData.orEmpty()
        html shouldNotContain "Member page"
        // The site's client's own title for it, and both clients named in the shipped words, since the client's own
        // body names a value the page does not supply.
        html shouldContain "<title>$placeholderTitle</title>"
        html shouldNotContain "Ask"
        html shouldContain "Client $grantsClient"
        html shouldContain "<strong>${ClientService.get(cxt).known(CL.public)?.name?.ifEmpty { null } ?: CL.public}</strong>"
        // A way out: signing out, and back to the application.
        html shouldContain "id=\"signOut\""
        html shouldContain "/kda${AEP.logout}"
        html shouldContain "href=\"/wa/\""
        html shouldContain "id=\"signOutFailed\""
        // A folder's page is a page too.
        other.sendGetRequestRaw("/cp/").rptResponseData.orEmpty() shouldContain "<title>$placeholderTitle</title>"

        // And so is the content root without its slash, which is sent to the address with it before anything is shown.
        val bare = other.sendGetRequestRaw("/cp")
        bare.rptResponseHeaders["location"] shouldBe mutableListOf("/cp/")
        bare.rptResponseData.orEmpty() shouldNotContain "Member page"

        // What is not a page is served to everyone, so a placeholder can use the site's look.
        val style = other.sendGetRequestRaw("/cp/site.css")
        style.rptResponseData.orEmpty() shouldContain "Member page /site.css"
        style.rptResponseHeaders["vary"] shouldBe null

        // Signed out, the same visitor is shown the page.
        other.sendGetRequest(AEP.logout)
        other.sendGetRequestRaw("/cp/apply.html").rptResponseData.orEmpty() shouldContain "Member page /apply.html"
    }

    "a caller an edge or an env login vouched for, signed in to no user, is shown the site's pages" {
        val vouched = cxt.mkSubContext("vouched").also { it.bindToUserProfile(UserProfile.envAuthed("staff@ms2023.test")) }
        vouched.userProfile.isLoggedIn shouldBe true
        SitePlaceholder.admits(vouched, grantsSite) shouldBe true
        val signedIn = cxt.mkSubContext("signedIn").also {
            it.bindToUserProfile(UserProfile(authId = "7", client = CL.public, isRowBacked = true))
        }
        SitePlaceholder.admits(signedIn, grantsSite) shouldBe false
    }

    "a site shown to everyone shows its pages to a visitor signed in to another client (issue #2094)" {
        val elsewhere = cxt.mkSubContext("elsewhere").also {
            it.bindToUserProfile(UserProfile(authId = "8", client = CL.public, isRowBacked = true))
        }
        SitePlaceholder.admits(elsewhere, grantsSite) shouldBe false
        val everyone = SiteDef(
            "open", "msopen2094", "Plain public pages.", publicCalls = listOf("GET /health"), pages = pages,
            shownToEveryone = true, signIn = SiteSignIn.nobody,
        )
        SitePlaceholder.admits(elsewhere, everyone) shouldBe true

        // An instance of its own, where the site is the one at the content root, which the applicants' is on the shared one.
        val open = boot("msOpen2094", listOf(everyone), "open")
        val visitor = TestUser.create(open, "elsewhere@ms2094.test", userClient = CL.public)
        results(visitor.client.sendGetRequest(AEP.selfInfo))["client"] shouldBe CL.public
        val page = visitor.client.sendGetRequestRaw("/cp/about.html")
        page.rptStatusCode shouldBe 200
        page.rptResponseData.orEmpty() shouldContain "Member page /about.html"
        TestHttpClient(open.instanceConfig).sendGetRequestRaw("/cp/").rptResponseData.orEmpty() shouldContain "Member page /"
        // Signing nobody in, it opens only its copy and its own calls behind the env gate, none of the sign-in ones.
        MemberSites.publicCalls(open.instanceConfig).keys shouldBe setOf(SITE.copyCall, "GET /health")
    }

    "two live sites serve their pages from one node, each at its own address and by its own rule (issue #2144)" {
        val front = SiteDef("applicants", grantsClient, "At the content root.", pages = StaticSitePages("ms2144-front"))
        val staff = SiteDef(
            "staff", staffClient, "At its own address.", pages = StaticSitePages("ms2144-staff"), placeholderPage = "/elsewhere.html",
        )
        // Named as a section of the API is, whose roles its pages are not held to.
        val operator = SiteDef(
            "operator", "msopen2144", "Shown to everyone.", pages = pages, shownToEveryone = true, signIn = SiteSignIn.nobody,
        )
        val both = boot("msBoth2144", listOf(staff, operator, sharedSite, front), "shared,applicants,staff,operator")
        // A site with no pages takes no address, so the first with some is at the content root.
        MemberSites.pagesSites(both.instanceConfig).map { it.def.name to it.root } shouldBe
            listOf("applicants" to "", "staff" to "/staff", "operator" to "/operator")
        MemberSites.pagesRootOf(both.instanceConfig, "staff") shouldBe "/staff"
        MemberSites.pagesRootOf(both.instanceConfig, "shared") shouldBe null

        fun get(client: TestHttpClient, path: String): RequestHandler = client.sendGetRequestRaw(path)
        fun title(client: TestHttpClient, path: String): String =
            get(client, path).rptResponseData.orEmpty().substringAfter("<title>", "").substringBefore("</title>")

        // Signed out, each site's pages at its own address, and no page at two.
        val anyone = TestHttpClient(both.instanceConfig)
        title(anyone, "/cp/") shouldBe "Front home"
        title(anyone, "/cp/help/") shouldBe "Front help"
        title(anyone, "/cp/staff/") shouldBe "Staff home"
        title(anyone, "/cp/staff/more/") shouldBe "Staff more"
        get(anyone, "/cp/applicants/").rptStatusCode shouldBe EXC.notFound
        get(anyone, "/cp/rota.html").rptStatusCode shouldBe EXC.notFound
        // Only the whole name is the site's address.
        get(anyone, "/cp/staffing.html").rptStatusCode shouldBe EXC.notFound
        get(anyone, "/cp/operator/about.html").rptResponseData.orEmpty() shouldContain "Member page /about.html"

        // An address without its slash goes to the one with it, a folder's within a site among them.
        for (path in listOf("/cp", "/cp/staff", "/cp/staff/more", "/cp/operator")) {
            get(anyone, path).rptResponseHeaders["location"] shouldBe mutableListOf("$path/")
            // With what the link said after it.
            anyone.sendGetRequestRaw(path, mapOf("ref" to "mail")).rptResponseHeaders["location"] shouldBe mutableListOf("$path/?ref=mail")
        }

        // A page's script tag is checked against the site it is a page of.
        fun log(path: String): String = get(anyone, path).logCapture.shouldNotBeNull().text()
        log("/cp/staff/index.html") shouldNotContain "names the site"
        log("/cp/staff/rota.html") shouldContain "names the site 'applicants', but the page is served for 'staff'"

        // Signed in to one site's client, a visitor is shown that site, and the other's placeholder.
        createClient(grantsClient, on = both)
        createClient(staffClient, on = both)
        val applicant = TestUser.create(both, "applicant@ms2144.test", userClient = grantsClient).client
        title(applicant, "/cp/") shouldBe "Front home"
        title(applicant, "/cp/staff/rota.html") shouldBe "Staff elsewhere"
        get(applicant, "/cp/staff/site.css").rptResponseData.orEmpty() shouldContain "color"
        get(applicant, "/cp/operator/about.html").rptResponseData.orEmpty() shouldContain "Member page /about.html"
        val worker = TestUser.create(both, "worker@ms2144.test", userClient = staffClient).client
        title(worker, "/cp/staff/rota.html") shouldBe "Staff rota"
        get(worker, "/cp/").rptResponseData.orEmpty() shouldContain "id=\"signOut\""
        title(worker, "/cp/") shouldNotBe "Front home"
    }

    "the order KDR_SITES names the sites in decides which is at the content root (issue #2144)" {
        val front = SiteDef("front", "msfront2144", "A site.", pages = StaticSitePages("ms2144-front"))
        val staff = SiteDef("staff", staffClient, "Another.", pages = StaticSitePages("ms2144-staff"))
        val swapped = TestHttpClient(boot("msSwapped2144", listOf(front, staff), "staff,front").instanceConfig)
        swapped.sendGetRequestRaw("/cp/").rptResponseData.orEmpty() shouldContain "Staff home"
        swapped.sendGetRequestRaw("/cp/front/help/").rptResponseData.orEmpty() shouldContain "Front help"
    }

    "a landingFocus naming neither the application nor the content root refuses the start" {
        shouldThrow<KdrException> {
            Startup.mkTestBootCxt("landingBad", "kdnLandingBad2006", mapOf(ACFG.landingFocus to ContextFocus.api.name))
        }.message shouldContain ACFG.landingFocus
    }

    // --- visitors -------------------------------------------------------------------------------------------------

    "registering through a site makes the visitor its member, in its client" {
        val client = browser()
        register(client, "reg@ms2006.test", "applicants").rptStatusCode shouldBe 200
        me(client)["client"] shouldBe grantsClient
        val row = userOf(client)
        row.persona shouldBe PERSONA.member
        row.labels shouldContain applicantLabel
        row.roles shouldContain applicantRole
        row.roles shouldNotContain "admin"
    }

    "signing in through a site gives a person with no user there one, named as they are" {
        val client = browser()
        register(client, "join@ms2006.test", null).rptStatusCode shouldBe 200
        me(client)["client"] shouldBe CL.public
        val first = userOf(client)
        first.name = "Jo Applicant"
        UserService.get(cxt).updateUser(cxt, first)
        client.sendGetRequest(AEP.logout)

        signIn(client, "join@ms2006.test", "applicants").rptStatusCode shouldBe 200
        me(client)["client"] shouldBe grantsClient
        val joined = userOf(client)
        joined.labels shouldContain applicantLabel
        joined.name shouldBe "Jo Applicant"
        // A second sign-in through the site finds the same user.
        client.sendGetRequest(AEP.logout)
        signIn(client, "join@ms2006.test", "applicants").rptStatusCode shouldBe 200
        userOf(client).userId shouldBe joined.userId
    }

    "a person who last acted as a role that adds to their name is a site's member by their own name (issue #2125)" {
        val users = UserService.get(cxt)
        val address = "guide@ms2006.test"
        val guide = TestUser.create(cxt, address, capabilities = listOf(ROLE.editor), userClient = sharedClient, name = "Gale (Guide)")
        val row = users.queryByUserId(cxt, guide.userId).shouldNotBeNull()
        row.joinedAs = guideRole.name
        users.updateUser(cxt, row)

        val client = browser()
        signIn(client, address, "applicants").rptStatusCode shouldBe 200
        me(client)["client"] shouldBe grantsClient
        userOf(client).name shouldBe "Gale"
    }

    "a member an administrator disabled stays out" {
        val client = browser()
        register(client, "off@ms2006.test", null).rptStatusCode shouldBe 200
        client.sendGetRequest(AEP.logout)
        signIn(client, "off@ms2006.test", "applicants").rptStatusCode shouldBe 200
        val member = userOf(client)
        member.enabled = false
        UserService.get(cxt).updateUser(cxt, member)
        client.sendGetRequest(AEP.logout)
        // Their user in public still signs in, but through the site the disabled member is not brought back.
        val refused = signIn(client, "off@ms2006.test", "applicants")
        refused.rptStatusCode shouldBe EXC.badInput
        message(refused) shouldContain "disabled"
        signIn(client, "off@ms2006.test", null).rptStatusCode shouldBe 200
        me(client)["client"] shouldBe CL.public
    }

    "a shared demo space is joined only with the visitor's acknowledgment" {
        val client = browser()
        register(client, "demo@ms2006.test", null).rptStatusCode shouldBe 200
        client.sendGetRequest(AEP.logout)
        val refused = signIn(client, "demo@ms2006.test", "shared")
        refused.rptStatusCode shouldBe EXC.badInput
        message(refused) shouldContain "shared demo space"
        signIn(client, "demo@ms2006.test", "shared", acknowledged = true).rptStatusCode shouldBe 200
        me(client)["client"] shouldBe sharedClient
        userOf(client).joinedAs shouldBe "visitor"
        // Once joined, the acknowledgment is not asked again.
        client.sendGetRequest(AEP.logout)
        signIn(client, "demo@ms2006.test", "shared").rptStatusCode shouldBe 200

        val fresh = browser()
        register(fresh, "demoreg@ms2006.test", "shared").rptStatusCode shouldBe EXC.badInput
        register(fresh, "demoreg@ms2006.test", "shared", acknowledged = true).rptStatusCode shouldBe 200
        me(fresh)["client"] shouldBe sharedClient
    }

    "a site that is not live is refused, and the visitor's code is not spent on it" {
        val client = browser()
        register(client, "idle@ms2006.test", null).rptStatusCode shouldBe 200
        client.sendGetRequest(AEP.logout)
        val refused = signIn(client, "idle@ms2006.test", "idle")
        refused.rptStatusCode shouldBe EXC.badInput
        message(refused) shouldContain "not a site of this deployment"
        register(browser(), "idlereg@ms2006.test", "nosuch").rptStatusCode shouldBe EXC.badInput
    }

    "nobody registers or signs in through a site that signs nobody in, though it is live (issue #2094)" {
        val client = browser()
        val registering = register(client, "read@ms2094.test", "reading")
        registering.rptStatusCode shouldBe EXC.badInput
        message(registering) shouldContain "Nobody registers or signs in through the site 'reading'"
        register(client, "read@ms2094.test", null).rptStatusCode shouldBe 200
        client.sendGetRequest(AEP.logout)
        val signingIn = signIn(client, "read@ms2094.test", "reading")
        signingIn.rptStatusCode shouldBe EXC.badInput
        message(signingIn) shouldContain "Nobody registers or signs in through the site 'reading'"
        // Beside sites that sign people in, the sign-in calls stay open, and not on its account.
        val calls = MemberSites.publicCalls(cxt.instanceConfig)
        (SITE.signInCalls + SITE.registerCalls).forEach { calls[it].shouldNotBeNull() shouldNotContain "reading" }
        calls[SITE.copyCall].shouldNotBeNull() shouldContain "reading"
    }

    // --- a site for its client's existing users (issue #2145) --------------------------------------------------------

    "a site for existing users signs a person in as the user they have in its client, whatever it is" {
        val users = UserService.get(cxt)
        val address = "editor@ms2145.test"
        val made = TestUser.create(cxt, address, capabilities = listOf(ROLE.editor), userClient = staffClient, persona = PERSONA.editor)
        // Their chosen default, and the user they last acted as, is another client's, where a plain sign-in lands.
        val elsewhere = TestUser.create(cxt, address, userClient = grantsClient)
        val identity = users.queryIdentityByAddress(cxt, address).shouldNotBeNull()
        identity.defaultUserId = elsewhere.userId
        users.updateIdentity(cxt, identity)
        val client = browserAt("10.214.5.1")
        signIn(client, address, null).rptStatusCode shouldBe 200
        me(client)["client"] shouldBe grantsClient
        client.sendGetRequest(AEP.logout)

        val before = users.queryByUserId(cxt, made.userId).shouldNotBeNull()
        signIn(client, address, "staff").rptStatusCode shouldBe 200
        val row = userOf(client)
        row.userId shouldBe made.userId
        row.persona shouldBe PERSONA.editor
        row.roles shouldBe before.roles
        row.labels shouldBe before.labels
        users.usersOfIdentity(cxt, identity.identityId).map { it.userId }.toSet() shouldBe setOf(made.userId, elsewhere.userId)
    }

    "with several users there, the usual rule chooses, and a username names one of them" {
        val users = UserService.get(cxt)
        val address = "several@ms2145.test"
        val first = TestUser.create(cxt, address, userClient = staffClient)
        val second = TestUser.create(cxt, address, userClient = staffClient, personaSuffix = "B")
        users.updateUser(cxt, users.queryByUserId(cxt, first.userId).shouldNotBeNull().also { it.username = "severalfirst" })
        val client = browserAt("10.214.5.2")
        fun landsOn(): Any = userOf(client).userId

        // The one last acted as, then the chosen default.
        signIn(client, address, "staff").rptStatusCode shouldBe 200
        landsOn() shouldBe second.userId
        val identity = users.queryIdentityByAddress(cxt, address).shouldNotBeNull()
        identity.defaultUserId = first.userId
        users.updateIdentity(cxt, identity)
        signIn(client, address, "staff").rptStatusCode shouldBe 200
        landsOn() shouldBe first.userId

        // The username of the one that is not the default, whose code goes to the same address.
        users.updateIdentity(cxt, users.queryIdentityByAddress(cxt, address).shouldNotBeNull().also { it.defaultUserId = second.userId })
        val token = tokenOf(client)
        client.sendEditRequest(
            AEP.loginByCode, null,
            mapOf(AFLD.loginId to "severalfirst", AFLD.formAuthToken to token, AFLD.verifyCode to codeFor(token, address)) +
                siteFields("staff", false),
            HttpMethod.POST,
        ).rptStatusCode shouldBe 200
        landsOn() shouldBe first.userId
    }

    "a user nobody has claimed is claimed by their first sign-in through the site" {
        val users = UserService.get(cxt)
        // One whose only user it is, and one who also has a registered user elsewhere.
        for ((i, address) in listOf("unclaimed@ms2145.test", "unclaimed-too@ms2145.test").withIndex()) {
            if (i == 1) TestUser.create(cxt, address, userClient = grantsClient)
            val made = users.provisionUser(
                cxt, address, staffClient, listOf(ROLE.user, ROLE.editor), createdAt = cxt.now(), persona = PERSONA.editor,
            )
            users.queryByUserId(cxt, made).shouldNotBeNull().isRegistered shouldBe false
            val client = browserAt("10.214.5.${3 + i}")
            signIn(client, address, "staff").rptStatusCode shouldBe 200
            userOf(client).userId shouldBe made
            userOf(client).isRegistered shouldBe true
            userOf(client).roles shouldContain ROLE.editor
        }
    }

    "a stranger, and a person of other clients only, are refused, make no user, and are told so only with a code proven" {
        val users = UserService.get(cxt)
        val stranger = "stranger@ms2145.test"
        val outsider = "outsider@ms2145.test"
        val member = "insider@ms2145.test"
        val outsiderUser = TestUser.create(cxt, outsider, userClient = grantsClient)
        TestUser.create(cxt, member, userClient = staffClient)

        // Asking for a code, and typing a wrong one, answer each alike.
        fun unproven(address: String, ip: String): List<Pair<Int, Any?>> {
            val client = browserAt(ip)
            val token = tokenOf(client)
            val fields = mapOf(AFLD.loginId to address, AFLD.formAuthToken to token) + siteFields("staff", false)
            return listOf(
                client.sendEditRequest(AEP.userSendVerify, null, fields, HttpMethod.POST),
                client.sendEditRequest(AEP.loginByCode, null, fields + (AFLD.verifyCode to "WRONG1"), HttpMethod.POST),
            ).map { it.rptStatusCode to it.rptResponseData?.jsonMap()?.get(EP.errorMessage) }
        }
        val forMember = unproven(member, "10.214.5.6")
        forMember.map { it.first } shouldBe listOf(200, EXC.badInput)
        unproven(outsider, "10.214.5.7") shouldBe forMember
        unproven(stranger, "10.214.5.8") shouldBe forMember

        val client = browserAt("10.214.5.9")
        val refused = signIn(client, outsider, "staff")
        refused.rptStatusCode shouldBe EXC.badInput
        message(refused) shouldContain "You have no account in Client $staffClient"
        me(client)["authId"] shouldBe "anonymous"
        val identity = users.queryIdentityByAddress(cxt, outsider).shouldNotBeNull()
        users.usersOfIdentity(cxt, identity.identityId).map { it.userId } shouldBe listOf(outsiderUser.userId)

        signIn(client, stranger, "staff").rptStatusCode shouldBe EXC.badInput
        users.queryIdentityByAddress(cxt, stranger) shouldBe null
        MailService.get(cxt).lastEmailTo(stranger) shouldBe null
    }

    "a disabled user of the client is refused through the site, and stays disabled" {
        val users = UserService.get(cxt)
        val address = "off@ms2145.test"
        val made = TestUser.create(cxt, address, userClient = staffClient)
        TestUser.create(cxt, address, userClient = grantsClient)
        users.updateUser(cxt, users.queryByUserId(cxt, made.userId).shouldNotBeNull().also { it.enabled = false })
        val client = browserAt("10.214.5.10")
        val refused = signIn(client, address, "staff")
        refused.rptStatusCode shouldBe EXC.badInput
        message(refused) shouldContain "disabled by one of its administrators"
        users.queryByUserId(cxt, made.userId).shouldNotBeNull().enabled shouldBe false
    }

    "nobody registers through a site for existing users, by any of the calls that could" {
        val client = browserAt("10.214.5.11")
        val known = "known@ms2145.test"
        TestUser.create(cxt, known, userClient = staffClient)
        for (address in listOf("new@ms2145.test", known)) {
            val token = tokenOf(client)
            for (refused in listOf(
                sendCode(client, address, token, "staff"), register(client, address, "staff"),
                loginOrRegister(client, address, token, codeFor(token, address), "staff"),
            )) {
                refused.rptStatusCode shouldBe EXC.badInput
                message(refused) shouldContain "Nobody registers through the site 'staff'"
            }
        }
        UserService.get(cxt).queryIdentityByAddress(cxt, "new@ms2145.test") shouldBe null
        // Nor does the site open those calls on a node behind the env gate, though it opens the sign-in ones.
        val calls = MemberSites.publicCalls(cxt.instanceConfig)
        SITE.signInCalls.forEach { calls[it].shouldNotBeNull() shouldContain "staff" }
        SITE.registerCalls.forEach { calls[it].shouldNotBeNull() shouldNotContain "staff" }
    }

    // --- one code for a new visitor and a returning one (issue #2120) -----------------------------------------------

    "one call with the mailed code signs in a new visitor and a returning one, in the site's client" {
        val client = browserAt("10.212.0.1")
        enter(client, "once@ms2120.test", "applicants", AFLD.name to " Pat Once ").rptStatusCode shouldBe 200
        me(client)["client"] shouldBe grantsClient
        val made = userOf(client)
        made.name shouldBe "Pat Once"
        made.isRegistered shouldBe true
        made.labels shouldContain applicantLabel
        made.roles shouldContain applicantRole
        client.sendGetRequest(AEP.logout)

        // The same call for the same address, months later say: the same user, whose name the call does not change.
        enter(client, "once@ms2120.test", "applicants", AFLD.name to "Somebody Else").rptStatusCode shouldBe 200
        userOf(client).userId shouldBe made.userId
        userOf(client).name shouldBe "Pat Once"

        // A person whose only user is in another client is joined to the site's, named as they are there.
        val elsewhere = browserAt("10.212.0.2")
        enter(elsewhere, "from@ms2120.test", null, AFLD.name to "Jo Elsewhere").rptStatusCode shouldBe 200
        me(elsewhere)["client"] shouldBe CL.public
        elsewhere.sendGetRequest(AEP.logout)
        enter(elsewhere, "from@ms2120.test", "applicants").rptStatusCode shouldBe 200
        me(elsewhere)["client"] shouldBe grantsClient
        userOf(elsewhere).name shouldBe "Jo Elsewhere"
    }

    "with no site, the one call registers into the deployment's default client and then signs in, and may be repeated" {
        val client = browserAt("10.212.0.3")
        val address = "plain@ms2120.test"
        val token = tokenOf(client)
        val code = codeFor(token, address)
        loginOrRegister(client, address, token, code, null).rptStatusCode shouldBe 200
        me(client)["client"] shouldBe CL.public
        val made = userOf(client)
        // The answer was lost, say, and the page sends it again: the code is not spent, and no second user is made.
        loginOrRegister(client, address, token, code, null).rptStatusCode shouldBe 200
        userOf(client).userId shouldBe made.userId
        // What an administrator has made of the user since is left alone.
        val users = UserService.get(cxt)
        users.updateUser(cxt, userOf(client).also { it.roles += "reviewer" })
        loginOrRegister(client, address, token, code, null).rptStatusCode shouldBe 200
        userOf(client).roles shouldContain "reviewer"
    }

    "a typed name is taken by a returning visitor who has none, and by their new user in the site's client" {
        val client = browserAt("10.212.0.11")
        val address = "nameless@ms2120.test"
        enter(client, address, null).rptStatusCode shouldBe 200
        val first = userOf(client)
        first.name shouldBe null
        // Through the site, the name is the new user's there; the user elsewhere is left as it was.
        enter(client, address, "applicants", AFLD.name to " Lee Late ").rptStatusCode shouldBe 200
        userOf(client).userId shouldNotBe first.userId
        userOf(client).name shouldBe "Lee Late"
        UserService.get(cxt).queryByUserId(cxt, first.userId).shouldNotBeNull().name shouldBe null

        // With no site, the user they already have takes it, once.
        val plain = browserAt("10.212.0.12")
        enter(plain, "nameless-plain@ms2120.test", null).rptStatusCode shouldBe 200
        val id = userOf(plain).userId
        enter(plain, "nameless-plain@ms2120.test", null, AFLD.name to "Sam Later").rptStatusCode shouldBe 200
        enter(plain, "nameless-plain@ms2120.test", null, AFLD.name to "Somebody Else").rptStatusCode shouldBe 200
        userOf(plain).userId shouldBe id
        userOf(plain).name shouldBe "Sam Later"
    }

    "calls at once for a new address, as a double click makes, all sign in as the one user" {
        val atOnce = 3
        val pool = Executors.newFixedThreadPool(atOnce)
        try {
            for (site in listOf(null, "applicants")) repeat(15) { round ->
                val address = "twice-${site ?: "plain"}$round@ms2120.test"
                val clients = List(atOnce) { browserAt("10.212.2.$it") }
                val token = tokenOf(clients.first())
                val code = codeFor(token, address)
                val start = CountDownLatch(1)
                val calls = clients.map { client ->
                    pool.submit<Int> {
                        start.await()
                        loginOrRegister(client, address, token, code, site, mapOf(AFLD.name to "Dee Double")).rptStatusCode
                    }
                }
                start.countDown()
                calls.map {
                    @Suppress("BlockingMethodInNonBlockingContext")
                    it.get()
                } shouldBe List(atOnce) { 200 }
                clients.map { me(it)["userId"] }.toSet().size shouldBe 1
                userOf(clients.first()).name shouldBe "Dee Double"
            }
        } finally {
            pool.shutdown()
        }
    }

    "a wrong code gets the same answers, and the same limit, for an address with an account and one without" {
        val known = "known@ms2120.test"
        enter(browserAt("10.212.0.4"), known, "applicants").rptStatusCode shouldBe 200

        // Each answer as its status and its message, then the right code's once the limit is reached.
        fun answers(address: String, ip: String): List<Pair<Int, Any?>> {
            val client = browserAt(ip)
            val token = tokenOf(client)
            val codes = List(RL.verifyMax + 1) { "WRONG$it" } + codeFor(token, address)
            return codes.map { code ->
                val h = loginOrRegister(client, address, token, code, "applicants")
                h.rptStatusCode to h.rptResponseData?.jsonMap()?.get(EP.errorMessage)
            }
        }
        val forKnown = answers(known, "10.212.0.5")
        forKnown.map { it.first } shouldBe List(RL.verifyMax) { EXC.badInput } + List(2) { EXC.tooManyRequests }
        answers("unknown@ms2120.test", "10.212.0.6") shouldBe forKnown
        UserService.get(cxt).queryIdentityByAddress(cxt, "unknown@ms2120.test") shouldBe null

        // The limit is the sign-in's own: attempts at one call count against the other.
        val client = browserAt("10.212.0.7")
        signIn(client, known, "applicants").rptStatusCode shouldBe EXC.tooManyRequests
    }

    "a disabled user is refused by the one call, and stays disabled" {
        val users = UserService.get(cxt)
        for ((i, site) in listOf(null, "applicants").withIndex()) {
            val address = "off$i@ms2120.test"
            val client = browserAt("10.212.1.$i")
            enter(client, address, site).rptStatusCode shouldBe 200
            val row = userOf(client).also { it.enabled = false }
            users.updateUser(cxt, row)
            client.sendGetRequest(AEP.logout)
            val refused = enter(client, address, site)
            refused.rptStatusCode shouldBe EXC.badInput
            message(refused) shouldContain "not active"
            users.queryByUserId(cxt, row.userId).shouldNotBeNull().enabled shouldBe false
            me(client)["authId"] shouldBe "anonymous"
        }
    }

    "the one call, and the code's mail, are refused through a site that signs nobody in, and one that is not live" {
        val client = browserAt("10.212.0.8")
        val address = "reading@ms2120.test"
        val token = tokenOf(client)
        val refusals = mapOf(
            "reading" to "Nobody registers or signs in through the site 'reading'", "idle" to "not a site of this deployment",
        )
        for ((site, why) in refusals) {
            for (refused in listOf(
                sendCode(client, address, token, site),
                loginOrRegister(client, address, token, codeFor(token, address), site),
            )) {
                refused.rptStatusCode shouldBe EXC.badInput
                message(refused) shouldContain why
            }
        }
        MailService.get(cxt).lastEmailTo(address) shouldBe null
        UserService.get(cxt).queryIdentityByAddress(cxt, address) shouldBe null
        // A site open to anyone opens the call on a node behind the env gate.
        MemberSites.publicCalls(cxt.instanceConfig)["POST ${AEP.loginOrRegister}"].shouldNotBeNull() shouldContain "applicants"
    }

    "the one call joins a shared demo space only with the visitor's acknowledgment, and the same code then works" {
        val client = browserAt("10.212.0.9")
        val address = "demo@ms2120.test"
        val token = tokenOf(client)
        val refused = loginOrRegister(client, address, token, codeFor(token, address), "shared")
        refused.rptStatusCode shouldBe EXC.badInput
        message(refused) shouldContain "shared demo space"
        val told = mapOf(AFLD.acknowledged to true)
        loginOrRegister(client, address, token, codeFor(token, address), "shared", told).rptStatusCode shouldBe 200
        me(client)["client"] shouldBe sharedClient
    }

    "a code sent from a site's page is mailed in its client's words, whether or not the address has an account" {
        val mail = MailService.get(cxt)
        val client = browserAt("10.212.0.10")

        // The mail [send] leads to, with its code masked, so two can be compared.
        fun mailed(address: String, send: (String) -> RequestHandler): List<String?> {
            val token = tokenOf(client)
            send(token).rptStatusCode shouldBe 200
            val sent = mail.lastEmailTo(address).shouldNotBeNull()
            val code = codeFor(token, address)
            sent.text shouldContain code
            return listOf(sent.from, sent.subject, sent.text.replace(code, "######"), sent.html?.replace(code, "######"))
        }

        val known = "mailed@ms2120.test"
        enter(client, known, null).rptStatusCode shouldBe 200
        val toKnown = mailed(known) { sendCode(client, known, it, "applicants") }
        toKnown[0].shouldNotBeNull() shouldContain "\"Client $grantsClient\""
        toKnown[1] shouldBe "Your code for the grants program"
        mailed("mailed-new@ms2120.test") { sendCode(client, "mailed-new@ms2120.test", it, "applicants") } shouldBe toKnown
        // The sign-in's own code too, though the person's user is in another client.
        fun signInCode(site: String?) = mailed(known) { token ->
            client.sendEditRequest(
                AEP.userSendVerify, null,
                mapOf(AFLD.loginId to known, AFLD.formAuthToken to token) + siteFields(site, false), HttpMethod.POST,
            )
        }
        signInCode("applicants") shouldBe toKnown
        // With no site named, the words are as they were: the deployment's.
        signInCode(null)[1] shouldBe "Your verification code"
        mailed("mailed-plain@ms2120.test") { sendCode(client, "mailed-plain@ms2120.test", it, null) }[1] shouldBe "Your verification code"
    }
})

/** A component declaring the sites a test gives it (issue #2006). */
class SiteFixture(private val defs: List<SiteDef>) : ComponentDefinition {
    override val providerName: String = "memberSitesFixture"

    override fun sites(cxt: KdrCxt): List<SiteDef> = defs
}
