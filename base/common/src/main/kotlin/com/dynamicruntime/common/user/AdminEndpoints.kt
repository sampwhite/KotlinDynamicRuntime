package com.dynamicruntime.common.user

import com.dynamicruntime.common.gedra.SelfServeMail
import com.dynamicruntime.common.gedra.VisitorPrivacy
import com.dynamicruntime.common.gedra.overseenClientField
import com.dynamicruntime.common.gedra.sandboxParentOf
import com.dynamicruntime.common.gedra.isSandboxClient
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.ListPage
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.SchModuleBuilder
import com.dynamicruntime.common.endpoint.defaultListLimit
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.workflow.UserLabelUseReader
import com.dynamicruntime.common.gedra.PlanLimits
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.http.request.RoleLadder
import com.dynamicruntime.common.http.request.SECT
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchTypeBuilder
import com.dynamicruntime.common.util.getOptBool
import com.dynamicruntime.common.util.getReqNonBlankStr
import com.dynamicruntime.common.util.isEmailAddress
import com.dynamicruntime.common.util.normalizeEmail
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toOptInstant
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr

/**
 * The administrator's user-management endpoints: list users, create one, and edit an existing one's roles or
 * enabled state.
 *
 * Access control is the path itself, and this module is built **twice** under two sections (see
 * [scopedUserAdminSchema]): the full-scope `admin` section, which `SectionAccess.adminSections` gates on
 * [ROLE.admin] **and** the [ROLE.allClients] capability (issue #464), and the `clientAdmin` section, gated on
 * [ROLE.admin] alone and confined to the caller's scope. So a handler can assume an authenticated administrator
 * and never repeats the section check -- but it must **not** assume full scope: every read passes
 * `ReadScopeRules.forCaller(c)` (see the listing below), which is what makes the same handler correct on both
 * surfaces. An `allClients` caller is simply unconfined there. Granting the role in the first place is
 * [AdminRules]' job (an auto-admin email domain) or the `GrantRole` command-line script's; from there,
 * [ADEP.userSetRoles] grants it to anyone else.
 *
 * Two self-inflicted foot-guns are refused outright: an admin may not strip their **own** admin role or disable
 * their **own** account. Either would let the last administrator lock the deployment out of its own admin
 * surface, recoverable only by going back to the command-line script. Editing *another* admin is allowed --
 * that is co-equal administration, not a lock-out.
 *
 * Registered by the `common` component.
 */
/** The paths one user-administration surface is served under. */
class UserAdminPaths(
    val users: String,
    val userSearch: String,
    val userCreate: String,
    val userSetRoles: String,
    val userSetEnabled: String,
    val userSetOrg: String,
    val userSetName: String,
    val userInvite: String,
    val userRemind: String,
    val userDelete: String,
    val userSetLabels: String,
    val userLabelSuggestions: String,
    val userIdentity: String,
)

/** The **full-scope** surface: the `admin` section, which requires [ROLE.allClients]. */
fun adminSchema(cxt: KdrCxt): SchModule = userAdminModule(
    cxt, "kdr.${SECT.admin}", published = false,
    UserAdminPaths(
        ADEP.users, ADEP.userSearch, ADEP.userCreate, ADEP.userSetRoles, ADEP.userSetEnabled, ADEP.userSetOrg,
        ADEP.userSetName, ADEP.userInvite, ADEP.userRemind, ADEP.userDelete, ADEP.userSetLabels, ADEP.userLabelSuggestions,
        ADEP.userIdentity,
    ),
)

/**
 * The **scoped** surface: the `clientAdmin` section (renamed from `userAdmin` in issue #466), which requires
 * only [ROLE.admin] and confines every read to `ReadScopeRules.forCaller` (issue #225).
 *
 * The same module built twice rather than a second set of handlers, because the difference between the two
 * surfaces is *who may enter*, not what they do once inside: the scope is derived from the caller's roles, so
 * one handler serves a client-scoped administrator and a full-scope one correctly. Copying the handlers would
 * mean two implementations of the same rules, and the copy is the one that would miss a fix.
 *
 * The one other difference is publication (issue #1483): here, the listing and the calls that create a user and set
 * their roles, labels, enablement, name, and organization are `publicApi`, as what an AI configuring one client's users
 * needs. The `admin` build publishes none, since that section may not be published at all.
 */
fun scopedUserAdminSchema(cxt: KdrCxt): SchModule = userAdminModule(
    cxt, "kdr.${SECT.clientAdmin}", published = true,
    UserAdminPaths(
        UADEP.users, UADEP.userSearch, UADEP.userCreate, UADEP.userSetRoles, UADEP.userSetEnabled, UADEP.userSetOrg,
        UADEP.userSetName, UADEP.userInvite, UADEP.userRemind, UADEP.userDelete, UADEP.userSetLabels, UADEP.userLabelSuggestions,
        UADEP.userIdentity,
    ),
)

