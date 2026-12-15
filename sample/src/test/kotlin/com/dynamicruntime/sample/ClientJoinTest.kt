package com.dynamicruntime.sample

import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.UPF
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.flavor.FLV
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.JOIN
import com.dynamicruntime.common.gedra.VisitorPrivacy
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.simulation.DesignDemo
import com.dynamicruntime.kdn.Startup
import com.dynamicruntime.common.user.ADEP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.user.USF
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.AFLD
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UCF
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.kdn.confdemo.ConfDemo
import com.dynamicruntime.sample.gedra.SC
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import com.dynamicruntime.common.home.HEP
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.content.UIC
import com.dynamicruntime.common.gedra.sandboxOf
import com.dynamicruntime.common.util.toJsonMapOrEmpty

/**
 * Joining a demo client from `public` (issue #1248): on a reference deployment, a visitor becomes an administrator of
 * `acme` or `designdemo`, or a speaker, organizer or committee member of `confdemo` -- a user of their own identity in
 * that one shared client, with the session moved there. Nowhere else is it offered.
 *
 * On the two shared sample instances (issue #1736): one under the `reference` flavor, which offers joining and
 * provisions the two data-defined demos at boot, and one without it.
 */
class ClientJoinTest : StringSpec({
    val reference = SampleTestInstances.reference("clientJoinRef")
    val plain = SampleTestInstances.default("clientJoinPlain")

    fun joinable(user: TestUser) = user.getItems(JOIN.joinablePath)
    fun roleOf(rows: List<Map<String, Any?>>, client: String, role: String): Map<String, Any?> =
        rows.first { it[JOIN.client] == client }[JOIN.roles].toJsonListOfMaps().first { it[JOIN.name] == role }
    /** Joins [client] as [role], shown to the others as [name] (issue #2039); null sends none, as the person's own. */
    fun join(user: TestUser, client: String, role: String, name: String? = "Test Visitor") =
        user.postData(
            JOIN.joinPath,
            mapOf(JOIN.client to client, JOIN.role to role, JOIN.acknowledged to true) + listOfNotNull(name?.let { JOIN.shownName to it }),
        )

    "the reference deployment carries all three demos, designdemo provisioned at boot" {
        val clients = ClientService.get(reference)
        clients.present(DesignDemo.client).shouldNotBeNull()
        clients.present(ConfDemo.client).shouldNotBeNull()
        clients.present(SC.acme).shouldNotBeNull()
    }

    "a visitor in public is offered each demo client, with its roles" {
        val visitor = TestUser.create(reference, "looker@join1248.test")
        visitor.selfClient() shouldBe CL.public
        val rows = joinable(visitor)
        rows.map { it[JOIN.client] } shouldContainAll listOf(SC.acme, DesignDemo.client, ConfDemo.client)
        rows.first { it[JOIN.client] == ConfDemo.client }[JOIN.roles].toJsonListOfMaps().map { it[JOIN.name] } shouldBe
            listOf(ConfDemo.speakerRole, ConfDemo.organizerRole, ConfDemo.committeeRole)
        // Not joined yet: no user held in any role.
        roleOf(rows, SC.acme, PERSONA.admin)[JOIN.userId] shouldBe null
    }

    "joining acme makes the visitor its administrator there, of their own identity, and moves the session" {
        val visitor = TestUser.create(reference, "admin@join1248.test")
        val identity = visitor.getData(AEP.selfInfo)[UPF.identityId]
        val result = join(visitor, SC.acme, PERSONA.admin)
        val info = visitor.getData(AEP.selfInfo)
        info[UPF.client] shouldBe SC.acme
        info[UPF.userId] shouldBe result[JOIN.userId]
        info[UPF.identityId] shouldBe identity
        val roles = info[UPF.roles].toJsonListOfStrings()
        roles shouldContain ROLE.admin
        // The persona's roles and nothing more: the platform's capability never comes with a join.
        roles shouldNotContain ROLE.allClients
        visitor.expectError(EXC.notAuthorized, ADEP.users)

        // Back in public, the joined role shows its user, and joining again finds the same one.
        val again = TestUser.create(reference, "admin@join1248.test", userClient = CL.public)
        roleOf(joinable(again), SC.acme, PERSONA.admin)[JOIN.userId] shouldBe result[JOIN.userId]
        join(again, SC.acme, PERSONA.admin)[JOIN.userId] shouldBe result[JOIN.userId]
    }

    "each conference-demo role is a user of its own, with the role's persona, roles and labels" {
        val visitor = TestUser.create(reference, "conf@join1248.test")
        val committee = join(visitor, ConfDemo.client, ConfDemo.committeeRole)[JOIN.userId].toOptLong().shouldNotBeNull()
        val inPublic = TestUser.create(reference, "conf@join1248.test", userClient = CL.public)
        val organizer = join(inPublic, ConfDemo.client, ConfDemo.organizerRole)[JOIN.userId].toOptLong().shouldNotBeNull()
        organizer shouldNotBe committee
        val users = UserService.get(reference)
        val committeeRow = users.queryByUserId(reference, committee).shouldNotBeNull()
        // An editor (issue #1455): the persona's roles, so it reaches every talk and is no administrator.
        committeeRow.persona shouldBe PERSONA.editor
        committeeRow.personaSuffix shouldBe ""
        committeeRow.roles shouldBe listOf(ROLE.user, ROLE.editor)
        committeeRow.labels shouldBe listOf(ConfDemo.committeeLabel)
        val organizerRow = users.queryByUserId(reference, organizer).shouldNotBeNull()
        organizerRow.personaSuffix shouldBe ""
        organizerRow.labels shouldBe emptyList()
        // A speaker is an ordinary user.
        val speaker = join(TestUser.create(reference, "conf@join1248.test", userClient = CL.public), ConfDemo.client, ConfDemo.speakerRole)
        val speakerRow = users.queryByUserId(reference, speaker[JOIN.userId].toOptLong()!!).shouldNotBeNull()
        speakerRow.persona shouldBe PERSONA.member
        speakerRow.roles shouldNotContain ROLE.admin
    }

    "the shell says a joined demo client is a shared space, in its sandbox too, and nowhere else" {
        fun sharedDemo(user: TestUser) = user.getData(HEP.homeUiConfig)[UIC.state].toJsonMapOrEmpty()[HFLD.sharedDemo]
        val visitor = TestUser.create(reference, "shell@join1248.test")
        sharedDemo(visitor) shouldBe null
        join(visitor, SC.acme, PERSONA.admin)
        sharedDemo(visitor) shouldBe true
        // Every administrator who joined may open acme's sandbox, which is as shared, though its definition declares no roles.
        visitor.postData(AEP.openSandbox, emptyMap())
        visitor.selfClient() shouldBe sandboxOf(SC.acme)
        sharedDemo(visitor) shouldBe true
        // Without the flavor, acme is not a shared space.
        sharedDemo(TestUser.create(plain, "shell@join1248.test", userClient = SC.acme)) shouldBe null
    }

    "the shell tells a visitor in public that joining is offered, so the public home page asks (issue #1324)" {
        fun joinOffered(user: TestUser) = user.getData(HEP.homeUiConfig)[UIC.state].toJsonMapOrEmpty()[HFLD.joinOffered]
        joinOffered(TestUser.create(reference, "offered@join1324.test")) shouldBe true
        joinOffered(TestUser.create(reference, "inacme@join1324.test", userClient = SC.acme)) shouldBe null
        joinOffered(TestUser.create(plain, "offered@join1324.test")) shouldBe null
    }

    "designdemo, defined in stored configuration, is joined as its designer" {
        val visitor = TestUser.create(reference, "designer@join1248.test")
        join(visitor, DesignDemo.client, PERSONA.admin)
        visitor.selfClient() shouldBe DesignDemo.client
    }

    "a user an administrator disabled is not joined again; one deleted for good may join afresh" {
        val users = UserService.get(reference)
        val disabled = TestUser.create(reference, "disabled@join1248.test")
        val disabledId = join(disabled, SC.acme, PERSONA.admin)[JOIN.userId].toOptLong().shouldNotBeNull()
        users.deleteUser(reference.mkSubContext("joinTest", SC.acme), users.queryByUserId(reference, disabledId)!!, permanent = false)
        val back = TestUser.create(reference, "disabled@join1248.test", userClient = CL.public)
        roleOf(joinable(back), SC.acme, PERSONA.admin)[JOIN.removed] shouldBe true
        roleOf(joinable(back), SC.acme, PERSONA.admin)[JOIN.userId] shouldBe null
        back.expectError(EXC.badInput, JOIN.joinPath, mapOf(JOIN.client to SC.acme, JOIN.role to PERSONA.admin, JOIN.acknowledged to true))
            .toString() shouldContain "was disabled by one of its administrators"
        users.queryByUserId(reference, disabledId).shouldNotBeNull().enabled shouldBe false

        // A delete for good gives up the user's key, so the person joins as the role again with a user of their own.
        val deleted = TestUser.create(reference, "deleted@join1248.test")
        val deletedId = join(deleted, SC.acme, PERSONA.admin)[JOIN.userId].toOptLong().shouldNotBeNull()
        users.deleteUser(reference.mkSubContext("joinTest", SC.acme), users.queryByUserId(reference, deletedId)!!, permanent = true)
        val again = TestUser.create(reference, "deleted@join1248.test", userClient = CL.public)
        roleOf(joinable(again), SC.acme, PERSONA.admin)[JOIN.removed] shouldBe null
        join(again, SC.acme, PERSONA.admin)[JOIN.userId] shouldNotBe deletedId
    }

    "a visitor who has joined a client joins it as another role without the acknowledgment (issue #1410)" {
        fun joined(user: TestUser, client: String) = joinable(user).first { it[JOIN.client] == client }[JOIN.joined]
        fun joinUnacknowledged(user: TestUser, client: String, role: String) =
            user.postData(JOIN.joinPath, mapOf(JOIN.client to client, JOIN.role to role, JOIN.shownName to "Test Visitor"))
        val visitor = TestUser.create(reference, "returning@join1410.test")
        joined(visitor, ConfDemo.client) shouldBe null
        val speaker = join(visitor, ConfDemo.client, ConfDemo.speakerRole)[JOIN.userId].toOptLong().shouldNotBeNull()

        val back = TestUser.create(reference, "returning@join1410.test", userClient = CL.public)
        joined(back, ConfDemo.client) shouldBe true
        // Only the client joined: another still asks.
        joined(back, SC.acme) shouldBe null
        back.expectError(EXC.badInput, JOIN.joinPath, mapOf(JOIN.client to SC.acme, JOIN.role to PERSONA.admin))
            .toString() shouldContain "shared demo space"
        val organizer = joinUnacknowledged(back, ConfDemo.client, ConfDemo.organizerRole)[JOIN.userId].toOptLong().shouldNotBeNull()
        back.getData(AEP.selfInfo)[UPF.userId] shouldBe organizer

        // Users an administrator disabled still count: the visitor joined, and acknowledged it then.
        val users = UserService.get(reference)
        for (userId in listOf(speaker, organizer)) {
            users.deleteUser(reference.mkSubContext("joinTest", ConfDemo.client), users.queryByUserId(reference, userId)!!, permanent = false)
        }
        val again = TestUser.create(reference, "returning@join1410.test", userClient = CL.public)
        joined(again, ConfDemo.client) shouldBe true
        joinUnacknowledged(again, ConfDemo.client, ConfDemo.committeeRole)[JOIN.userId].toOptLong().shouldNotBeNull()
    }

    "a joined user takes the person's name, and the switcher names it by its role (issue #1689)" {
        val visitor = TestUser.create(reference, "pat@join1689.test", userClient = CL.public, name = "Pat Visitor")
        val publicUser = visitor.userId
        val speaker = join(visitor, ConfDemo.client, ConfDemo.speakerRole, name = null)[JOIN.userId].toOptLong().shouldNotBeNull()
        visitor.getData(AEP.selfInfo)[UPF.name] shouldBe "Pat Visitor"
        visitor.postData(AEP.switchUser, mapOf(AFLD.userId to publicUser))
        val committee = join(visitor, ConfDemo.client, ConfDemo.committeeRole, name = null)[JOIN.userId].toOptLong().shouldNotBeNull()
        // The role each was joined as, by its label; none for the public user, who joined nothing.
        val roles = visitor.getData(AEP.selfUsers)[AFLD.users].toJsonListOfMaps().associate { it[UCF.userId] to it[UCF.roleLabel] }
        roles shouldBe mapOf(publicUser to null, speaker to "Speaker", committee to "Committee member")

        // A name the joined user already has stays: a rename on the profile survives joining again.
        visitor.postData(AEP.profileSetName, mapOf(AFLD.name to "Pat (committee)"))
        visitor.postData(AEP.switchUser, mapOf(AFLD.userId to publicUser))
        join(visitor, ConfDemo.client, ConfDemo.committeeRole, name = null)[JOIN.userId] shouldBe committee
        visitor.getData(AEP.selfInfo)[UPF.name] shouldBe "Pat (committee)"
    }

    "a join is refused without the acknowledgment, and for what is not offered" {
        val visitor = TestUser.create(reference, "careful@join1248.test")
        visitor.expectError(EXC.badInput, JOIN.joinPath, mapOf(JOIN.client to SC.acme, JOIN.role to PERSONA.admin))
            .toString() shouldContain "shared demo space"
        visitor.expectError(
            EXC.badInput, JOIN.joinPath, mapOf(JOIN.client to "globex", JOIN.role to PERSONA.admin, JOIN.acknowledged to true),
        ).toString() shouldContain "not a client you may join"
        visitor.expectError(
            EXC.badInput, JOIN.joinPath, mapOf(JOIN.client to SC.acme, JOIN.role to "owner", JOIN.acknowledged to true),
        ).toString() shouldContain "not a role"
        // Nothing was made: the visitor is still in public.
        visitor.selfClient() shouldBe CL.public
    }

    "joining is absent outside public, and on a deployment that does not offer it" {
        val inAcme = TestUser.create(reference, "elsewhere@join1248.test", userClient = SC.acme)
        inAcme.expectError(EXC.notFound, JOIN.joinablePath)
        inAcme.expectError(EXC.notFound, JOIN.joinPath, mapOf(JOIN.client to SC.acme, JOIN.role to PERSONA.admin, JOIN.acknowledged to true))

        val visitor = TestUser.create(plain, "plain@join1248.test")
        visitor.selfClient() shouldBe CL.public
        visitor.expectError(EXC.notFound, JOIN.joinablePath)
        visitor.expectError(EXC.notFound, JOIN.joinPath, mapOf(JOIN.client to SC.acme, JOIN.role to PERSONA.admin, JOIN.acknowledged to true))
    }

    "a visitor of a shared demo sees no other person's address, finds nobody by one, and mails nobody (issue #2039)" {
        val ada = TestUser.create(reference, "ada@vpriv2039.test", name = "Ada")
        val adaId = join(ada, SC.acme, PERSONA.admin, name = null)[JOIN.userId].toOptLong().shouldNotBeNull()
        val bob = TestUser.create(reference, "bob@vpriv2039.test", name = "Bob")
        val bobId = join(bob, SC.acme, PERSONA.admin, name = null)[JOIN.userId].toOptLong().shouldNotBeNull()
        // The shell says Ada is a visitor of the demo, so the Users page offers no mail.
        ada.getData(HEP.homeUiConfig)[UIC.state].toJsonMapOrEmpty()[HFLD.demoVisitor] shouldBe true

        // The listing: Bob is there by name, with no address; Ada's own address is hers to see.
        val rows = ada.getItems(UADEP.users).associateBy { it[ADF.userId].toOptLong() }
        val bobRow = rows[bobId].shouldNotBeNull()
        bobRow[ADF.primaryId] shouldBe null
        bobRow[ADF.addressHidden] shouldBe true
        bobRow[ADF.name] shouldBe "Bob"
        bobRow.toString() shouldNotContain "bob@vpriv2039.test"
        rows[adaId].shouldNotBeNull()[ADF.primaryId] shouldBe "ada@vpriv2039.test"
        rows[adaId]!![ADF.addressHidden] shouldBe null
        // Neither search finds Bob by his address, nor orders anyone by it; both find him by his name.
        fun ids(items: List<Map<String, Any?>>) = items.map { it[ADF.userId].toOptLong() }
        ids(ada.getItems(UADEP.users, mapOf(ADF.search to "bob@vpriv"))) shouldNotContain bobId
        ids(ada.getItems(UADEP.userSearch, mapOf(EI.q to "bob@vpriv"))) shouldNotContain bobId
        ids(ada.getItems(UADEP.userSearch, mapOf(USF.email to "bob@vpriv"))) shouldNotContain bobId
        ids(ada.getItems(UADEP.userSearch, mapOf(EI.q to "Bob"))) shouldContain bobId
        ada.getItems(UADEP.userSearch).toString() shouldNotContain "bob@vpriv2039.test"
        // Nor does naming him by his address reach him: a form listing for him by address knows no such user, by id it does.
        ada.expectError(EXC.badInput, clientPath(GEP.formDocs, SC.acme), args = mapOf(EI.user to "bob@vpriv2039.test"))
        ada.getItems(clientPath(GEP.formDocs, SC.acme), mapOf(EI.user to bobId.toString()))

        // No mail: no invitation, no reminder, and no user at another address.
        ada.expectError(EXC.notAuthorized, UADEP.userRemind, mapOf(ADF.userId to bobId)).toString() shouldContain "sends no mail"
        ada.expectError(EXC.notAuthorized, UADEP.userInvite, mapOf(ADF.userId to bobId))
        ada.expectError(
            EXC.notAuthorized, UADEP.userCreate,
            mapOf(ADF.primaryId to "stranger@vpriv2039.test", ADF.roles to listOf(ROLE.user)),
        )
        UserService.get(reference).queryIdentityByAddress(reference, "stranger@vpriv2039.test") shouldBe null

        // A further user Ada makes for herself there is a visitor's too: acting as it is no way out.
        val adaB = ada.postData(UADEP.userCreate, mapOf(ADF.primaryId to "ada@vpriv2039.test", ADF.persona to PERSONA.admin, ADF.personaSuffix to "B"))[ADF.userId]
            .toOptLong().shouldNotBeNull()
        ada.postData(AEP.switchUser, mapOf(AFLD.userId to adaB))
        ada.getData(HEP.homeUiConfig)[UIC.state].toJsonMapOrEmpty()[HFLD.demoVisitor] shouldBe true
        ada.getItems(UADEP.users).first { it[ADF.userId].toOptLong() == bobId }[ADF.primaryId] shouldBe null
        ada.expectError(EXC.notAuthorized, UADEP.userRemind, mapOf(ADF.userId to bobId))

        // With env auth -- the deployment's own people, who may become anyone -- even a visitor sees the address.
        ada.client.alwaysWithTestAccess()
        ada.getItems(UADEP.users).first { it[ADF.userId].toOptLong() == bobId }[ADF.primaryId] shouldBe "bob@vpriv2039.test"
        ada.getData(HEP.homeUiConfig)[UIC.state].toJsonMapOrEmpty()[HFLD.demoVisitor] shouldBe null

        // The deployment's own administrators are no visitors: they see the address, and find Bob by it in either field.
        val root = TestUser.createFullAdmin(reference, "root@vpriv2039.test")
        root.getItems(ADEP.users, mapOf(ADF.search to "bob@vpriv")).map { it[ADF.primaryId] } shouldContain "bob@vpriv2039.test"
        ids(root.getItems(ADEP.userSearch, mapOf(USF.publicName to "bob@vpriv"))) shouldContain bobId

        // A report no person runs -- a stored snapshot's -- carries no address in a shared demo, whoever reads it later.
        val bobUser = UserService.get(reference).queryByUserId(reference, bobId).shouldNotBeNull()
        VisitorPrivacy.reportAddress(reference.mkSubContext("snapshot", SC.acme), SC.acme, bobUser) shouldBe null
        val hubUser = UserService.get(reference).queryByUserId(reference, root.userId).shouldNotBeNull()
        VisitorPrivacy.reportAddress(reference.mkSubContext("snapshot", CL.hub), CL.hub, hubUser) shouldBe "root@vpriv2039.test"
    }

    "a join sent no name takes the person's own, as the role shows it, and one sent is kept as it is (issue #2125)" {
        val users = UserService.get(reference)
        val address = "pat@names2125.test"
        fun nameAfterJoining(role: String, given: String?): String? {
            val inPublic = TestUser.create(reference, address, userClient = CL.public, name = "Pat")
            val userId = join(inPublic, ConfDemo.client, role, given)[JOIN.userId].toOptLong().shouldNotBeNull()
            return users.queryByUserId(reference, userId).shouldNotBeNull().name
        }
        // A speaker fills in forms, so the role adds nothing.
        nameAfterJoining(ConfDemo.speakerRole, null) shouldBe "Pat"
        nameAfterJoining(ConfDemo.committeeRole, null) shouldBe "Pat (Committee)"
        nameAfterJoining(ConfDemo.organizerRole, "Olive") shouldBe "Olive"
        // A user that has a name keeps it when joined again with none.
        nameAfterJoining(ConfDemo.organizerRole, null) shouldBe "Olive"
        // The Join page is told what each role adds.
        val rows = joinable(TestUser.create(reference, address, userClient = CL.public))
        roleOf(rows, ConfDemo.client, ConfDemo.committeeRole)[JOIN.nameSuffix] shouldBe "Committee"
        roleOf(rows, ConfDemo.client, ConfDemo.speakerRole)[JOIN.nameSuffix] shouldBe null
    }

    "a visitor is shown by a name, never an address: a join needs one, and none at all reads as a visitor (issue #2039)" {
        val nameless = TestUser.create(reference, "nameless@vpriv2039.test")
        // Refused before anything was made: still in public.
        nameless.expectError(
            EXC.badInput, JOIN.joinPath, mapOf(JOIN.client to SC.acme, JOIN.role to PERSONA.admin, JOIN.acknowledged to true),
        ).toString() shouldContain "will see you by"
        nameless.selfClient() shouldBe CL.public
        // Given a name, it joins with it.
        val joined = join(nameless, SC.acme, PERSONA.admin, name = "Nell")[JOIN.userId].toOptLong().shouldNotBeNull()
        val users = UserService.get(reference)
        users.queryByUserId(reference, joined).shouldNotBeNull().name shouldBe "Nell"
        // A visitor who clears their name is shown as a visitor, not by their address.
        nameless.postData(AEP.profileSetName, mapOf(AFLD.name to ""))
        users.queryByUserId(reference, joined).shouldNotBeNull().publicName() shouldBe "Visitor $joined"
    }
})
