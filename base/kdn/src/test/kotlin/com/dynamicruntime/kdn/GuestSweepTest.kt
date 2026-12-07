package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.datafile.DFILE
import com.dynamicruntime.common.datafile.DataFileService
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.filekind.FKIND
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.job.JobCounts
import com.dynamicruntime.common.job.JobLaunchKind
import com.dynamicruntime.common.job.JobRunMode
import com.dynamicruntime.common.job.JobService
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.context.UPF
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.AFLD
import com.dynamicruntime.common.user.GSWP
import com.dynamicruntime.common.user.GuestAccounts
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.guestAddressOf
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.mkUniqueId
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Duration.Companion.days

/**
 * The guest sweep (issue #1994): a guest past its deletion date is deleted whole -- every user of its identity, in
 * whatever client, and the forms they own -- and its ID makes a fresh guest after; a guest whose time is not up is
 * left; a rerun, or one after a task stopped part-way, finishes cleanly; and a dry run deletes nothing. Guests are
 * refused uploads, so the files a sweep removes are checked on an ordinary owner, through the same per-user delete.
 *
 * Its own instance: guest sign-in is instance configuration, and the cases move the instance clock.
 *
 * Theme: #GUEST.
 */
class GuestSweepTest : StringSpec({
    val cxt = Startup.mkTestBootCxt("guestSweep1994", "guestSweep1994", mapOf(GuestAccounts.signInEnvVar.name to "true"))
    val config = cxt.instanceConfig
    val users = UserService.get(cxt)
    val client = "gsw1994"

    // A client of the guest's own, as one it created would be: a trait for a form, and one whose field is a file.
    val setup = cxt.mkSubContext("setup", client).also { it.userId = 19940L }
    GedraConfigService.get(cxt).writeConfig(
        setup,
        gedraConfig(cxt, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            trait("VisitEntry", "visit", setOf(GedraDataType.formDoc), "A site visit.") {
                property("note", "What was seen.")
                property("photo", "A photograph of the site.") { dataFile(FKIND.png) }
            }
        },
    )
    GedraConfigReload.reloadClient(cxt, client)

    var ip = 0

    /** Signs in as the guest [guestId] from an address of its own, answering the guest as a [TestUser]. */
    fun guest(guestId: String): TestUser {
        val browser = TestHttpClient(config).apply { setHeader("X-Forwarded-For", "10.19.94.${++ip}") }
        val envelope = browser.sendEditRequest(AEP.guestSignIn, null, mapOf(AFLD.guestId to guestId), HttpMethod.POST)
            .rptResponseData?.jsonMap() ?: emptyMap()
        envelope[EP.status] shouldBe null
        return TestUser(browser, cxt, envelope[EP.results].toJsonMapOrEmpty())
    }

    fun userIdOf(user: TestUser): Long = user.userInfo[UPF.userId].toOptLong().shouldNotBeNull()

    /** A form [user] makes in the client, its photo [photo] when given. */
    fun createForm(user: TestUser, photo: String? = null): String {
        val data = mapOf("note" to "seen") + listOfNotNull(photo?.let { "photo" to it }).toMap()
        val created = user.client.sendEditRequest(
            clientPath(GEP.formDocCreate, client), null,
            mapOf(GDF.entries to listOf(mapOf(GE.traitId to "visit", GE.data to data))), HttpMethod.POST,
        ).rptResponseData?.jsonMap() ?: emptyMap()
        created[EP.status] shouldBe null
        return created[EP.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr().shouldNotBeNull()
    }

    fun formExists(formId: String): Boolean =
        GedraDataService.get(cxt).queryGedra(cxt, formId, GedraDataType.formDoc, ReadScope.unrestricted) != null

    fun sweep(dryRun: Boolean = false): JobCounts =
        JobService.get(cxt).launch(
            cxt, GSWP.jobType, "sweep-${cxt.mkUniqueId()}", JobLaunchKind.endpoint, JobRunMode.sync,
            clients = listOf(CL.public), dryRun = dryRun,
        ).counts.shouldNotBeNull()

    /** The guest [guestId]'s identity's users that are not deleted. */
    fun liveUsersOf(guestId: String): List<Long> {
        val identity = users.queryIdentityByAddress(cxt, guestAddressOf(guestId)) ?: return emptyList()
        return users.usersOfIdentity(cxt, identity.identityId).filter { !it.isDeleted }.map { it.userId }
    }

    "an expired guest goes whole -- every user and their forms -- and its ID then makes a fresh guest" {
        val old = guest("old1994")
        val address = guestAddressOf("old1994")
        // A further user at its own address, and its user in a client of its own, with a form there.
        old.postData(UADEP.userCreate, mapOf(ADF.primaryId to address, ADF.personaSuffix to "B"))
        val inClient = TestUser.create(cxt, address, userClient = client)
        val form = createForm(inClient)
        liveUsersOf("old1994").size shouldBe 3

        // A guest made ten days later, whose time is not up when the first's is.
        config.clock.advanceBy(10.days)
        val young = guest("young1994")
        config.clock.advanceBy((GuestAccounts.defaultDays - 10).days)

        sweep(dryRun = true).completed shouldBe 1L
        liveUsersOf("old1994").size shouldBe 3
        formExists(form) shouldBe true

        val inClientId = userIdOf(inClient)
        sweep().completed shouldBe 1L
        liveUsersOf("old1994") shouldBe emptyList()
        // Erased, not merely deleted: nothing deleted of theirs is left to erase.
        GedraDataService.get(cxt).purgeOwnedBy(cxt, client, inClientId) shouldBe 0
        users.queryIdentityByAddress(cxt, address).shouldBeNull()
        formExists(form) shouldBe false
        users.queryByUserId(cxt, userIdOf(young)).shouldNotBeNull().enabled shouldBe true
        // A rerun finds nothing.
        sweep().completed shouldBe 0L

        val fresh = guest("old1994")
        userIdOf(fresh) shouldNotBe userIdOf(old)
        liveUsersOf("old1994") shouldBe listOf(userIdOf(fresh))
    }

    "a sweep stopped part-way finishes on the next, and a guest whose own user is gone goes at the next" {
        val partial = guest("partial1994")
        val further = partial.postData(UADEP.userCreate, mapOf(ADF.primaryId to guestAddressOf("partial1994"), ADF.personaSuffix to "B"))
        config.clock.advanceBy((GuestAccounts.defaultDays + 1).days)
        // As though a task had deleted one user and stopped.
        users.deleteUser(cxt, users.queryByUserId(cxt, further[ADF.userId].toOptLong().shouldNotBeNull()).shouldNotBeNull(), permanent = true)
        liveUsersOf("partial1994").size shouldBe 1

        // A guest that removed its own user, keeping a further one, has nothing to end on: it goes now, early.
        val orphaned = guest("orphan1994")
        orphaned.postData(UADEP.userCreate, mapOf(ADF.primaryId to guestAddressOf("orphan1994"), ADF.personaSuffix to "B"))
        users.deleteUser(cxt, users.queryByUserId(cxt, userIdOf(orphaned)).shouldNotBeNull(), permanent = true)
        liveUsersOf("orphan1994").size shouldBe 1

        // The earlier case's guests are past their dates by now too, so the count is at least these two.
        (sweep().completed >= 2L) shouldBe true
        liveUsersOf("partial1994") shouldBe emptyList()
        liveUsersOf("orphan1994") shouldBe emptyList()
    }

    "the per-user delete takes an owner's forms, then its files, a file a form links and an upload under way among them, and the purge erases them" {
        val owner = TestUser.create(cxt, "owner@gsw1994.test", userClient = client)
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A) +
            ByteArray(300) { it.toByte() }
        val sent = owner.client.sendRawBodyRequest(DFILE.uploadPath, mapOf(DFILE.name to "a.png", DFILE.mimeType to "image/png"), png)
            .rptResponseData?.jsonMap() ?: emptyMap()
        val linked = sent[EP.results].toJsonMapOrEmpty()[DFILE.fileId].toOptStr().shouldNotBeNull()
        val uploading = owner.postItem(DFILE.beginPath, mapOf(DFILE.mimeType to "image/png", DFILE.declaredSize to 5000))[DFILE.fileId]
            .toOptStr().shouldNotBeNull()
        val form = createForm(owner, photo = linked)

        val bound = cxt.mkSubContext("sweepOwner", client)
        GedraDataService.get(cxt).deleteOwnedBy(bound, client, userIdOf(owner), GedraDataType.formDoc, guarded = false) shouldBe 1
        formExists(form) shouldBe false
        DataFileService.deleteOwnedBy(bound, client, userIdOf(owner)) shouldBe 2
        val gedras = GedraDataService.get(cxt)
        gedras.queryGedra(cxt, linked, GedraDataType.dataFile, ReadScope.unrestricted).shouldBeNull()
        gedras.queryGedra(cxt, uploading, GedraDataType.dataFile, ReadScope.unrestricted).shouldBeNull()
        // Nothing left: a second pass deletes nothing.
        DataFileService.deleteOwnedBy(bound, client, userIdOf(owner)) shouldBe 0
        gedras.ownsAny(bound, client, userIdOf(owner), GedraDataType.formDoc) shouldBe false
        // Erased: the form and both files, and nothing the second time.
        gedras.purgeOwnedBy(bound, client, userIdOf(owner)) shouldBe 3
        gedras.purgeOwnedBy(bound, client, userIdOf(owner)) shouldBe 0
    }
})
