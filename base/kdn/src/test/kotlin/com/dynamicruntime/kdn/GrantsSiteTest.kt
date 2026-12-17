package com.dynamicruntime.kdn

import com.dynamicruntime.common.app.EMBED
import com.dynamicruntime.common.content.UIC
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.JOIN
import com.dynamicruntime.common.gedra.ListingColumn
import com.dynamicruntime.common.gedra.workflow.CDF
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.currentApprovals
import com.dynamicruntime.common.home.HCARD
import com.dynamicruntime.common.home.HEP
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.node.NodeService
import com.dynamicruntime.common.site.EmbedScripts
import com.dynamicruntime.common.site.SITE
import com.dynamicruntime.common.site.SITEDBG
import com.dynamicruntime.common.site.SiteDef
import com.dynamicruntime.common.site.StaticSitePages
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.AFLD
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMap
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.kdn.grantsdemo.GrantsDemo
import com.dynamicruntime.kdn.grantsdemo.GrantsSite
import com.dynamicruntime.kdn.grantsdemo.grantsDemoBase
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * The grants demo's member site (issue #2007), as the `reference` flavor serves it: its pages under `/cp`, pinned to this
 * node's `embed.js` or served as written, each revalidated by its `ETag`; the copy its pages fill themselves with; a
 * visitor who signs up from it joining the demo as an applicant; the site's own placeholder for a visitor of another
 * client; and the home page's cards pointing to it, with the demo's own description. On the shared reference instance, which provisions the demo;
 * `embed.js` is a placeholder on this module's test classpath.
 */
