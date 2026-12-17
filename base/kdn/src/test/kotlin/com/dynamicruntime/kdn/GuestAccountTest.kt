package com.dynamicruntime.kdn

import com.dynamicruntime.common.content.UIC
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.datafile.DFILE
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.gedra.CHKL
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.home.HCARD
import com.dynamicruntime.common.home.HEP
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.http.request.ContentData
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.AFEAT
import com.dynamicruntime.common.user.AFLD
import com.dynamicruntime.common.user.AKEY
import com.dynamicruntime.common.user.GuestAccounts
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.context.UPF
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.guestAddressOf
import com.dynamicruntime.common.user.guestIdOf
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.webasset.WAS
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import com.dynamicruntime.common.uiblock.UIB

/**
 * Guest accounts (issue #1993): a guest ID and nothing else makes a guest the first time and signs back in to it after;
 * the per-address limits and the node's daily ceiling bound how many are made; a guest's session ends when the guest
 * does; and a guest is refused mail to others, API keys, and form files.
 *
 * Its own instance: guest sign-in is instance configuration, which the tests also change while running (the days a guest
 * lasts, the limits), and they move the instance clock. The case with guests off uses the shared default.
 *
 * Theme: #GUEST.
 */
class GuestAccountTest : StringSpec({
    val cxt = Startup.mkTestBootCxt("guest1993", "guest1993", mapOf(GuestAccounts.signInEnvVar.name to "true"))
    val config = cxt.instanceConfig

    /** A visitor's browser, from source address [ip], so the per-address limits count it alone. */
    fun visitor(ip: String): TestHttpClient = TestHttpClient(config).apply { setHeader("X-Forwarded-For", ip) }

    /** What signing in as [guestId] from [client] answered: the envelope, an error's or a success's. */
    fun signIn(client: TestHttpClient, guestId: String): Map<String, Any?> =
        client.sendEditRequest(AEP.guestSignIn, null, mapOf(AFLD.guestId to guestId), HttpMethod.POST).rptResponseData?.jsonMap() ?: emptyMap()

    fun statusOf(envelope: Map<String, Any?>): Int? = (envelope[EP.status] as? Number)?.toInt()

    /** Signs in as [guestId] from [client], which must succeed, answering the guest as a [TestUser]. */
    fun guest(client: TestHttpClient, guestId: String): TestUser {
        val envelope = signIn(client, guestId)
        statusOf(envelope) shouldBe null
        return TestUser(client, cxt, envelope[EP.results].toJsonMapOrEmpty())
    }

    fun userIdOf(user: TestUser): Long = user.userInfo[UPF.userId].toOptLong().shouldNotBeNull()

    fun rowOf(user: TestUser) = UserService.get(cxt).queryByUserId(cxt, userIdOf(user)).shouldNotBeNull()

    fun homeState(user: TestUser): Map<String, Any?> = user.getData(HEP.homeUiConfig)[UIC.state].toJsonMapOrEmpty()

    "a guest ID is 3 to 40 letters, digits, hyphens, or underscores, in any case" {
        guestIdOf(" Ada_Lovelace-1 ") shouldBe "ada_lovelace-1"
        guestIdOf("abc") shouldBe "abc"
        guestIdOf("x".repeat(40)) shouldBe "x".repeat(40)
        for (bad in listOf("ab", "x".repeat(41), "has space", "dot.ted", "émile", "a@b")) guestIdOf(bad).shouldBeNull()
        val client = visitor("10.19.93.1")
        for (bad in listOf("ab", "has space")) statusOf(signIn(client, bad)) shouldBe EXC.badInput
    }

    "where guests are not offered, guest sign-in is refused and not offered" {
        val plain = TestInstances.default("guestOff1993")
        val client = TestHttpClient(plain.instanceConfig)
        statusOf(signIn(client, "nobody1993")) shouldBe EXC.notFound
        val features = client.sendJsonGetRequest(AEP.authUiConfig)[EP.results].toJsonMapOrEmpty()[UIC.features].toJsonMapOrEmpty()
        features[AFEAT.guestSignIn] shouldBe false
        visitor("10.19.93.2").sendJsonGetRequest(AEP.authUiConfig)[EP.results].toJsonMapOrEmpty()[UIC.features]
            .toJsonMapOrEmpty()[AFEAT.guestSignIn] shouldBe true
    }

    "the Account menu offers a signed-out visitor the guest page, beside Log in (issue #2041)" {
        val state = visitor("10.20.41.9").sendJsonGetRequest(HEP.homeUiConfig)[EP.results].toJsonMapOrEmpty()[UIC.state].toJsonMapOrEmpty()
        val item = state[HFLD.menu].toJsonListOfMaps().firstOrNull { it[HFLD.id] == HMENU.guestSignIn }.shouldNotBeNull()
        item[UIB.parentId] shouldBe HMENU.account
        item[UIB.action] shouldBe HMENU.pageGuest
    }

    "a guest sign-in says whether it made the guest or signed back in to it (issue #2041)" {
        fun made(ip: String) = signIn(visitor(ip), "made2041")[EP.results].toJsonMapOrEmpty()[AFLD.guestMade]
        made("10.20.41.1") shouldBe true
        made("10.20.41.2") shouldBe false
    }

    "a new guest ID makes a public guest, and the same ID in any case signs back in to it, its date unmoved" {
        val ada = guest(visitor("10.19.93.3"), "Ada1993")
        val row = rowOf(ada)
        row.primaryId shouldBe guestAddressOf("ada1993")
        row.client shouldBe CL.public
        row.persona shouldBe PERSONA.member
        row.isGuestUser shouldBe true
        row.isRegistered shouldBe true
        row.name shouldBe "Guest ada1993"
        row.publicName() shouldBe "Guest ada1993"
        row.roles shouldContainAll listOf(ROLE.user, ROLE.admin)
        row.roles.contains(ROLE.allClients) shouldBe false
        val expiresAt = row.guestExpiresAt.shouldNotBeNull()
        expiresAt shouldBe row.registeredAt.shouldNotBeNull() + GuestAccounts.defaultDays.days
        // What the bar's chip says.
        val state = homeState(ada)
        state[HFLD.guestId] shouldBe "ada1993"
        state[HFLD.guestExpiresAt].toOptStr().shouldNotBeNull()
        // In public, a guest administers its own users and nobody else's.
        ada.getItems(UADEP.users).map { it[ADF.userId].toOptLong() } shouldBe listOf(row.userId)
        // Signed in already, a guest sign-in is refused.
        statusOf(signIn(ada.client, "other1993")) shouldBe EXC.badInput

        config.clock.advanceBy(1.days)
        val again = guest(visitor("10.19.93.4"), "ADA1993")
        userIdOf(again) shouldBe row.userId
        rowOf(again).guestExpiresAt shouldBe expiresAt
    }

    "a guest an administrator disabled stays disabled, and a guest that clears its name is still shown as a guest" {
        val named = guest(visitor("10.19.93.13"), "named1993")
        named.postData(AEP.profileSetName, mapOf(AFLD.name to ""))
        rowOf(named).name.shouldBeNull()
        rowOf(named).publicName() shouldBe "Guest named1993"

        val row = rowOf(named)
        row.enabled = false
        UserService.get(cxt).updateUser(cxt, row)
        val refused = signIn(visitor("10.19.93.14"), "named1993")
        statusOf(refused) shouldBe EXC.badInput
        refused[EP.errorMessage].toOptStr().orEmpty() shouldContain "not active"
        UserService.get(cxt).queryByUserId(cxt, row.userId).shouldNotBeNull().enabled shouldBe false
    }

    "a guest's session ends with the guest, and a guest past its date is refused" {
        // A guest lasting a day, under the deployment's two-day session.
        config.put(GuestAccounts.daysEnvVar.name, "1")
        try {
            val brief = guest(visitor("10.19.93.5"), "brief1993")
            config.clock.advanceBy(23.hours)
            brief.isSignedIn() shouldBe true
            config.clock.advanceBy(1.hours + 1.minutes)
            brief.isSignedIn() shouldBe false
            val refusal = signIn(visitor("10.19.93.6"), "brief1993")
            statusOf(refusal) shouldBe EXC.badInput
            refusal[EP.errorMessage].toOptStr().orEmpty() shouldContain "brief1993"
        } finally {
            config.put(GuestAccounts.daysEnvVar.name, null)
        }
    }

    "the address limits bound new guests and every attempt, and the node's ceiling bounds them all" {
        // Past any window an earlier case opened.
        config.clock.advanceBy(2.days)
        val client = visitor("10.19.93.7")
        for (n in 1..3) guest(visitor("10.19.93.7"), "many$n-1993")
        val fourth = signIn(client, "many4-1993")
        statusOf(fourth) shouldBe EXC.tooManyRequests
        // It says the limit is on the network, and what the visitor can do instead (issue #2147).
        fourth[EP.errorMessage].toOptStr().orEmpty().let {
            it shouldContain "the network you are on"
            it shouldContain "register with your email address"
        }
        // A guest already made is still signed back in to from that address, until every attempt is spent.
        guest(visitor("10.19.93.7"), "many1-1993")
        @Suppress("CanBeVal") var attempts = 5 // three made, one refused, one returning
        while (attempts < 20) {
            signIn(visitor("10.19.93.7"), "many2-1993")
            attempts++
        }
        statusOf(signIn(visitor("10.19.93.7"), "many2-1993")) shouldBe EXC.tooManyRequests

        // The ceiling: two a day, whoever asks.
        config.clock.advanceBy(2.days)
        config.put(GuestAccounts.dailyMaxEnvVar.name, "2")
        try {
            guest(visitor("10.19.93.8"), "ceiling1-1993")
            guest(visitor("10.19.93.9"), "ceiling2-1993")
            val third = signIn(visitor("10.19.93.10"), "ceiling3-1993")
            statusOf(third) shouldBe EXC.tooManyRequests
            third[EP.errorMessage].toOptStr().orEmpty() shouldNotContain "the network you are on"
            config.clock.advanceBy(1.days + 1.minutes)
            guest(visitor("10.19.93.10"), "ceiling3-1993")
        } finally {
            config.put(GuestAccounts.dailyMaxEnvVar.name, null)
        }
    }

    "a deployment raises the limit on new guests for a room sharing one address, and they all sign in (issue #2147)" {
        config.clock.advanceBy(2.days)
        val room = "10.21.47.1"
        config.put(GuestAccounts.newPerAddressMaxEnvVar.name, "25")
        try {
            // Past the 20 sign-ins an address has by default too, which follow the raised limit up.
            for (n in 1..25) guest(visitor(room), "room$n-2147")
            statusOf(signIn(visitor(room), "room26-2147")) shouldBe EXC.tooManyRequests
            // A limit on sign-ins of its own is held to as it is set, whatever the other.
            config.put(GuestAccounts.signInPerAddressMaxEnvVar.name, "2")
            for (n in 1..2) guest(visitor("10.21.47.2"), "own$n-2147")
            val third = signIn(visitor("10.21.47.2"), "own3-2147")
            statusOf(third) shouldBe EXC.tooManyRequests
            third[EP.errorMessage].toOptStr().orEmpty() shouldContain "too many guest sign-ins"
        } finally {
            config.put(GuestAccounts.newPerAddressMaxEnvVar.name, null)
            config.put(GuestAccounts.signInPerAddressMaxEnvVar.name, null)
        }
    }

    "a limit that is not a whole number in its range is ignored, and no new guests is one" {
        fun limits(newGuests: String?, signIns: String?): Pair<Int, Int> {
            config.put(GuestAccounts.newPerAddressMaxEnvVar.name, newGuests)
            config.put(GuestAccounts.signInPerAddressMaxEnvVar.name, signIns)
            return GuestAccounts.newPerAddressMax(config) to GuestAccounts.signInPerAddressMax(config)
        }
        try {
            limits(null, null) shouldBe (3 to 20)
            limits("many", "0") shouldBe (3 to 20)
            limits("-1", "2.5") shouldBe (3 to 20)
            limits("0", "1") shouldBe (0 to 1)
            // Only a higher one lifts the sign-ins with it.
            limits("10", null) shouldBe (10 to 20)
            limits("40", null) shouldBe (40 to 40)
            limits("40", "30") shouldBe (40 to 30)
        } finally {
            limits(null, null)
        }
    }

    "a guest is refused mail to others, API keys, and form files, which an ordinary public user is not" {
        config.clock.advanceBy(2.days)
        val guest = guest(visitor("10.19.93.11"), "refused1993")
        val plain = TestUser.create(cxt, "plain@refused1993.test", userClient = CL.public)

        /** What [user] calling [path] with [data] was told when refused, or null when it succeeded. */
        fun refusalOf(user: TestUser, path: String, data: Map<String, Any?>): String? {
            val envelope = user.client.sendEditRequest(path, null, data, HttpMethod.POST).rptResponseData?.jsonMap() ?: emptyMap()
            return envelope[EP.errorMessage].toOptStr()?.takeIf { statusOf(envelope) != null }
        }

        fun refusedAsGuest(path: String, data: (TestUser) -> Map<String, Any?>) {
            val toGuest = guest.client.sendEditRequest(path, null, data(guest), HttpMethod.POST).rptResponseData?.jsonMap() ?: emptyMap()
            statusOf(toGuest) shouldBe EXC.notAuthorized
            toGuest[EP.errorMessage].toOptStr().orEmpty() shouldContain "Guest accounts can't"
            refusalOf(plain, path, data(plain)).orEmpty() shouldNotContain "Guest accounts"
        }

        refusedAsGuest(AKEY.selfCreate) { mapOf(AKEY.name to "script") }
        refusedAsGuest(DFILE.beginPath) { mapOf(DFILE.mimeType to "image/png", DFILE.declaredSize to 10) }
        refusedAsGuest(UADEP.userCreate) { mapOf(ADF.primaryId to "someone@refused1993.test") }
        refusedAsGuest(UADEP.userInvite) { mapOf(ADF.userId to userIdOf(it)) }
        refusedAsGuest(UADEP.userRemind) { mapOf(ADF.userId to userIdOf(it)) }
        // Nothing was made for the guest.
        guest.getItems(UADEP.users).size shouldBe 1

        // A further user at its own address it may make, which mails nobody: a guest's too, ending when the guest does.
        val further = guest.postData(UADEP.userCreate, mapOf(ADF.primaryId to rowOf(guest).primaryId, ADF.personaSuffix to "B"))
        val furtherRow = UserService.get(cxt).queryByUserId(cxt, further[ADF.userId].toOptLong().shouldNotBeNull()).shouldNotBeNull()
        furtherRow.isGuestUser shouldBe false
        GuestAccounts.expiryOf(cxt, furtherRow) shouldBe rowOf(guest).guestExpiresAt
        furtherRow.publicName() shouldBe "Guest refused1993"
        guest.getItems(UADEP.users).size shouldBe 2

        // Its address is no way in: no code is sent to it, and nobody registers it.
        val anon = visitor("10.19.93.12")
        val token = anon.sendJsonGetRequest(AEP.createToken)[EP.results].toJsonMapOrEmpty()[AFLD.formAuthToken]
        val register = anon.sendEditRequest(
            AEP.newContactSendVerify, null,
            mapOf(AFLD.contactAddress to guestAddressOf("refused1993"), AFLD.contactType to "email", AFLD.formAuthToken to token),
            HttpMethod.POST,
        ).rptResponseData?.jsonMap() ?: emptyMap()
        statusOf(register) shouldBe EXC.badInput
        register[EP.errorMessage].toOptStr().orEmpty() shouldContain "guest ID"
    }

    "the home page offers a visitor the guest page, and a guest is offered no password and no API keys page (issue #1995)" {
        val visitorHome = visitor("10.19.95.1").sendJsonGetRequest(HEP.homeUiConfig)[EP.results].toJsonMapOrEmpty()
        val card = visitorHome[UIC.state].toJsonMapOrEmpty()[HCARD.cards].toJsonListOfMaps().single { it[HFLD.id] == HCARD.guest }
        card[UIB.action] shouldBe HMENU.pageGuest
        card[HCARD.textCopy] shouldBe HCARD.guestCopy
        val (ns, key) = HCARD.guestCopy.split('.')
        MarkdownFragmentService.get(cxt).effectiveFragments(cxt, HFRAG.home).shouldNotBeNull().content[ns]?.get(key)
            .orEmpty().isNotBlank() shouldBe true
        // Signed in, as a guest or anyone, the card is gone.
        val guest = guest(visitor("10.19.95.2"), "cards1995")
        homeState(guest)[HCARD.cards].toJsonListOfMaps().none { it[HFLD.id] == HCARD.guest } shouldBe true
        // A guest's address takes no mail, so Profile offers no password.
        guest.getData(AEP.profileUiConfig)[UIC.features].toJsonMapOrEmpty()[AFEAT.canSetPassword] shouldBe false
        TestUser.create(cxt, "pw1995@example.com").getData(AEP.profileUiConfig)[UIC.features].toJsonMapOrEmpty()[AFEAT.canSetPassword] shouldBe true

        // A guest administering a client is not sent to the API keys page, as an ordinary administrator is.
        fun menuIds(user: TestUser) = homeState(user)[HFLD.menu].toJsonListOfMaps().map { it[HFLD.id] }
        menuIds(TestUser.create(cxt, guestAddressOf("keys1995"), level = ROLE.admin)).contains(HMENU.apiKeys) shouldBe false
        menuIds(TestUser.create(cxt, "keys1995@example.com", level = ROLE.admin)).contains(HMENU.apiKeys) shouldBe true
    }

    "a guest's own client's Getting started list does not ask them to invite someone, which they may not do" {
        fun stepIds(user: TestUser) = user.getItem(UADEP.clientChecklist)[CHKL.steps].toJsonListOfMaps().map { it[CHKL.id] }
        val guest = guest(visitor("10.19.93.20"), "checklist1993")
        guest.postData(AEP.createOwnClient, mapOf(CLD.name to "Guest's own"))[CLD.client].toOptStr().shouldNotBeNull()
        stepIds(guest) shouldBe listOf(CHKL.newForm, CHKL.workflow, CHKL.firstForm)
        // Someone who is not a guest is asked, in a client of their own on the same node.
        val plain = TestUser.create(cxt, "plain@checklist1993.test", userClient = CL.public)
        plain.postData(AEP.createOwnClient, mapOf(CLD.name to "Plain's own"))[CLD.client].toOptStr().shouldNotBeNull()
        stepIds(plain) shouldBe listOf(CHKL.newForm, CHKL.workflow, CHKL.invite, CHKL.firstForm)
    }

    "a guest attaches no file to a form, and gives a client of their own its images (issue #2153)" {
        val guest = guest(visitor("10.21.53.1"), "images2153")
        guest.postData(AEP.createOwnClient, mapOf(CLD.name to "Pictured"))
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
        val image = ContentData(png, "image/png", saveAsFilename = "mark.png", inLine = false)

        val toForm = mapOf(DFILE.mimeType to "image/png", DFILE.declaredSize to png.size)
        guest.expectError(EXC.notAuthorized, DFILE.beginPath, toForm)[EP.errorMessage] shouldBe
            "Guest accounts can't attach files to forms. Register with your email address to do that."

        val mark = guest.upload(UADEP.clientWebUpload, mapOf(WAS.slot to WAS.brandMark, WAS.file to image))
        mark[EP.errorMessage].shouldBeNull()
        mark[EP.results].toJsonMapOrEmpty()[WAS.slot] shouldBe WAS.brandMark
    }
})
