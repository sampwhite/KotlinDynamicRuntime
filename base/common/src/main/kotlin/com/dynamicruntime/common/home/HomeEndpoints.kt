package com.dynamicruntime.common.home

import com.dynamicruntime.common.user.SandboxAccess
import com.dynamicruntime.common.content.ComponentImageService
import com.dynamicruntime.common.content.ContentResources
import com.dynamicruntime.common.fileref.FileRefService
import com.dynamicruntime.common.gedra.clientConfigurationMarkdown
import com.dynamicruntime.common.gedra.sandboxParentOf
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.SelfServeMail
import com.dynamicruntime.common.gedra.VisitorPrivacy
import com.dynamicruntime.common.gedra.ClientJoin
import com.dynamicruntime.common.gedra.ClientSelfServeCreate
import com.dynamicruntime.common.content.DOCORDER
import com.dynamicruntime.common.content.MDOC
import com.dynamicruntime.common.content.MarkdownDocDef
import com.dynamicruntime.common.content.MarkdownDocService
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.content.UIC
import com.dynamicruntime.common.content.fragmentRefs
import com.dynamicruntime.common.content.uiFragmentsProperty
import com.dynamicruntime.common.cfact.CFACT
import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CallerCfacts
import com.dynamicruntime.common.cfact.factsMarkdown
import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.uiblock.UIB
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.uiblock.UiBlockService
import com.dynamicruntime.common.uiblock.UiCall
import com.dynamicruntime.common.uiblock.UiRoute
import com.dynamicruntime.common.uiblock.UiBlockSource
import com.dynamicruntime.common.uiblock.uiBlock
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.UserProfile
import com.dynamicruntime.common.context.timed
import com.dynamicruntime.common.endpoint.ETAG
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.formLayoutsMarkdown
import com.dynamicruntime.common.user.rolesAndAccessMarkdown
import com.dynamicruntime.common.schema.schemaDialectMarkdown
import com.dynamicruntime.common.schema.validationMessagesMarkdown
import com.dynamicruntime.common.gedra.report.reportPathsMarkdown
import com.dynamicruntime.common.util.copyMarkdown
import com.dynamicruntime.common.page.pageWidgetsMarkdown
import com.dynamicruntime.common.util.expressionsMarkdown
import com.dynamicruntime.common.user.AdminRules
import com.dynamicruntime.common.user.UserChoice
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.GuestAccounts
import com.dynamicruntime.common.user.guestIdOfAddress
import com.dynamicruntime.common.user.refreshActingRoles
import com.dynamicruntime.common.webasset.ClientWebAssetService
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.util.genericZoneLabel
import com.dynamicruntime.common.util.parseMarkdownFragments
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr

/**
 * The home/shell widget-group's endpoints (issue #70's `nav`/`shell` hub). Follows the per-group UI-config
 * model: one cheap "construction manifest" endpoint returning the shared `{ fragments, features, state }`
 * envelope, so the frontend learns how to build the home page rather than hardcoding it.
 *
 * What makes the home page *flexible* is that both halves are data:
 *  - `features` -- the layout affordances ([HFEAT]), read from the deployment's instance config ([HCFG]), so a
 *    deployment chooses a top bar, a left bar, inline links, any combination, or none. They are independent
 *    toggles, not one mode.
 *  - `state.links` -- the navigable Markdown documents, each already carrying its `docId:buildId` so the
 *    frontend can fetch it from the cache-immutable document server ([MarkdownDocService]). The home page's own
 *    copy comes from the `home` fragment file.
 *
 * Anonymous (no `userSections` gate): the home page is the shell a logged-out visitor lands on.
 * Registered by the `common` component.
 */
