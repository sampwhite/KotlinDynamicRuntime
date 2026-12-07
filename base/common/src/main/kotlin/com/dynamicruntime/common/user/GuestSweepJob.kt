package com.dynamicruntime.common.user

import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.datafile.DataFileService
import com.dynamicruntime.common.filestore.FileStoreService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.job.JobDef
import com.dynamicruntime.common.job.JobProfile
import com.dynamicruntime.common.job.JobRunCxt
import com.dynamicruntime.common.job.JobSchedule
import com.dynamicruntime.common.job.JobTaskResult
import com.dynamicruntime.common.util.toOptStr
import kotlin.time.Instant

/** The guest sweep's names (issue #1994). Each name matches its value. */
@Suppress("ConstPropertyName")
object GSWP {
    /** The job type. */
    const val jobType = "guestSweep"

    /** Its profile: a deployment tunes it under `jobProfiles.guestSweep`. */
    const val profile = "guestSweep"
}

/**
 * The nightly sweep of guests (issue #1994): deletes each guest whose deletion date has passed, with everything it
 * owns. See [GuestAccounts].
 *
 * **A guest is every user of its identity**, whatever their client: the user guest sign-in made, which carries the date
 * ([AuthUserRow.guestExpiresAt]); further users at its own address; and its user in a client it created, with that
 * client's sandbox user. All end on that one date, and a guest whose own user is gone -- removed by the guest -- has
 * nothing left to end on, so the rest go at the next sweep.
 *
 * **One task per guest identity**, its key the identity's id, listed for `public` alone, where guest sign-in makes every
 * guest. Each task asks again before it deletes anything, since a run's list is made before its tasks run, and leaves an
 * identity whose address is not a guest's. Then, for every user of the identity:
 * 1. its forms (every gedra it owns but a data file), and then its data files, so a file a form links goes after the
 *    form -- soft-deleted as any delete is, with no write guard to refuse them (a trait lock, a file a form links),
 *    since no person asked and none may refuse. The bytes go with the data-file sweep, once no record names them;
 * 2. the user itself, permanently ([UserService.deleteUser]), the user guest sign-in made last. The last retires the
 *    identity, moving its address to `deleted.invalid`, so the guest ID is free again.
 *
 * Each step asks for what is still there, so a rerun -- or a task stopped part-way -- finishes cleanly. A client the
 * guest created outlives it, since nothing deletes a client; the task's log line names it. **A dry run** notes each
 * guest it would delete and deletes nothing.
 *
 * Theme: #GUEST.
 */
fun guestSweepJob(): JobDef = JobDef(
    jobType = GSWP.jobType,
    description = "Deletes guest accounts past their deletion date: every user of each guest, and the forms and files " +
        "they own.",
    profile = JobProfile(GSWP.profile, platformThreads = 2),
    tasks = ::guestTasks,
    countTasks = { run, client -> guestTasks(run, client).size },
    runTask = ::sweepGuest,
    schedule = JobSchedule.daily("05:00"),
)

/** The guest identities whose time is up, for `public` alone: where every guest's own user is. */
private fun guestTasks(run: JobRunCxt, client: String): List<String> {
    if (client != CL.public) return emptyList()
    val cxt = run.cxt
    val users = UserService.getOrNull(cxt) ?: return emptyList()
    val now = cxt.instanceNow()
    return users.identityIdsOnDomain(cxt, GUEST.domain).filter { liveUsersIfDue(cxt, it, now) != null }
}

/**
 * The live users of the guest identity [identityId] when its time is up at [now], else null: its own user's date has
 * passed, or that user is gone and nothing is left to end on. Disabled users count as live, since a permanent delete of
 * the rest would not retire the identity beside one.
 */
private fun liveUsersIfDue(cxt: KdrCxt, identityId: String, now: Instant): List<AuthUserRow>? {
    val live = UserService.get(cxt).usersOfIdentity(cxt, identityId).filter { !it.isDeleted }
    if (live.isEmpty()) return null
    val expiresAt = live.firstOrNull { it.isGuestUser }?.guestExpiresAt
    return live.takeIf { expiresAt == null || expiresAt <= now }
}

/** Runs the task for the guest identity [identityId]: deletes the guest when its time is still up. */
private fun sweepGuest(run: JobRunCxt, identityId: String): JobTaskResult {
    val cxt = run.cxt
    val users = UserService.get(cxt)
    val identity = users.queryIdentityFresh(cxt, identityId)
    if (identity == null || !isGuestAddress(identity.primaryId)) {
        run.trace("Not a guest's identity, so it is left alone.", identityId)
        return JobTaskResult.nothingToDo
    }
    val live = liveUsersIfDue(cxt, identityId, cxt.instanceNow()) ?: return JobTaskResult.nothingToDo
    val guestId = guestIdOfAddress(identity.primaryId)
    val ownClient = identity.identityData[IDD.selfServeClient].toOptStr()
    val keeps = ownClient?.let { ", leaving the client '$it' it created" }.orEmpty()
    if (run.dryRun) {
        run.trace("A real run would delete guest '$guestId', ${live.size} users$keeps.", identityId)
        return JobTaskResult.done
    }
    val gedras = GedraDataService.get(cxt)
    var forms = 0
    for (user in live) {
        run.checkAbort()
        for (kind in GedraDataType.entries.filter { it != GedraDataType.dataFile }) {
            forms += gedras.deleteOwnedBy(cxt, user.client, user.userId, kind)
        }
    }
    var files = 0
    if (FileStoreService.getOrNull(cxt) != null) {
        for (user in live) {
            run.checkAbort()
            files += DataFileService.deleteOwnedBy(cxt, user.client, user.userId)
        }
    }
    // The user guest sign-in made last, so a run stopped part-way still finds the guest's date on the next.
    for (user in live.sortedBy { it.isGuestUser }) {
        run.checkAbort()
        users.deleteUser(cxt, user, permanent = true)
    }
    LogAuth.info(cxt) { "Deleted guest '$guestId': ${live.size} users, $forms forms, $files files$keeps." }
    return JobTaskResult.done
}
