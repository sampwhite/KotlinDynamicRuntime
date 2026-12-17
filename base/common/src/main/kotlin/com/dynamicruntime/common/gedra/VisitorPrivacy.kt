package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.annotation.KdrPrivate
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.filestore.FileMeta
import com.dynamicruntime.common.user.AuthUserRow
import com.dynamicruntime.common.user.UserFieldUsers
import com.dynamicruntime.common.util.toOptStr

/** [VisitorPrivacy]'s names. Each name matches its value. */
@Suppress("ConstPropertyName")
object VPRV {
    /** Where a context's locals keep the caller's [VisitorPrivacy.Veil], before the acting user's id. */
    const val veilKey = "visitorPrivacyVeil"
}

/**
 * What a visitor of a shared demo may learn of the other people there, whom they may mail, and whose API keys they may make
 * (issue #2039).
 *
 * A shared demo (issue #1248) is one client every visitor joins, so the people a visitor administers there are
 * strangers to them. So a visitor -- the caller acting as a user of a person who joined the demo
 * ([ClientJoin.joinedDemoName]) -- sees **no address but their own identity's**: the user records they read say the
 * address is hidden ([AuthUserRow.toAdminInfo]), a search never matches one, and whatever else names a person -- a
 * form's owner, a user field, an approver, an API key's owner, who uploaded an image, a report, a prefill -- leaves it
 * out ([shownAddress]), and leaves out a name that is one ([shownName]). Code that sends a user's address or name to a
 * caller asks here, never the row. And a visitor **mails nobody** through user administration: no invitation, no
 * reminder, and no user made at an address but their own. Everyone else -- the client's own users, a deployment's
 * administrators, a visitor in a client they made themselves -- is untouched. So is a session with env auth
 * ([KdrCxt.isEnvAuthEffective]), even acting as a visitor: it is the deployment's own people, who may already become
 * anyone (the `becomeUser` fixture, which needs the address).
 *
 * Asked once per context: the answer is kept in its locals, keyed by the acting user, so a listing of many rows asks it
 * once.
 *
 * Theme: #VPRIV.
 */
object VisitorPrivacy {
    /**
     * The caller's veil: the identity whose addresses they still see -- their own -- and the demo's name. Null for a
     * caller who is no visitor of a shared demo.
     */
    class Veil(val ownIdentityId: String?, val demo: String)

    /** The caller's [Veil], or null when they are no visitor of a shared demo, or the session has env auth. */
    fun veilOf(cxt: KdrCxt): Veil? {
        if (cxt.isEnvAuthEffective) return null
        val key = "${VPRV.veilKey}:${cxt.userProfile.userId}"
        val known = cxt.locals[key]
        if (known != null) return known as? Veil
        val veil = ClientJoin.joinedDemoName(cxt, cxt.userProfile.client)?.let { Veil(cxt.userProfile.identityId, it) }
        cxt.locals[key] = veil ?: noVeil
        return veil
    }

    /** Whether the caller may not see [row]'s address: they are a visitor, and it is another person's. */
    fun hidesAddressOf(cxt: KdrCxt, row: AuthUserRow): Boolean = veilOf(cxt)?.let { row.identityId != it.ownIdentityId } == true

    /** [row]'s address as the caller may see it: null when it is hidden from them ([hidesAddressOf]). */
    fun shownAddress(cxt: KdrCxt, row: AuthUserRow): String? = row.primaryId.takeUnless { hidesAddressOf(cxt, row) }

    /**
     * [row]'s name as the caller may see it: what others call them ([AuthUserRow.shownName]), which falls back to the
     * address of a person who has neither a name nor a username. While their address is hidden from the caller
     * ([hidesAddressOf]), a name that is one, or looks like one, gives way to the username they chose, and is null for a
     * person with none. A page then says which user it is by id.
     */
    fun shownName(cxt: KdrCxt, row: AuthUserRow): String? = UserFieldUsers.nameFor(row) { !hidesAddressOf(cxt, row) }

