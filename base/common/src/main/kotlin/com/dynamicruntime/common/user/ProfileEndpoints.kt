package com.dynamicruntime.common.user

import com.dynamicruntime.common.content.UIC
import com.dynamicruntime.common.content.fragmentRefs
import com.dynamicruntime.common.content.uiFragmentsProperty
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.util.defaultDisplayLen
import com.dynamicruntime.common.util.getOptStr
import com.dynamicruntime.common.context.UserProfile
import com.dynamicruntime.common.endpoint.ETAG
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.mail.MailService
import com.dynamicruntime.common.schema.SCT

/**
 * The profile widget-group's endpoints (issue #70). A separate namespace/section from `auth`: the profile
 * page is a *different* group -- login-required, post-authentication account management -- so it gets its own
 * UI-config endpoint and its own `profile` Markdown fragment file, per the per-group endpoint model.
 *
 * The `profile` section is login-gated (see `SectionAccess.userSections`), so these endpoints run with a real
 * authenticated user. Registered by the `common` component.
 */
fun profileSchema(cxt: KdrCxt): SchModule = schemaModule(cxt, "kdr.profile") {
    // UserInfo (declared with UserProfile) is reused for the config state and the clear-password response.
    UserProfile.defineInfoType(this)
    AccountHistory.defineInfoType(this)

    // The profile widget-group's UI config: which fragment file holds its copy, which password features apply
    // to this user, and the user's current info.
    type(ATYPE.profileUiConfig) {
        type = SCT.kObject
        uiFragmentsProperty()
        property(UIC.features, "Which profile features apply to the current user.", required = true) {
            type = SCT.kObject
            property(AFEAT.hasPassword, "Whether the user currently has a password set.", required = true) { type = SCT.boolean }
            property(AFEAT.canSetPassword, "Whether the user may set or change a password.", required = true) { type = SCT.boolean }
            property(AFEAT.codeReadBack, "Whether this caller may read a mailed code back (dev: email is simulated, and the caller has test access).", required = true) { type = SCT.boolean }
        }
        property(UIC.state, "Dynamic state for constructing the profile page.", required = true) {
            type = SCT.kObject
            property(AFLD.userInfo, "The current user's info.", required = true) { ref(UserProfile.infoTypeName) }
            property(AFLD.loginId, "The id this user signs in with, for the password calls.", required = true)
            property(AFLD.account, "The user's registration, previous sign-in, and when their address was proven (issue #1480).", required = true) {
                ref(AccountHistory.infoTypeName)
            }
        }
    }

    // The manifest for building the profile page. Login-required (the `profile` section), so it always runs for
    // a real user; it loads that user's row for the password status, the info, and the user's own history. A
    // session's only (issue #1480): the page's own, and what it says of the person's identity -- whether a password is
    // set, when the address was proven -- is the person's to read, not a program's holding a key an administrator
    // made for their user.
    generalEndpoint(AEP.profileUiConfig, "Returns the config for constructing the profile page.",
        HttpMethod.GET, outputRef = ATYPE.profileUiConfig, tags = setOf(ETAG.frontend), sessionOnly = true) { c, _ ->
        val row = UserService.get(c).queryByUserId(c, c.userProfile.userId)
            ?: throw KdrException("The current user could not be found.", code = EXC.notFound)
        mapOf(
            UIC.fragments to fragmentRefs(c, AFRAG.profile),
            UIC.features to mapOf(
                AFEAT.hasPassword to row.hasPassword,
                // A guest's address takes no mail, so no code can set a password (issue #1995). Theme: #GUEST.
                AFEAT.canSetPassword to !isGuestAddress(row.primaryId),
                // Carried here too (the auth config has it as well): the page enters a code, so it wants the
                // same dev autofill, and a group's config should carry what that group needs.
                AFEAT.codeReadBack to MailService.get(c).readBackOffered(c),
            ),
            // The page needs a login id for the (code-verified) password calls. It is served explicitly rather
            // than reused from the user info's publicName: that is a display name, and only resolves as a login
            // id by coincidence of today's fallback (see AuthUserRow.publicName).
            UIC.state to mapOf(
                AFLD.userInfo to row.toActingProfile(c).toUserInfo(),
                AFLD.loginId to row.primaryId,
                AFLD.account to accountHistoryOf(c, row).toInfo(),
            ),
        )
    }

    // Set the name you are shown under (issue #323). Login-required and session-authorized like the clear-password
    // call below -- a display name is not a credential -- and capped by the schema at the length past which a
    // display would truncate it anyway, so an over-long value is refused by validation rather than by hand.
    generalEndpoint(AEP.profileSetName, "Sets the name the caller is shown under; blank clears it.",
        HttpMethod.POST, outputRef = UserProfile.infoTypeName, inputFields = {
            field(AFLD.name, "The name to be shown under. Blank clears it, falling back to the login email.") {
                maxLength = defaultDisplayLen
            }
        }) { c, req ->
        authHandler(c).setOwnName(c, req.getOptStr(AFLD.name))
    }

    // Opt back out of password login. Login-required (relies on the session, not a verification code); removing
    // a password is a de-escalation, and code login still works afterward.
    generalEndpoint(AEP.profileClearPassword, "Removes the caller's password (opt out of password login).",
        HttpMethod.POST, outputRef = UserProfile.infoTypeName, sessionOnly = true) { c, _ ->
        authHandler(c).removePassword(c)
    }
}

/**
 * The history of [row], the caller's own user (issue #1480): when it was registered, the sign-in before this one, and
 * when its person's address was proven -- the identity's, read for this one user, so nothing about the person's other
 * users is said.
 */
fun accountHistoryOf(cxt: KdrCxt, row: AuthUserRow): AccountHistory = AccountHistory(
    registeredAt = row.registeredAt,
    previousLoggedInAt = row.previousLoggedInAt,
    verifiedAt = UserService.get(cxt).identityOfUser(cxt, row).verifiedAt,
)
