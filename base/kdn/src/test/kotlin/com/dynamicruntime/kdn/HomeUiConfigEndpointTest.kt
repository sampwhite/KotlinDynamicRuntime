package com.dynamicruntime.kdn

import com.dynamicruntime.common.content.MarkdownDocDef
import com.dynamicruntime.common.content.MarkdownDocService
import com.dynamicruntime.common.content.checkedMarkdownDocs
import io.kotest.matchers.collections.shouldContainExactly
import com.dynamicruntime.common.content.DOCORDER
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.content.UIC
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.home.HCFG
import com.dynamicruntime.common.home.HDOC
import com.dynamicruntime.common.home.HDOCENV
import com.dynamicruntime.common.home.HEP
import com.dynamicruntime.common.home.HFEAT
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.home.GKEYS
import com.dynamicruntime.common.home.GRIDG
import com.dynamicruntime.common.home.PFRAG
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.util.componentImageNames
import com.dynamicruntime.common.util.evalTemplate
import com.dynamicruntime.common.util.imageRefIds
import com.dynamicruntime.common.util.renderMarkdown
import com.dynamicruntime.common.util.toJsonMap
import com.dynamicruntime.kdn.confdemo.ConfDemo
import com.dynamicruntime.kdn.claimsdemo.ClaimsDemo
import com.dynamicruntime.kdn.grantsdemo.GrantsDemo
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Exercises the home/shell UI-config endpoint: the manifest the frontend fetches to build the home page. It is
 * anonymous, carries the shared `{ fragments, features, state }` envelope, resolves its layout flags from the
 * deployment's instance config, and offers the README as a versioned Markdown document link.
 */
