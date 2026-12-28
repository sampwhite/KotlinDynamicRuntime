package com.dynamicruntime.common.user

import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.exception.KdrMsg
import kotlin.random.Random
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * Guest accounts (issue #1993): a visitor signs in with a guest ID they choose, and gives no email. The ID is the whole
 * credential -- no password, no mail -- so anyone who types it gets the account, which suits a deployment whose
 * accounts are disposable, such as a reference instance. A person who wants an account to themselves registers with
 * their email, as before; a deployment holding anything real leaves guests off, as they are by default.
 *
 * A guest is an ordinary `public` user at the address `guest-<id>@guest.invalid` (`GUEST`, in the kernel), carrying two
 * flags in its auth data: that guest sign-in made it ([AuthUserRow.isGuestUser]), and when it expires
 * ([AuthUserRow.guestExpiresAt]), a fixed [days] after it was made. It starts with a plain name made for other people to
 * see, such as `Guest 4821` ([newName], issue #2146), which has nothing to do with its ID and stays its name whenever it
 * has none of its own ([AuthUserRow.guestName]); the ID is shown to the guest alone. Signing in again never moves that date.
 * **Expiring deletes nothing**: from then on the guest's sign-in is refused and its sessions are over, and the account,
 * what it made, and its ID stay until the deployment is reset, as a reference instance is every month. Deleting guests
 * on their date is deferred work (`deferred-work.md`, "When guests run on a deployment that isn't reset"). Whether a user is a guest's is its **address** ([isGuestAddress]), so a further user the guest
 * makes -- in a client of its own -- is a guest's as well, and refused what a guest is ([GuestRules]).
 *
 * The settings, all off or bounded by default: [signInEnvVar] offers it, [daysEnvVar] says how long a guest lasts,
 * [dailyMaxEnvVar] bounds how many this node makes a day, and [newPerAddressMaxEnvVar] and [signInPerAddressMaxEnvVar]
 * bound what one internet address may do, which a deployment raises for a group sharing one (issue #2147). The sign-in
 * itself is `AuthFormHandler.signInAsGuest`.
 *
 * Theme: #GUEST.
 */
@Suppress("ConstPropertyName")
object GuestAccounts {
    /** How many days a guest lasts when [daysEnvVar] is unset. */
    const val defaultDays = 30

    /** How many guests a node makes a day when [dailyMaxEnvVar] is unset. */
    const val defaultDailyMax = 200

    /** How many new guests one internet address may make in an hour when [newPerAddressMaxEnvVar] is unset. */
    const val defaultNewPerAddressMax = 3

    /** How many guest sign-ins one internet address may make in 15 minutes when [signInPerAddressMaxEnvVar] is unset. */
    const val defaultSignInPerAddressMax = 20

    /** Env var offering guest sign-in. */
    val signInEnvVar = EnvVarDef(
        "KDR_GUEST_SIGN_IN", group = ENVGRP.application, defaultDoc = "false",
        description = "Offers **guest accounts** (issue #1993): a visitor signs in with a guest ID they choose, and no " +
            "email. The ID is the whole credential, so anyone who types it gets that account -- for a deployment whose " +
            "accounts are disposable, such as a reference instance. A guest expires " +
            "`KDR_GUEST_DAYS` after it was made, when its sign-in and sessions end (nothing is deleted), and may not invite or remind people, create users at other addresses, " +
            "have API keys, or attach files to forms. On a public test deployment a guest may sign in even where " +
            "`KDR_PUBLIC_SIGN_IN` refuses everyone else.",
    )

    /** Env var saying how many days a guest lasts. */
    val daysEnvVar = EnvVarDef(
        "KDR_GUEST_DAYS", group = ENVGRP.application, defaultDoc = "$defaultDays",
        description = "How many days a guest account lasts (issue #1993), from when it was made; signing in again " +
            "never extends it. A value that is not a whole number of at least 1 is ignored.",
    )

    /** Env var bounding how many guests this node makes a day. */
    val dailyMaxEnvVar = EnvVarDef(
        "KDR_GUEST_DAILY_MAX", group = ENVGRP.application, defaultDoc = "$defaultDailyMax",
        description = "The most guest accounts this node makes in a day (issue #1993), whoever asks: a ceiling under " +
            "the per-address limits, so a flood of new guest IDs stops. Counted in memory, per node, in a window of " +
            "24 hours from the first. A value that is not a whole number of at least 0 is ignored; 0 makes none.",
    )

    /** Env var bounding how many new guests one internet address may make. */
    val newPerAddressMaxEnvVar = EnvVarDef(
        "KDR_GUEST_NEW_PER_ADDRESS_MAX", group = ENVGRP.application, defaultDoc = "$defaultNewPerAddressMax",
        description = "The most new guest accounts one internet address may make in an hour (issue #2147). People on the " +
            "same Wi-Fi usually share an address, so raise it before showing the site to a group, such as a class or a " +
            "meetup, to more than the number of people. A guest signing back in is not counted. `KDR_GUEST_DAILY_MAX` " +
            "still bounds the whole node, and an address allowed as many could use up the day's guests by itself. Counted " +
            "in memory, per node, in a window of an hour from the first. A value that is not a whole number of at least 0 " +
            "is ignored; 0 makes none.",
    )

    /** Env var bounding how many guest sign-ins one internet address may make. */
    val signInPerAddressMaxEnvVar = EnvVarDef(
        "KDR_GUEST_SIGN_IN_PER_ADDRESS_MAX", group = ENVGRP.application,
        defaultDoc = "$defaultSignInPerAddressMax, or `KDR_GUEST_NEW_PER_ADDRESS_MAX` when that is higher",
        description = "The most guest sign-ins one internet address may make in 15 minutes (issue #2147), by new guests and " +
            "returning ones, the refused ones included. It slows somebody guessing other people's guest IDs. Unset, it " +
            "is never below `KDR_GUEST_NEW_PER_ADDRESS_MAX`, so raising that alone lets a group sign in together. Counted " +
            "in memory, per node, in a window of 15 minutes from the first. A value that is not a whole number of at " +
            "least 1 is ignored.",
    )

    /** Whether guest sign-in is offered: [signInEnvVar]. */
    fun isOn(config: KdrInstanceConfig): Boolean = config.getEnvBool(signInEnvVar) == true

    /** How many days a guest lasts: [daysEnvVar], else [defaultDays]. */
    fun days(config: KdrInstanceConfig): Int =
        config.getEnvVar(daysEnvVar)?.trim()?.toIntOrNull()?.takeIf { it >= 1 } ?: defaultDays

    /** The most guests this node makes a day: [dailyMaxEnvVar], else [defaultDailyMax]. */
    fun dailyMax(config: KdrInstanceConfig): Int =
        config.getEnvVar(dailyMaxEnvVar)?.trim()?.toIntOrNull()?.takeIf { it >= 0 } ?: defaultDailyMax

    /** The most new guests one internet address may make in an hour: [newPerAddressMaxEnvVar], else [defaultNewPerAddressMax]. */
    fun newPerAddressMax(config: KdrInstanceConfig): Int =
        config.getEnvVar(newPerAddressMaxEnvVar)?.trim()?.toIntOrNull()?.takeIf { it >= 0 } ?: defaultNewPerAddressMax

    /**
     * The most guest sign-ins one internet address may make in 15 minutes: [signInPerAddressMaxEnvVar], else
     * [defaultSignInPerAddressMax], or [newPerAddressMax] when that is higher -- each new guest is a sign-in too, so a
     * lower limit here would quietly undo a raised one there.
     */
    fun signInPerAddressMax(config: KdrInstanceConfig): Int =
        config.getEnvVar(signInPerAddressMaxEnvVar)?.trim()?.toIntOrNull()?.takeIf { it >= 1 }
            ?: maxOf(defaultSignInPerAddressMax, newPerAddressMax(config))

    /** When a guest made at [madeAt] expires: [days] later. */
    fun expiresAt(config: KdrInstanceConfig, madeAt: Instant): Instant = madeAt + days(config).days

    /**
     * A name for a new guest, as other people see it: `Guest 4821` (issue #2146). The number is picked at random and says
     * nothing else about the account. It is none of [taken], so two guests are told apart: four digits, or five once
     * every four-digit one is in use. Two guests made at the same moment may still get one number, which harms nothing,
     * since a name need not be unique.
     */
    fun newName(taken: Set<String>, random: Random = Random.Default): String {
        val free = (1000..9999).map { GUEST.namePrefix + it }.filterNot { it in taken }
        return free.randomOrNull(random) ?: (GUEST.namePrefix + random.nextInt(10_000, 100_000))
    }

    /**
     * The user guest sign-in made for the identity [identityId], enabled or not, or null when it has none: the one
     * that carries the guest's flags ([AuthUserRow.isGuestUser]).
     */
    fun guestUserOf(cxt: KdrCxt, identityId: String): AuthUserRow? =
        UserService.get(cxt).usersOfIdentity(cxt, identityId).firstOrNull { it.isGuestUser && !it.isDeleted }

    /**
     * When the guest [row] is a user of expires, or null when it is no guest's: its own date, or for a further user
     * the guest made, the date of the user guest sign-in made -- found through the user cache, which the home config
     * and every session renewal ask, and through SQL only when the cache holds no such user (it holds enabled ones).
     */
    fun expiryOf(cxt: KdrCxt, row: AuthUserRow): Instant? {
        if (!isGuestAddress(row.primaryId)) return null
        row.guestExpiresAt?.let { return it }
        val guestUser = UserService.get(cxt).enabledUsersOf(cxt, row.identityId).firstOrNull { it.isGuestUser }
            ?: guestUserOf(cxt, row.identityId)
        return guestUser?.guestExpiresAt
    }

    /**
     * [endMs], the end a new session cookie for user [userId] would have, held to the guest's expiry when the
     * user is a guest's (issue #1993): a guest's session never outlasts the guest. Asked where a session cookie is
     * issued or renewed, and read through the user cache, so an ordinary user costs a cached lookup.
     */
    fun capSessionEnd(cxt: KdrCxt, userId: Long, endMs: Long): Long {
        val row = UserService.getOrNull(cxt)?.queryByUserId(cxt, userId) ?: return endMs
        val expiry = expiryOf(cxt, row) ?: return endMs
        return minOf(endMs, expiry.toEpochMilliseconds())
    }

    /**
     * Refuses a code, password, or invitation flow for a guest's [address] (issue #1993): a guest signs in with its
     * guest ID, and no mail reaches its address. Asked of the address as typed, so a guest's address cannot be
     * registered, sent a code, or signed in to by one.
     */
    fun requireNotGuestAddress(address: String) {
        if (isGuestAddress(address)) {
            throw KdrException.mkMsg(KdrMsg(AFRAG.auth, AERR.ns, AERR.guestAddress), code = EXC.badInput)
        }
    }
}

/**
 * What a guest may not do (issue #1993), in one place: mail other people (invite, remind, or create a user for
 * somebody else's address -- a further user at its own address it may create, which stays a guest's), have an API key,
 * or attach a file to a form. The images of a client they made, its icon and brand mark and those its copy shows, they may
 * upload: giving a client its look is part of trying the site (issue #2153). Each refusal says why, in the auth copy's
 * `guestRefused`. A guest is
 * any user at a guest's address ([isGuestAddress]), so a further user the guest makes -- the administrator of a client
 * it created -- is refused as the guest is.
 *
 * Theme: #GUEST.
 */
object GuestRules {
    /** What a guest is refused, as the refusal names it. */
    @Suppress("ConstPropertyName")
    object ACT {
        const val inviteOrRemind = "invite or remind people"
        const val createUsers = "create users for other addresses"
        const val apiKeys = "have API keys"
        const val attachFiles = "attach files to forms"
    }

    /**
     * Whether the caller of [cxt] acts as a guest's user. Read off the acting user's row, through the user cache; a
     * caller with no row -- anonymous, env-authed with no user -- is no guest.
     */
    fun isGuest(cxt: KdrCxt): Boolean {
        val profile = cxt.userProfile
        if (!profile.isLoggedIn || !profile.isRowBacked) return false
        val row = UserService.getOrNull(cxt)?.queryByUserId(cxt, profile.userId) ?: return false
        return isGuestAddress(row.primaryId)
    }

    /** Refuses the caller of [cxt] [action] (one of [ACT]) when they act as a guest's user ([isGuest]). */
    fun requireNotGuest(cxt: KdrCxt, action: String) {
        if (isGuest(cxt)) throw refusal(action)
    }

    /** Refuses [action] (one of [ACT]) for [row] when it is a guest's user: for a key that would act as a guest. */
    fun requireNotGuest(row: AuthUserRow, action: String) {
        if (isGuestAddress(row.primaryId)) throw refusal(action)
    }

    private fun refusal(action: String): KdrException =
        KdrException.mkMsg(KdrMsg(AFRAG.auth, AERR.ns, AERR.guestRefused), mapOf(AERR.actionParam to action), code = EXC.notAuthorized)
}