private fun userAdminModule(cxt: KdrCxt, namespace: String, published: Boolean, paths: UserAdminPaths): SchModule =
    schemaModule(cxt, namespace) {
    AuthUserRow.defineAdminType(this)

    // --- read ---------------------------------------------------------------

    userReadEndpoints(paths.users, paths.userSearch, published)

    // --- create -------------------------------------------------------------

    generalEndpoint(
        paths.userCreate,
        "Creates a user directly, bypassing self-service email verification.",
        HttpMethod.POST,
        publicApi = published,
        outputRef = ADTY.adminUser,
        inputFields = {
            field(ADF.primaryId, "The new user's primary email address.", required = true)
            field(
                ADF.persona,
                "The new user's persona, frozen at creation: ${PERSONA.defs.joinToString(", ") { "'${it.name}'" }}. " +
                    "Absent, the one the roles imply ('${PERSONA.admin}' for an administrator, else '${PERSONA.member}').",
            ) { for (def in PERSONA.defs) option(def.name, def.label) }
            field(
                ADF.personaSuffix,
                "Distinguishes a further user of the same address, client and persona (a UAT batch: '1', '2', 'A', " +
                    "'B'); up to ${PERSONASUFFIX.maxLength} letters, digits or underscores. Empty for the ordinary user.",
            ) { maxLength = PERSONASUFFIX.maxLength }
            field(
                ADF.roles,
                "Roles to grant; defaults to the persona's own (just '${ROLE.user}' for a member). Only a caller holding " +
                    "'${ROLE.allClients}' may grant '${ROLE.operator}', whose surface is deployment-wide.",
            ) {
                type = SCT.array
                items { type = SCT.string }
            }
            field(ADF.org, "Primary organization for the new user; defaults to the creator's own.")
            overseenClientField(
                ADF.client,
                "Client for the new user; defaults to the creator's own. Naming a different one requires the " +
                    "'${ROLE.allClients}' capability, and it cannot be changed afterward.",
            )
            field(ADF.isEntity, "Whether the new account belongs to a business rather than a person.") { type = SCT.boolean }
            field(ADF.name, "The new account's name: a person's full name, or the business's name.")
            field(ADF.enabled, "Whether the account starts active; defaults to true. False creates it disabled.") {
                type = SCT.boolean
            }
            field(
                ADF.sendInvitation,
                "Whether to mail the invitation; defaults to true. False makes the user and mails nobody: send it later " +
                    "from the Users page. Nothing is sent for a disabled user, or at your own address, either way.",
            ) { type = SCT.boolean }
            // Issues #786, #1481.
            field(
                ADF.labels,
                "Free-form labels the new user starts with. Given, they replace any a recovered disabled user carried " +
                    "(empty clears them); absent, a recovered user keeps its own.",
            ) {
                labelList()
            }
        },
    ) { c, request ->
        // Normalized first (issue #743), so the shape check, the duplicate check and the stored row all see one spelling.
        val primaryId = request.getReqNonBlankStr(ADF.primaryId).normalizeEmail()
        // The address is the login identity and a real destination for verification mail -- so it is checked
        // for shape here rather than taken on faith. The self-service path proves the address by emailing a
        // code; this path skips that, which makes a syntactic check the only thing standing between a typo and
        // a permanent, unreachable account. Same validator the create form runs (base/kernel), so the two agree.
        if (!primaryId.isEmailAddress()) {
            throw KdrException.mkInput("'$primaryId' is not a valid email address.")
        }
        // The persona is frozen at creation and names the roles a user of it starts with (issue #750), and the
        // other way round: roles given without a persona imply one (`PERSONA.defaultFor`). An explicit role
        // list still wins over the persona's defaults, and is checked against what the caller may grant.
        val namedPersona = request[ADF.persona].toOptStr()?.trim()?.ifEmpty { null }
        val personaSuffix = request[ADF.personaSuffix].toOptStr()?.trim() ?: ""
        val givenRoles = request[ADF.roles].toJsonListOfStrings()
        val roles = givenRoles.ifEmpty { PERSONA.def(namedPersona ?: PERSONA.member)?.defaultRoles ?: listOf(ROLE.user) }
        val persona = namedPersona ?: PERSONA.defaultFor(roles)
        requireUsableRoles(c, roles)
        val service = userService(c)
        // A user the administrator creates at their **own** address is an *associated* user -- another of the
        // person's own, registered from the start since the identity is already theirs (issue #750) -- and the
        // key (client, persona, personaSuffix) says which; a duplicate key is refused by `provisionUser`. Any other
        // address -- new, or another person's -- gets a user nobody has claimed yet and an **invitation** to
        // claim it (issue #751): the mailed link is the proof, and accepting registers the user (and verifies
        // a new identity). Guarded on `isRowBacked` like every other read of the actor's row: an env-authed
        // administrator has no row, and asking would send a query after the system user id.
        val ownAddress = c.userProfile.isRowBacked && service.queryByUserId(c, c.userProfile.userId)?.primaryId == primaryId
        // A guest creates users at its own address alone, which mails nobody and stay a guest's, ending with it; and
        // nobody else creates one at a guest's address, which only guest sign-in makes (issue #1993).
        if (!ownAddress) {
            GuestRules.requireNotGuest(c, GuestRules.ACT.createUsers)
            GuestAccounts.requireNotGuestAddress(primaryId)
            // Nor a visitor of a shared demo, whose user at somebody else's address would mail them an invitation, and
            // whose users there are strangers' (issue #2039, #VPRIV).
            VisitorPrivacy.requireMayMail(c, "creating a user at another address")
        }
        // An administrator in `public` administers only their own users (issue #805), so they create only
        // users of their own -- at their own address, which is registered at once and mails nothing. Anything
        // else would let anyone who registers make this deployment mail an invitation to an arbitrary address,
        // and leave them a user they could neither see nor undo.
        if (AdminRules.adminScope(c) == AdminScope.ownIdentity && !ownAddress) {
            throw KdrException.mkInput(
                "In '${CL.public}' you can create users only at your own address -- further users of your own, " +
                    "registered at once. Nothing is sent to any other address.",
            )
        }

        // The new user belongs to the administrator's own client. It was hardcoded to `public`, which a
        // client-scoped administrator would have found absurd: they would create a user they could not then
        // see. For a full-scope administrator this is the same value it always was.
        // Defaults to the creator's own organization for the same reason the client does: a confined
        // administrator creating a user outside their own scope would immediately lose sight of them.
        val org = request[ADF.org].toOptStr()?.trim()?.ifEmpty { null } ?: c.userProfile.org
        requireAssignableOrg(c, org)
        val client = assignableClient(c, request[ADF.client].toOptStr(), "create users in")
        requireNoSandboxAdmin(client, roles)
        // A disabled user under the key is recovered only when the caller administers it (issue #1300): an administrator
        // confined to an organization does not re-enable another organization's user and move it into theirs. Nor one
        // with no organization, which belongs to the whole client: recovering it would stamp the caller's organization
        // on it and take it out of every other organization's view. So a confined administrator recovers only a user
        // already in their own organization.
        val scope = ReadScopeRules.forUserAdmin(c)
        val confinedTo = orgName(c.userProfile.org).takeIf { AdminRules.adminScope(c) != AdminScope.allClients }
        val userId = service.provisionUser(
            c, primaryId, client, roles, org, c.now(),
            persona = persona, personaSuffix = personaSuffix, registered = ownAddress,
            mayRecover = {
                scope.admitsUserRow(it.client, it.org, it.userId, it.identityId) && (confinedTo == null || orgName(it.org) == confinedTo)
            },
        ) { authUserData ->
            // The address and its contact are the identity's (issue #748), which `provisionUser` creates
            // unverified: only a code read from the inbox proves it, and the person's first code login does
            // that. They have no password either; setting one remains their own (code-verified) act.
            // Mirrors the registration path: the name is display copy, neither required nor checked for
            // uniqueness, and set independently of the flag -- a person has a full name just as a business does.
            if (request.getOptBool(ADF.isEntity) == true) {
                authUserData[AD.isEntity] = true
            }
            AuthUserRow.normalizeName(request[ADF.name].toOptStr())?.let { authUserData[AD.name] = it }
        }
        // Honor an explicit request to create the account disabled. insertUser always stamps `enabled = true`
        // (prepForStdExecute does, to revive a disabled placeholder -- issue #48), so "create disabled" cannot
        // ride the insert; it is a follow-up disable through the same durable path the Enabled toggle uses.
        // Defaults to enabled, so a caller that omits the field (every existing one) is unaffected.
        val enabled = request.getOptBool(ADF.enabled) ?: true
        // The labels ride the same follow-up write rather than `provisionUser`'s data map: recovering a disabled
        // user rewrites its data from the row, whose labels would win. Given, they replace whatever a recovered user
        // carried -- an empty list too, since a label can back approval authority (#787) and a re-created user should
        // not come back with one nobody asked for. Written only when that changes something, so a new user given none
        // costs no write. Labels alone are part of the creation, not an edit of it, so they leave the Edited date
        // unstamped.
        val labels = request[ADF.labels]?.let { normalizeUserLabels(it.toJsonListOfStrings()) }
        if (!enabled || labels != null) {
            val row = loadUser(c, userId)
            val relabel = labels != null && labels != row.labels
            if (!enabled || relabel) {
                if (!enabled) row.enabled = false
                if (relabel) row.labels = labels
                service.updateUser(c, row, isEdit = !enabled)
            }
        }
        // Somebody else's user, live: invite them to claim it, unless the administrator said not to (issue #1504). A
        // disabled one waits for its enable, and the administrator sends the invitation then (`userInvite`), as they do
        // for one they held back. A mail that cannot go out (the provider down) does not fail the create -- the user
        // exists, and a retry would only be refused as a duplicate -- it is logged, and the editor offers to send the
        // invitation again.
        var invitationSent = false
        // A self-serve client's administrator, where the deployment holds them to their own mailbox, makes the user but
        // has nothing sent to an address that is not theirs (issue #2044): that person gets in by claiming it.
        if (!ownAddress && enabled && request.getOptBool(ADF.sendInvitation) != false && SelfServeMail.mayMail(c, primaryId)) {
            try {
                authHandler(c).inviteUser(c, loadUser(c, userId))
                invitationSent = true
            } catch (e: KdrException) {
                LogAuth.warn(c) { "User $userId ('$primaryId') was created but its invitation could not be sent: ${e.message}" }
            }
        }
        LogAuth.info(c) {
            "Admin ${c.userProfile.userId} created user $userId ('$primaryId', persona '$persona'" +
                (if (personaSuffix.isEmpty()) "" else ", personaSuffix '$personaSuffix'") + ") with roles $roles" +
                (if (labels.isNullOrEmpty()) "" else ", labels $labels") + (if (!enabled) " (disabled)." else ".")
        }
        loadUser(c, userId).toAdminInfo(c) + (ADF.invitationSent to invitationSent)
    }

    // (Re)send the invitation for a user nobody has claimed (issue #751): a lapsed link, a lost mail, or a
    // user created disabled and enabled since. Refused for a claimed or disabled user, with the reason.
    generalEndpoint(
        paths.userInvite,
        "Sends (or re-sends) the invitation for a user nobody has claimed yet.",
        HttpMethod.POST,
        outputRef = ADTY.adminUser,
        inputFields = { field(ADF.userId, "Id of the unclaimed user to invite.", required = true) { type = SCT.integer } },
    ) { c, request ->
        VisitorPrivacy.requireMayMail(c, "sending an invitation")
        val row = loadEditableUser(c, requireUserId(request))
        SelfServeMail.requireMayMail(c, row.primaryId, "sending an invitation")
        authHandler(c).inviteUser(c, row)
        row.toAdminInfo(c)
    }

    // Remind a claimed user where and how to sign in (issue #1504): the ordinary sign-in page, since an invitation's
    // link would sign in whoever holds the mail. Refused for a user nobody has claimed, or one that could not sign in.
    generalEndpoint(
        paths.userRemind,
        "Mails a claimed user a reminder of where and how to sign in.",
        HttpMethod.POST,
        outputRef = ADTY.adminUser,
        inputFields = { field(ADF.userId, "Id of the claimed user to remind.", required = true) { type = SCT.integer } },
    ) { c, request ->
        VisitorPrivacy.requireMayMail(c, "sending a sign-in reminder")
        val row = loadEditableUser(c, requireUserId(request))
        SelfServeMail.requireMayMail(c, row.primaryId, "sending a sign-in reminder")
        authHandler(c).remindUser(c, row)
        row.toAdminInfo(c)
    }

    // The person behind a user (issue #770): what the editor shows above the editable data. Read through the
    // same user-admin scope as everything else here, so the users listed are only ever ones the caller may
    // administer. The person's own facts -- a proven address, a password, where a login lands -- describe their
    // users in every client, so they are said only where `AdminRules.seesIdentityFacts` (issue #1298): a client
    // administrator learns nothing from this about the person's users in another client.
    type(ADTY.adminIdentity) {
        type = SCT.kObject
        property(ADF.verifiedAt, "When the address was proven (a code or an invitation link); absent while unproven, and $identityFactsNote") { dateTime() }
        property(ADF.hasPassword, "Whether the identity has a password set; $identityFactsNote") { type = SCT.boolean }
        property(ADF.signsInAsUserId, "The user an unnamed login at this address lands on; $identityFactsNote") { type = SCT.integer }
        property(ADF.users, "The identity's users you administer, this one included, lowest id first.", required = true) {
            type = SCT.array
            items { ref(ADTY.adminUser) }
        }
    }
    generalEndpoint(
        paths.userIdentity,
        "The person behind a user: their identity's facts, and the users of it you administer.",
        HttpMethod.GET,
        outputRef = ADTY.adminIdentity,
        inputFields = { field(ADF.userId, "Id of the user whose person to describe.", required = true) { type = SCT.integer } },
    ) { c, request ->
        adminIdentityInfo(c, loadUser(c, requireUserId(request)))
    }

    // --- edit ---------------------------------------------------------------

    generalEndpoint(
        paths.userSetRoles,
        "Replaces a user's roles -- the call that grants or revokes administrator privileges.",
        HttpMethod.POST,
        publicApi = published,
        outputRef = ADTY.adminUser,
        inputFields = {
            field(ADF.userId, "Id of the user to edit.", required = true) { type = SCT.integer }
            field(
                ADF.roles,
                "The complete new set of roles (replaces, not merges). Only a caller holding '${ROLE.allClients}' may " +
                    "grant '${ROLE.operator}', whose surface is deployment-wide; one already held may be kept.",
                required = true,
            ) {
                type = SCT.array
                items { type = SCT.string }
            }
        },
    ) { c, request ->
        val userId = requireUserId(request)
        val roles = request[ADF.roles].toJsonListOfStrings()
        // Loaded before the role checks, so a user outside the caller's scope is a 404 rather than a complaint
        // about roles -- the complaint would confirm the id belongs to somebody.
        val row = loadEditableUser(c, userId)
        // An opened sandbox user acts with the roles of the user it was opened from (issue #1198): set here, they
        // would change nothing it may do.
        if (row.isOpenedSandboxUser) {
            throw KdrException.mkInput(
                "User $userId was opened from outside the sandbox and acts with the roles of the user that opened " +
                    "it; change that user's roles instead.",
            )
        }
        requireUsableRoles(c, roles, row.roles)
        requireNoSandboxAdmin(row.client, roles, row.roles)
        // Nobody may change their **own** standing on the admin surface, in either direction.
        //
        // Downward, it stops the last administrator locking the deployment out of its own admin surface.
        // Upward matters more as the capability narrows: today only an administrator reaches this endpoint, so
        // self-promotion is merely redundant -- but the whole point of AdminRules.canManageUsers is that it will
        // one day admit someone weaker (a client manager, say), and self-promotion is exactly how such a
        // caller would escalate to full administrator. Writing the rule symmetrically now means that widening
        // cannot open the hole later.
        //
        // It covers `allClients` as well as `admin` (issue #225), because the surface now requires the
        // capability: dropping your own is the lock-out this guard already existed to prevent, and it would
        // otherwise slip through as an ordinary "editing my other roles" edit -- a role list is a replacement,
        // so omitting the capability revokes it without ever naming it.
        //
        // A self-update that leaves both *unchanged* is fine -- editing your own other roles is not what this
        // guards.
        val selfProtected = listOf(ROLE.admin, ROLE.allClients).filter {
            roles.contains(it) != row.roles.contains(it)
        }
        if (userId == c.userProfile.userId && selfProtected.isNotEmpty()) {
            throw KdrException.mkInput(
                "You cannot change your own '${selfProtected.joinToString("', '")}' role; " +
                    "have another administrator do it.",
            )
        }
        val previous = row.roles
        row.roles = roles
        userService(c).updateUser(c, row)
        LogAuth.info(c) { "Admin ${c.userProfile.userId} set user $userId roles: $previous -> $roles." }
        row.toAdminInfo(c)
    }

    generalEndpoint(
        paths.userSetEnabled,
        "Enables or disables a user's account (a disabled account cannot log in).",
        HttpMethod.POST,
        publicApi = published,
        outputRef = ADTY.adminUser,
        inputFields = {
            field(ADF.userId, "Id of the user to edit.", required = true) { type = SCT.integer }
            field(ADF.enabled, "Whether the account is active.", required = true) { type = SCT.boolean }
        },
    ) { c, request ->
        val userId = requireUserId(request)
        val enabled = request[ADF.enabled] == true
        if (userId == c.userProfile.userId && !enabled) {
            throw KdrException.mkInput("You cannot disable your own account.")
        }
        val row = loadEditableUser(c, userId)
        // A user coming back counts against the client's plan as a new one does (issue #1109).
        if (enabled && !row.enabled) PlanLimits.requireRoomForUser(c, row.client)
        row.enabled = enabled
        // Re-enabling is an **activation**, not an edit (issue #462): it is the account coming back into
        // being, which is the same event as its creation and the one `activatedAt` records. Disabling is an
        // ordinary administrative change and takes the default, so the two directions are deliberately not
        // symmetric.
        if (enabled) {
            row.activatedAt = c.now()
        }
        userService(c).updateUser(c, row, isEdit = !enabled)
        LogAuth.info(c) { "Admin ${c.userProfile.userId} set user $userId enabled=$enabled." }
        row.toAdminInfo(c)
    }

    // A DELETE on the user resource rather than a POST to a `/delete` path (issue #335): the verb carries the
    // action, so the path does not have to say it twice. Both fields arrive as query params -- a DELETE sends
    // no body -- and are coerced from their string forms by the same input validation every endpoint runs.
    generalEndpoint(
        paths.userDelete,
        "Deletes a user: recoverable (disabled) by default, or -- when permanent -- disabled with the user's " +
            "email and identity obfuscated so the deletion cannot be undone.",
        HttpMethod.DELETE,
        outputRef = ADTY.adminUser,
        inputFields = {
            field(ADF.userId, "Id of the user to delete.", required = true) { type = SCT.integer }
            field(
                ADF.permanent,
                "When true, obfuscate the user's email and clear their stored identity -- not recoverable. " +
                    "Defaults to false, a recoverable disable.",
            ) {
                type = SCT.boolean
            }
        },
    ) { c, request ->
        val userId = requireUserId(request)
        val permanent = request[ADF.permanent] == true
        // The same self-protection the disable toggle has, and it matters more here: a permanent self-delete
        // would obfuscate the acting administrator out of their own account irrecoverably.
        if (userId == c.userProfile.userId) {
            throw KdrException.mkInput("You cannot delete your own account.")
        }
        val row = loadEditableUser(c, userId)
        val result = userService(c).deleteUser(c, row, permanent)
        LogAuth.info(c) { "Admin ${c.userProfile.userId} deleted user $userId (permanent=$permanent)." }
        result.toAdminInfo(c)
    }

    generalEndpoint(
        paths.userSetOrg,
        "Sets or clears a user's primary organization within their client.",
        HttpMethod.POST,
        publicApi = published,
        outputRef = ADTY.adminUser,
        inputFields = {
            field(ADF.userId, "Id of the user to edit.", required = true) { type = SCT.integer }
            field(ADF.org, "The organization to assign; omit or send empty to clear it.")
        },
    ) { c, request ->
        val userId = requireUserId(request)
        val org = request[ADF.org].toOptStr()?.trim()?.ifEmpty { null }
        requireAssignableOrg(c, org)
        val row = loadEditableUser(c, userId)
        // An opened sandbox user's organization is its opener's (issue #1196): set here, it would be overwritten at
        // the next opening, and would never have been what the user acts in.
        if (row.isOpenedSandboxUser) {
            throw KdrException.mkInput(
                "User $userId was opened from outside the sandbox and is in the organization of the user that opened " +
                    "it; set that user's organization instead.",
            )
        }
        val previous = row.org
        row.org = org
        userService(c).updateUser(c, row)
        userService(c).followOpenerOrg(c, row)
        LogAuth.info(c) { "Admin ${c.userProfile.userId} set user $userId org: $previous -> $org." }
        row.toAdminInfo(c)
    }

    generalEndpoint(
        paths.userSetName,
        "Sets a user's name, and whether the account is a business rather than a person.",
        HttpMethod.POST,
        publicApi = published,
        outputRef = ADTY.adminUser,
        inputFields = {
            field(ADF.userId, "Id of the user to edit.", required = true) { type = SCT.integer }
            field(ADF.isEntity, "Whether this account belongs to a business rather than a person.") { type = SCT.boolean }
            field(ADF.name, "The account's name; omit or send empty to leave it unnamed.")
        },
    ) { c, request ->
        val userId = requireUserId(request)
        val isEntity = request.getOptBool(ADF.isEntity) == true
        val row = loadEditableUser(c, userId)
        row.isEntity = isEntity
        // The name is kept across a change of the flag rather than cleared with it: a personal account has a
        // full name just as a business has a business name, so clearing `isEntity` reclassifies the name
        // instead of discarding it. Sending an empty name is still how a caller unsets it.
        val name = request[ADF.name].toOptStr()
        // A name withheld from the caller, being an address (issue #2039, #VPRIV), reads as none, so none sent back keeps it.
        val withheld = row.name != null && VisitorPrivacy.shownProfileName(c, row) == null
        if (!withheld || !name.isNullOrBlank()) row.name = name // the row normalizes
        userService(c).updateUser(c, row)
        LogAuth.info(c) { "Admin ${c.userProfile.userId} set user $userId name/isEntity=$isEntity." }
        row.toAdminInfo(c)
    }

    // --- labels (issue #786) --------------------------------------------------

    generalEndpoint(
        paths.userSetLabels,
        "Replaces a user's free-form labels -- what a workflow can test for (a reviewer, say). Labels grant nothing.",
        HttpMethod.POST,
        publicApi = published,
        outputRef = ADTY.adminUser,
        inputFields = {
            field(ADF.userId, "Id of the user to edit.", required = true) { type = SCT.integer }
            field(ADF.labels, "The complete new set of labels (replaces, not merges); empty to clear them.", required = true) {
                labelList()
            }
        },
    ) { c, request ->
        val userId = requireUserId(request)
        // Loaded first, so a user outside the caller's scope is a 404; the section gate already made the caller an
        // administrator.
        //
        // An administrator **may** label themselves -- deliberately, not by omission. A label grants nothing on any
        // surface, so there is no escalation here to guard, which is what setRoles' self-edit rule prevents. Where a
        // label backs approval authority, the approve endpoint (#787) settles the second-person question itself: it
        // refuses whoever owns the form -- in production any user of the owner's identity -- so a self-labeled
        // reviewer may approve colleagues' forms but never their own. A guard here would only move the question,
        // since another administrator could apply the label.
        val row = loadEditableUser(c, userId)
        val previous = row.labels
        row.labels = request[ADF.labels].toJsonListOfStrings() // the row normalizes
        userService(c).updateUser(c, row)
        LogAuth.info(c) { "Admin ${c.userProfile.userId} set user $userId labels: $previous -> ${row.labels}." }
        row.toAdminInfo(c)
    }

    generalEndpoint(
        paths.userLabelSuggestions,
        "The user labels a client suggests, and those its users already carry -- what a label editor offers. " +
            "Suggestions only: any label may be applied.",
        HttpMethod.GET,
        outputRef = ADTY.labelSuggestions,
        inputFields = {
            overseenClientField(ADF.client, "The client whose suggestions to read; the caller's own when absent.")
        },
    ) { c, request ->
        // The same rule as naming a client on create: your own, or any present one with `allClients`.
        val client = assignableClient(c, request[ADF.client].toOptStr(), "read the label suggestions of")
        val def = ClientService.get(c).present(client)
        val suggested = def?.userLabels ?: emptyList()
        val scope = ReadScopeRules.forUserAdmin(c)
        // What each suggested label does (issue #1658): the client's configuration's uses of it, and who carries it.
        val uses = UserLabelUseReader.usesByLabel(c, client)
        val carriers = userService(c).labelCarriers(c, client, scope)
        mapOf(
            ADF.client to client,
            ADF.labels to suggested,
            ADF.labelsInUse to userService(c).labelsInUse(c, client, scope),
            ULU.details to suggested.map { label ->
                UserLabelDetail(label, uses[label].orEmpty(), carriers[label] ?: 0, def?.userLabelNotes?.get(label)).toJsonMap()
            },
        )
    }

    type(ADTY.labelSuggestions) {
        type = SCT.kObject
        description = "A client's suggested user labels, and the labels its users already carry."
        property(ADF.client, "The client the suggestions belong to.", required = true)
        property(ADF.labels, "The suggested labels, in the client's order.", required = true) {
            type = SCT.array
            items { type = SCT.string }
        }
        property(
            ADF.labelsInUse,
            "The labels the client's active users carry (those the caller can see), alphabetically. Unlike the " +
                "suggestions, not what a workflow may name.",
            required = true,
        ) {
            type = SCT.array
            items { type = SCT.string }
        }
        property(
            ULU.details,
            "Each suggested label in the client's order, with what the client's configuration does with it and how many of " +
                "its active users carry it (issue #1658).",
            required = true,
        ) {
            type = SCT.array
            items { ref(ADTY.labelDetail) }
        }
    }

    type(ADTY.labelDetail) {
        type = SCT.kObject
        description = "A label a client suggests: what its configuration does with it, and how many users carry it (issue #1658)."
        property(ULU.label, "The label.", required = true)
        property(ULU.note, "The client's own sentence about who should carry it (issue #1660); absent when it wrote none.")
        property(
            ULU.uses,
            "What the client's configuration does with it: its turned-on workflows, in workflow and task order, then its " +
                "form types, traits, and menu, and the client's facts it gives. Empty when nothing names it.",
            required = true,
        ) {
            type = SCT.array
            items { ref(ADTY.labelUse) }
        }
        property(
            ULU.carriers,
            "How many of the client's active users carry it, exactly as written, among those the caller sees.",
            required = true,
        ) { type = SCT.integer }
    }

    type(ADTY.labelUse) {
        type = SCT.kObject
        description = "One thing a client's configuration does with a user label (issue #1658)."
        property(
            ULU.kind,
            "What a holder can do. `approves` or `saves`: a fact the label gives, by a task's userHasLabel or as the " +
                "client's own, helps meet the task's approval rule or its rule for who may save; `blocks`: one of those " +
                "rules holds against it; `tests`: it only changes what the task shows. `sees`: the workflow is restricted to " +
                "holders of its labels. `assigned`: a task's ctaFilterByUser reads a user field requiring it, so a holder may be " +
                "assigned the task. And for one of the client's own facts (issue #2082), `overrides`: it helps meet a lock's " +
                "overrideWhen; `setsType`: a form type's setWhen; `reads`: a trait's readWhen; `menu`: a menu entry's condition; " +
                "`gives`: the fact itself.",
            required = true,
        ) { options(UserLabelUseKind.entries) }
        property(ULU.workflowId, "For a workflow's use: the workflow. Absent for `setsType`, `reads`, `menu`, and `gives`.")
        property(ULU.workflowLabel, "For a workflow's use: its label, as the client's page shows it.")
        property(ULU.taskId, "For a task's use: the task.")
        property(ULU.taskLabel, "For a task's use: the task's label, as the client's page shows it.")
        property(ULU.cfact, "The fact of a holder's the use is made of, for a kind a fact makes.")
        property(
            ULU.subject,
            "What the use is of, as the client's page names it: the trait (`overrides`, `reads`), the form type, or the menu entry.",
        )
        property(
            ULU.otherWays,
            "True when the same can be allowed to a user with no label, so a user without this one may still be able to. " +
                "Absent otherwise.",
        ) { type = SCT.boolean }
        property(
            ULU.otherLabels,
            "The other labels that can allow the same without this one, when a user with no label cannot have it. Absent when none.",
        ) {
            type = SCT.array
            items { type = SCT.string }
        }
        property(
            ULU.condition,
            "For a use that holds only for some forms, which ones: `Region is Southwest`, for a label a user field's " +
                $$"template (`region-${region}`) comes to when the form's region is the Southwest (issue #1937).",
        )
    }
}