fun homeSchema(cxt: KdrCxt): SchModule = schemaModule(cxt, "kdr.home") {
    // A template a self-serve client may start from: its name alone, since a definition's description is an internal
    // note, not for the public.
    type(HTYPE.selfServeTemplate) {
        type = SCT.kObject
        property(HFLD.id, "The template client's id, which the create names as the client to extend.", required = true)
        property(HFLD.label, "The template's display name.", required = true)
    }

    // One navigable document: a display label plus the versioned id the frontend fetches it by.
    type(HTYPE.homeLink) {
        type = SCT.kObject
        property(HFLD.id, "Stable id for this link (the frontend addresses it in its own URL).", required = true)
        property(HFLD.label, "Display label for the link.", required = true)
        property(HFLD.docId, "Markdown document id, fetched at /<staticRoot>/<appId>/doc/<docId:buildId>.", required = true)
        property(HFLD.buildId, "Cache-busting content hash for the document.", required = true)
        property(HFLD.sourcePath, "The document's repo-relative source path, used to resolve its interior links.", required = true)
        property(HFLD.description, "One line on what the document covers, shown beside its link (issue #554).", required = true)
        property(
            HFLD.listed,
            "Whether the Documents list offers it (issue #1136); an unlisted document is a page of a suite, reached by links.",
            required = true,
        ) { type = SCT.boolean }
    }

    // One app-bar menu item: an id the frontend can recognize, a label to show, and either a page to navigate
    // to or a client-side action to run.
    type(HTYPE.menuItem) {
        type = SCT.kObject
        property(HFLD.id, "Stable id for this item (see HMENU); the frontend keys behavior off it.", required = true)
        property(HFLD.label, "Display label.", required = true)
        property(UIB.parentId, "The parent item this drills down under (issue #517); absent for a top-level item.")
        property(
            HFLD.inBar,
            "Whether the app bar shows the item too, beside the brand (issue #2117): the first item with it, and no other.",
        ) { type = SCT.boolean }
        property(
            UIB.action,
            "What the item does when chosen: a **string** is a frontend page id to navigate to, an **array** " +
                "is a call whose first element names a registered frontend function and whose rest are its " +
                "parameters (issue #483). Absent on a drill-down **parent** (issue #517), which is drawn as a " +
                "group header rather than an action -- the boot check refuses a parent that also names one.",
        ) {
            // Unconstrained, because the layer cannot yet say "string or array": `SchParser` does not model
            // `anyOf`. Declaring either type alone would be a schema that rejects half the values this
            // endpoint really sends, so it says "any value" and the description carries the shape in prose.
            anyValue()
        }
    }

    // One home card (issue #1636): what Home shows this caller beyond its copy -- see `homeCardsBlock`.
    type(HTYPE.homeCardLink) {
        type = SCT.kObject
        property(HCARD.linkLabel, "The link's words.", required = true)
        property(UIB.action, "The frontend page id the link opens (a route).", required = true) { anyValue() }
    }
    type(HTYPE.homeCard) {
        type = SCT.kObject
        property(HFLD.id, "Stable id for this card (see HCARD); what an overlay names to change it.", required = true)
        property(HCARD.title, "The card's heading.")
        property(HCARD.text, "The card's body, as Markdown.")
        property(
            HCARD.textCopy,
            "The card's body as copy (issue #1652): 'namespace.key' of the home fragment file, drawn in place of the text.",
        )
        property(UIB.action, "The frontend page id the card's primary button opens (a route).") { anyValue() }
        property(HCARD.actionLabel, "The words on the card's primary button.")
        property(
            HCARD.offerLabel,
            "The primary button's words while what the card opens is offered but not yet on, for a card whose kind knows.",
        )
        property(
            HCARD.jumpLabel,
            "The words of a link to the card in the row of links under Home's title; absent for a card the row does not name.",
        )
        property(
            HCARD.actionFirst,
            "Whether the card is the page's call to action: its button and links before its words, and in place of a link to " +
                "it under Home's title, a button doing what its button does.",
        ) { type = SCT.boolean }
        property(HCARD.links, "Further links, drawn under the card's text.") {
            type = SCT.array
            items { ref(HTYPE.homeCardLink) }
        }
        property(
            HCARD.kind,
            "The live body the card draws, which the webapp reads when it draws the card; absent for a card of words alone.",
        )
    }

    // UserInfo (declared with UserProfile) describes who the caller is, for the menu's signed-in label.
    UserProfile.defineInfoType(this)
    UserChoice.defineInfoType(this)

    // The home widget-group's UI config: which fragment file holds its copy, which layout affordances are
    // enabled, the links to offer, and the menu this particular caller gets.
    type(HTYPE.homeUiConfig) {
        type = SCT.kObject
        uiFragmentsProperty()
        property(UIC.features, "Which home layout affordances are enabled (independent toggles).", required = true) {
            type = SCT.kObject
            property(HFEAT.topBar, "Whether the shell shows a top menu bar.", required = true) { type = SCT.boolean }
            property(HFEAT.leftBar, "Whether the shell shows a left nav bar listing the links.", required = true) {
                type = SCT.boolean
            }
            property(HFEAT.inlineLinks, "Whether the links are also listed inline on the page body.", required = true) {
                type = SCT.boolean
            }
            property(HFEAT.canManageUsers, "Whether the caller may create and edit other users.", required = true) {
                type = SCT.boolean
            }
            property(HFEAT.canSeeAllClients, "Whether the caller administers across clients (holds allClients).", required = true) {
                type = SCT.boolean
            }
            property(
                HFEAT.administersClient,
                "Whether the caller administers a client -- their own or every one -- and so lists more than their own rows (issue #1091).",
                required = true,
            ) {
                type = SCT.boolean
            }
            property(
                HFEAT.browsesUsers,
                "Whether the caller is an editor of its client (issue #1432), offered the Users page read-only.",
                required = true,
            ) {
                type = SCT.boolean
            }
            property(
                HFEAT.seesClientForms,
                "Whether the caller's reads reach every form of a client -- an administrator of one, or an editor (issue " +
                    "#1432) -- so the forms list is \"Forms\" and shows whose each is.",
                required = true,
            ) {
                type = SCT.boolean
            }
            property(HFEAT.hasCoreDetails, "Whether the caller's client declares a core details workflow (issue #695) -- the forms " +
                "list then offers its status filter.", required = true) {
                type = SCT.boolean
            }
            property(HFEAT.canOpenSandbox, "Whether the caller may open their own client's sandbox (issue #931).", required = true) {
                type = SCT.boolean
            }
            property(
                HFEAT.hasWaitingWorkflows,
                "Whether the caller's client has a workflow whose step can wait on somebody (issue #1637).",
                required = true,
            ) { type = SCT.boolean }
        }
        property(UIC.state, "Dynamic state for constructing the home page.", required = true) {
            type = SCT.kObject
            property(HFLD.links, "The navigable documents, in display order.", required = true) {
                type = SCT.array
                items { ref(HTYPE.homeLink) }
            }
            property(HFLD.menu, "The app-bar menu items for this caller, in display order.", required = true) {
                type = SCT.array
                items { ref(HTYPE.menuItem) }
            }
            property(HCARD.cards, "The home cards for this caller (issue #1636), in display order.", required = true) {
                type = SCT.array
                items { ref(HTYPE.homeCard) }
            }
            property(HFLD.userInfo, "Who the caller is (the anonymous profile when signed out).", required = true) {
                ref(UserProfile.infoTypeName)
            }
            property(HFLD.users, "The users the caller's identity may act as (issue #749); empty when signed out.", required = true) {
                type = SCT.array
                items { ref(UserChoice.infoTypeName) }
            }
            property(
                HFLD.sourceRepoBase,
                "The source repository's blob base (.../blob/<branch>) for rewriting a document's interior " +
                    "links; absent when the deployment configured no source repo.",
            )
            property(
                HFLD.privacyPolicy,
                "The id of the document that is the deployment's privacy policy (issue #1711), which every page links to; " +
                    "absent when it names none.",
            )
            property(
                HFLD.termsOfService,
                "The id of the document that is the deployment's terms of service (issue #1711), which every page links " +
                    "to; absent when it names none.",
            )
            property(
                HFLD.about,
                "The id of the document that is the deployment's About page (issue #1769), which every page's footer links " +
                    "to; absent when it names none.",
            )
            property(HFLD.aboutTitle, "The About page's title, the footer's words for its link (issue #1769); absent with it.")
            property(
                HFLD.timeZone,
                "The IANA time zone the caller's moments are shown in (issue #1115): their client's, else the " +
                    "deployment's display default (KDR_DISPLAY_TIME_ZONE); absent when neither is set, for the " +
                    "deployment's day start.",
            )
            property(
                HFLD.timeZoneLabel,
                "Beside timeZone, the zone's generic short name (CT), which a moment shown in it is labeled with (issue " +
                    "#1321); absent for a zone named only by its offset.",
            )
            property(
                HFLD.sharedDemo,
                "True when the caller's client is a demo client visitors join (issue #1248), or its sandbox, on a deployment that offers " +
                    "joining, so every page notes it is a shared space; absent otherwise.",
            ) { type = SCT.boolean }
            property(
                HFLD.demoVisitor,
                "True when the caller is a visitor who joined that demo (issue #2039): they see no other person's address and " +
                    "mail nobody through user administration. Absent otherwise.",
            ) { type = SCT.boolean }
            property(
                HFLD.ownAddressOnly,
                "True when the caller administers a self-serve client the deployment holds to its administrators' own " +
                    "mailbox (issue #2044): invitations and reminders only to the caller's own address or a + form of it. " +
                    "Absent otherwise.",
            ) { type = SCT.boolean }
            property(
                HFLD.guestId,
                "For a guest (issue #1993), the guest ID they sign back in with; absent for anyone else.",
            )
            property(
                HFLD.guestExpiresAt,
                "Beside guestId, when the guest's account expires (issue #1993).",
            ) { dateTime() }
            property(
                HFLD.selfServeClient,
                "For a caller signed in to public, the self-serve client their person created (issue #1228); absent when " +
                    "they have made none.",
            )
            property(
                HFLD.selfServeClientAbsent,
                "Beside selfServeClient, true when this node does not carry that client (retired, or run elsewhere); absent " +
                    "otherwise.",
            ) { type = SCT.boolean }
            property(
                HFLD.selfServeTemplates,
                "For a caller signed in to public who has made no self-serve client, the code-defined templates a new one " +
                    "may start from; absent when there are none.",
            ) {
                type = SCT.array
                items { ref(HTYPE.selfServeTemplate) }
            }
            property(
                HFLD.joinOffered,
                "True for a caller signed in to public on a deployment that offers joining a demo client (issue #1248); " +
                    "absent otherwise.",
            ) { type = SCT.boolean }
            property(HFLD.sandboxOf, "When the caller is in a client's sandbox (issue #931), that client's id; absent otherwise.")
            property(HFLD.sandboxOfName, "Beside sandboxOf, that client's display name.")
            property(
                HFLD.sandboxStranded,
                "Beside sandboxOf, true when the caller's sandbox user acts with no roles (issue #1197) -- nobody stands behind it any more, or it was disabled; absent otherwise.",
            ) { type = SCT.boolean }
            property(
                HFLD.webAssets,
                "The caller's client's own web assets (issue #1130): each slot it has set, to its image by name and " +
                    "content, served at the static root's `/<appId>/web/<name>`. An absent slot is the deployment's own image.",
            ) {
                type = SCT.kObject
                for (def in ClientWebAssetService.slotDefs) property(def.slot, "The client's ${def.label.lowercase()}, as `${def.slot}:<hash>`.")
            }
            property(
                HFLD.fileRefs,
                "The file refs the caller's client is served (issue #1186), each id to its file by name and content " +
                    "(`<refId>:<hash>`), served at the static root's `/<appId>/ref/<name>`: what copy naming an image " +
                    "`ref:<refId>` is drawn from. A ref whose file is not there is absent.",
            ) { mapOfValues { type = SCT.string } }
            property(
                HFLD.images,
                "The images components ship (issue #1339), each rooted name to its image by name and content " +
                    "(`<name>:<hash>`), served at the static root's `/<appId>/img/<name>`: what copy naming an image " +
                    "`img:<name>` is drawn from. The same for every caller.",
            ) { mapOfValues { type = SCT.string } }
            property(
                HFLD.imagePaths,
                "The images components ship that are kept in the repository (issue #1463), each path there to its " +
                    "rooted name, a key of `${HFLD.images}`: a document's link to that path is drawn as the image.",
            ) { mapOfValues { type = SCT.string } }
            property(
                HFLD.cfacts,
                "The caller's cfacts that are sent to the frontend (issue #1793), each name to whether it is present for " +
                    "them: the whole such vocabulary, so a test naming an absent one still parses. What a page's widget " +
                    "fences are judged on in the browser.",
            ) { mapOfValues { type = SCT.boolean } }
        }
    }

    generalEndpoint(HEP.homeUiConfig, "Returns the config for constructing the shell (layout, links, menu).",
        // Polled (issue #1372): the webapp's idle poll re-reads it, so a call to it renews no session.
        HttpMethod.GET, outputRef = HTYPE.homeUiConfig, tags = setOf(ETAG.frontend), polled = true) { c, _ ->
        // The menu says what this caller may reach, so it must be decided on live roles rather than the ones
        // their session cookie captured at login -- otherwise a revoked administrator keeps being offered a
        // page that now 401s, for as long as the cookie lives. The `admin` section is refreshed by the
        // dispatcher for the same reason; this is the one config that needs it outside a gated section.
        refreshActingRoles(c)
        mapOf(
            // The shell's own file first, then the files of the pages with no UI-config of their own (issue #1337), which
            // read their copy through this one.
            UIC.fragments to fragmentRefs(c, HFRAG.home, *PFRAG.files.toTypedArray()),
            // Default to a left nav bar alone: the classic shape, and the one that stays usable as the
            // document list grows. A deployment turns on the others (or off) via HCFG.
            UIC.features to mapOf(
                HFEAT.topBar to c.layoutFlag(HCFG.homeTopBar, default = false),
                // Off by default since the Documents page exists (issue #554): the bar only duplicated its listing.
                HFEAT.leftBar to c.layoutFlag(HCFG.homeLeftBar, default = false),
                HFEAT.inlineLinks to c.layoutFlag(HCFG.homeInlineLinks, default = false),
                HFEAT.canManageUsers to AdminRules.canManageUsers(c),
                HFEAT.canSeeAllClients to AdminRules.canSeeAllClients(c),
                // The rule the menu's "Forms" / "My forms" entries ask as a cfact (issue #1091), so they agree.
                HFEAT.administersClient to AdminRules.isClientAdministrator(c),
                // What an editor (issue #1432) is shown: the Users page read-only, and every form of its client with
                // its owner -- the rules the `clientDirectory` section and the forms' read scope enforce.
                HFEAT.browsesUsers to AdminRules.editsClient(c),
                HFEAT.seesClientForms to (AdminRules.isClientAdministrator(c) || AdminRules.editsClient(c)),
                // The caller's own client's registry (issue #695): a cross-client admin working in another
                // client's surface reads that client's rows, but the filter keys on where the caller belongs.
                HFEAT.hasCoreDetails to (WorkflowService.get(c).forClient(c.client).coreDetails != null),
                // Where a step can wait (issue #1637): the forms list's "Waiting on you" filter, as Home's card is offered.
                HFEAT.hasWaitingWorkflows to WorkflowService.get(c).forClient(c.client).hasWaitingWorkflows,
                // The rule the open endpoint enforces (issue #931), so the shell offers only what it would admit.
                // An edge has no clients to have sandboxes.
                HFEAT.canOpenSandbox to (ClientService.getOrNull(c) != null && c.userProfile.isLoggedIn &&
                    SandboxAccess.mayOpen(c, c.client) && SandboxAccess.hasSandbox(c, c.client)),
            ),
            UIC.state to buildMap {
                put(HFLD.links, homeLinksFor(c))
                // The caller's cfacts, assembled once (issue #1636) for the menu, the cards, and what a page's conditions
                // are judged on in the browser (issue #1793).
                val facts = CallerCfacts.assemble(c)
                put(HFLD.cfacts, facts.forPages)
                val blocks = UiBlockService.get(c).resolveAll(c, listOf(HMENU.block, HCARD.block), facts)
                put(HFLD.menu, blocks[HMENU.block]?.get(HFLD.menu) as? List<*> ?: emptyList<Any?>())
                put(HCARD.cards, blocks[HCARD.block]?.get(HCARD.cards) as? List<*> ?: emptyList<Any?>())
                put(HFLD.userInfo, c.userProfile.toUserInfo())
                // The switcher's list rides the shell config (issue #749), which the bar already re-reads on
                // every refresh generation -- a sign-in, a switch -- so it needs no fetch of its own. An edge
                // carries no user service, and no user to list: empty there.
                put(HFLD.users, UserService.getOrNull(c)?.selfUserChoices(c).orEmpty().map { it.toInfo() })
                // Only when configured -- an absent field says "no source repo", which is how the frontend
                // leaves a non-document interior link as written (issue #492).
                sourceRepoBase(c)?.let { put(HFLD.sourceRepoBase, it) }
                // The deployment's privacy policy and terms (issue #1711), which every page links to, and its About page
                // (issue #1769), which the footer does.
                putAll(sitePolicies(c))
                putAll(siteAbout(c))
                // Where the client's people are (issue #1115): the zone the webapp shows moments in -- the client's, else
                // the deployment's display default. Absent, the webapp shows the deployment's day start.
                ClientService.getOrNull(c)?.displayZoneOf(c.client)?.let { zone ->
                    put(HFLD.timeZone, zone)
                    // Named as a moment shown in it is labeled (issue #1321), so the browser's wording is the backend's.
                    genericZoneLabel(zone)?.let { put(HFLD.timeZoneLabel, it) }
                }
                // The self-serve client the caller's person made (issue #1228), read off the identity: in `public`, where
                // a person creates one, so the home page offers to open it rather than to create a second.
                if (c.client == CL.public && c.userProfile.isLoggedIn) {
                    // Joining a demo client (issue #1248), so the public home page (issue #1324) asks which there are.
                    if (ClientJoin.isOffered(c)) put(HFLD.joinOffered, true)
                    if (c.userProfile.identityId != null && UserService.getOrNull(c) != null) {
                        val made = ClientSelfServeCreate.madeBy(c)
                        made?.let {
                            put(HFLD.selfServeClient, it)
                            // A person creates one, so a client retired or run elsewhere is said, not offered to open.
                            if (ClientService.getOrNull(c)?.isPresent(it) != true) put(HFLD.selfServeClientAbsent, true)
                        }
                        // What a new one may start from, while the person may still make one.
                        val templates = if (made != null) emptyList() else ClientService.getOrNull(c)?.publicTemplates().orEmpty()
                        if (templates.isNotEmpty()) {
                            put(HFLD.selfServeTemplates, templates.map { mapOf(HFLD.id to it.clientId, HFLD.label to it.name) })
                        }
                    }
                }
                // A shared demo space (issue #1248): what the caller does here, other visitors see -- and in its sandbox
                // too, which every administrator who joined may open, and whose own definition declares no roles.
                val demo = sandboxParentOf(c.client) ?: c.client
                if (ClientJoin.isOffered(c) && ClientService.getOrNull(c)?.present(demo)?.joinRoles?.isNotEmpty() == true) {
                    put(HFLD.sharedDemo, true)
                    // A visitor of it, as against the client's own users (issue #2039, #VPRIV).
                    if (VisitorPrivacy.veilOf(c) != null) put(HFLD.demoVisitor, true)
                }
                // A self-serve client's administrator held to their own mailbox (issue #2044).
                if (SelfServeMail.appliesTo(c)) put(HFLD.ownAddressOnly, true)
                // A guest (issue #1993): the ID they come back with, and when they expire, which the bar's chip says.
                putAll(guestState(c))
                // In a sandbox (issue #931): whose it is, so the shell marks it and offers the way back.
                sandboxParentOf(c.client)?.let { parent ->
                    put(HFLD.sandboxOf, parent)
                    put(HFLD.sandboxOfName, ClientService.getOrNull(c)?.known(parent)?.name ?: parent)
                    // Said, so the shell explains a sandbox where nothing opens rather than offering doors (issue #1197):
                    // a signed-in sandbox user acting with no roles, whatever the reason -- nobody stands behind it
                    // any more, or it was itself disabled. Read off the profile refreshed above; no second lookup.
                    val profile = c.userProfile
                    if (profile.isLoggedIn && profile.isRowBacked && profile.roles.isEmpty()) put(HFLD.sandboxStranded, true)
                }
                // The client's own tab icon and brand mark (issue #1130), where it has set them. An edge keeps none.
                ClientWebAssetService.getOrNull(c)?.let { put(HFLD.webAssets, it.versionedNames(c, c.client)) }
                // The images its copy may name (issue #1186), as the static root serves them to this caller.
                FileRefService.getOrNull(c)?.let { put(HFLD.fileRefs, it.servedNames(c, c.client)) }
                // The images components ship (issue #1339): copy's `img:` names, the same for every caller.
                ComponentImageService.getOrNull(c)?.let {
                    put(HFLD.images, it.servedNames())
                    // And the paths in the repository a document names some of them by (issue #1463).
                    put(HFLD.imagePaths, it.paths)
                }
            },
        )
    }
}

