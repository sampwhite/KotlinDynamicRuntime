package com.dynamicruntime.common.cfact

import com.dynamicruntime.common.context.BOOT
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.filekind.DataFileFields
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.gedra.ClientSelfServeCreate
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.CustomerAccess
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.isSelfServeClient
import com.dynamicruntime.common.gedra.isSandboxClient
import com.dynamicruntime.common.gedra.sandboxParentOf
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.gedra.workflow.addCoreDetailsCFacts
import com.dynamicruntime.common.gedra.workflow.addWorkflowCFacts
import com.dynamicruntime.common.gedra.workflow.addWorkflowSingletonCFacts
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.http.request.RequestService
import com.dynamicruntime.common.http.request.RoleLadder
import com.dynamicruntime.common.http.request.SECT
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.user.AdminRules
import com.dynamicruntime.common.user.GuestAccounts
import com.dynamicruntime.common.user.GuestRules
import com.dynamicruntime.common.user.PublicTestDeployment
import com.dynamicruntime.common.user.SandboxAccess

/** The friendly labels the built-in cfacts group under. Metadata: they affect nothing but presentation. */
@Suppress("ConstPropertyName")
object CFGRP {
    /** Facts about the node serving the request. */
    const val node = "Node"

    /** Facts about who is calling. */
    const val caller = "Caller"
}

/**
 * The built-in cfacts' names (issue #455), each under core's root, `kdr` (issue #952): a global name is rooted, so
 * a client's own cfacts -- always bare -- can never take one. The boot-role ones are the role's name under that
 * root, **built from** [BOOT.app] and [BOOT.edge] rather than spelled again, so the role and its cfact cannot come
 * to disagree.
 */
@Suppress("ConstPropertyName")
object CFACTS {
    /** The node is an ordinary application node: the [BOOT.app] role. */
    const val app = "kdr:${BOOT.app}"

    /** The node is an edge: the [BOOT.edge] role. */
    const val edge = "kdr:${BOOT.edge}"

    /** The node is a test instance, carrying the test-only fixtures (issue #997). A fact about the node alone. */
    const val isTestInstance = "kdr:isTestInstance"

    /**
     * The caller has **test access** (issue #1149): a test instance, with env auth effective -- the caller for whom
     * the test-only fixtures exist. What the Simulations menu item is offered on.
     */
    const val hasTestAccess = "kdr:hasTestAccess"

    const val loggedIn = "kdr:loggedIn"
    const val anonymous = "kdr:anonymous"

    /**
     * The caller may sign in or register whatever their address (issue #1652): anywhere but a public test deployment
     * that refuses the public. What the home page's Register card is offered on.
     */
    const val signInOpenToEveryone = "kdr:signInOpenToEveryone"

    /**
     * The caller may sign in or register with some address (issue #1652): [signInOpenToEveryone], or an administrator
     * on the admin domain where their login carries env auth. What the menu's Register and Log in are offered on.
     */
    const val signInOpenToSome = "kdr:signInOpenToSome"

    /**
     * Guest sign-in is offered here (issue #1993): a visitor may sign in with a guest ID and no email. What the
     * home page's guest card and the sign-in page's guest choice are offered on, beside [anonymous].
     *
     * Theme: #GUEST.
     */
    const val guestSignInOffered = "kdr:guestSignInOffered"

    /**
     * The caller acts as a guest's user (issue #1993), refused what a guest is -- mail to others, API keys, form files --
     * so a menu or a card leaves out what would be refused.
     *
     * Theme: #GUEST.
     */
    const val guest = "kdr:guest"
    /** The caller ranks at `operator` or above on the ladder. **Level only** -- see the naming note. */
    const val hasOperatorLevel = "kdr:hasOperatorLevel"

    /** The caller ranks at `admin`. **Level only**: it is not "may reach `/admin`", which also takes scope. */
    const val hasAdminLevel = "kdr:hasAdminLevel"

    /** The caller may reach the `operator` section -- level **and** deployment-wide scope. */
    const val isDeploymentOperator = "kdr:isDeploymentOperator"