/**
 * The user reads -- the newest-first listing at [usersPath] and the cache search at [searchPath] -- shared by every
 * surface that reads users: the administrator's (`admin`, `clientAdmin`) and the editor's read-only directory
 * (`clientDirectory`, issue #1432). One definition, so the two cannot drift: what an editor reads is what an
 * administrator reads, confined the same way, by `ReadScopeRules.forUserAdmin`.
 */
private fun SchModuleBuilder.userReadEndpoints(usersPath: String, searchPath: String, published: Boolean = false) {
    listEndpoint(
        usersPath,
        "Lists users, newest first, optionally filtered by a search term over email, username, and name.",
        publicApi = published,
        outputRef = ADTY.adminUser,
        hasMore = true,
        inputFields = {
            field(ADF.search, "Case-insensitive substring to match against the email, username, or name.")
        },
    ) { c, request ->
        val limit = (request[EP.limit] as? Number)?.toInt() ?: defaultListLimit
        // listUsers trims to the page and reports the whole-set total (issue #499), so a truncated listing says
        // how many there are. Only the page is mapped to admin info.
        // A visitor of a shared demo finds nobody by an address they may not see (issue #2039).
        val page = userService(c).listUsers(
            c, request[ADF.search].toOptStr(), limit, ReadScopeRules.forUserAdmin(c),
        ) { VisitorPrivacy.hidesAddressOf(c, it) }
        ListPage(page.rows.map { it.toAdminInfo(c) }, numAvailable = page.numAvailable, hasMore = page.numAvailable > limit)
    }

    // A richer search than the plain listing above: brute force over the user cache (issue #411), with a
    // per-field filter, a sort, and a fairly large default cap. Active users only -- the cache holds enabled
    // rows -- so the newest-first listing above stays the way to reach a disabled or deleted account.
    listEndpoint(
        searchPath,
        "Searches active users over the in-memory cache -- email and name substrings, client, persona, roles, labels, " +
            "and date ranges -- sorted by most of those fields (default: newest first). Returns up to " +
            "'${USF.defaultLimit}'.",
        outputRef = ADTY.adminUser,
        hasMore = true,
        hasNumAvailable = true,
        // The list builder's auto-appended `limit` defaults to ${defaultListLimit}; this search wants a far
        // larger default, so it is declared here and the auto one suppressed.
        noLimit = true,
        inputFields = {
            field(
                EI.q,
                "Free text matched against email, name, username, persona, persona suffix, or label at once (any of " +
                    "them, case-insensitive substring) -- one box for finding a user however you remember them.",
            ) { emptyIsAbsent = true }
            field(USF.email, "Case-insensitive substring to match against the email address.")
            field(USF.name, "Case-insensitive substring to match against the account's real-world name or its username.")
            field(USF.publicName, "Case-insensitive substring to match against the public name (username or email).")
            field(
                USF.client,
                "Exact client id to confine to. Only meaningful to an '${ROLE.allClients}' caller; anyone " +
                    "else is already confined to their own client.",
            )
            field(USF.persona, "The persona to match exactly (case-insensitive); the free text 'q' also finds the personaSuffix.")
            field(USF.roles, "A role to match exactly (case-insensitive) against any one of the roles the user holds.")
            field(USF.labels, "A label to match exactly (case-insensitive) against any one of the user's labels.")
            // One pair per date attribute, generated from the registry (issue #462) rather than written out:
            // the keys and the wording both follow the root, so adding a date adds its range with them.
            for (date in userDateFields) {
                field(date.keys.after, "Only users ${date.keys.phrase} at or after this time (ISO-8601).") { dateTime() }
                field(date.keys.before, "Only users ${date.keys.phrase} at or before this time (ISO-8601).") { dateTime() }
            }
            field(
                USF.sortBy,
                "Which attribute to sort by: ${userSearchFields.joinToString(", ") { "'${it.name}'" }}. " +
                    "Defaults to '${USF.updatedAt}'.",
            )
            field(USF.descending, "Sort descending (newest / Z-A first). Defaults to true.") {
                type = SCT.boolean
            }
            field(EP.limit, "The maximum number of users to return; defaults to '${USF.defaultLimit}'.") {
                type = SCT.integer
                default = USF.defaultLimit
                // `?limit=` (empty) reads as no limit given rather than a 400, matching the auto-appended one.
                emptyIsAbsent = true
            }
        },
    ) { c, request ->
        val criteria = parseUserSearch(request)
        val page = userService(c).searchUsers(c, criteria, ReadScopeRules.forUserAdmin(c)) { VisitorPrivacy.hidesAddressOf(c, it) }
        ListPage(
            page.rows.map { it.toAdminInfo(c) },
            numAvailable = page.numAvailable,
            hasMore = page.rows.size < page.numAvailable,
        )
    }

}