/**
 * The app-bar menu, as data (issue #458).
 *
 * The menu is decided here rather than in the frontend so that what a user may reach is settled in one place,
 * by the side that knows -- the shell renders whatever list it is handed. What changed in #458 is that the
 * *conditions* are data too: each item carries a cfact expression instead of sitting inside an `if`, which is
 * what lets a client or a boot role vary the menu without another branch being added here. An item whose
 * expression does not match is absent from the response, exactly as before.
 *
 * **Most items are application-only**, and that is a correctness fix rather than tidying (issue #446). The
 * account, forms, and profile surfaces are contributed `appOnly` (#432), so an edge that offered them was
 * offering pages whose endpoints are not there: an anonymous edge caller was shown "Log in" and "Register" --
 * the account-creation surface #432 existed to remove -- and an env-authed one, who holds `admin`, was shown
 * Users, My forms, Profile, and Log out. Six items, all of which 404 on the node serving them.
 *
 * They say `,app` rather than an edge overlay setting them to `#never`, which is the whole reason the boot
 * role is a cfact: an edge does not *remove* the application's items, it fails to match them, so one list
 * stays readable as everything that exists.
 *
 * `envReference` is deliberately **not** marked, and the difference is worth seeing. Its condition is already
 * the real one -- can this caller reach the operator section -- which is false on an edge today because
 * env auth grants `admin` without `allClients`. Adding `,app` would suppress it for a *second* reason that is
 * not the true one, and would then wrongly hide it if an edge ever did have deployment operators.
 *
 * The three original conditions are worth reading against what they replaced:
 *
 * - **Users** was `AdminRules.canManageUsers`, which is `admin` held -- the same test [CFACTS.hasAdminLevel] makes.
 * - **Environment** was `RequestService.canAccess(...)` on the env-reference path, asked of the dispatcher so
 *   the menu and the gate could not drift (#211). [CFACTS.isDeploymentOperator] asks the dispatcher too, about
 *   the `operator` section rather than one endpoint in it, so the invariant survives the move.
 * - **Signed in / out** was an `if/else` on `isLoggedIn`, and is now the pair [CFACTS.loggedIn] and
 *   [CFACTS.anonymous] -- the positive form on both sides rather than a negation.
 *
 * Labels stay literal, as `coreDocs` link labels do. Their natural home is the `home` fragment file, and
 * moving them is deliberately *not* part of this change: the acceptance criterion is a response that does not
 * change, and moving copy in the same step would spend the one check that makes the move verifiable.
 */