    /**
     * The caller may reach the `admin` section -- the admin level **and** the `allClients` capability (issue #1000).
     * Delivered to the frontend, so a field only such a caller may use -- naming another client -- is hidden from the
     * rest.
     */
    const val isDeploymentAdmin = "kdr:isDeploymentAdmin"

    /** The caller may reach the `clientOperator` section -- operator level, confined to their own scope (#488). */
    const val isClientOperator = "kdr:isClientOperator"

    /**
     * The caller administers a **client** -- their own, or every one (issue #1091): an administrator anywhere but the
     * `public` placeholder, where an administrator reaches only their own users. A statement about **scope**, which
     * neither the level ([hasAdminLevel], true in `public` too) nor a section says -- and deliberately not named
     * after the `clientAdmin` section, which admits that `public` administrator for their own users' pages.
     */
    const val administersClient = "kdr:administersClient"

    /**
     * The caller administers a **customer** (issue #1114): client-wide, in the customer's root client, whose
     * administrators act for the customer as a whole (#1107). What offers "My customer".
     */
    const val administersCustomer = "kdr:administersCustomer"

    /**
     * The caller is an **editor** of its client (issue #1432): holds the `editor` role and is no administrator. It sees
     * every user and form of its client and edits forms, administering nothing -- what offers the read-only Users page.
     */
    const val isEditor = "kdr:isEditor"

    /**
     * The caller's reads reach **every form of a client** (issue #1432): an administrator of one ([administersClient])
     * or an editor ([isEditor]). What names the forms list "Forms" rather than "My forms", so the name agrees with
     * what it lists.
     */
    const val seesClientForms = "kdr:seesClientForms"

    /**
     * The caller's client's forms can hold **uploaded files** (issue #1863): some trait of its forms has a file field.
     * What offers the Files page, which for any other client could only ever say there are none.
     */
    const val clientHoldsFiles = "kdr:clientHoldsFiles"

    /**
     * The caller is **signed in to `public`** (issue #1636): a visitor who registered, acting in the placeholder client,
     * where they may create a client of their own. Not a visitor who has not signed in, though they act in `public` too.
     */
    const val publicMember = "kdr:publicMember"

    /**
     * The caller is [publicMember] and **has made their own client** (issue #1743), the one a person may: so the home
     * page offers to open it rather than to create one. Read off their identity, and only in `public`, where it is asked.
     */
    const val madeOwnClient = "kdr:madeOwnClient"

    /**
     * The caller's client is a **self-serve** one (issue #1636): created by a person from the public home page, its id
     * under the self-serve prefix -- or that client's sandbox. A statement about the client, read off its id.
     */
    const val selfServeClient = "kdr:selfServeClient"

    /**
     * The caller's client **has a sandbox** (issue #1636), or the caller is in it: a client whose configuration changes
     * are drafts until published. A statement about the client, not about whether the caller may open it.
     */
    const val clientHasSandbox = "kdr:clientHasSandbox"

    /**
     * The caller **is in a sandbox** (issue #1639): their client is some client's sandbox, which runs that client's
     * latest configuration over users and data of its own. What a card about the client itself is kept from, since
     * the client is set up from the client, not from its sandbox.
     */
    const val inSandbox = "kdr:inSandbox"

    /**
     * The caller's client **has a workflow whose step can wait on somebody** (issue #1637): a normal or a core details
     * workflow. What "Waiting on you" is offered by, so a client with none never asks a listing the question.
     */
    const val clientHasWaitingWorkflows = "kdr:clientHasWaitingWorkflows"

    /** The session is in ENV DEBUG (issue #517): env auth effective, and debug behaviors on. */
    const val hasEnvAuth = "kdr:hasEnvAuth"

    const val isEnvDebug = "kdr:isEnvDebug"

    /** The session may **turn debug on**: env auth is effective and debug is not already on (issue #517). */
    const val canEnableDebug = "kdr:canEnableDebug"
}