/**
 * The **read-only user directory** (issue #1432): the `clientDirectory` section, which requires [ROLE.editor] -- which an
 * administrator holds by implication -- and serves the user reads alone ([userReadEndpoints]), confined by scope. An
 * editor sees the users of its client here; nothing in the section creates, edits, labels, or deletes one.
 */
fun userDirectorySchema(cxt: KdrCxt): SchModule = schemaModule(cxt, "kdr.${SECT.clientDirectory}") {
    AuthUserRow.defineAdminType(this)
    userReadEndpoints(CDEP.users, CDEP.userSearch)
}

/**
 * The client an administrator may name: [named] when the caller may say so, and their own otherwise. Asked by
 * create (which client a new user belongs to, issue #352) and by the label-suggestions read (whose suggestions to
 * show, issue #786); [action] is the verb phrase the refusal uses, so each caller's message says what was refused.
 *
 * Two refusals, and they are different questions. Naming a client **other than your own** takes
 * [ROLE.allClients] -- a client-scoped administrator creating a user elsewhere would immediately lose sight of
 * them, which is the same reason the organization defaults the way it does. And any named client has to be one
 * this node **carries**, since a user in a client that is not present cannot get in.
 *
 * There is no set-client call to match the create case, and there should not be: a user's content carries their
 * client both in the `client` column and inside every `GedraId`, so moving one would strand it. Create is the only
 * point at which a user's client is answerable, which is why the console offers the choice only there.
 */