fun homeMenuBlock(): UiBlockSource = uiBlock(
    HMENU.block,
    origin = "HomeEndpoints",
    // Items are identified by their id: what an overlay names to mean *this* item, and so the one thing that
    // must survive a change of label, route or condition.
    arrayKeys = mapOf(HFLD.menu to HFLD.id),
) {
    items(HFLD.menu) {
        // Home comes first (issue #1730), for any app caller, signed in or not: the mark at the left of the bar goes
        // there too, but only for whoever knows it is a link, and on a phone the menu is the navigation. A client
        // that does not want it hides or renames it, as it does any item.
        menuItem(HMENU.home, "Home", UiRoute(HMENU.pageHome), cfactExpression = CFACTS.app)
        // The Account group leads the groups (issue #540): the signed-in user's account menu belongs at the
        // top, the way a user menu sits top-right in a conventional shell. The parent is gated on the app
        // boot role alone, so it shows to any app caller -- logged in or anonymous. The children keep their own
        // loggedIn/anonymous gates, so the group shows Profile+Log out or Log in+Register; and an anonymous caller
        // is offered Log in and Register only where some address may sign in (issue #1652), so a public test
        // deployment that refuses everyone without env auth offers neither. The group then has no child left, and
        // the app bar draws no header whose children were all filtered out (`menuTree`).
        menuItem(HMENU.account, "Account", cfactExpression = CFACTS.app)
        menuItem(HMENU.profile, "Profile", UiRoute(HMENU.pageProfile),
            cfactExpression = "${CFACTS.loggedIn},${CFACTS.app}", parentId = HMENU.account)
        menuItem(HMENU.logout, "Log out", UiCall(HACT.logout),
            cfactExpression = "${CFACTS.loggedIn},${CFACTS.app}", parentId = HMENU.account)
        menuItem(HMENU.login, "Log in", UiRoute(HMENU.pageLogin),
            cfactExpression = "${CFACTS.anonymous},${CFACTS.signInOpenToSome},${CFACTS.app}", parentId = HMENU.account)
        menuItem(HMENU.register, "Register", UiRoute(HMENU.pageRegister),
            cfactExpression = "${CFACTS.anonymous},${CFACTS.signInOpenToSome},${CFACTS.app}", parentId = HMENU.account)
        // A guest's way back in (issue #2041), beside Log in: a guest has no email to log in with, only a guest ID, which
        // the guest page takes. Where the deployment offers guests, as the home page's guest card is. Theme: #GUEST.
        menuItem(HMENU.guestSignIn, "Continue as a guest", UiRoute(HMENU.pageGuest),
            cfactExpression = "${CFACTS.anonymous},${CFACTS.guestSignInOffered},${CFACTS.app}", parentId = HMENU.account)
        // Becoming someone (issue #1183) -- the first thing anyone wants on a test instance -- for a caller with test
        // access, signed in or not: the fixture they call exists for nobody else (issue #1149).
        menuItem(HMENU.becomeDeploymentAdmin, "Become deployment admin", UiCall(HACT.becomeDeploymentAdmin),
            cfactExpression = "${CFACTS.hasTestAccess},${CFACTS.app}", parentId = HMENU.account)
        menuItem(HMENU.becomeUser, "Become a user…", UiRoute(HMENU.pageBecomeUser),
            cfactExpression = "${CFACTS.hasTestAccess},${CFACTS.app}", parentId = HMENU.account)

        // Forms are login-gated only (the `gedra` section), so every signed-in caller is offered the list; how
        // far it reaches is a scope question the endpoints answer, not a menu one (issue #408). Only "My forms"
        // is an entry: the list is the hub for the whole lifecycle, so creating a form is reached by its
        // "New form" button rather than a second, redundant nav item (issue #417).
        //
        // Two entries for the one page, mutually exclusive by cfact (issue #1091): the listing is named for whose
        // forms it shows. A caller who reads every form of a client -- an administrator of it, or an editor (issue
        // #1432) -- lists them all: "Forms". Everyone else lists their own -- "My forms" -- which is written by
        // exclusion on purpose: whatever kind of caller is invented later reads their own forms until something says
        // they read more.
        //
        // Just after Account, ahead of every administration page (issue #2117): what people come to the app to do, and the
        // page most of them open most. In the bar too, for the same reason.
        menuItem(
            HMENU.forms, "My forms", UiRoute(HMENU.pageForms),
            cfactExpression = "${CFACTS.loggedIn},~${CFACTS.seesClientForms},${CFACTS.app}", inBar = true,
        )
        menuItem(
            HMENU.clientForms, "Forms", UiRoute(HMENU.pageForms),
            cfactExpression = "${CFACTS.seesClientForms},${CFACTS.app}", inBar = true,
        )
        // The Files page (issue #1863), beside the forms whose fields hold the files, and named the same way: a caller who
        // reads every form of a client reads every file of it too (the `files` section's read scope), "Files"; everyone
        // else reads their own, "My files". Only for a client whose forms can hold files, since for any other the page
        // could only say there are none; app-only, since an edge keeps no files.
        menuItem(
            HMENU.files, "My files", UiRoute(HMENU.pageFiles),
            cfactExpression = "${CFACTS.loggedIn},~${CFACTS.seesClientForms},${CFACTS.clientHoldsFiles},${CFACTS.app}",
        )
        menuItem(
            HMENU.clientFiles, "Files", UiRoute(HMENU.pageFiles),
            cfactExpression = "${CFACTS.seesClientForms},${CFACTS.clientHoldsFiles},${CFACTS.app}",
        )
        // The workflow pages (issue #792): off by default -- a client with normal workflows turns it on by overlaying
        // this item with a real condition (the sample's acme does), the way an overlay turns an item off.
        menuItem(HMENU.workflows, "Workflows", UiRoute(HMENU.pageWorkflows), cfactExpression = CFACT.neverName)

        // An editor (issue #1432) is offered the page too, which it reads without the controls that change a user.
        menuItem(
            HMENU.users, "Users", UiRoute(HMENU.pageUsers),
            cfactExpression = "(${CFACTS.hasAdminLevel}|${CFACTS.isEditor}),${CFACTS.app}",
        )
        // The clients an administrator oversees (issue #905), as two entries for the one page, mutually exclusive by
        // cfact as the two "Debug" entries are, so only ever one shows (issue #1082). An administrator who sees across
        // clients gets a listing, and "Clients". Any other administrator of a client oversees that one, and the page
        // opens it directly -- so their entry says "My client", since "Clients" promised a list that is not there. A
        // `public` self-administrator administers no client (issue #805) and is offered neither (issue #1091): the
        // page would only refuse them.
        menuItem(HMENU.clients, "Clients", UiRoute(HMENU.pageClients), cfactExpression = "${CFACTS.isDeploymentAdmin},${CFACTS.app}")
        menuItem(
            HMENU.myClient, "My client", UiRoute(HMENU.pageClients),
            cfactExpression = "${CFACTS.administersClient},~${CFACTS.isDeploymentAdmin},${CFACTS.app}",
        )
        // A customer's page (issue #1114), as two entries for the one page as the Clients entries are: a deployment
        // administrator's list of customers, and for an administrator of a customer's root client their own customer,
        // opened directly.
        menuItem(HMENU.customers, "Customers", UiRoute(HMENU.pageCustomers), cfactExpression = "${CFACTS.isDeploymentAdmin},${CFACTS.app}")
        menuItem(
            HMENU.myCustomer, "My customer", UiRoute(HMENU.pageCustomers),
            cfactExpression = "${CFACTS.administersCustomer},~${CFACTS.isDeploymentAdmin},${CFACTS.app}",
        )
        // The client's named reports (issue #981), offered to whoever administers a client -- the caller the report
        // endpoints admit, so a `public` self-administrator is not offered a page that would refuse them (issue
        // #1091). The endpoints stay the authority.
        menuItem(HMENU.reports, "Reports", UiRoute(HMENU.pageReports), cfactExpression = "${CFACTS.administersClient},${CFACTS.app}")
        // The API keys of the users a client's administrator administers (issue #1402): offered as Reports is, to the
        // caller the key endpoints admit, so a `public` self-administrator -- who manages their own on Profile -- is not,
        // and neither is a guest administering a client it made, since guests have no keys (issue #1995, #GUEST).
        menuItem(
            HMENU.apiKeys, "API keys", UiRoute(HMENU.pageApiKeys),
            cfactExpression = "${CFACTS.administersClient},~${CFACTS.guest},${CFACTS.app}",
        )
        // The Operator group (issue #540): a parent header and the deployment-operator diagnostic pages under
        // it, plus an "Overview" landing page that explains each. Parent and children share the one cfact
        // (isDeploymentOperator), so a non-operator sees neither the header nor an orphaned child, and the
        // header never renders bare -- filtering removes the whole group together. Client facts is not here:
        // its gate is client-operator, a different axis, and it is under Reference.
        menuItem(HMENU.operator, "Operator", cfactExpression = CFACTS.isDeploymentOperator)
        menuItem(
            HMENU.operatorOverview, "Overview", UiRoute(HMENU.pageOperator),
            cfactExpression = CFACTS.isDeploymentOperator, parentId = HMENU.operator,
        )
        menuItem(
            HMENU.envReference, "Environment", UiRoute(HMENU.pageEnv),
            cfactExpression = CFACTS.isDeploymentOperator, parentId = HMENU.operator,
        )
        menuItem(
            HMENU.systemInfo, "System info", UiRoute(HMENU.pageSystemInfo),
            cfactExpression = CFACTS.isDeploymentOperator, parentId = HMENU.operator,
        )
        menuItem(
            HMENU.bootChecks, "Boot checks", UiRoute(HMENU.pageBootChecks),
            cfactExpression = CFACTS.isDeploymentOperator, parentId = HMENU.operator,
        )
        menuItem(
            HMENU.dbTables, "Database tables", UiRoute(HMENU.pageDbTables),
            cfactExpression = CFACTS.isDeploymentOperator, parentId = HMENU.operator,
        )
        menuItem(
            HMENU.fragmentsCheck, "Fragments check", UiRoute(HMENU.pageFragmentsCheck),
            cfactExpression = CFACTS.isDeploymentOperator, parentId = HMENU.operator,
        )
        menuItem(
            HMENU.cacheState, "Cache state", UiRoute(HMENU.pageCacheState),
            cfactExpression = CFACTS.isDeploymentOperator, parentId = HMENU.operator,
        )
        // The file-store browser (issue #1297): app-only, since an edge keeps no files.
        menuItem(
            HMENU.fileStore, "File store", UiRoute(HMENU.pageFileStore),
            cfactExpression = "${CFACTS.isDeploymentOperator},${CFACTS.app}", parentId = HMENU.operator,
        )

        // The Reference group: pages read to learn something, visited far less than the daily ones above, so a
        // level down. Grouped by how often they are visited, not by who sees them -- each child keeps its own
        // condition, and the header has none: a header whose children are all filtered out is not drawn (the
        // app bar's `menuTree`), so it needs no union of theirs.
        menuItem(HMENU.reference, "Reference")
        // The documents page (issue #554). App-only: an edge serves no documents (its `links` are empty), so
        // offering the listing there would be an entry that opens onto nothing.
        menuItem(HMENU.docs, "Documents", UiRoute(HMENU.pageDocs), cfactExpression = CFACTS.app, parentId = HMENU.reference)
        menuItem(HMENU.catalog, "Endpoint catalog", UiRoute(HMENU.pageCatalog), parentId = HMENU.reference)
        // Offered to a client-scoped operator or admin (issue #488) -- the same caller the `clientOperator`
        // section admits, asked as a cfact so the menu offer and the gate cannot drift.
        menuItem(
            HMENU.cfactReference, "Client facts", UiRoute(HMENU.pageCfacts),
            cfactExpression = "${CFACTS.isClientOperator},${CFACTS.app}", parentId = HMENU.reference,
        )

        // Simulations (issue #997): for a caller with test access (issue #1149) -- the simulations exist for nobody
        // else. No login is asked for: provisioning one then signing in as its users is the point.
        menuItem(HMENU.simulations, "Simulations", UiRoute(HMENU.pageSimulations),
            cfactExpression = "${CFACTS.hasTestAccess},${CFACTS.app}")

        // Debug (issue #517), offered only in an env-authed session. Not in debug yet: one top-level call to
        // turn it on. In debug: a "Debug" parent whose children drill down under it via parentId -- the debug
        // pages (which list the usable tools), and the switch back off. The two "Debug" entries are mutually
        // exclusive by cfact, so only ever one shows.
        menuItem(HMENU.debugEnable, "Debug", UiCall(HACT.setEnvDebug, listOf("true")),
            cfactExpression = "${CFACTS.canEnableDebug},${CFACTS.app}")
        menuItem(HMENU.debug, "Debug", cfactExpression = "${CFACTS.isEnvDebug},${CFACTS.app}")
        menuItem(HMENU.debugPages, "Debug pages", UiRoute(HMENU.pageDebug),
            cfactExpression = "${CFACTS.isEnvDebug},${CFACTS.app}", parentId = HMENU.debug)
        menuItem(HMENU.debugOff, "Turn off debug", UiCall(HACT.setEnvDebug, listOf("false")),
            cfactExpression = "${CFACTS.isEnvDebug},${CFACTS.app}", parentId = HMENU.debug)
    }
}