/**
 * Declares every cfact `base:common` declares, in one list (issue #1561): the core ones here, then the workflow task
 * facts, the core details form facts, and the workflow singletons. `CommonComponent` declares them through this, and the
 * facts reference ([factsMarkdown]) lists them from it, so a fact declared beside the others cannot be left off the page.
 */
fun addCommonCFacts(collector: SchemaCollector) {
    addCoreCFacts(collector)
    // The workflow target facts (issue #533), declared everywhere for the reason the core ones are.
    addWorkflowCFacts(collector)
    // The core details workflow's two form facts (issue #657); the deriver that fills them is registered by the component.
    addCoreDetailsCFacts(collector)
    // The framework singleton cfacts a normal workflow may emit about a form (issue #784), declared globally so any
    // scope's expressions can name them.
    addWorkflowSingletonCFacts(collector)
}

/**
 * Declares the cfacts every deployment has: what this node is, and who is calling (issue #455).
 *
 * **Contributed by a component every node carries, and that is load-bearing.** A cfact declared by an
 * optional component is absent from the registry on a node without it -- so shared data naming it would parse
 * on some nodes and refuse the boot on others, which is the same shape of failure the additive-only rule
 * keeps clients from causing. Anything a *shared* expression may name has to be declared by something
 * universal; a cfact only one component's own data refers to may be declared by that component.
 *
 * ### Why the boot role is a cfact
 *
 * It is what lets **one set of data serve every node**. An edge does not remove the application's menu items;
 * it fails to match them. Without this, an edge's UI would have to be described by subtracting from the
 * application's, and every item added later would need somebody to remember to subtract it again.
 *
 * ### Naming
 *
 * A boot-role cfact is the role's own name under the root (`kdr:app`, `kdr:edge`), because there is exactly one
 * boot role and nothing else the word could mean.
 *
 * A caller cfact says which of the **two axes** it tests, because the bare word does not. Level and scope are
 * separate (see `AdminRules` and `ReadScopeRules`), and the sections are their four combinations:
 *
 * | | level only | deployment-wide |
 * | --- | --- | --- |
 * | admin | [CFACTS.hasAdminLevel] | [CFACTS.isDeploymentAdmin] |
 * | operator | [CFACTS.hasOperatorLevel] | [CFACTS.isDeploymentOperator] |
 *
 * `has*Level` is a statement about **rank on the ladder**, and rank alone: [CFACTS.hasOperatorLevel] is true
 * for an administrator who does not hold `operator` at all, and [CFACTS.hasAdminLevel] is *not* the same as
 * "may reach `/admin`", which takes the `allClients` capability as well. A bare `isOperator` said neither
 * clearly, and its description drifted into claiming section parity it did not have once #464 landed.
 *
 * [CFACTS.isDeploymentAdmin] was named here long before it was declared: a *core* cfact with neither a producer
 * nor a consumer is a row in every deployment's discovery listing that nothing uses. It arrived with the first thing
 * that needed it (issue #1000): hiding a `client` field from a caller who may not name another client.
 *
 * [CFACTS.administersClient] is the one statement about **scope alone** (issue #1091): whether the caller's
 * administration reaches a client's rows at all, as opposed to their own users'. It is `AdminRules`' own answer
 * (`isClientAdministrator`), which is also how far their reads reach (`ReadScopeRules.forCaller`) -- so a surface
 * named for whose rows it shows ("Forms" against "My forms") asks it, and agrees with what it then lists.
 *
 * `isDeployment*`, and [CFACTS.isClientOperator], are statements about **a section**, and carry a rule: **a
 * cfact named after a section must ask that section**, through `RequestService.sectionAdmits`. That is what
 * keeps the name's promise true by construction rather than by a description somebody has to remember to
 * update. [CFACTS.isClientOperator] could not exist until issue #488: `/clientOperator` was reserved but had no
 * rules registered, and an unregistered section is served permissively, so the cfact would quietly have been
 * true for everybody. Now that the section is built, the cfact asks it like the others.
 */
