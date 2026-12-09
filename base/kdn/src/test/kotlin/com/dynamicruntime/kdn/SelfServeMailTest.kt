package com.dynamicruntime.kdn

import com.dynamicruntime.common.content.UIC
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.SSML
import com.dynamicruntime.common.home.HEP
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.mail.MailService
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A self-serve client's administrators held to their own mailbox (issue #2044): where the deployment says so (the
 * `reference` flavor), anyone may make such a client, so the site mails nobody its administrator names but themselves.
 * Users at any address they may still make -- unclaimed and unmailed, for the person to claim -- and invitations and
 * reminders go only to their own address or a `+` form of it. The deployment's own people (env auth) are untouched,
 * and a deployment that does not say so is as before.
 */
class SelfServeMailTest : StringSpec({
    val held = Startup.mkTestBootCxt("selfServeMail2044", "selfServeMail2044", mapOf(SSML.ownAddressOnlyKey to true))
    val open = TestInstances.default("selfServeMailOpen2044")

    /** A person's own client, made from `public`, and the person: now its administrator there. */
    fun ownClient(on: KdrCxt, email: String): Pair<String, TestUser> {
        val person = TestUser.create(on, email)
        val client = person.postData(AEP.createOwnClient, mapOf(CLD.name to "Shop"))[CLD.client].toOptStr().shouldNotBeNull()
        return client to person
    }

    fun ownAddressOnly(user: TestUser) = user.getData(HEP.homeUiConfig)[UIC.state].toJsonMapOrEmpty()[HFLD.ownAddressOnly]

    "a user at another address is made and not mailed; the administrator's own mailbox is invited; nobody else is" {
        val mail = MailService.get(held)
        val (_, admin) = ownClient(held, "maker@ssm2044.test")
        ownAddressOnly(admin) shouldBe true
        // A colleague's user: made, unclaimed, and nothing sent.
        val colleague = admin.postData(UADEP.userCreate, mapOf(ADF.primaryId to "colleague@ssm2044.test"))
        colleague[ADF.invitationSent] shouldBe false
        mail.lastEmailTo("colleague@ssm2044.test").shouldBeNull()
        val colleagueId = colleague[ADF.userId].toOptLong().shouldNotBeNull()
        admin.expectError(EXC.notAuthorized, UADEP.userInvite, mapOf(ADF.userId to colleagueId))
            .toString() shouldContain "mails only your own address"
        mail.lastEmailTo("colleague@ssm2044.test").shouldBeNull()
        // A + form of their own address is their own mailbox: invited, as the walk-through does.
        val pilot = admin.postData(UADEP.userCreate, mapOf(ADF.primaryId to "maker+pilot@ssm2044.test"))
        pilot[ADF.invitationSent] shouldBe true
        mail.lastEmailTo("maker+pilot@ssm2044.test").shouldNotBeNull()
        admin.postData(UADEP.userInvite, mapOf(ADF.userId to pilot[ADF.userId].toOptLong().shouldNotBeNull()))
        // The deployment's own people, with env auth, are untouched.
        admin.client.alwaysWithTestAccess()
        ownAddressOnly(admin) shouldBe null
        admin.postData(UADEP.userInvite, mapOf(ADF.userId to colleagueId))
        mail.lastEmailTo("colleague@ssm2044.test").shouldNotBeNull()
    }

    "a deployment that does not hold them is as before, and the reference flavor does" {
        val (_, admin) = ownClient(open, "maker@ssmopen2044.test")
        ownAddressOnly(admin) shouldBe null
        admin.postData(UADEP.userCreate, mapOf(ADF.primaryId to "colleague@ssmopen2044.test"))[ADF.invitationSent] shouldBe true
        TestInstances.reference("selfServeMailRef2044").instanceConfig.get(SSML.ownAddressOnlyKey) shouldBe true
    }
})