/**
 * A place in the menu right after the core item [itemId], for an item an overlay adds: halfway to the item after it. Read
 * from [homeMenuBlock], so the added item stays beside its neighbor however the core's items are numbered -- a number
 * written out goes stale when an item is added or moved ahead of it, and says nothing when it does (issue #2117).
 */
fun homeMenuOrderAfter(itemId: String): Int {
    val orders = homeMenuBlock().content[HFLD.menu].toJsonListOfMaps()
        .map { it[HFLD.id].toString() to (it[UIB.displayOrder].toOptLong()?.toInt() ?: 0) }
    val at = orders.firstOrNull { it.first == itemId }?.second
        ?: throw KdrException("The menu has no item '$itemId' to place another after.")
    val next = orders.map { it.second }.filter { it > at }.minOrNull() ?: (at + UIB.orderStep)
    return at + (next - at) / 2
}

/** A layout toggle from the deployment's instance config, or [default] when it is not configured. */
private fun KdrCxt.layoutFlag(key: String, default: Boolean): Boolean =
    (instanceConfig.get(key) as? Boolean) ?: default

/**
 * The documents the home page links to, in display order: every one a component declared (`docs`, issue #1136),
 * each with [HFLD.listed] saying whether the Documents list offers it -- an unlisted one is still sent, since a link
 * to it from another document or from form copy resolves by its source path. Each is paired with its current build
 * id, so the frontend fetches an immutably cacheable URL. A document whose resource is absent (its owning module is
 * not in the deployment) is simply left out, rather than offered as a link that would 404.
 */
