package com.dynamicruntime.kdn

import com.dynamicruntime.common.app.APP
import com.dynamicruntime.common.app.EnvAuthOp
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.home.HFEAT
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.home.HEP
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HACT
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.uiblock.UIB
import com.dynamicruntime.common.content.UIC
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.user.ENVA
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMap
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe

/**
 * The app-bar menu, exactly, for each kind of caller (issue #458).
 *
 * **This is the oracle for turning the menu into data.** The slice changes how the menu is produced, not what
 * it produces, so the whole of "did the refactor preserve behavior?" is whether these lists still match. Every
 * item is asserted whole -- keys and all -- rather than by id, because an extra key (a `displayOrder` that
 * leaked out of the merge, say) is exactly the kind of change that a by-id assertion would not see and that a
 * frontend would.
 *
 * Written against the hardcoded `menuItems()` before it moved, so passing it after the move means the move was
 * faithful rather than merely plausible. It has since changed exactly once, in #483, and in one enumerable
 * way: `page: "x"` became `action: "x"` and `action: "logout"` became `action: ["logout"]`. Nothing else about
 * the response has moved across five rounds of refactoring, which is the property this test exists to have.
 */
class HomeMenuTest : StringSpec({

    val cxt = TestInstances.default("homeMenu")

    /** A group header (a parent, issue #517/#540): id and label only -- no action, and the cfact is stripped
     *  by resolution. Drawn as the header its children drill down under. */
    fun header(id: String, label: String) = mapOf(HFLD.id to id, HFLD.label to label)

    /** A route item. Since #483 the field is `action` and a **string** is what makes it a navigation. A
     *  [parentId] is present only for a child that drills down under a group header. */
    fun page(id: String, label: String, page: String, parentId: String? = null) =
        if (parentId == null) mapOf(HFLD.id to id, HFLD.label to label, UIB.action to page)
        else mapOf(HFLD.id to id, HFLD.label to label, UIB.action to page, UIB.parentId to parentId)

    /** [item] as one the app bar shows too (issue #2117). */
    fun inBar(item: Map<String, Any?>) = item + (HFLD.inBar to true)

    /** A call item: an **array**, whose head names a registered frontend function. */
    fun call(id: String, label: String, function: String, parentId: String? = null, vararg args: String) =
        (mapOf(HFLD.id to id, HFLD.label to label, UIB.action to listOf(function) + args.toList()) +
            (if (parentId != null) mapOf(UIB.parentId to parentId) else emptyMap()))

    /** The menu out of a `results` map. */
    fun menuIn(results: Map<String, Any?>): List<Map<String, Any?>> =
        results.getValue(UIC.state)!!.toJsonMap()[HFLD.menu].toJsonListOfMaps()

    /** The same, for the anonymous call, which goes through the raw client rather than a TestUser. */
    fun anonymousMenu(): List<Map<String, Any?>> =
        menuIn(TestHttpClient(cxt.instanceConfig).sendJsonGetRequest(HEP.homeUiConfig)[EP.results].toJsonMapOrEmpty())

    "a signed-out visitor is offered only what they can open" {
        anonymousMenu() shouldBe listOf(
            page(HMENU.home, "Home", HMENU.pageHome),
            header(HMENU.account, "Account"),
            page(HMENU.login, "Log in", HMENU.pageLogin, HMENU.account),
            page(HMENU.register, "Register", HMENU.pageRegister, HMENU.account),
            header(HMENU.reference, "Reference"),
            page(HMENU.docs, "Documents", HMENU.pageDocs, HMENU.reference),
            page(HMENU.catalog, "Endpoint catalog", HMENU.pageCatalog, HMENU.reference),
        )
    }

    "an ordinary signed-in user gets the forms and profile entries, and logout as an action" {
        val user = TestUser.create(cxt, "menu-user@example.com")
        menuIn(user.getData(HEP.homeUiConfig)) shouldBe listOf(
            page(HMENU.home, "Home", HMENU.pageHome),
            header(HMENU.account, "Account"),
            page(HMENU.profile, "Profile", HMENU.pageProfile, HMENU.account),
            call(HMENU.logout, "Log out", HACT.logout.name, HMENU.account),
            inBar(page(HMENU.forms, "My forms", HMENU.pageForms)),
            header(HMENU.reference, "Reference"),
            page(HMENU.docs, "Documents", HMENU.pageDocs, HMENU.reference),
            page(HMENU.catalog, "Endpoint catalog", HMENU.pageCatalog, HMENU.reference),
        )
    }

    "a client-scoped administrator gets Users and Client facts, and not the deployment's Environment" {
        // The pair that makes the conditions distinguishable: `users` follows the admin level, `cfactReference`
        // the `clientOperator` section (which an admin satisfies without `allClients`), while `envReference`
        // follows the deployment `operator` section, which has required `allClients` since #464 (issue #488).
        val admin = TestUser.create(cxt, "menu-admin@example.com", level = ROLE.admin)
        menuIn(admin.getData(HEP.homeUiConfig)) shouldBe listOf(
            page(HMENU.home, "Home", HMENU.pageHome),
            header(HMENU.account, "Account"),
            page(HMENU.profile, "Profile", HMENU.pageProfile, HMENU.account),
            call(HMENU.logout, "Log out", HACT.logout.name, HMENU.account),
            // What they come to do, ahead of what they administer (issue #2117). Their listing is every form in their client,
            // not only their own (issue #1091). No Files (issue #1863): this client's forms hold no files.
            inBar(page(HMENU.clientForms, "Forms", HMENU.pageForms)),
            page(HMENU.users, "Users", HMENU.pageUsers),
            // One client to oversee, which the page opens directly (issue #1082): the entry says so.
            page(HMENU.myClient, "My client", HMENU.pageClients),
            // Their client is `hub`, the root of the platform's own customer, which they act for (issue #1114).
            page(HMENU.myCustomer, "My customer", HMENU.pageCustomers),
            page(HMENU.reports, "Reports", HMENU.pageReports),
            // The keys of the users they administer (issue #1402), offered as Reports is.
            page(HMENU.apiKeys, "API keys", HMENU.pageApiKeys),
            header(HMENU.reference, "Reference"),
            page(HMENU.docs, "Documents", HMENU.pageDocs, HMENU.reference),
            page(HMENU.catalog, "Endpoint catalog", HMENU.pageCatalog, HMENU.reference),
            page(HMENU.cfactReference, "Client facts", HMENU.pageCfacts, HMENU.reference),
        )
    }

    "the forms listing has one menu entry, named for whose forms it shows" {
        fun entries(user: TestUser) =
            menuIn(user.getData(HEP.homeUiConfig)).filter { it[UIB.action] == HMENU.pageForms }.map { it[HFLD.id] to it[HFLD.label] }
        fun administers(user: TestUser) = user.getData(HEP.homeUiConfig)[UIC.features].toJsonMapOrEmpty()[HFEAT.administersClient]
        // A client's administrator, of one client or of all, lists more than their own forms.
        val scoped = TestUser.create(cxt, "forms-one@example.com", level = ROLE.admin)
        entries(scoped) shouldBe listOf(HMENU.clientForms to "Forms")
        entries(TestUser.createFullAdmin(cxt, "forms-root@example.com")) shouldBe listOf(HMENU.clientForms to "Forms")
        // Everyone else lists their own -- an administrator in `public` among them, who reaches only their own users
        // however the admin level reads.
        val member = TestUser.create(cxt, "forms-member@example.com", level = ROLE.user)
        entries(member) shouldBe listOf(HMENU.forms to "My forms")
        val publicAdmin = TestUser.create(cxt, "forms-public@example.com", level = ROLE.admin, userClient = CL.public)
        entries(publicAdmin) shouldBe listOf(HMENU.forms to "My forms")
        // The page is told the same thing the menu was, so its heading agrees with the entry that led to it.
        administers(scoped) shouldBe true
        administers(member) shouldBe false
        administers(publicAdmin) shouldBe false
        // And that administrator is offered neither entry for the Clients page, nor Reports, each of which would
        // only refuse them -- while Users, where they administer their own users, is still theirs.
        val offered = menuIn(publicAdmin.getData(HEP.homeUiConfig)).map { it[UIB.action] }
        offered shouldNotContain HMENU.pageClients
        offered shouldNotContain HMENU.pageReports
        offered shouldContain HMENU.pageUsers
        menuIn(scoped.getData(HEP.homeUiConfig)).map { it[UIB.action] } shouldContain HMENU.pageReports
    }

    "the Clients page has one menu entry, named for what it opens: a listing, or the caller's one client" {
        fun entries(user: TestUser) =
            menuIn(user.getData(HEP.homeUiConfig)).filter { it[UIB.action] == HMENU.pageClients }.map { it[HFLD.id] to it[HFLD.label] }
        // Across clients there is a listing.
        entries(TestUser.createFullAdmin(cxt, "menu-root@example.com")) shouldBe listOf(HMENU.clients to "Clients")
        // One client: the page opens it, and a "Clients" entry would promise a list that is not there.
        entries(TestUser.create(cxt, "menu-one@example.com", level = ROLE.admin)) shouldBe listOf(HMENU.myClient to "My client")
        // Nobody who does not administer is offered either.
        entries(TestUser.create(cxt, "menu-member@example.com", level = ROLE.user)) shouldBe emptyList()
    }

    "a deployment operator gets Environment and Client facts, and not Users" {
        val operator = TestUser.createOperator(cxt, "menu-ops@example.com")
        menuIn(operator.getData(HEP.homeUiConfig)) shouldBe listOf(
            page(HMENU.home, "Home", HMENU.pageHome),
            header(HMENU.account, "Account"),
            page(HMENU.profile, "Profile", HMENU.pageProfile, HMENU.account),
            call(HMENU.logout, "Log out", HACT.logout.name, HMENU.account),
            inBar(page(HMENU.forms, "My forms", HMENU.pageForms)),
            header(HMENU.operator, "Operator"),
            page(HMENU.operatorOverview, "Overview", HMENU.pageOperator, HMENU.operator),
            page(HMENU.envReference, "Environment", HMENU.pageEnv, HMENU.operator),
            page(HMENU.systemInfo, "System info", HMENU.pageSystemInfo, HMENU.operator),
            page(HMENU.bootChecks, "Boot checks", HMENU.pageBootChecks, HMENU.operator),
            page(HMENU.dbTables, "Database tables", HMENU.pageDbTables, HMENU.operator),
            page(HMENU.fragmentsCheck, "Fragments check", HMENU.pageFragmentsCheck, HMENU.operator),
            page(HMENU.cacheState, "Cache state", HMENU.pageCacheState, HMENU.operator),
            page(HMENU.fileStore, "File store", HMENU.pageFileStore, HMENU.operator),
            header(HMENU.reference, "Reference"),
            page(HMENU.docs, "Documents", HMENU.pageDocs, HMENU.reference),
            page(HMENU.catalog, "Endpoint catalog", HMENU.pageCatalog, HMENU.reference),
            page(HMENU.cfactReference, "Client facts", HMENU.pageCfacts, HMENU.reference),
        )
    }

    // Simulations (issue #997) for a caller with test access only (issue #1149): every test runs on a test instance,
    // and the menus above, which go without env auth, leave it out -- the simulations do not exist for them.
    "Simulations is offered to an env-authed session on a test instance, signed in or not" {
        val anon = TestHttpClient(cxt.instanceConfig).alwaysWithTestAccess()
        val ids = menuIn(anon.sendJsonGetRequest(HEP.homeUiConfig)[EP.results].toJsonMapOrEmpty()).map { it[HFLD.id] }
        ids shouldContain HMENU.simulations
        // And becoming someone, under Account (issue #1183), by the same rule.
        ids shouldContain HMENU.becomeDeploymentAdmin
        ids shouldContain HMENU.becomeUser
        val plain = anonymousMenu().map { it[HFLD.id] }
        plain shouldNotContain HMENU.simulations
        plain shouldNotContain HMENU.becomeDeploymentAdmin
    }

    // ---- the Debug menu, driven by env auth (issue #517) ----------------------------------------------

    /** The menu the anonymous client sees with whatever env-auth state the client currently carries. */
    fun rawMenu(client: TestHttpClient): List<Map<String, Any?>> =
        menuIn(client.sendJsonGetRequest(HEP.homeUiConfig)[EP.results].toJsonMapOrEmpty())

    fun ids(menu: List<Map<String, Any?>>) = menu.map { it[HFLD.id] }

    "the Debug affordance is absent without env auth, a flat call when env-authed, a drill-down in debug" {
        // A fresh env-auth context so the header/cookie transitions here do not touch the shared `cxt`.
        val ecxt = TestInstances.default("homeMenuDebug")
        val client = TestHttpClient(ecxt.instanceConfig)

        // No env auth: neither the enable call nor the drill-down parent exists (both new cfacts are false).
        ids(rawMenu(client)).let { bare ->
            bare shouldNotContain HMENU.debugEnable
            bare shouldNotContain HMENU.debug
        }

        // Env-authed, not yet in debug (`canEnableDebug`): a single flat "Debug" call that turns debug on.
        client.setHeader(ENVA.header, "envauth.dev@gyassa.com")
        val enable = rawMenu(client)
        ids(enable).let { withAuth ->
            withAuth shouldContain HMENU.debugEnable
            withAuth shouldNotContain HMENU.debug // mutually exclusive: enable XOR the drill-down
            withAuth shouldNotContain HMENU.debugPages
        }
        enable.single { it[HFLD.id] == HMENU.debugEnable }[UIB.action] shouldBe
            listOf(HACT.setEnvDebug.name, "true")

        // In debug (`isEnvDebug`): the enable call is gone, replaced by a parent and its children.
        client.sendJsonPostRequest(APP.envAuthPath, mapOf(APP.envAuthOp to EnvAuthOp.debug.name))
        val debug = rawMenu(client)
        ids(debug).let { inDebug ->
            inDebug shouldNotContain HMENU.debugEnable
            inDebug shouldContain HMENU.debug
            inDebug shouldContain HMENU.debugPages
            inDebug shouldContain HMENU.debugOff
        }
        // The parent is a pure header -- no action of its own (the boot check refuses one).
        debug.single { it[HFLD.id] == HMENU.debug }.containsKey(UIB.action) shouldBe false
        // The children name the parent on the wire and carry their own actions.
        val pages = debug.single { it[HFLD.id] == HMENU.debugPages }
        pages[UIB.parentId] shouldBe HMENU.debug
        pages[UIB.action] shouldBe HMENU.pageDebug
        val off = debug.single { it[HFLD.id] == HMENU.debugOff }
        off[UIB.parentId] shouldBe HMENU.debug
        off[UIB.action] shouldBe listOf(HACT.setEnvDebug.name, "false")
    }
})