private fun assignableClient(cxt: KdrCxt, named: String?, action: String): String {
    val own = cxt.userProfile.client
    val client = named?.trim()?.ifEmpty { null } ?: return own
    if (client == own) {
        return own
    }
    if (AdminRules.adminScope(cxt) != AdminScope.allClients) {
        throw KdrException.mkInput(
            "You may only $action your own client ('$own'); naming another takes the " +
                "'${ROLE.allClients}' capability.",
        )
    }
    val clients = ClientService.get(cxt)
    if (!clients.isPresent(client)) {
        throw KdrException.mkInput(
            "There is no client '$client' on this node. The clients present here are " +
                "${clients.presentClients.joinToString(", ") { it.clientId }}.",
        )
    }
    return client
}

/**
 * Guards the organization an administrator is assigning: one confined to an organization may only ever assign
 * **that** organization (issue #225).
 *
 * Both other answers would be an escalation of a kind. A *different* organization moves the user out of the
 * caller's own scope -- they would be editing somebody into invisibility. **Clearing** it is subtler and
 * worse: a row with no organization is visible to the whole client under the lenient rule, so clearing one
 * widens that user's reach beyond the caller's own. Applied to the caller themselves it is the escape hatch
 * from confinement altogether, which is why this needs no separate self-check.
 *
 * An administrator not confined to an organization -- most of them -- may assign anything, including
 * nothing.
 */