class HomeUiConfigEndpointTest : StringSpec({

    fun results(resp: Map<String, Any?>): Map<String, Any?> = resp.getValue(EP.results)!!.toJsonMap()
    fun Map<String, Any?>.obj(key: String): Map<String, Any?> = getValue(key)!!.toJsonMap()
    fun Map<String, Any?>.list(key: String): List<Any?> = getValue(key) as List<*>

    "home ui config is anonymous and carries the fragments/features/state envelope" {
        val cxt = TestInstances.default("uiHome")
        val client = TestHttpClient(cxt.instanceConfig)

        // No login: the home page is the shell a logged-out visitor lands on.
        val cfg = results(client.sendJsonGetRequest(HEP.homeUiConfig))

        val frag = cfg.list(UIC.fragments).first()!!.toJsonMap()
        frag[UIC.fileId] shouldBe HFRAG.home
        (frag[UIC.buildId] as String).isNotEmpty() shouldBe true

        // The links default to a left nav bar alone (the other two presentations are opt-in).
        val features = cfg.obj(UIC.features)
        // Off by default since the Documents page exists (issue #554); it only duplicated that listing.
        features[HFEAT.leftBar] shouldBe false
        features[HFEAT.topBar] shouldBe false
        features[HFEAT.inlineLinks] shouldBe false
    }

    "home ui config names the pages' copy files after its own, each carrying its explanations (issue #1337)" {
        // The Clients page, Reports, Design View, Users, the endpoint catalog, and the data grid have no UI-config of their
        // own, so the shell's names their files.
        val cxt = TestInstances.default("uiHome")
        val cfg = results(TestHttpClient(cxt.instanceConfig).sendJsonGetRequest(HEP.homeUiConfig))
        cfg.list(UIC.fragments).map { it!!.toJsonMap()[UIC.fileId] } shouldContainExactly listOf(HFRAG.home) + PFRAG.files
        // Each explanation the pages read is there, and says something: an empty one would draw no link.
        val explained = mapOf(
            HFRAG.home to listOf(HFRAG.formsNs, HFRAG.workflowFormsNs, HFRAG.sandboxNs),
            PFRAG.clients to PFRAG.clientsExplained,
            PFRAG.reports to listOf(PFRAG.viewsNs, PFRAG.newReportNs),
            PFRAG.design to listOf(PFRAG.ownCopyNs, PFRAG.approvalCopyNs),
            PFRAG.users to listOf(PFRAG.userListNs),
            PFRAG.catalog to listOf(PFRAG.endpointListNs),
        )
        val fragments = MarkdownFragmentService.get(cxt)
        for ((fileId, namespaces) in explained) {
            val content = fragments.effectiveFragments(cxt, fileId).shouldNotBeNull().content
            for (ns in namespaces) {
                content[ns]?.get(HFRAG.explanation).orEmpty().isNotBlank() shouldBe true
            }
        }
        // The data grid's keyboard guide (issue #1989): its link and groups say something, and each evaluates with the key
        // names the webapp supplies ([GKEYS.names], as `GridKeyNames.data` does), so a placeholder it does not supply fails
        // here, not in a form.
        val guide = fragments.effectiveFragments(cxt, PFRAG.grid).shouldNotBeNull().content.getValue(GRIDG.ns)
        guide.keys.toList() shouldContainExactly GRIDG.all
        val keyNames = mapOf(GKEYS.keys to GKEYS.names.associateWith { "<$it>" })
        for ((key, text) in guide) {
            withClue(key) { text.evalTemplate(keyNames).isNotBlank() shouldBe true }
        }
        guide.getValue(GRIDG.copy).evalTemplate(keyNames) shouldContain "<ctrl>D fills down"
        guide.getValue(GRIDG.move).evalTemplate(keyNames) shouldContain "<ctrl><home> and <ctrl><end> to the table's"
        // Each page links the references about its subject (issue #1633), each by the source path of a document this node
        // serves, so a reference renamed or withdrawn fails here rather than leaving a link to nothing. Theme: #DOCDR.
        val served = cfg.obj(UIC.state).list(HFLD.links).map { it!!.toJsonMap()[HFLD.sourcePath] }.toSet()
        val pageLinks = listOf(
            Triple(PFRAG.clients, PFRAG.bundleListNs, "docs/reference/client-configuration.md"),
            Triple(PFRAG.reports, PFRAG.newReportNs, "docs/reference/report-paths.md"),
            Triple(PFRAG.design, PFRAG.ownCopyNs, "docs/reference/form-layouts.md"),
            Triple(PFRAG.design, PFRAG.ownCopyNs, "docs/reference/schema-dialect.md"),
            Triple(PFRAG.design, PFRAG.approvalCopyNs, "docs/reference/form-layouts.md"),
            Triple(PFRAG.users, PFRAG.userListNs, "docs/reference/roles-and-access.md"),
            Triple(PFRAG.catalog, PFRAG.endpointListNs, "docs/api-guide.md"),
            Triple(PFRAG.catalog, PFRAG.endpointListNs, "docs/reference/roles-and-access.md"),
        )
        for ((fileId, ns, path) in pageLinks) {
            withClue(path) { (path in served) shouldBe true }
            fragments.effectiveFragments(cxt, fileId).shouldNotBeNull().content.getValue(ns).getValue(HFRAG.explanation) shouldContain
                "](/$path)"
        }
        // The Files explanation shows the image it teaches a client to replace, and its examples are code: they name
        // no image and no file, so a client's edit of it is not refused for a `ref:` the steps only spell out.
        val files = fragments.effectiveFragments(cxt, PFRAG.clients).shouldNotBeNull().content
            .getValue(PFRAG.filesNs).getValue(HFRAG.explanation)
        files.componentImageNames() shouldContainExactly listOf("kdr:fileRefs")
        files.imageRefIds() shouldBe emptyList()
        files.lines().first() shouldContain "(img:kdr:fileRefs)"
        // The sandbox's explanations, on the Clients page and in the chip's popover, share one shipped image (issue #1397).
        for ((fileId, ns) in listOf(PFRAG.clients to PFRAG.sandboxNs, HFRAG.home to HFRAG.sandboxNs)) {
            val sandbox = fragments.effectiveFragments(cxt, fileId).shouldNotBeNull().content.getValue(ns).getValue(HFRAG.explanation)
            sandbox.componentImageNames() shouldContainExactly listOf("kdr:sandbox")
        }
    }

    "home ui config offers the readme as a versioned document link" {
        val cxt = TestInstances.default("uiHomeLinks")
        val client = TestHttpClient(cxt.instanceConfig)

        val links = results(client.sendJsonGetRequest(HEP.homeUiConfig)).obj(UIC.state).list(HFLD.links)
            .map { it!!.toJsonMap() }
        val readme = links.single { it[HFLD.id] == HDOC.readme }
        readme[HFLD.docId] shouldBe HDOC.readme
        // The build id is what makes the document's URL cache-immutable, so it must be present.
        (readme[HFLD.buildId] as String).isNotEmpty() shouldBe true
        (readme[HFLD.label] as String).isNotEmpty() shouldBe true
        // The source path is what the frontend resolves the document's interior links against (issue #492).
        readme[HFLD.sourcePath] shouldBe "README.md"

        // The repo docs the README links to are registered too, each with its own source path, so a link to one
        // resolves to an in-app document (issue #492). This also proves the build copied them onto the classpath.
        val codeGuide = links.single { it[HFLD.id] == HDOC.codeGuide }
        codeGuide[HFLD.sourcePath] shouldBe "docs/development/code-guide.md"
        (codeGuide[HFLD.buildId] as String).isNotEmpty() shouldBe true
    }

    // Guards the three-places-in-step footgun (HDOC ids, the coreDocs declaration, and the build's md-docs copy):
    // a registered document whose resource was not packaged is dropped silently by homeLinks, vanishing from
    // the list and -- worse -- from the link-resolution map. Enumerating the expected ids turns that into a
    // named failure. Keep this list in step when registering a document (issue #492).
    "every registered document is served -- registry, build copy, and HDOC ids in step" {
        val cxt = TestInstances.default("uiHomeAll")
        val links = results(TestHttpClient(cxt.instanceConfig).sendJsonGetRequest(HEP.homeUiConfig))
            .obj(UIC.state).list(HFLD.links).map { it!!.toJsonMap() }
        val ids = links.map { it[HFLD.id] }
        val core = listOf(
            HDOC.startHere, HDOC.readme, HDOC.extending, HDOC.apiKeysAndTokens, HDOC.codeGuide, HDOC.clientDefinition, HDOC.deferredWork,
            HDOC.gedraConfigAndData, HDOC.gedraEntry, HDOC.gedraStates, HDOC.gedraValueTiming, HDOC.uiBlock,
            HDOC.reporting,
            HDOC.configFileRefs, HDOC.sandboxes, HDOC.userSearch, HDOC.apiKeys, HDOC.gedraWorkflow,
            HDOC.schemaDialect, HDOC.validationMessages, HDOC.expressions, HDOC.facts, HDOC.copy, HDOC.reportPaths,
            HDOC.formLayouts, HDOC.rolesAndAccess, HDOC.clientConfiguration, HDOC.apiGuide, HDOC.referenceIndex, HDOC.license,
        )
        ids shouldContainAll core
        // Each carries the source path the resolver needs, so none is served without it.
        links.forEach { (it[HFLD.sourcePath] as String).isNotEmpty() shouldBe true }
        // And the one-line description the Documents listing shows beside each (issue #554).
        links.forEach { (it[HFLD.description] as String).isNotEmpty() shouldBe true }
        // The listing offers eight, in this order (issue #1632): "Start here", the documentation's map by audience (issue
        // #1510); the walk-through and the README, the ways in; the conference demo, the grants demo (issue #1799),
        // and the claims demo (issue #1897); the reference index; and the license. The walk-through and the demos are kdn's, declared after common's documents,
        // so their places are set by order.
        // The guides and the references are served but unlisted, reached from "Start here" and the index, as the design
        // documents (issue #1238) and a suite's inner pages -- the conference demo's, say -- are (issue #1136).
        val listed = links.filter { it[HFLD.listed] == true }.map { it[HFLD.id] }
        listed shouldContainExactly listOf(
            HDOC.startHere, WalkThrough.docId, HDOC.readme, ConfDemo.docIdPrefix + "README", GrantsDemo.docIdPrefix + "README",
            ClaimsDemo.docIdPrefix + "README", HDOC.referenceIndex, HDOC.license,
        )
    }

    // Issue #1136: a component declares its own documents, and one it marks unlisted is still sent -- so a link to it
    // resolves -- but flagged, so the Documents listing leaves it out.
    "a component's own documents are served, an unlisted one flagged as such" {
        val suite = object : ComponentDefinition {
            override val providerName = "testDocs"
            override fun docs(cxt: KdrCxt) = listOf(
                MarkdownDocDef("test-suite-page", "A suite page", "docs/test-suite/page.md", "A page of a suite.", listed = false),
            )
        }
        val cxt = Startup.mkTestBootCxt("uiHomeDocs", "uiHomeDocsTest", additionalComponents = listOf(suite))
        val links = results(TestHttpClient(cxt.instanceConfig).sendJsonGetRequest(HEP.homeUiConfig))
            .obj(UIC.state).list(HFLD.links).map { it!!.toJsonMap() }
        val page = links.single { it[HFLD.id] == "test-suite-page" }
        page[HFLD.listed] shouldBe false
        page[HFLD.sourcePath] shouldBe "docs/test-suite/page.md"
        (page[HFLD.buildId] as String).isNotEmpty() shouldBe true
        // The core documents are still there, ahead of it: "Start here" reads first whichever component declares a
        // document (issue #1510), and a listed document keeps its place ahead of a later component's unordered one.
        links.first()[HFLD.id] shouldBe HDOC.startHere
        links.map { it[HFLD.id] }.indexOf(HDOC.readme) shouldBe 2
    }

    "two documents with one id, or one source path, are refused at boot" {
        fun doc(id: String, path: String) = MarkdownDocDef(id, id, path, "d")
        shouldThrow<KdrException> { checkedMarkdownDocs(listOf(doc("a", "a.md"), doc("a", "b.md"))) }.message shouldContain "'a'"
        shouldThrow<KdrException> { checkedMarkdownDocs(listOf(doc("a", "x.md"), doc("b", "x.md"))) }.message shouldContain "'x.md'"
        // Listing order (issue #1238): by order, and within one order as declared.
        val last = MarkdownDocDef("z", "z", "z.md", "d", order = DOCORDER.license)
        val first = MarkdownDocDef("f", "f", "f.md", "d", order = DOCORDER.startHere)
        checkedMarkdownDocs(listOf(last, doc("a", "a.md"), first, doc("b", "b.md"))).map { it.docId } shouldContainExactly
            listOf("f", "a", "b", "z")
        shouldThrow<KdrException> { checkedMarkdownDocs(listOf(doc("demo/x", "x.md"))) }.message shouldContain "'demo/x'"
    }

    "source repo base is the upstream repository by default, configured from the env var, and off when empty" {
        val plain = TestInstances.default("uiHomeNoRepo")
        val plainState = results(TestHttpClient(plain.instanceConfig).sendJsonGetRequest(HEP.homeUiConfig)).obj(UIC.state)
        // Unset (issue #1380): the documents served are the runtime's own, so their links lead into its repository.
        plainState[HFLD.sourceRepoBase] shouldBe "${HDOCENV.defaultRepoUrl}/blob/${HDOCENV.defaultBranch}"

        // Its own instance (issue #1075): it changes instance configuration (`instanceConfig.put`) while running.
        val off = Startup.mkTestBootCxt("uiHomeRepoOff", "uiHomeRepoOffTest")
        off.instanceConfig.put(HDOCENV.sourceRepoUrl.name, "")
        val offState = results(TestHttpClient(off.instanceConfig).sendJsonGetRequest(HEP.homeUiConfig)).obj(UIC.state)
        // Set empty: an empty value is read as set, not replaced by the default, and the field is absent -- how the
        // frontend draws a non-document link as its text.
        offState.containsKey(HFLD.sourceRepoBase) shouldBe false

        // Its own instance (issue #1075): it changes instance configuration (`instanceConfig.put`) while running.
        val cxt = Startup.mkTestBootCxt("uiHomeRepo", "uiHomeRepoTest")
        cxt.instanceConfig.put(HDOCENV.sourceRepoUrl.name, "https://github.com/o/r")
        cxt.instanceConfig.put(HDOCENV.sourceRepoBranch.name, "trunk")
        val state = results(TestHttpClient(cxt.instanceConfig).sendJsonGetRequest(HEP.homeUiConfig)).obj(UIC.state)
        // Assembled as the blob base the frontend prefixes a repo link with -- branch honored.
        state[HFLD.sourceRepoBase] shouldBe "https://github.com/o/r/blob/trunk"
    }

    "layout flags come from the deployment's instance config" {
        // Its own instance (issue #1075): it changes instance configuration (`instanceConfig.put`) while running.
        val cxt = Startup.mkTestBootCxt("uiHomeCfg", "uiHomeCfgTest")
        // A deployment that wants a top menu bar and inline links instead of the default left bar.
        cxt.instanceConfig.put(HCFG.homeTopBar, true)
        cxt.instanceConfig.put(HCFG.homeLeftBar, false)
        cxt.instanceConfig.put(HCFG.homeInlineLinks, true)
        val client = TestHttpClient(cxt.instanceConfig)

        val features = results(client.sendJsonGetRequest(HEP.homeUiConfig)).obj(UIC.features)
        features[HFEAT.topBar] shouldBe true
        features[HFEAT.leftBar] shouldBe false
        features[HFEAT.inlineLinks] shouldBe true
    }

    "the readme document is served whole and renders as Markdown" {
        val cxt = TestInstances.default("uiHomeDoc")
        val client = TestHttpClient(cxt.instanceConfig)

        val buildId = MarkdownDocService.docBuildId(HDOC.readme)
        buildId.shouldNotBeNull()
        // The document server lives under the *static* root (not the API root), and takes the cache-busting
        // suffix, so the request goes out unrouted.
        val resp = client.sendGetRequestRaw("/st/testapp/doc/${HDOC.readme}:$buildId")
        resp.rptStatusCode shouldBe 200
        resp.rptResponseHeaders["cache-control"]?.first() shouldContain "immutable"

        // It is the raw README (headings intact -- the fragment format could not carry it), and the kernel
        // renderer turns it into HTML the frontend can show.
        val markdown = resp.rptResponseData ?: ""
        markdown shouldContain "# KotlinDynamicRuntime"
        val html = markdown.renderMarkdown()
        html shouldContain "<h1 id=\"kotlindynamicruntime\">KotlinDynamicRuntime</h1>"
        html shouldContain "<pre><code"
    }

    "docBuildId is stable for a present document and null for an absent one" {
        val first = MarkdownDocService.docBuildId(HDOC.readme)
        first.shouldNotBeNull()
        MarkdownDocService.docBuildId(HDOC.readme) shouldBe first // memoized, same value
        MarkdownDocService.docBuildId("no-such-document") shouldBe null
    }
})