    /** [shownName], or null when it is [row]'s address: the name a page shows beside the address ([shownAddress]), if any. */
    fun nameBesideAddress(cxt: KdrCxt, row: AuthUserRow): String? = shownName(cxt, row)?.takeIf { it != row.primaryId }

    /** The name on [row]'s profile as the caller may see it, null when they have none, or it is a hidden address. */
    fun shownProfileName(cxt: KdrCxt, row: AuthUserRow): String? = row.name?.takeUnless { isHiddenAddress(cxt, row, it) }

    /** [row]'s public name ([AuthUserRow.publicName]) as the caller may see it: null when it is a hidden address. */
    fun shownPublicName(cxt: KdrCxt, row: AuthUserRow): String? = row.publicName().takeUnless { isHiddenAddress(cxt, row, it) }

    private fun isHiddenAddress(cxt: KdrCxt, row: AuthUserRow, name: String): Boolean =
        UserFieldUsers.looksLikeAddress(name) && hidesAddressOf(cxt, row)

    /**
     * [row]'s address as a report of [client] carries it: as [shownAddress] says for a person running it, and never in a
     * shared demo's report that no person runs -- a stored snapshot's (`ReportHistoryJob`), which the demo's visitors
     * read later, whoever they are.
     */
    fun reportAddress(cxt: KdrCxt, client: String, row: AuthUserRow): String? {
        if (!cxt.userProfile.isRowBacked && isSharedDemo(cxt, client)) return null
        return shownAddress(cxt, row)
    }

    /** [row]'s [name], of those it has, as a report of [client] carries it: not one that is an address [reportAddress] leaves out. */
    fun reportName(cxt: KdrCxt, client: String, row: AuthUserRow, name: String?): String? =
        name?.takeUnless { UserFieldUsers.looksLikeAddress(it) && reportAddress(cxt, client, row) == null }

    /**
     * [meta], a stored file's record, as the caller may read it. The record keeps what its uploader was called then, under
     * [nameKey] of its [FileMeta.extra], which is their address when they had no other name: a visitor is given the record
     * without it, unless they uploaded the file themselves.
     */
    fun shownUpload(cxt: KdrCxt, meta: FileMeta, nameKey: String): FileMeta {
        val name = meta.extra[nameKey].toOptStr() ?: return meta
        val hidden = UserFieldUsers.looksLikeAddress(name) && meta.uploadedBy != cxt.userProfile.userId && veilOf(cxt) != null
        return if (hidden) meta.withoutExtra(nameKey) else meta
    }

    /** Whether [client] -- or the client whose sandbox it is -- is a demo client visitors join. */
    fun isSharedDemo(cxt: KdrCxt, client: String): Boolean =
        ClientService.getOrNull(cxt)?.known(sandboxParentOf(client) ?: client)?.joinRoles?.isNotEmpty() == true

    /** Refuses [what], a mail a visitor would send to somebody through user administration. */
    fun requireMayMail(cxt: KdrCxt, what: String) {
        val veil = veilOf(cxt) ?: return
        throw KdrException(
            "You joined ${veil.demo} as a visitor, and a visitor of a shared demo sends no mail to other people. So $what " +
                "is refused.",
            code = EXC.notAuthorized,
        )
    }

    /**
     * Refuses a visitor [what], which gives them or keeps alive an API key that acts as [owner], another person. Whoever
     * makes a key holds it, and acts through it as [owner] does: it reads their address, which is hidden from the visitor,
     * and works as them. Their own users' keys stay theirs, and taking a key's access away, or revoking it, is refused to
     * nobody.
     */
    fun requireMayKey(cxt: KdrCxt, owner: AuthUserRow, what: String) {
        val veil = veilOf(cxt) ?: return
        if (!hidesAddressOf(cxt, owner)) return
        throw KdrException(
            "You joined ${veil.demo} as a visitor, and a visitor of a shared demo has no API key that acts as another person. " +
                "So $what is refused.",
            code = EXC.notAuthorized,
        )
    }

    /** What the locals hold for a caller who is no visitor, so the answer is kept either way. */
    @KdrPrivate
    val noVeil = Any()
}