private fun requireAssignableOrg(cxt: KdrCxt, org: String?) {
    val actingOrg = cxt.userProfile.org ?: return
    if (AdminRules.adminScope(cxt) == AdminScope.allClients) return
    if (org != actingOrg) {
        throw KdrException.mkInput(
            "You can only assign the '$actingOrg' organization; you are confined to it.",
        )
    }
}

/**
 * The wire shape of a user's label list (issues #786, #1481), on create and on replace alike. Not bound to the client's
 * suggestions: labels are free-form by design, and the suggestion list is what a label editor *offers* (see
 * `userLabelSuggestions`), not what it permits. Bounded, though: labels are free text on the user row, which every node
 * holds in its user cache. And a real array only -- no coercing a string, which would comma-split it and make a comma
 * unsendable.
 */
private fun SchTypeBuilder.labelList() {
    type = SCT.array
    allowCoerce = false
    maxItems = ULIM.maxLabels
    items {
        type = SCT.string
        maxLength = ULIM.maxLabelLength
    }
}

private fun userService(cxt: KdrCxt): UserService = UserService.get(cxt)

/** An organization as compared (issue #1300): an empty or blank one is no organization, the same as an absent one. */
private fun orgName(org: String?): String? = org?.trim()?.ifEmpty { null }

/** What the identity view's facts say of when they are given ([AdminRules.seesIdentityFacts]). */
private const val identityFactsNote = "only for a caller who sees every client, or about their own identity."

