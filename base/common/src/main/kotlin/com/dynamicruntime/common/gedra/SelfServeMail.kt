package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.user.AdminRules
import com.dynamicruntime.common.user.AdminScope
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.isSameMailbox

/** [SelfServeMail]'s names. Each name matches its value. */
@Suppress("ConstPropertyName")
object SSML {
    /**
     * The instance-config key that holds a self-serve client's administrators to mailing their own mailbox alone (issue
     * #2044), set by the `reference` flavor: anyone may make such a client, so without it anyone could make this site
     * mail an address they name.
     */
    const val ownAddressOnlyKey = "selfServeOwnAddressOnly"
}

/**
 * Whom a self-serve client's administrator may have this site mail (issue #2044).
 *
 * Anyone may register and make a self-serve client (issue #1113), and is its administrator. Where the deployment holds
 * those clients to their own mailbox ([SSML.ownAddressOnlyKey], the `reference` flavor), such an administrator --
 * acting in their client or its sandbox -- **makes the site mail nobody but themselves**:
 * - **Users at any address** they may still make, for a team: a user at somebody else's address is made unclaimed, and
 *   **nothing is sent** to it. That person gets in by claiming it (the claim page), whose code is mailed to them only
 *   when they ask for it there.
 * - **Invitations and sign-in reminders** go only to the administrator's own mailbox ([isSameMailbox]): their own
 *   address or a `+` form of it, as the walk-through's invitation does.
 *
 * The deployment's own people are untouched: an administrator of every client (`allClients`), and a session with env
 * auth, who may already become anyone.
 */
object SelfServeMail {
    /** Whether the caller on [cxt] is held to their own mailbox: a self-serve client's administrator, where it applies. */
    fun appliesTo(cxt: KdrCxt): Boolean {
        if (cxt.instanceConfig.get(SSML.ownAddressOnlyKey) != true || cxt.isEnvAuthEffective) return false
        if (AdminRules.adminScope(cxt) == AdminScope.allClients) return false
        val client = cxt.userProfile.client
        return isSelfServeClient(sandboxParentOf(client) ?: client)
    }

    /** Whether the caller on [cxt] may have the site mail [address]: anyone, unless [appliesTo], then only their own. */
    fun mayMail(cxt: KdrCxt, address: String): Boolean {
        if (!appliesTo(cxt)) return true
        val own = UserService.get(cxt).queryByUserId(cxt, cxt.userProfile.userId)?.primaryId ?: return false
        return isSameMailbox(own, address)
    }

    /** Refuses [what], a mail to [address], where the caller may not have the site mail it ([mayMail]). */
    fun requireMayMail(cxt: KdrCxt, address: String, what: String) {
        if (mayMail(cxt, address)) return
        throw KdrException(
            "In a client of your own on this site, the site mails only your own address, or a + form of it. So $what is " +
                "refused. A person you made a user for gets in by claiming it, at the site's claim page.",
            code = EXC.notAuthorized,
        )
    }
}