private fun homeLinks(cxt: KdrCxt): List<Map<String, Any?>> = declaredDocs(cxt).mapNotNull { doc ->
    val buildId = MarkdownDocService.docBuildId(doc) ?: return@mapNotNull null
    mapOf(
        HFLD.id to doc.docId,
        HFLD.label to doc.label,
        HFLD.docId to doc.docId,
        HFLD.buildId to buildId,
        HFLD.sourcePath to doc.sourcePath,
        HFLD.description to doc.description,
        HFLD.listed to doc.listed,
    )
}

/** The documents the components declared, as the boot collected them (empty on an instance built without them). */
@Suppress("UNCHECKED_CAST")
private fun declaredDocs(cxt: KdrCxt): List<MarkdownDocDef> =
    cxt.instanceConfig.get(MDOC.registryKey) as? List<MarkdownDocDef> ?: emptyList()

/**
 * The Documents list for this caller: empty on an edge's anonymous landing, [homeLinks] everywhere else
 * (issue #493). An anonymous visitor to an edge lands on a marketing page, not a document index.
 *
 * **A quick gate, deliberately not the principled form.** The list is computed in code and returned whole
 * under `state.links`, so a cfact cannot reach into it the way it filters a UiBlock's items. The natural
 * direction is *links become data* -- a UiBlock the edge overlays away exactly as it does the menu, the move
 * #458 made for the menu -- at which point this evaluate-and-null-it disappears. Until then, it is decided by
 * the *same cfact vocabulary the menu uses* (`anonymous` and the boot role), evaluated through the registry,
 * rather than a raw boot-role branch -- so the shortcut is in the shape (links are still not data), not in
 * reaching past the vocabulary.
 */
private fun homeLinksFor(cxt: KdrCxt): List<Map<String, Any?>> {
    val registry = SchemaService.get(cxt).cfactsFor(null)
    val onAnonymousEdgeLanding = registry.parse("${CFACTS.anonymous},${CFACTS.edge}").matches(registry.assemble(cxt))
    // Timed (issue #2002): a node's first call generates the documents made from code and hashes those kept as files,
    // some tens of milliseconds that otherwise show only as the handler's own time.
    return if (onAnonymousEdgeLanding) emptyList() else cxt.timed("docs.buildIds") { homeLinks(cxt) }
}