/**
 * The person behind [user] as the caller may see them (issue #770): the identity's own facts, and those of its
 * users the caller's user-admin scope admits. Tombstones are left out -- a permanently deleted user is nobody's
 * any more. The identity's facts are given only where [AdminRules.seesIdentityFacts] (issue #1298): to a caller
 * who sees every client, or about their own identity -- decided by who asks, so their absence says nothing about
 * the person. [ADF.signsInAsUserId] is given, besides, only when it names an admitted user, which the editor can
 * show: one of the caller's own outside their reach is theirs to know already.
 */
private fun adminIdentityInfo(cxt: KdrCxt, user: AuthUserRow): Map<String, Any?> {
    val service = userService(cxt)
    val scope = ReadScopeRules.forUserAdmin(cxt)
    val identity = service.identityOfUser(cxt, user)
    val admitted = service.usersOfIdentity(cxt, identity.identityId)
        .filter { !it.isDeleted && scope.admitsUserRow(it.client, it.org, it.userId, it.identityId) }
    return buildMap {
        if (AdminRules.seesIdentityFacts(cxt, identity.identityId)) {
            identity.verifiedAt?.let { put(ADF.verifiedAt, it) }
            put(ADF.hasPassword, identity.hasPassword)
            service.registeredDefaultOf(cxt, identity)?.userId?.takeIf { id -> admitted.any { it.userId == id } }
                ?.let { put(ADF.signsInAsUserId, it) }
        }
        put(ADF.users, admitted.map { it.toAdminInfo(cxt) })
    }
}

/**
 * Loads a user by id, or a 404 -- **within the caller's administration scope** (issue #225). A user in
 * another client is reported as absent rather than forbidden, so a scoped administrator cannot use this
 * endpoint to discover that an id belongs to somebody in a client they cannot see.
 */
private fun loadUser(cxt: KdrCxt, userId: Long): AuthUserRow =
    userService(cxt).queryAdministrableUser(cxt, userId, ReadScopeRules.forUserAdmin(cxt))
        ?: throw KdrException("No user with id $userId.", code = EXC.notFound)

/**
 * Loads a user for an **edit**, refusing a permanently-deleted tombstone: its identity is obfuscated, and there
 * is nothing left to administer -- re-enabling, renaming, or re-deleting one would either resurrect an account
 * meant to be gone or write to a hollowed-out row. The single gate every mutating handler passes
 * through, so the UI's read-only treatment is a convenience over an enforced rule, not the rule itself.
 */