fun addCoreCFacts(collector: SchemaCollector) {
    // The profile the boot already computed, not a fresh `NodeProfile.of` off the config. Two reasons, and
    // the second is the one that bites: a node's role is fixed for its life, so each of these is a constant
    // per node rather than something to recompute per request -- and the config is read *again* between when
    // `InstanceRegistry` fixes the profile and when this runs, since every component's `applyInstanceConfig`
    // sits in between. A component defaulting the boot role there would leave the presence gates admitting an
    // application while this said `edge`, so the one cfact whose job is to report what the node is would
    // report the opposite of what it loaded.
    val role = collector.node.role
    collector.addCFact(
        CFactDef(
            CFACTS.app, CFGRP.node,
            "True on an ordinary application node -- the boot role a node has when it declares none. " +
                "Exactly one boot-role cfact is present on any node.",
            scope = CScope.caller,
        ),
    ) { role == BOOT.app }
    collector.addCFact(
        CFactDef(
            CFACTS.edge, CFGRP.node,
            "True on an edge node: the perimeter that fronts other servers.",
            scope = CScope.caller,
        ),
    ) { role == BOOT.edge }
    collector.addCFact(
        CFactDef(
            CFACTS.isTestInstance, CFGRP.node,
            "True on a test instance -- one carrying the test-only fixtures, whoever is asking. That a caller may " +
                "use them is `${CFACTS.hasTestAccess}`.",
            scope = CScope.caller,
        ),
    ) { it.instanceConfig.isTestInstance }

    collector.addCFact(
        CFactDef(
            CFACTS.loggedIn, CFGRP.caller,
            "True when the request carries an authenticated identity -- neither the anonymous profile nor " +
                "the unauthenticated system one.",
            // Delivered to the frontend (issue #1793): a page's widget fence tests it, judged in the browser.
            toFrontend = true,
            scope = CScope.caller,
        ),
    ) { it.userProfile.isLoggedIn }
    collector.addCFact(
        CFactDef(
            CFACTS.anonymous, CFGRP.caller,
            "True when the request carries no authenticated identity. The positive form of `~${CFACTS.loggedIn}`, and " +
                "preferred over it: a test written by exclusion admits every state invented later.",
            // Delivered with `loggedIn` (issue #1793), so a page's fence can say it the preferred way.
            toFrontend = true,
            scope = CScope.caller,
        ),
    ) { !it.userProfile.isLoggedIn }
    collector.addCFact(
        CFactDef(
            CFACTS.hasOperatorLevel, CFGRP.caller,
            "True when the caller ranks at `operator` or above on the privilege ladder -- so an administrator " +
                "satisfies it without holding `operator` at all. **Level only**: the `operator` section also " +
                "requires `allClients`, so this is not the test that section applies -- " +
                "`${CFACTS.isDeploymentOperator}` is.",
            scope = CScope.caller,
        ),
    ) { RoleLadder.satisfies(it.userProfile.roles, ROLE.operator) }
    collector.addCFact(
        CFactDef(
            CFACTS.isDeploymentOperator, CFGRP.caller,
            "True when the caller may reach the `operator` section -- the deployment-wide surface, which " +
                "takes the operator level **and** the `allClients` capability. A " +
                "client-scoped administrator is not one, despite the ladder ranking them above operator.",
            scope = CScope.caller,
        ),
        // Asked of the dispatcher rather than restated here, which is the whole point: the menu offering this
        // surface and the gate admitting a caller to it are then one answer, and cannot drift (the #211
        // invariant). Restating "operator and allClients" would be a second copy of a rule that has already
        // changed once.
    ) { RequestService.get(it).sectionAdmits(it.userProfile, SECT.operator) }
    collector.addCFact(
        CFactDef(
            CFACTS.isDeploymentAdmin, CFGRP.caller,
            "True when the caller may reach the `admin` section -- the deployment-wide administrative surface, which " +
                "takes the admin level **and** the `allClients` capability. A client-scoped administrator is not " +
                "one. It is what may name another client on a scoped surface.",
            // Delivered to the frontend (issue #1000): a `client` field only such a caller may use is gated on it.
            toFrontend = true,
            scope = CScope.caller,
        ),
        // Asked of the dispatcher, like `isDeploymentOperator`, so the field shown and the gate behind it agree.
    ) { RequestService.get(it).sectionAdmits(it.userProfile, SECT.admin) }
    collector.addCFact(
        CFactDef(
            CFACTS.isClientOperator, CFGRP.caller,
            "True when the caller may reach the `clientOperator` section -- the client-scoped operator surface " +
                "(its own client's pages), which takes the operator level but **not** `allClients`, so an operator or an " +
                "administrator confined to one client is one, unlike `${CFACTS.isDeploymentOperator}`.",
            scope = CScope.caller,
        ),
        // Asked of the dispatcher, like `isDeploymentOperator`: the menu item offering the cfacts page and the
        // gate admitting a caller to it are then one answer.
    ) { RequestService.get(it).sectionAdmits(it.userProfile, SECT.clientOperator) }
    collector.addCFact(
        CFactDef(
            CFACTS.administersClient, CFGRP.caller,
            "True when the caller administers a client -- their own, or every one with `allClients`. An " +
                "administrator in the `public` placeholder is not one: they reach their own users only, so " +
                "`${CFACTS.hasAdminLevel}` is true for them and this is not. It is what a caller's reads " +
                "reach beyond their own rows by, so a surface named for whose rows it shows asks it.",
            scope = CScope.caller,
        ),
        // `AdminRules`' own answer rather than a restatement of it: the rule has a carve-out (`public`) that a
        // second copy here would be the first place to forget.
    ) { AdminRules.isClientAdministrator(it) }
    collector.addCFact(
        CFactDef(
            CFACTS.administersCustomer, CFGRP.caller,
            "True when the caller administers a customer's root client, client-wide: the administrators " +
                "who act for the customer as a whole, and may see its page. An administrator confined to an " +
                "organization of the root is not one.",
            scope = CScope.caller,
        ),
        // The page's own rule, so the menu entry and the endpoint behind it are one answer.
    ) { CustomerAccess.administeredCustomer(it) != null }
    collector.addCFact(
        CFactDef(
            CFACTS.isEditor, CFGRP.caller,
            "True when the caller is an editor of its client: holds the `editor` role and is no " +
                "administrator. An editor sees every user and form of its client and edits forms, but administers " +
                "nothing -- no user edits, no user creation, no client configuration.",
            scope = CScope.caller,
        ),
        // `AdminRules`' own answer, as `administersClient` is: its `public` carve-out stays in one place.
    ) { AdminRules.editsClient(it) }
    collector.addCFact(
        CFactDef(
            CFACTS.seesClientForms, CFGRP.caller,
            "True when the caller's reads reach every form of a client: an administrator of one " +
                "(`${CFACTS.administersClient}`) or an editor (`${CFACTS.isEditor}`). So a surface named " +
                "for whose forms it shows -- \"Forms\" against \"My forms\" -- asks it.",
            scope = CScope.caller,
        ),
    ) { AdminRules.isClientAdministrator(it) || AdminRules.editsClient(it) }
    collector.addCFact(
        CFactDef(
            CFACTS.clientHoldsFiles, CFGRP.caller,
            "True when some trait of the caller's client's forms has a file field (format `gedra-file`), so its forms can " +
                "hold uploaded files. What offers the Files page.",
            scope = CScope.caller,
        ),
    ) { cxt ->
        // An edge runs no form data, and keeps no files: false there, as the boot role's own fact would answer.
        val data = cxt.instanceConfig.get(GedraDataService.serviceName) as? GedraDataService
        data != null && holdsFilesOf(data.entryUnion(cxt, cxt.client, GedraDataType.formDoc))
    }
    // Three cheap facts about where the caller is (issue #1636), read off the context and the loaded clients, so the
    // home cards can be offered by them: each is asked on every read of the shell config, which is polled.
    collector.addCFact(
        CFactDef(
            CFACTS.publicMember, CFGRP.caller,
            "True when the caller is signed in to the `public` placeholder client: a visitor who registered, who may " +
                "create a client of their own there. A visitor who has not signed in acts in `public` too, and is not one.",
            // Delivered to the frontend (issue #1794): Home's document shows the walk-through's note only to such a visitor.
            toFrontend = true,
            scope = CScope.caller,
        ),
    ) { it.userProfile.isLoggedIn && it.client == CL.public }
    // Not a cheap fact like its neighbors: it reads the identity, though from its cache, and only for a `public` member.
    collector.addCFact(
        CFactDef(
            CFACTS.madeOwnClient, CFGRP.caller,
            "True when the caller is signed in to `public` (`${CFACTS.publicMember}`) and has made their own client, the " +
                "one a person may make there -- whatever has become of it since.",
            scope = CScope.caller,
        ),
    ) { it.userProfile.isLoggedIn && it.client == CL.public && ClientSelfServeCreate.madeBy(it) != null }
    collector.addCFact(
        CFactDef(
            CFACTS.selfServeClient, CFGRP.caller,
            "True when the caller's client is a self-serve one -- created by a person from the public home page, its " +
                "id under the self-serve prefix -- or that client's sandbox.",
            scope = CScope.caller,
        ),
    ) { isSelfServeClient(sandboxParentOf(it.client) ?: it.client) }
    collector.addCFact(
        CFactDef(
            CFACTS.clientHasSandbox, CFGRP.caller,
            "True when the caller's client has a sandbox, so its configuration changes are drafts until published -- " +
                "or the caller is in that sandbox. Whether the caller may open it is a separate question.",
            scope = CScope.caller,
        ),
        // An edge carries no clients, and so no sandboxes.
    ) { ClientService.getOrNull(it) != null && SandboxAccess.hasSandbox(it, sandboxParentOf(it.client) ?: it.client) }
    collector.addCFact(
        CFactDef(
            CFACTS.inSandbox, CFGRP.caller,
            "True when the caller's client is a sandbox: another client's, running its latest configuration over users " +
                "and data of its own.",
            scope = CScope.caller,
        ),
    ) { isSandboxClient(it.client) }
    collector.addCFact(
        CFactDef(
            CFACTS.clientHasWaitingWorkflows, CFGRP.caller,
            "True when the caller's client has a workflow whose step can wait on somebody: a normal or a core details " +
                "workflow, whose current task stays to be taken after a form is made.",
            scope = CScope.caller,
        ),
    ) { WorkflowService.getOrNull(it)?.forClient(it.client)?.hasWaitingWorkflows == true }
    collector.addCFact(
        CFactDef(
            CFACTS.hasAdminLevel, CFGRP.caller,
            "True when the caller ranks at `admin` on the privilege ladder. **Level only**: it says what the " +
                "caller may do, not over whose rows, so it is not the same as reaching the deployment-wide " +
                "`/admin` section, which takes the `allClients` capability too.",
            // Delivered to the frontend (issue #564): an admin-only field gated `hasAdminLevel` is hidden
            // client-side, so the client must be told whether the caller has the level.
            toFrontend = true,
            scope = CScope.caller,
        ),
    ) { RoleLadder.satisfies(it.userProfile.roles, ROLE.admin) }

    collector.addCFact(
        CFactDef(
            CFACTS.hasEnvAuth, CFGRP.caller,
            "True when the session's env auth is effective: the request came through an authenti" +
                "cated edge, or a direct local start assumed it, and it is not suppressed. Gates a field a " +
                "caller may set only from such a channel -- e.g. importing with entry ids preserved.",
            // Delivered to the frontend (issue #564): `preserveEntryIds` is gated `hasEnvAuth`, so the client
            // needs the fact to decide whether to show it.
            toFrontend = true,
            scope = CScope.caller,
        ),
    ) { it.isEnvAuthEffective }

    // The sign-in pair (issue #1652), asked of the rule the sign-in flows refuse by, so an offer to sign in or register
    // is made exactly where the flow would take the caller. Two facts, since that rule turns on the address typed.
    collector.addCFact(
        CFactDef(
            CFACTS.signInOpenToEveryone, CFGRP.caller,
            "True when the caller may sign in or register whatever their address: anywhere but a public test " +
                "deployment that refuses the public a sign-in. The home page's Register card is offered on it.",
            scope = CScope.caller,
        ),
    ) { PublicTestDeployment.signInOpenToEveryone(it) }
    collector.addCFact(
        CFactDef(
            CFACTS.signInOpenToSome, CFGRP.caller,
            "True when the caller may sign in or register with some address: `${CFACTS.signInOpenToEveryone}`, or " +
                "a public test deployment where an administrator on the admin domain still may. The menu's Register " +
                "and Log in are offered on it.",
            scope = CScope.caller,
        ),
    ) { PublicTestDeployment.signInOpenToSome(it) }

    // Guest accounts (issue #1993): whether they are offered, and whether the caller is one, which is what is refused.
    collector.addCFact(
        CFactDef(
            CFACTS.guestSignInOffered, CFGRP.caller,
            "True when a visitor may sign in as a guest, with a guest ID and no email (KDR_GUEST_SIGN_IN). The home " +
                "page's guest card and the Account menu's Continue as a guest are offered on it.",
            scope = CScope.caller,
        ),
    ) { GuestAccounts.isOn(it.instanceConfig) }
    collector.addCFact(
        CFactDef(
            CFACTS.guest, CFGRP.caller,
            "True when the caller acts as a guest's user: one signed in with a guest ID, or a further user the guest " +
                "made. A guest may not invite or remind people, create users at other addresses, have API keys, or " +
                "attach files to forms, so what offers those is left out.",
            // Delivered to the frontend, so a page hides a control a guest would be refused.
            toFrontend = true,
            scope = CScope.caller,
        ),
    ) { GuestRules.isGuest(it) }

    // Read off the context, so the menu offer and the dispatcher's fence are one answer (issue #1149).
    collector.addCFact(
        CFactDef(
            CFACTS.hasTestAccess, CFGRP.caller,
            "True when the caller may use the test-only fixtures: a test instance, with env auth " +
                "effective. The Simulations menu item is offered on it, since the simulations exist for nobody else.",
            scope = CScope.caller,
        ),
    ) { it.hasTestAccess }

    // The env-debug pair (issue #517), read off the context so the menu offer and the fence cannot drift: the
    // debug items appear exactly where `KdrCxt.isEnvDebug` is true, and the "Enable debug" item exactly where a
    // session could turn it on. Two positive facts rather than one plus a `~`, the convention `anonymous`
    // follows -- an expression by exclusion admits every state invented later.
    collector.addCFact(
        CFactDef(
            CFACTS.isEnvDebug, CFGRP.caller,
            "True when the session is in ENV DEBUG: env auth is effective and it turned debug on. " +
                "The debug menu items are offered on it.",
            scope = CScope.caller,
        ),
    ) { it.isEnvDebug }
    collector.addCFact(
        CFactDef(
            CFACTS.canEnableDebug, CFGRP.caller,
            "True when the session may **turn debug on**: env auth is effective and debug is not " +
                "already on -- so the 'Enable debug' item is offered exactly to a session that could act on it.",
            scope = CScope.caller,
        ),
    ) { it.isEnvAuthEffective && !it.isEnvDebug }
}

/**
 * Whether [union], a client's entry union, has a file field anywhere (`DataFileFields.holdsFiles`), remembered for each
 * union: a fact asked on every read of the shell config, which is polled, and a union only changes as a whole, when the
 * client's configuration is reloaded -- so a new union is a new key, and an old one goes with its last reference.
 */
private val holdsFilesByUnion: MutableMap<SchType, Boolean> = java.util.Collections.synchronizedMap(java.util.WeakHashMap())

private fun holdsFilesOf(union: SchType?): Boolean =
    union != null && holdsFilesByUnion.getOrPut(union) { DataFileFields.holdsFiles(union) }