class GrantsSiteTest : StringSpec({

    val cxt = TestInstances.reference("grantsSite")

    fun browser(): TestHttpClient = TestHttpClient(cxt.instanceConfig)
    fun results(h: RequestHandler): Map<String, Any?> = h.rptResponseData?.jsonMap()?.get(EP.results)?.toJsonMap() ?: emptyMap()
    fun header(h: RequestHandler, name: String): String? = h.rptResponseHeaders[name.lowercase()]?.firstOrNull()

    val script = EmbedScripts.of(cxt).shouldNotBeNull()
    fun approval(gid: String) =
        mapOf(GDF.gedraId to gid, GDF.workflowId to GrantsDemo.reviewWorkflow, GDF.taskId to GrantsDemo.commitTask)

    // --- the pages ----------------------------------------------------------------------------------------------------

    "the site's pages are served under the content root, pinned to this node's embed.js" {
        val page = browser().sendGetRequestRaw("/cp/")
        page.rptStatusCode shouldBe 200
        page.rptResponseMimeType shouldBe "text/html; charset=utf-8"
        val html = page.rptResponseData.orEmpty()
        html shouldContain "Riverbend Community Fund"
        html shouldContain "src=\"${script.src}\""
        html shouldContain "integrity=\"${script.integrity}\""
        html shouldNotContain "src=\"/wa/${EMBED.scriptFile}\""
        // The rest of the tag is as written: its site, and the pin marker, which the browser ignores.
        html shouldContain "data-kdr-site=\"${GrantsSite.name}\""
        for (file in listOf("sign-in.html", "apply.html", "forms.html", "form.html", "budget.html")) {
            browser().sendGetRequestRaw("/cp/$file").rptResponseData.orEmpty() shouldContain "integrity=\"${script.integrity}\""
        }
    }

    "with _debug=rawSitePages a page is served as written, loading the script by its bare address" {
        val raw = browser().sendGetRequestRaw("/cp/apply.html", mapOf("_debug" to SITEDBG.rawPages.name))
        raw.rptStatusCode shouldBe 200
        val html = raw.rptResponseData.orEmpty()
        html shouldContain "src=\"/wa/${EMBED.scriptFile}\""
        html shouldNotContain "integrity="
        // Exactly the file the component ships.
        html shouldBe GrantsSiteTest::class.java.getResource("/${GrantsSite.resourceDir}/apply.html")!!.readText()
    }

    "every file is revalidated by its ETag, and a current copy is answered with no body" {
        for (path in listOf("/cp/", "/cp/site.css", "/cp/site.js")) {
            val c = browser()
            val first = c.sendGetRequestRaw(path)
            first.rptStatusCode shouldBe 200
            header(first, "Cache-Control") shouldBe "no-cache"
            val etag = header(first, "ETag").shouldNotBeNull()
            c.setHeader("If-None-Match", etag)
            c.sendGetRequestRaw(path).rptStatusCode shouldBe 304
        }
        // A pinned page and the same page as written are different bytes, so different tags.
        val pinned = header(browser().sendGetRequestRaw("/cp/index.html"), "ETag")
        val raw = header(browser().sendGetRequestRaw("/cp/index.html", mapOf("_debug" to SITEDBG.rawPages.name)), "ETag")
        pinned.shouldNotBeNull() shouldNotBe raw
    }

    "the content root without its slash is sent to the address with one, which the pages' links are written against" {
        val root = browser().sendGetRequestRaw("/cp")
        root.rptStatusCode shouldBe 303
        header(root, "Location") shouldBe "/cp/"
        browser().sendGetRequestRaw("/cp/site.css").rptResponseMimeType shouldBe "text/css; charset=utf-8"
    }

    "a path naming no file of the site, or one it may not serve, is not found" {
        for (path in listOf("/cp/nosuch.html", "/cp/nosuch", "/cp/../grants-site/index.html", "/cp/.hidden", "/cp/index.")) {
            browser().sendGetRequestRaw(path).rptStatusCode shouldBe 404
        }
    }

    // --- the copy -----------------------------------------------------------------------------------------------------

    "the site's copy is answered in its client, for a visitor who is not signed in" {
        val copy = browser().sendGetRequest(EMBED.siteCopyPath, mapOf(EMBED.siteParam to GrantsSite.name, EMBED.fileParam to GrantsSite.copyFile))
        copy.rptStatusCode shouldBe 200
        val answer = results(copy)
        answer[EMBED.client] shouldBe GrantsDemo.client
        val words = answer[EMBED.copy].toJsonMapOrEmpty()
        words["welcome"].toJsonMapOrEmpty()["title"] shouldBe "Small grants for the places we share"
        words["signIn"].toJsonMapOrEmpty().keys shouldContain "acknowledge"
    }

    "no copy for a file the client has none of, nor for a site this deployment does not run" {
        fun ask(site: String, file: String) = browser().sendGetRequest(EMBED.siteCopyPath, mapOf(EMBED.siteParam to site, EMBED.fileParam to file))
        ask(GrantsSite.name, "noSuchCopy").rptStatusCode shouldBe 404
        ask("nosuchsite", GrantsSite.copyFile).rptStatusCode shouldBe 400
    }

    // --- joining ------------------------------------------------------------------------------------------------------

    "a visitor who signs up from the site joins the demo as an applicant" {
        val c = browser()
        val address = "applicant@grantssite2007.test"
        val token = results(c.sendGetRequest(AEP.createToken))[AFLD.formAuthToken] as String
        c.sendEditRequest(
            AEP.newContactSendVerify, null,
            mapOf(AFLD.contactAddress to address, AFLD.contactType to "email", AFLD.formAuthToken to token), HttpMethod.POST,
        )
        val code = NodeService.get(cxt).computeVerifyCode(token, address)
        val created = c.sendEditRequest(
            AEP.createInitial, null,
            mapOf(
                AFLD.contactAddress to address, AFLD.contactType to "email", AFLD.formAuthToken to token, AFLD.verifyCode to code,
                AFLD.site to GrantsSite.name, AFLD.acknowledged to true,
            ),
            HttpMethod.PUT,
        )
        created.rptStatusCode shouldBe 200
        c.sendEditRequest(
            AEP.setLoginData, null,
            mapOf(AFLD.userId to results(created)[AFLD.userId], AFLD.formAuthToken to token, AFLD.verifyCode to code), HttpMethod.PUT,
        ).rptStatusCode shouldBe 200
        val me = results(c.sendGetRequest(AEP.selfInfo))
        me["client"] shouldBe GrantsDemo.client
        val row = UserService.get(cxt).queryByUserId(cxt, me["userId"] as Long).shouldNotBeNull()
        row.persona shouldBe PERSONA.member
        row.joinedAs shouldBe GrantsDemo.applicantRole
    }

    // --- a decision --------------------------------------------------------------------------------------------------

    "a reviewer's decision is committed by the review's last step, a denial as much as an approval, and the listing says so" {
        val applicant = TestUser.create(cxt, "decision@grantssite2007.test", userClient = GrantsDemo.client)
        // As the demo provisions them: an editor with the reviewer label.
        val reviewer = TestUser.create(
            cxt, "reviewer@${GrantsDemo.client}.example", capabilities = listOf(ROLE.editor), userClient = GrantsDemo.client,
        )
        fun entry(traitId: String, vararg data: Pair<String, Any?>) = mapOf(GE.traitId to traitId, GE.data to mapOf(*data))
        val gid = applicant.postData(
            GEP.workflowSave,
            mapOf(
                WFD.workflowId to GrantsDemo.applyWorkflow, GDF.taskId to GrantsDemo.nameTask, GDF.saveId to GrantsDemo.createSave,
                GDF.entries to listOf(
                    entry(GT.name, GT.nameField to "Decided garden"), entry(GrantsDemo.request, GrantsDemo.amount to 800),
                    entry(GrantsDemo.proposal, GrantsDemo.projectType to "garden", GrantsDemo.whyItMatters to "Shade and beans."),
                ),
            ),
        )[WSF.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr()!!
        fun score(decision: String) = mapOf(
            WFD.workflowId to GrantsDemo.reviewWorkflow, GDF.taskId to GrantsDemo.scoreTask, GDF.saveId to GrantsDemo.saveScore,
            GDF.gedraId to gid,
            GDF.entries to listOf(entry(GrantsDemo.scoreTrait, GrantsDemo.scoreField to 4, GrantsDemo.decisionField to decision)),
        )
        fun states(): List<Map<String, Any?>> =
            applicant.getItems(GEP.formDocs, mapOf(GDF.withStates to true)).single { it[GDF.gedraId] == gid }[GDF.states].toJsonListOfMaps()
        fun committed(): Boolean = GrantsDemo.commitTask in currentApprovals(states(), GrantsDemo.reviewWorkflow)

        reviewer.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to GrantsDemo.reviewWorkflow))
        reviewer.postData(GEP.workflowSave, score(GrantsDemo.denied))
        committed() shouldBe false
        // Saved, the score is no longer the step to do, so it cannot change under its commit.
        reviewer.expectError(EXC.notAuthorized, GEP.workflowSave, score(GrantsDemo.approved))

        // An approval of a denial: the step commits the decision, whichever it is.
        applicant.expectError(EXC.notAuthorized, GEP.workflowApprove, approval(gid))
        reviewer.postData(GEP.workflowApprove, approval(gid))
        committed() shouldBe true
        // And the review is finished: the form has no core details workflow, so this is its only word on that.
        states().single { it[GE.traitId] == GT.cfacts }[GE.data].toJsonMapOrEmpty()[GT.facts].toJsonListOrEmpty() shouldContain WSC.finished
    }

    "the core details workflow saves an application with no score, and shows the applicant the score once it is committed" {
        val applicant = TestUser.create(cxt, "details@grantssite2007.test", userClient = GrantsDemo.client)
        val reviewer = TestUser.create(
            cxt, "reviewer@${GrantsDemo.client}.example", capabilities = listOf(ROLE.editor), userClient = GrantsDemo.client,
        )
        fun entry(traitId: String, vararg data: Pair<String, Any?>) = mapOf(GE.traitId to traitId, GE.data to mapOf(*data))
        val project = entry(GT.name, GT.nameField to "Seed library")
        val gid = applicant.postData(
            GEP.workflowSave,
            mapOf(
                WFD.workflowId to GrantsDemo.applyWorkflow, GDF.taskId to GrantsDemo.nameTask, GDF.saveId to GrantsDemo.createSave,
                GDF.entries to listOf(
                    project, entry(GrantsDemo.request, GrantsDemo.amount to 400),
                    entry(GrantsDemo.proposal, GrantsDemo.projectType to "garden", GrantsDemo.whyItMatters to "Seeds for all."),
                ),
            ),
        )[WSF.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr()!!
        // What the page draws for a new application: the budget, to fill in here or in its own step, and no score.
        fun details(): List<Any?> = applicant.getData(GEP.workflowView, mapOf(GDF.gedraId to gid))[WFD.tasks].toJsonListOfMaps()
            .single()[WFD.traits].toJsonListOfMaps().map { it[WFD.traitId] }
        val unscored = listOf(GT.name, GrantsDemo.request, GrantsDemo.proposal, GrantsDemo.budget)
        details() shouldBe unscored
        // As the page saves it: an empty entry for each section it draws and the applicant left alone.
        val saved = applicant.postData(
            GEP.workflowSave,
            mapOf(
                WFD.workflowId to GrantsDemo.detailsWorkflow, GDF.taskId to GrantsDemo.detailsTask, GDF.saveId to GrantsDemo.saveDetails,
                GDF.gedraId to gid,
                GDF.entries to listOf(project, entry(GrantsDemo.request, GrantsDemo.amount to 450), entry(GrantsDemo.budget)),
            ),
        )
        saved[WSF.saved] shouldBe true
        // An empty section does not do another workflow's step: each workflow requires what its own step asks for.
        fun status(user: TestUser, workflow: String, task: String): Map<String, Any?> =
            user.getData(GEP.workflowView, mapOf(WFD.workflowId to workflow, GDF.gedraId to gid))[WFD.tasks].toJsonListOfMaps()
                .single { it[WFD.id] == task }[WVF.status].toJsonMapOrEmpty()
        status(applicant, GrantsDemo.budgetWorkflow, GrantsDemo.listTask)[CDF.valid] shouldBe false

        reviewer.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to GrantsDemo.reviewWorkflow))
        status(reviewer, GrantsDemo.reviewWorkflow, GrantsDemo.scoreTask)[CDF.complete] shouldBe false
        // A score has its decision, or it is no score.
        fun score(vararg data: Pair<String, Any?>) = mapOf(
            WFD.workflowId to GrantsDemo.reviewWorkflow, GDF.taskId to GrantsDemo.scoreTask, GDF.saveId to GrantsDemo.saveScore,
            GDF.gedraId to gid, GDF.entries to listOf(entry(GrantsDemo.scoreTrait, *data)),
        )
        reviewer.expectError(EXC.badInput, GEP.workflowSave, score(GrantsDemo.scoreField to 3)).toString() shouldContain
            GrantsDemo.decisionField
        details() shouldBe unscored
        reviewer.postData(GEP.workflowSave, score(GrantsDemo.scoreField to 3, GrantsDemo.decisionField to GrantsDemo.approved))
        // Saved, the score is not the applicant's to read until the decision is committed (issue #2078): not in the form,
        // nor in its row of the forms list.
        fun formTraits(): List<Any?> =
            applicant.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps().map { it[GE.traitId] }
        fun listedTraits(): List<Any?> = applicant.getItems(GEP.formDocs).single { it[GDF.gedraId] == gid }[GDF.entries]
            .toJsonListOfMaps().map { it[GE.traitId] }
        details() shouldBe unscored
        formTraits() shouldNotContain GrantsDemo.scoreTrait
        listedTraits() shouldNotContain GrantsDemo.scoreTrait
        reviewer.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps().map { it[GE.traitId] } shouldContain
            GrantsDemo.scoreTrait
        reviewer.postData(GEP.workflowApprove, approval(gid))
        details() shouldBe unscored + GrantsDemo.scoreTrait
        formTraits() shouldContain GrantsDemo.scoreTrait
        listedTraits() shouldContain GrantsDemo.scoreTrait
    }

    // --- the application's questions ---------------------------------------------------------------------------------

    "starting an application asks for its kind and its case, and the forms list shows its kind by its label" {
        val applicant = TestUser.create(cxt, "proposal@grantssite2022.test", userClient = GrantsDemo.client)
        fun entry(traitId: String, vararg data: Pair<String, Any?>) = mapOf(GE.traitId to traitId, GE.data to mapOf(*data))
        fun apply(vararg proposal: Pair<String, Any?>) = mapOf(
            WFD.workflowId to GrantsDemo.applyWorkflow, GDF.taskId to GrantsDemo.nameTask, GDF.saveId to GrantsDemo.createSave,
            GDF.entries to listOf(
                entry(GT.name, GT.nameField to "Ferry Point benches"), entry(GrantsDemo.request, GrantsDemo.amount to 1200),
                entry(GrantsDemo.proposal, *proposal),
            ),
        )
        // Without its case, then without its kind: refused, naming what is missing.
        applicant.expectError(EXC.badInput, GEP.workflowSave, apply(GrantsDemo.projectType to "gathering"))[EP.errorMessage]
            .toString() shouldContain GrantsDemo.whyItMatters
        applicant.expectError(EXC.badInput, GEP.workflowSave, apply(GrantsDemo.whyItMatters to "Somewhere to sit."))[EP.errorMessage]
            .toString() shouldContain GrantsDemo.projectType
        // A kind the fund does not pay for is not one of the choices.
        applicant.expectError(
            EXC.badInput, GEP.workflowSave, apply(GrantsDemo.projectType to "racetrack", GrantsDemo.whyItMatters to "Speed."),
        )
        // With both, and the rest of the proposal, it starts.
        val gid = applicant.postData(
            GEP.workflowSave,
            apply(
                GrantsDemo.projectType to "gathering", GrantsDemo.whyItMatters to "Somewhere to sit by the river.",
                GrantsDemo.neighborhood to "ferryPoint", GrantsDemo.serves to 300,
            ),
        )[WSF.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr()!!
        val listing = applicant.client.sendJsonGetRequest(clientPath(GEP.formDocs, GrantsDemo.client), emptyMap())
        listing[EP.items].toJsonListOfMaps().map { it[GDF.gedraId] } shouldContain gid
        val kind = ListingColumn.listFrom(listing[EP.summary].toJsonMapOrEmpty()[GDF.columns]).single { it.columnId == GrantsDemo.projectType }
        kind.label shouldBe "Kind"
        kind.choices.single { it.value == "gathering" }.label shouldBe "Gathering spaces"
    }

    // --- a visitor of another client (issue #2023) -----------------------------------------------------------------

    "a visitor signed in to another client is shown the site's own placeholder page, at the page they asked for" {
        val other = TestUser.create(cxt, "other@public2023.test").client
        val placeholder = other.sendGetRequestRaw("/cp/forms.html")
        placeholder.rptStatusCode shouldBe 200
        header(placeholder, "Vary") shouldBe "Cookie"
        val html = placeholder.rptResponseData.orEmpty()
        html shouldContain "data-kdr-copy=\"elsewhere.title\""
        // With the way on for someone signed in to `public`, who joins the demo rather than signing out (issue #2110).
        html shouldContain "href=\"/wa/join/${GrantsDemo.client}\" data-kdr-copy=\"elsewhere.join\""
        html shouldNotContain "data-kdr-copy=\"forms.title\""
        // It is one of the site's pages, so pinned as the rest are, and in the site's look.
        html shouldContain "src=\"${script.src}\""
        html shouldContain "href=\"site.css\""
        // The site's files are served to them as usual.
        other.sendGetRequestRaw("/cp/site.css").rptStatusCode shouldBe 200
        // An applicant is shown the page itself.
        val applicant = TestUser.create(cxt, "applicant@grantssite2023.test", userClient = GrantsDemo.client).client
        applicant.sendGetRequestRaw("/cp/forms.html").rptResponseData.orEmpty() shouldNotContain "elsewhere.title"
    }

    // --- the home page ------------------------------------------------------------------------------------------------

    "a signed-out visitor's home page points to the site where it is served, and only there" {
        fun cardIds(c: TestHttpClient): List<Any?> =
            results(c.sendGetRequest(HEP.homeUiConfig))[UIC.state].toJsonMapOrEmpty()[HCARD.cards].toJsonListOfMaps().map { it[HFLD.id] }
        cardIds(browser()) shouldContain GrantsSite.homeCard
        cardIds(TestHttpClient(TestInstances.default("grantsSiteElsewhere").instanceConfig)) shouldNotContain GrantsSite.homeCard
    }

    "the card links to the site's own address, which follows the site named first when there is another (issue #2144)" {
        fun cardText(of: KdrCxt): String =
            results(TestHttpClient(of.instanceConfig).sendGetRequest(HEP.homeUiConfig))[UIC.state].toJsonMapOrEmpty()[HCARD.cards]
                .toJsonListOfMaps().single { it[HFLD.id] == GrantsSite.homeCard }[HCARD.text].toString()
        cardText(cxt) shouldContain "(/cp/)"
        val front = SiteDef("front", "gsfront2144", "The site named first.", pages = StaticSitePages("ms2144-front"))
        val second = Startup.mkTestBootCxt(
            "gsSecond2144", "gsSecond2144", mapOf(SITE.liveEnvVar.name to "front,${GrantsSite.name}"),
            additionalComponents = listOf(SiteFixture(listOf(front))),
        )
        cardText(second) shouldContain "(/cp/grants/)"
        // The site's pages are the same there.
        TestHttpClient(second.instanceConfig).sendGetRequestRaw("/cp/grants/").rptResponseData.orEmpty() shouldContain script.src
    }

    "the demo's own home page points its people to the site, and no other client's does" {
        fun cardIds(user: TestUser): List<Any?> =
            user.getData(HEP.homeUiConfig)[UIC.state].toJsonMapOrEmpty()[HCARD.cards].toJsonListOfMaps().map { it[HFLD.id] }
        val member = TestUser.create(cxt, "home@grantssite2022.test", userClient = GrantsDemo.client)
        cardIds(member) shouldContain GrantsSite.clientHomeCard
        cardIds(member) shouldNotContain GrantsSite.homeCard
        cardIds(TestUser.create(cxt, "home@public2022.test")) shouldNotContain GrantsSite.clientHomeCard
    }

    "a visitor signed in to public is shown the site, and told to join the demo to visit it, where they can" {
        fun cards(user: TestUser): List<Map<String, Any?>> =
            user.getData(HEP.homeUiConfig)[UIC.state].toJsonMapOrEmpty()[HCARD.cards].toJsonListOfMaps()
        fun cardIds(user: TestUser): List<Any?> = cards(user).map { it[HFLD.id] }
        fun description(user: TestUser): String =
            user.getItems(JOIN.joinablePath).single { it[JOIN.client] == GrantsDemo.client }[JOIN.description].toString()
        val visitor = TestUser.create(cxt, "visitor@public2110.test", userClient = CL.public)
        val feature = cards(visitor).single { it[HFLD.id] == GrantsSite.featureCard }
        // It leads to the Join page, not to the site, which would show this visitor its placeholder.
        feature[HCARD.text].toString() shouldContain "(/wa/join/${GrantsDemo.client})"
        feature[HCARD.text].toString() shouldNotContain "(/cp/"
        feature[HCARD.text].toString() shouldContain "img:${GrantsSite.featureImage}"
        description(visitor) shouldContain "website of its own"
        // Only a visitor signed in to `public` is sent it: the demo's own people and a signed-out visitor have their own cards.
        cardIds(TestUser.create(cxt, "member@grantssite2110.test", userClient = GrantsDemo.client)) shouldNotContain GrantsSite.featureCard
        results(browser().sendGetRequest(HEP.homeUiConfig))[UIC.state].toJsonMapOrEmpty()[HCARD.cards].toJsonListOfMaps()
            .map { it[HFLD.id] } shouldNotContain GrantsSite.featureCard
        // Nor is anyone where the site is not served.
        val elsewhere = TestInstances.default("grantsSiteElsewhere")
        cardIds(TestUser.create(elsewhere, "visitor@public2110.test", userClient = CL.public)) shouldNotContain GrantsSite.featureCard
        grantsDemoBase(elsewhere).client.shouldNotBeNull().description shouldNotContain "website of its own"
        // And a fresh copy of the demo has no site.
        grantsDemoBase(cxt, "${GrantsDemo.client}2").client.shouldNotBeNull().description shouldNotContain "website of its own"
    }
})