private fun loadEditableUser(cxt: KdrCxt, userId: Long): AuthUserRow {
    val row = loadUser(cxt, userId)
    if (row.isDeleted) {
        throw KdrException.mkInput("User $userId was permanently deleted and can no longer be edited.")
    }
    return row
}

/** Reads the required numeric user id. */
private fun requireUserId(request: Map<String, Any?>): Long =
    request[ADF.userId].toOptLong() ?: throw KdrException.mkInput("A numeric '${ADF.userId}' is required.")

/**
 * Builds a [UserSearchCriteria] from the cache-search request (issue #411). The text terms are collected only
 * when non-blank -- a blank one is "no filter", not "match everything" -- and an unknown [USF.sortBy] is
 * rejected outright rather than silently falling back, so a typo in the sort field is a clear 400 instead of a
 * list ordered by something other than what was asked for.
 */
private fun parseUserSearch(request: Map<String, Any?>): UserSearchCriteria {
    // Only the text-searchable fields, keyed by their own names so `searchUserRows` can resolve each back to
    // its field. A field with no term is simply absent.
    val textTerms = buildMap {
        for (field in userSearchFields) {
            if (field.textsOf == null) continue
            request[field.name].toOptStr()?.trim()?.ifEmpty { null }?.let { put(field.name, it) }
        }
    }
    val sortBy = request[USF.sortBy].toOptStr()?.trim()?.ifEmpty { null }
    if (sortBy != null && !userSearchFieldsByName.containsKey(sortBy)) {
        throw KdrException.mkInput(
            "Unknown sort field '$sortBy'; expected one of ${userSearchFields.joinToString(", ") { "'${it.name}'" }}.",
        )
    }
    // The date ranges the caller asked for, keyed by root. A range with neither end is dropped rather than
    // carried as an empty filter, so `dateRanges` holds only what was actually constrained -- the same rule
    // the text terms follow.
    val dateRanges = buildMap {
        for (date in userDateFields) {
            val range = InstantRange(request[date.keys.after].toOptInstant(), request[date.keys.before].toOptInstant())
            if (!range.isEmpty) put(date.keys.root, range)
        }
    }
    return UserSearchCriteria(
        textTerms = textTerms,
        anyText = request[EI.q].toOptStr()?.trim()?.ifEmpty { null },
        dateRanges = dateRanges,
        sortBy = sortBy ?: USF.updatedAt,
        descending = request.getOptBool(USF.descending) ?: true,
        // Floored at 0: a negative limit would otherwise reach `List.take`, which throws -- surfacing as a 500
        // rather than the harmless empty page a nonsensical `?limit=-1` should get. Zero is left as a valid
        // "just tell me the count" request (the matched total still comes back in numAvailable).
        limit = ((request[EP.limit] as? Number)?.toInt() ?: USF.defaultLimit).coerceAtLeast(0),
    )
}

/**
 * Refuses giving `admin` to a user of a sandbox [client] (issue #929): there it is never a grant. An administrator
 * of the parent becomes one in its sandbox by opening it, and a sandbox's own user holding `admin` acts with it
 * only for a person who is an administrator outside -- and with nothing at all for one who is nobody in the parent
 * (`SandboxAccess`). Nor, beside `admin`, another level (issue #1199): on such a user one takes effect only while
 * the person's user outside holds it, so granting it here would save and change nothing. Like
 * [requireUsableRoles], a check on *adding*: a role list sent back unchanged passes.
 *
 * Theme: #SBXAU.
 */
private fun requireNoSandboxAdmin(client: String, roles: List<String>, current: List<String> = emptyList()) {
    if (!isSandboxClient(client) || ROLE.admin !in roles) return
    if (ROLE.admin !in current) {
        throw KdrException.mkInput(
            "'${ROLE.admin}' is not granted in a sandbox: an administrator of '${sandboxParentOf(client)}' becomes " +
                "one here by opening the sandbox.",
        )
    }
    val added = roles.filter { it !in current && it != ROLE.user && RoleLadder.rankOf(it) != null }
    if (added.isNotEmpty()) {
        throw KdrException.mkInput(
            "'${added.first()}' is not granted beside '${ROLE.admin}' in a sandbox: it takes effect there only while " +
                "the person's user in '${sandboxParentOf(client)}' holds it.",
        )
    }
}

/**
 * Guards a supplied role set: no blanks, and [ROLE.user] must be present. Role *names* are deliberately not
 * restricted to a known list -- roles are dynamic model values (the code guide's string-constant rule), and a
 * deployment will add its own. But a user without [ROLE.user] cannot log in at all (`requireUsableForLogin`),
 * so silently creating one is never what an administrator meant.
 */
private fun requireUsableRoles(cxt: KdrCxt, roles: List<String>, current: List<String> = emptyList()) {
    // Anti-escalation: a role set may not hand out reach the granter does not have, or a client-scoped
    // administrator could promote someone in their own client to see every client -- and then act through
    // them. The general rule is "you cannot grant reach you do not hold".
    //
    // It is a check on *adding*, not on the resulting set. A role list replaces rather than merges, so an
    // administrator editing somebody who already holds the role sends it back unchanged -- and judging the
    // result alone would refuse that, meaning a scoped administrator could never touch such a user at all, for
    // a reason ("you cannot grant") that has nothing to do with what they were changing. [current] is empty on
    // a create, where every role in the list is by definition being added.
    if (ROLE.allClients in roles && ROLE.allClients !in current && ROLE.allClients !in cxt.userProfile.roles) {
        throw KdrException.mkInput("You cannot grant the '${ROLE.allClients}' capability; you do not hold it.")
    }
    // The operator *level*, since #464. The operator surface is deployment-wide -- it requires `allClients` as
    // well as the rung -- so a granter who cannot reach it (one without `allClients`, i.e., a client-scoped
    // administrator) may not confer it. Without this they could grant the rung and produce a role set that
    // does nothing -- an operator with no `allClients` reaches no operator endpoint -- with nothing to say why.
    // The gate on the section already makes it *safe*; this makes the refusal *legible*, at the grant.
    if (ROLE.operator in roles && ROLE.operator !in current && ROLE.allClients !in cxt.userProfile.roles) {
        throw KdrException.mkInput(
            "You cannot grant the '${ROLE.operator}' role; the operator surface is deployment-wide and " +
                "requires the '${ROLE.allClients}' capability, which you do not hold.",
        )
    }
    if (roles.any { it.isBlank() }) {
        throw KdrException.mkInput("Role names cannot be blank.")
    }
    if (!roles.contains(ROLE.user)) {
        throw KdrException.mkInput("The '${ROLE.user}' role is required; without it the account cannot log in.")
    }
}