/**
 * The documents `base/common` serves (issue #492): the README plus the repo docs it links to, declared by the common
 * component. Other components declare their own (`docs`, issue #1136). Of these the listing offers four (issue #1632),
 * each in its [DOCORDER] place among the documents other components list: "Start here", the documentation's map by
 * audience (issue #1510); the README; the reference index; and the license. The rest are served unlisted: "Start
 * here" links the guides, the index lists the references, and the README links the design documents (issue #1238).
 */
fun coreDocs(): List<MarkdownDocDef> = listOf(
    MarkdownDocDef(HDOC.startHere, "Start here", "docs/start-here.md",
        "What to read for what you want to do: use a site, run a client, build on the runtime, or have an AI configure it.",
        order = DOCORDER.startHere),
    MarkdownDocDef(HDOC.readme, "Read me", "README.md",
        "What the runtime is, where it came from, and how to set it up.", order = DOCORDER.readme),
    MarkdownDocDef(HDOC.extending, "Extending", "docs/extending.md",
        "How a deployment, a component, or a client varies what the runtime does, and the rule behind it.", listed = false),
    MarkdownDocDef(HDOC.apiGuide, "Using the API", "docs/api-guide.md",
        "For a program or an AI assistant with a key: the model, the conventions every call shares, and a recipe for each job.",
        listed = false),
    MarkdownDocDef(HDOC.apiKeysAndTokens, "API keys and access tokens", "docs/api-keys-and-tokens.md",
        "How a program calls the API with a key or a token, and how another service checks a token.", listed = false),
    MarkdownDocDef(HDOC.codeGuide, "Code guide", "docs/development/code-guide.md",
        "How code here is written, including where it deliberately departs from Kotlin norms.", listed = false),
    MarkdownDocDef(HDOC.clientDefinition, "Client definition", "docs/design/client-definition.md",
        "A guide to what a client's definition holds and who changes each part, then how clients were designed.",
        listed = false),
    MarkdownDocDef(HDOC.deferredWork, "Deferred work", "docs/development/deferred-work.md",
        "What has deliberately not been done yet, each item under the condition that should reopen it.", listed = false),
    MarkdownDocDef(HDOC.gedraConfigAndData, "Gedra config and data", "docs/design/gedra/config-and-data.md",
        "How gedra definitions and stored data are separated, identified, and kept apart.", listed = false),
    MarkdownDocDef(HDOC.gedraEntry, "Gedra entry", "docs/design/gedra/entry.md",
        "The design of the universal stored entity and the schema constructs it needs.", listed = false),
    MarkdownDocDef(HDOC.gedraStates, "Gedra states", "docs/design/gedra/states.md",
        "What a gedra records beyond its data: derived and asserted state, and who writes and reads it.", listed = false),
    MarkdownDocDef(HDOC.gedraValueTiming, "When values and state change", "docs/design/gedra/value-timing.md",
        "How defaults, computed values, and a form's state behave when a form is edited or its rules change.", listed = false),
    MarkdownDocDef(HDOC.uiBlock, "UI block", "docs/design/ui-block.md",
        "The menu and Home's cards as data: a guide to changing and declaring a block, then why blocks are built as they are.",
        listed = false),
    MarkdownDocDef(HDOC.reporting, "Reporting", "docs/design/reporting.md",
        "Named reports over a client's forms: a guide to making and running one, then paths, checks, and the paged run.",
        listed = false),
    MarkdownDocDef(HDOC.configFileRefs, "Named images", "docs/design/config-file-refs.md",
        "A client's named images: a guide to adding one and showing it in copy, then where the bytes are and how they are served.",
        listed = false),
    MarkdownDocDef(HDOC.sandboxes, "Sandboxes", "docs/design/sandboxes.md",
        "A client's sandbox, where a change is tried before it is published: a guide to using one, then how it is built.",
        listed = false),
    MarkdownDocDef(HDOC.userSearch, "User search", "docs/design/user-search.md",
        "The admin user search, and the server-driven shape its console is built from.", listed = false),
    MarkdownDocDef(HDOC.apiKeys, "API keys (design)", "docs/design/api-keys.md",
        "How keys and the tokens exchanged for them are made, checked, and limited.", listed = false),
    MarkdownDocDef(HDOC.gedraWorkflow, "Gedra workflow (superseded)", "docs/history/gedra-workflow.md",
        "The first workflow design, retired under #533 and kept for its reasoning.", listed = false),
    MarkdownDocDef(HDOC.schemaDialect, "Schema dialect", "docs/reference/schema-dialect.md",
        "Every keyword the runtime reads in a JSON Schema, the ones it refuses, and its own -- made from the parser's tables.",
        listed = false, generate = ::schemaDialectMarkdown),
    MarkdownDocDef(HDOC.validationMessages, "Validation messages", "docs/reference/validation-messages.md",
        "Every code a refused value is reported with, what a message for it may say, and how to write your own -- made from the validator's codes.",
        listed = false, generate = ::validationMessagesMarkdown),
    MarkdownDocDef(HDOC.expressions, "Expressions", "docs/reference/expressions.md",
        "The expression language copy, columns, layouts, and computed values are written in, and its functions -- made from the functions.",
        listed = false, generate = ::expressionsMarkdown),
    MarkdownDocDef(HDOC.facts, "Facts", "docs/reference/facts.md",
        "The yes-or-no facts that decide who sees a menu entry or a field, who may save, and which forms a workflow takes.",
        listed = false, generate = ::factsMarkdown),
    MarkdownDocDef(HDOC.copy, "Copy", "docs/reference/copy.md",
        "The Markdown copy is written in, the roles that set a phrase or an image apart, and the fragment files copy is kept in.",
        listed = false, generate = ::copyMarkdown),
    MarkdownDocDef(HDOC.pageWidgets, "Page widgets", "docs/reference/page-widgets.md",
        "How a page written as copy places widgets with fences, what the checks refuse, and every kind of widget -- made from the kinds.",
        listed = false, generate = ::pageWidgetsReference),
    MarkdownDocDef(HDOC.reportPaths, "Report paths", "docs/reference/report-paths.md",
        "How a report column names where its value comes from, and every attribute a path can end in, with its kind.",
        listed = false, generate = ::reportPathsMarkdown),
    MarkdownDocDef(HDOC.formLayouts, "Form layouts", "docs/reference/form-layouts.md",
        "What a type's layout may hold: field copy, which fields show and in what order, form wording, and a client's changes.",
        listed = false, generate = ::formLayoutsMarkdown),
    MarkdownDocDef(HDOC.menuAndHomeCards, "Menu and home cards", "docs/reference/menu-and-home-cards.md",
        "How a client's menu and Home's cards are changed, by an overlay or the menu editor, and every item the platform ships.",
        listed = false, generate = ::menuAndHomeCardsMarkdown),
    MarkdownDocDef(HDOC.rolesAndAccess, "Roles and access", "docs/reference/roles-and-access.md",
        "What each role grants, who may call each section of the API, whose data a caller reads, and how to ask why not.",
        listed = false, generate = ::rolesAndAccessMarkdown),
    MarkdownDocDef(HDOC.clientConfiguration, "Client configuration", "docs/reference/client-configuration.md",
        "Every slot of a client's configuration, what its entries hold, and what a write or an edit of one must send.",
        listed = false, generate = ::clientConfigurationMarkdown),
    MarkdownDocDef(HDOC.makingChanges, "Making changes", "docs/reference/making-changes.md",
        "For each kind of change to a client, the editor to make it with, its endpoint, and the assistant's tool.",
        listed = false, generate = ::makingChangesMarkdown),
    MarkdownDocDef(HDOC.whatAClientIs, "What a client is", "docs/reference/what-a-client-is.md",
        "A client as a whole, in the order to read it: its definition, people and forms, bundles, sandbox, layers, and pages.",
        listed = false, generate = ::whatAClientIsMarkdown),
    MarkdownDocDef(HDOC.referenceIndex, "Reference", REFDOC.indexPath,
        "Every reference generated from the code, with what each covers: the keywords, codes, functions, facts, roles, and endpoints.",
        order = DOCORDER.reference, generate = ::referenceIndexMarkdown),
    MarkdownDocDef(HDOC.license, "License", "LICENSE",
        "The MIT license the runtime is released under.", order = DOCORDER.license),
)

