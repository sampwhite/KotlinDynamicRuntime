package com.dynamicruntime.sample

import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.content.UIC
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.UPF
import com.dynamicruntime.common.datafile.DFILE
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.fileref.FREF
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientJoinRole
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.DUF
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GSORT
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.JOIN
import com.dynamicruntime.common.gedra.VisitorPrivacy
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.sandboxOf
import com.dynamicruntime.common.gedra.workflow.PFO
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFP
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfParams
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.WfWindow
import com.dynamicruntime.common.gedra.workflow.WfWindows
import com.dynamicruntime.common.gedra.workflow.prefillFromOwner
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.home.HEP
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.http.request.ContentData
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.simulation.DesignDemo
import com.dynamicruntime.common.sql.PF
import com.dynamicruntime.common.user.ADEP
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.AFLD
import com.dynamicruntime.common.user.AKEY
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.user.UCF
import com.dynamicruntime.common.user.USF
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.webasset.WAS
import com.dynamicruntime.kdn.confdemo.ConfDemo
import com.dynamicruntime.sample.gedra.SC
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.days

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

    "a visitor is told no other person's address wherever a page names them: forms, user fields, and API keys (issue #2039)" {
        val users = UserService.get(reference)
        val formDocs = clientPath(GEP.formDocs, ConfDemo.client)
        val domain = "@named2039.test"
        // Ada administers the demo as its organizer. Bob joined it too, and Cy -- one of the client's own users, who joined
        // nothing -- has neither a name nor a username, so anything naming him falls back to his address.
        val ada = TestUser.create(reference, "ada$domain", name = "Ada")
        val adaId = join(ada, ConfDemo.client, ConfDemo.organizerRole, name = null)[JOIN.userId].toOptLong().shouldNotBeNull()
        val bob = TestUser.create(reference, "bob$domain", name = "Bob")
        val bobId = join(bob, ConfDemo.client, ConfDemo.speakerRole, name = null)[JOIN.userId].toOptLong().shouldNotBeNull()
        val cy = TestUser.create(reference, "cy$domain", userClient = ConfDemo.client)
        for ((who, title) in listOf(ada to "Ada's", bob to "Bob's", cy to "Cy's")) {
            who.postData(
                clientPath(GEP.formDocCreate, ConfDemo.client),
                mapOf(GDF.entries to listOf(mapOf(GE.traitId to "kdr:name", GE.data to mapOf("name" to "$title talk")))),
            )
        }
        for (who in listOf(bob, cy)) who.postData(AKEY.selfCreate, mapOf(AKEY.name to "a program"))

        // The forms list's User column: Bob by name, Cy by neither, and Ada's own address, which is hers to see.
        fun ownersFor(user: TestUser, vararg more: Pair<String, Any?>) =
            user.getItems(formDocs, mapOf(EI.includeUsers to true, EP.limit to 500) + more)
                .map { it[PF.userId].toOptLong() to it[GDF.owner].toJsonMapOrEmpty() }
        val owners = ownersFor(ada).toMap()
        owners[bobId].shouldNotBeNull().let { it[DUF.name] to it[DUF.email] } shouldBe ("Bob" to null)
        owners[cy.userId].shouldNotBeNull().let { it[DUF.name] to it[DUF.email] } shouldBe (null to null)
        owners[adaId].shouldNotBeNull()[DUF.email] shouldBe "ada$domain"
        // Sorted by owner, the nameless come last whichever way it runs, so the order says nothing of their address.
        for (dir in listOf(GSORT.asc, GSORT.desc)) {
            ownersFor(ada, GSORT.sort to GSORT.owner, GSORT.sortDir to dir).last().first shouldBe cy.userId
        }
        // Nor does the user a listing is confined to say it.
        for (id in listOf(bobId, cy.userId)) {
            val summary = ada.client.sendJsonGetRequest(formDocs, mapOf(EI.user to id.toString()))[EP.summary].toJsonMapOrEmpty()
            val scoped = summary[GDF.scopeUser].toJsonMapOrEmpty()
            scoped[DUF.userId].toOptLong() shouldBe id
            scoped.toString() shouldNotContain domain
        }

        // Who a user field may name: never Cy, whom the picker could show only by address, and nobody is found by one.
        val candidates = clientPath(GEP.formDocUserCandidates, ConfDemo.client)
        fun candidateIds(q: String) = ada.getItems(candidates, mapOf(EI.q to q, EP.limit to 500)).map { it[GDF.userId].toOptLong() }
        candidateIds("Bob") shouldContain bobId
        candidateIds("bob$domain") shouldBe emptyList()
        candidateIds("cy$domain") shouldBe emptyList()

        // API keys: the owner by name, never by address, in the listing and in what a change to a key answers.
        val keys = ada.getItems(AKEY.adminKeys)
        keys.map { it[PF.userId].toOptLong() } shouldContainAll listOf(bobId, cy.userId)
        keys.toString() shouldNotContain domain
        val bobsKey = keys.first { it[PF.userId].toOptLong() == bobId }
        bobsKey[AKEY.ownerName] shouldBe "Bob"
        ada.postData(AKEY.adminRevoke, mapOf(AKEY.keyId to bobsKey[AKEY.keyId])).toString() shouldNotContain domain

        // A report's name goes the same way as the address it would repeat.
        val cyRow = users.queryByUserId(reference, cy.userId).shouldNotBeNull()
        val snapshot = reference.mkSubContext("snapshot", ConfDemo.client)
        VisitorPrivacy.reportName(snapshot, ConfDemo.client, cyRow, cyRow.publicName()) shouldBe null

        // The deployment's own administrator is no visitor, and is told each address as before.
        val root = TestUser.createFullAdmin(reference, "root$domain")
        ownersFor(root, EI.client to ConfDemo.client).toMap().let { seen ->
            seen[bobId].shouldNotBeNull()[DUF.email] shouldBe "bob$domain"
            seen[cy.userId].shouldNotBeNull()[DUF.email] shouldBe "cy$domain"
        }
    }

    "nor is a visitor told one by an approval, a prefill, a setting, an image, or a name that is an address (issue #2039)" {
        val client = "toldby2039"
        val domain = "@$client.test"
        val users = UserService.get(reference)
        val setup = reference.mkSubContext("setup", client).also { it.userId = 20390L }
        val config = gedraConfig(reference, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = "Named", usageType = ClientUsageType.demo, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), includedTraits = listOf(GT.name),
                    userLabels = listOf("reviewer"),
                    joinRoles = listOf(ClientJoinRole("organizer", "Organizer", PERSONA.admin, "Run it.")),
                ),
            )
            trait("ContactEntry", "contact", setOf(GedraDataType.formDoc), "Whose form it is.") {
                property("publicName", "What others call them.")
            }
            cfact("accepted", "named", "The form is accepted.", scope = CScope.engagement)
            workflow("details", WfEntry.coreDetails) {
                task("fill", "Fill it in") {
                    trait("contact", required = false)
                    function(prefillFromOwner { userAttribute = PFO.publicName; targetTrait = "contact"; targetValuePath = "publicName" })
                    save("go", "Save", WfSaveKind.edit)
                }
            }
            workflow("review", WfEntry.normal) {
                task("accept", "Accept it") {
                    approval("accepted", "Accept this form?", "Accept")
                    function(userHasLabel { label = "reviewer" })
                }
            }
        }
        GedraConfigService.get(reference).writeConfig(setup, config)
        GedraConfigReload.reloadClient(reference, client)

        // Cy administers the client with neither a name nor a username. Dee's name is an address, and she has a username.
        val cy = TestUser.create(reference, "cy$domain", level = ROLE.admin, userClient = client)
        val dee = TestUser.create(reference, "dee$domain", userClient = client, name = "dee$domain")
        users.queryByUserId(reference, dee.userId).shouldNotBeNull().let { it.username = "dee2039"; users.updateUser(reference, it) }
        cy.postData(UADEP.userSetLabels, mapOf(ADF.userId to cy.userId, ADF.labels to listOf("reviewer")))
        fun form(who: TestUser) = who.postItem(
            GEP.formDocCreate, mapOf(GDF.entries to listOf(mapOf(GE.traitId to GT.name, GE.data to mapOf(GT.nameField to "A form")))),
        )[GDF.gedraId].toOptStr().shouldNotBeNull()
        val cysForm = form(cy)
        val deesForm = form(dee)
        dee.postData(GEP.workflowEngage, mapOf(GDF.gedraId to deesForm, WFD.workflowId to "review"))
        cy.postData(GEP.workflowApprove, mapOf(GDF.gedraId to deesForm, GDF.workflowId to "review", GDF.taskId to "accept"))
        val windows = WfWindows(lifetime = WfWindow(end = reference.instanceNow() + 30.days))
        cy.postData(UADEP.clientWorkflowParams, mapOf(WFD.workflowId to "review", WFP.params to WfParams(windows).toInfo()))
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
        val image = ContentData(png, "image/png", saveAsFilename = "icon.png", inLine = false)
        cy.upload(UADEP.clientWebUpload, mapOf(WAS.slot to WAS.favicon, WAS.file to image))[EP.status] shouldBe null
        cy.upload(UADEP.clientFilesUpload, mapOf(CCT.refId to "logo", FREF.file to image))[EP.status] shouldBe null
        dee.postData(AKEY.selfCreate, mapOf(AKEY.name to "a program"))

        // Everything that names either of them, as the page it is on reads it.
        fun taskOf(who: TestUser, gid: String, workflowId: String) =
            who.getData(GEP.workflowView, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId))[WFD.tasks].toJsonListOfMaps().single()
        fun namedTo(who: TestUser): Map<String, Any?> = mapOf(
            "approval" to taskOf(who, deesForm, "review")[WVF.approval],
            "prefill" to taskOf(who, cysForm, "details")[WVF.entries],
            "settings" to who.getItem(UADEP.clientWorkflows),
            "web images" to who.getItems(UADEP.clientWeb),
            "a web image's record" to who.getItem(UADEP.clientWebDownloadMeta, mapOf(WAS.slot to WAS.favicon)),
            "file refs" to who.getItems(UADEP.clientFiles),
            "a file ref's record" to who.getItem(UADEP.clientFilesDownloadMeta, mapOf(CCT.refId to "logo")),
        )
        // Cy, who is no visitor, finds the address in each: so a visitor's not finding it says something.
        for ((what, read) in namedTo(cy)) withClue(what) { read.toString() shouldContain "cy$domain" }

        val ada = TestUser.create(reference, "ada$domain", name = "Ada")
        join(ada, client, "organizer", name = null)
        for ((what, read) in namedTo(ada)) withClue(what) { read.toString() shouldNotContain domain }

        // Dee's name is withheld, being an address, and her username is shown in its place.
        val owner = ada.getItems(GEP.formDocs, mapOf(EI.includeUsers to true)).first { it[GDF.gedraId] == deesForm }[GDF.owner]
        owner.toJsonMapOrEmpty()[DUF.name] shouldBe "dee2039"
        ada.getItems(AKEY.adminKeys).single { it[PF.userId].toOptLong() == dee.userId }[AKEY.ownerName] shouldBe "dee2039"
        ada.getItems(GEP.formDocUserCandidates, mapOf(EI.q to "dee")).map { it[GDF.shownName] } shouldBe listOf("dee2039")

        // The Files page and a report show the name on the profile alone, so each is sent none.
        dee.postItem(DFILE.beginPath, mapOf(DFILE.name to "icon.png", DFILE.mimeType to "image/png", DFILE.declaredSize to png.size))
        dee.getItems(DFILE.listPath).single()[DFILE.ownerName] shouldBe "dee$domain"
        ada.getItems(DFILE.listPath).single()[DFILE.ownerName] shouldBe null
        val deeRow = users.queryByUserId(reference, dee.userId).shouldNotBeNull()
        VisitorPrivacy.reportName(reference.mkSubContext("snapshot", client), client, deeRow, deeRow.name) shouldBe null
        VisitorPrivacy.reportName(reference.mkSubContext("snapshot", client), client, deeRow, deeRow.publicName()) shouldBe "dee2039"

        // The Users page is sent neither, finds nobody by one, and an edit that sends no name back keeps the one withheld.
        val listed = ada.getItems(UADEP.users)
        listed.map { it[ADF.userId].toOptLong() } shouldContainAll listOf(cy.userId, dee.userId)
        listed.filter { it[ADF.userId].toOptLong() in listOf(cy.userId, dee.userId) }.toString() shouldNotContain domain
        ada.getItems(UADEP.users, mapOf(ADF.search to "dee$domain")) shouldBe emptyList()
        ada.postData(UADEP.userSetName, mapOf(ADF.userId to dee.userId, ADF.isEntity to true))
        users.queryByUserId(reference, dee.userId).shouldNotBeNull().let { it.name to it.isEntity } shouldBe ("dee$domain" to true)
    }

    "a visitor has no API key that acts as another person, whatever their role, and may still revoke theirs (issue #2039)" {
        val domain = "@keys2039.test"
        fun joined(local: String, role: String): TestUser =
            TestUser.create(reference, "$local$domain").also { join(it, ConfDemo.client, role, name = local) }
        fun idOf(user: TestUser) = user.getData(AEP.selfInfo)[UPF.userId].toOptLong().shouldNotBeNull()
        val ada = joined("Ada", ConfDemo.organizerRole)
        val bob = joined("Bob", ConfDemo.speakerRole)
        val fay = joined("Fay", ConfDemo.committeeRole)
        val eve = joined("Eve", ConfDemo.organizerRole)
        // A member of the demo who never joined it, and Eve once Ada has made her an ordinary user, are no way around it.
        val own = TestUser.create(reference, "staff$domain", userClient = ConfDemo.client, name = "Staff")
        ada.postData(UADEP.userSetRoles, mapOf(ADF.userId to idOf(eve), ADF.roles to listOf(ROLE.user)))
        fun ask(userId: Long) = mapOf(AKEY.userId to userId, AKEY.name to "a program", AKEY.access to AKEY.read)
        for (other in listOf(bob, fay, eve, own)) withClue(other.userId) {
            ada.expectError(EXC.notAuthorized, AKEY.adminCreate, ask(idOf(other))).toString() shouldContain "as a visitor"
        }

        // Nor may she add to a key Bob made. She may take from it, and the answer says as little of him as the listing.
        val made = bob.postData(AKEY.selfCreate, mapOf(AKEY.name to "his own"))[AKEY.key].toJsonMapOrEmpty()
        val bobsKey = mapOf(AKEY.keyId to made[AKEY.keyId])
        ada.expectError(EXC.notAuthorized, AKEY.adminAccess, bobsKey + (AKEY.access to AKEY.full))
        ada.expectError(EXC.notAuthorized, AKEY.adminExtend, bobsKey + (AKEY.days to 5))
        ada.postData(AKEY.adminAccess, bobsKey + (AKEY.access to AKEY.read)).toString() shouldNotContain domain
        ada.postData(AKEY.adminRevoke, bobsKey)[AKEY.status] shouldBe AKEY.revoked

        // Her own keys are hers, on either surface, and the demo's own administrator is no visitor.
        ada.postData(AKEY.selfCreate, mapOf(AKEY.name to "mine"))[AKEY.secret].shouldNotBeNull()
        ada.postData(AKEY.adminCreate, ask(idOf(ada)))[AKEY.secret].shouldNotBeNull()
        val chief = TestUser.create(reference, "chief$domain", level = ROLE.admin, userClient = ConfDemo.client)
        chief.postData(AKEY.adminCreate, ask(idOf(bob)))[AKEY.secret].shouldNotBeNull()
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