/**
 * The source repository's blob base for this deployment (`.../blob/<branch>`), or null when
 * [HDOCENV.sourceRepoUrl] is set empty. A document's interior link to a repo file that is not itself served in-app
 * is rewritten under this (issue #492); with none, such a link is drawn as its text (issue #1380). Unset is the
 * upstream repository: the documents served are the runtime's own, so that is where their links lead.
 */
private fun sourceRepoBase(cxt: KdrCxt): String? {
    val repoUrl = (cxt.getEnvVar(HDOCENV.sourceRepoUrl) ?: HDOCENV.defaultRepoUrl).trim()
    if (repoUrl.isEmpty()) {
        return null
    }
    val branch = cxt.getEnvVar(HDOCENV.sourceRepoBranch)?.trim()?.ifEmpty { null } ?: HDOCENV.defaultBranch
    return "${repoUrl.trimEnd('/')}/blob/$branch"
}

/** Environment variables for linking a served document back to its source repository (issue #492). */
@Suppress("ConstPropertyName")
object HDOCENV {
    /** The branch a source-repo link points at when [sourceRepoBranch] is unset. */
    const val defaultBranch = "main"

    /** The repository a source-repo link points into when [sourceRepoUrl] is unset (issue #1380). */
    const val defaultRepoUrl = "https://github.com/sampwhite/KotlinDynamicRuntime"

    val sourceRepoUrl = EnvVarDef(
        "KDR_SOURCE_REPO_URL", group = ENVGRP.content, defaultDoc = "'$defaultRepoUrl'",
        description = "The web base URL of the source repository that served documents link into, e.g. " +
            "'https://github.com/owner/repo'. A served Markdown document's interior links to repo files that are " +
            "not themselves served in-app are rewritten to '<this>/blob/<branch>/<path>' (issue #492). Unset, it is " +
            "the upstream repository, since the documents served are the runtime's own (issue #1380); a fork that " +
            "serves its own copies sets its own. Set empty, nothing is rewritten, and such a link is drawn as its " +
            "text, since it has nowhere to go from inside the app.",
    )

    val sourceRepoBranch = EnvVarDef(
        "KDR_SOURCE_REPO_BRANCH", group = ENVGRP.content, defaultDoc = "'main'",
        description = "The branch that source-repository document links point at (see KDR_SOURCE_REPO_URL). " +
            "Defaults to 'main'. Has no effect when KDR_SOURCE_REPO_URL is set empty.",
    )
}

/**
 * Instance-config keys for the home layout (backend-only -- the frontend receives the resolved [HFEAT] flags,
 * never these). Defaults live at the read sites in [homeSchema].
 */
@Suppress("ConstPropertyName")
object HCFG {
    const val homeTopBar = "homeTopBar"
    const val homeLeftBar = "homeLeftBar"
    const val homeInlineLinks = "homeInlineLinks"

    /**
     * The id of the document that is the deployment's privacy policy, and of its terms of service (issue #1711): a
     * deployment's own pages, set in its configuration or by a flavor, as the `reference` flavor sets dynamicruntime.org's.
     * Each must name a document a component declares, or the boot is refused ([sitePolicyFaults]). Unset, the deployment
     * has none, and no page links to one.
     */
    const val privacyPolicyDoc = "privacyPolicyDoc"
    const val termsOfServiceDoc = "termsOfServiceDoc"

    /**
     * The id of the document that is the deployment's About page (issue #1769): what the product is and who makes it,
     * linked from every page's footer by its title. Held to a declared document as the site policies are
     * ([sitePolicyFaults]). Unset, the footer links none.
     */
    const val aboutDoc = "aboutDoc"
}

/**
 * The site policies [HCFG.privacyPolicyDoc] and [HCFG.termsOfServiceDoc] name (issue #1711), by the home config field
 * each is sent as, for those the deployment names: what every page's footer links to.
 */
fun sitePolicies(cxt: KdrCxt): Map<String, String> = buildMap {
    cxt.instanceConfig.get(HCFG.privacyPolicyDoc).toOptStr()?.let { put(HFLD.privacyPolicy, it) }
    cxt.instanceConfig.get(HCFG.termsOfServiceDoc).toOptStr()?.let { put(HFLD.termsOfService, it) }
}

/**
 * The deployment's About page [HCFG.aboutDoc] names (issue #1769), by the home config fields it is sent as: its id, and
 * its title, which the footer's link says. Nothing for a deployment that names none.
 */
fun siteAbout(cxt: KdrCxt): Map<String, String> {
    val docId = cxt.instanceConfig.get(HCFG.aboutDoc).toOptStr() ?: return emptyMap()
    val title = MarkdownDocService.declaredDoc(cxt, docId)?.label ?: return emptyMap()
    return mapOf(HFLD.about to docId, HFLD.aboutTitle to title)
}

/**
 * What is wrong with the site policies and About page a deployment names (issues #1711, #1769), read through [config],
 * against [docs], the documents its components declare: each must be one of them, or every page would link to a page
 * that is not there. A deployment's configuration or a flavor's, so a fault refuses the boot.
 */
fun sitePolicyFaults(config: (String) -> Any?, docs: List<MarkdownDocDef>): List<String> {
    val declared = docs.map { it.docId }.toSet()
    return listOf(HCFG.privacyPolicyDoc, HCFG.termsOfServiceDoc, HCFG.aboutDoc).mapNotNull { key ->
        config(key).toOptStr()?.takeIf { it !in declared }?.let { "'$key' names the document '$it', which no component declares." }
    }
}

/**
 * The page widgets reference with Home's document as shipped as its worked example (issue #1794): the `home` file's
 * `page.home`, read from the file itself, so the example cannot part from what Home draws.
 */
fun pageWidgetsReference(): String = pageWidgetsMarkdown(shippedHomeDocument())

/** Home's document as the `home` file ships it, before any overlay; null when the file or the key is absent. */
fun shippedHomeDocument(): String? =
    ContentResources.readText(MarkdownFragmentService.resourceDir, HFRAG.home)?.parseMarkdownFragments()
        ?.get(HFRAG.pageNs)?.get(HFRAG.pageHome)

/**
 * For a caller acting as a guest's user (issue #1993), the guest ID and when the guest expires ([HFLD.guestId],
 * [HFLD.guestExpiresAt]); empty for anyone else. Read off the acting user's row, through the user cache.
 *
 * Theme: #GUEST.
 */
private fun guestState(cxt: KdrCxt): Map<String, Any?> {
    val profile = cxt.userProfile
    if (!profile.isLoggedIn || !profile.isRowBacked) return emptyMap()
    val row = UserService.getOrNull(cxt)?.queryByUserId(cxt, profile.userId) ?: return emptyMap()
    val guestId = guestIdOfAddress(row.primaryId) ?: return emptyMap()
    return buildMap {
        put(HFLD.guestId, guestId)
        GuestAccounts.expiryOf(cxt, row)?.let { put(HFLD.guestExpiresAt, it) }
    }
}
