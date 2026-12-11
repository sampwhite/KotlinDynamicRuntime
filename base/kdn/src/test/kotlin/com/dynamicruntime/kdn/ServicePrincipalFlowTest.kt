package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.EndpointKind
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.KdrEndpoint
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.http.request.TestHttpClient
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.user.ActsAsCall
import com.dynamicruntime.common.user.ApiKeyAccess
import com.dynamicruntime.common.user.AKEY
import com.dynamicruntime.common.user.DeclaredPrincipal
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.user.ReadScopeRules
import com.dynamicruntime.common.user.SVCP
import com.dynamicruntime.common.user.ServicePrincipalDef
import com.dynamicruntime.common.user.ServicePrincipals
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.principalAddressOf
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Service principals over real HTTP (issue #2033): a fixture client declared in code with a principal, and two endpoints
 * acting as it -- one listing the client's notes, one trying to write one. The principal's user is made at boot; the
 * listing answers the same to an anonymous caller, a signed-in one, and one of another client, as the principal and
 * reading as an editor; the write is refused; the real caller is kept beside it; and the boot refuses what is declared
 * wrong.
 */
class ServicePrincipalFlowTest : StringSpec({
    // Its own instance (issue #1075): ServicePrincipalFixtureComponent, a fixture component no shared entry has.
    val cxt = Startup.mkTestBootCxt("servicePrincipal", "servicePrincipalTest", emptyMap(), listOf(ServicePrincipalFixtureComponent()))
    val client = ServicePrincipalFixtureComponent.client
    val users = UserService.get(cxt)
    val principalRow = users.queryIdentityByAddress(cxt, principalAddressOf(ServicePrincipalFixtureComponent.principal))
        ?.let { users.userInClient(cxt, it, client) }

    // Two people of the client, each with a note of their own.
    val ada = TestUser.create(cxt, "ada@$client.test", userClient = client)
    val bob = TestUser.create(cxt, "bob@$client.test", userClient = client)
    fun note(user: TestUser, text: String): String {
        val owner = cxt.mkSubContext("note", client).also { it.userId = user.userId }
        val entry = mapOf(GE.traitId to ServicePrincipalFixtureComponent.trait, GE.data to mapOf("text" to text))
        return GedraDataService.get(cxt).createGedra(owner, GedraDataType.formDoc, listOf(entry)).gedraId.fullId
    }
    val notes = listOf(note(ada, "Ada's"), note(bob, "Bob's"))

    fun listed(items: List<Map<String, Any?>>) = items.map { it["id"].toOptStr() }

    "the boot makes the principal's user: in its client, an editor, at an address that takes no mail" {
        val row = principalRow.shouldNotBeNull()
        row.enabled shouldBe true
        row.client shouldBe client
        row.persona shouldBe PERSONA.editor
        row.roles.toSet() shouldBe SVCP.roles
        row.primaryId shouldBe "${ServicePrincipalFixtureComponent.principal}@${SVCP.domain}"
    }

    "an anonymous caller is answered as the principal, which reads the whole client as an editor does" {
        val anonymous = TestHttpClient(cxt.instanceConfig)
        val items = anonymous.sendJsonGetRequest(ServicePrincipalFixtureComponent.notes)[EP.items].toJsonListOfMaps()
        listed(items) shouldContainExactlyInAnyOrder notes
        items.forEach {
            it["actingUser"] shouldBe principalRow!!.userId
            it["caller"] shouldBe "as principal '${ServicePrincipalFixtureComponent.principal}' for anonymous"
        }
    }

    "a signed-in caller, of the client or another, gets the same answer, and is kept beside the principal" {
        val outsider = TestUser.create(cxt, "carol@elsewhere2033.test")
        for (caller in listOf(ada, outsider)) {
            val items = caller.getItems(ServicePrincipalFixtureComponent.notes)
            listed(items) shouldContainExactlyInAnyOrder notes
            items.forEach {
                it["actingUser"] shouldBe principalRow!!.userId
                it["caller"] shouldBe "as principal '${ServicePrincipalFixtureComponent.principal}' for user ${caller.userId}"
            }
        }
        // Their own reach is unchanged: Ada, a member, still sees only her own note through her own scope.
        listed(ada.getItems(ServicePrincipalFixtureComponent.ownNotes)) shouldBe listOf(notes[0])
    }

    "a write attempted under the principal is refused" {
        val anonymous = TestHttpClient(cxt.instanceConfig).sendJsonGetRequest(ServicePrincipalFixtureComponent.tryWrite)
        anonymous[EP.status] shouldBe EXC.notAuthorized
        anonymous[EP.errorMessage].toOptStr().shouldNotBeNull() shouldContain "reads forms only; it may not create a form"
        ada.expectError(EXC.notAuthorized, ServicePrincipalFixtureComponent.tryWrite)
    }

    "a principal an administrator disabled, or gave other roles, refuses until put right" {
        val row = users.queryByUserId(cxt, principalRow!!.userId)!!
        row.enabled = false
        users.updateUser(cxt, row)
        ada.expectError(EXC.notAuthorized, ServicePrincipalFixtureComponent.notes)
        val disabled = users.queryByUserId(cxt, row.userId)!!
        disabled.enabled = true
        disabled.roles = listOf(ROLE.user, ROLE.admin)
        users.updateUser(cxt, disabled)
        ada.expectError(EXC.notAuthorized, ServicePrincipalFixtureComponent.notes)
        val promoted = users.queryByUserId(cxt, row.userId)!!
        promoted.roles = SVCP.roles.toList()
        users.updateUser(cxt, promoted)
        listed(ada.getItems(ServicePrincipalFixtureComponent.notes)) shouldContainExactlyInAnyOrder notes
    }

    "the log names the principal and the real caller" {
        ActsAsCall("svc-a", null, null).logText() shouldBe "as principal 'svc-a' for anonymous"
        ActsAsCall("svc-a", "12", null).logText() shouldBe "as principal 'svc-a' for user 12"
        ActsAsCall("svc-a", "12", ApiKeyAccess("k1", AKEY.read)).logText() shouldBe "as principal 'svc-a' for key k1 (user 12)"
    }

    "the boot refuses a principal declared wrong" {
        fun declared(name: String, client: String = "acme") = DeclaredPrincipal(ServicePrincipalDef(name, client, "A principal."), "test")
        fun refusal(vararg principals: DeclaredPrincipal) =
            shouldThrow<KdrException> { ServicePrincipals.checkDeclared(principals.toList()) }.message.orEmpty()
        refusal(declared("Svc")) shouldContain "lower-case letters"
        refusal(declared("svc-a"), declared("svc-a")) shouldContain "declared by both"
        refusal(declared("svc-a", "public")) shouldContain "never 'public'"
        refusal(declared("svc-a", " acme")) shouldContain "not a client's id"
        ServicePrincipals.checkDeclared(listOf(declared("svc-a"), declared("svc-b")))
    }

    "the boot refuses a principal in a client not defined in code, and an endpoint that cannot act as one" {
        val fixture = ServicePrincipals.declared(cxt.instanceConfig)
        fun refusal(principals: List<DeclaredPrincipal>, endpoints: List<KdrEndpoint> = emptyList()) =
            shouldThrow<KdrException> { ServicePrincipals.checkBoot(cxt, principals, endpoints) }.message.orEmpty()
        // A client nobody defined, and one defined only by stored configuration.
        refusal(listOf(DeclaredPrincipal(ServicePrincipalDef("svc-x", "nosuch2033", "None."), "test"))) shouldContain
            "is not one defined in code"
        val stored = "svcpstored2033"
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", stored), clientConfig(cxt, stored))
        refusal(listOf(DeclaredPrincipal(ServicePrincipalDef("svc-y", stored, "Stored."), "test"))) shouldContain
            "is not one defined in code"
        // Endpoints: a principal nobody declared, a method that writes, one copied per client, a section the principal
        // cannot pass, and one in the svcp section acting as nobody (issue #2080).
        fun endpoint(path: String, method: HttpMethod = HttpMethod.GET, actsAs: String? = ServicePrincipalFixtureComponent.principal) =
            KdrEndpoint(
                path, method, EndpointKind.list, "svcpcheck", "A check.", null, null, true, emptyMap(), false,
                { _, _ -> emptyList<Any>() }, actsAs = actsAs,
            )
        refusal(fixture, listOf(endpoint("/fixture/svcp/a", actsAs = "svc-nobody"))) shouldContain "no loaded component declares"
        refusal(fixture, listOf(endpoint("/fixture/svcp/b", HttpMethod.POST))) shouldContain "is not a GET"
        refusal(fixture, listOf(endpoint("/gedra/svcp/e"))) shouldContain "gets a copy per client"
        refusal(fixture, listOf(endpoint("/admin/svcp/c"))) shouldContain "whose rules a principal does not meet"
        refusal(fixture, listOf(endpoint("/svcp/svcp/g", actsAs = null))) shouldContain
            "'GET /svcp/svcp/g' is in the 'svcp' section, what a public website reads, and acts as no principal"
        ServicePrincipals.checkBoot(
            cxt, fixture, listOf(endpoint("/fixture/svcp/d"), endpoint("/demo/svcp/f"), endpoint("/svcp/svcp/h")),
        )
    }
})

/** A client defined as [client], with the fixture's note trait. */
private fun clientConfig(cxt: KdrCxt, client: String): GedraConfig =
    gedraConfig(cxt, "main", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev,
                audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
            ),
        )
        trait("NoteEntry", "${client}Note", setOf(GedraDataType.formDoc), "A note.") {
            property("text", "What it says.")
        }
    }

/**
 * A fixture component (issue #2033): a client defined in code, a service principal of it, and three listings in the
 * `fixture` section -- the client's notes as the principal, one that tries to write as the principal, and the caller's
 * own notes as themselves, for comparison.
 */
class ServicePrincipalFixtureComponent : ComponentDefinition {
    override val providerName: String = "servicePrincipalFixture"
    override val ownerRoot: String = namespace

    override fun gedraConfigs(cxt: KdrCxt): List<GedraConfig> = listOf(clientConfig(cxt, client))

    override fun servicePrincipals(cxt: KdrCxt): List<ServicePrincipalDef> =
        listOf(ServicePrincipalDef(principal, client, "Reads the fixture client's notes for anyone."))

    override fun addSchema(cxt: KdrCxt, collector: SchemaCollector) {
        collector.addModule(
            schemaModule(cxt, namespace) {
                type("Note") {
                    type = SCT.kObject
                    property("id", "The note's form.", required = true)
                    property("actingUser", "Who the request acted as.") { type = SCT.integer }
                    property("caller", "Who really called, beside the principal.")
                }
                listEndpoint(notes, "The client's notes, read as its principal.", outputRef = "Note", actsAs = principal) { c, _ ->
                    notesOf(c)
                }
                listEndpoint(tryWrite, "Tries to write a note as the principal.", outputRef = "Note", actsAs = principal) { c, _ ->
                    val entry = mapOf(GE.traitId to trait, GE.data to mapOf("text" to "written"))
                    GedraDataService.get(c).createGedra(c, GedraDataType.formDoc, listOf(entry))
                    emptyList<Any>()
                }
                listEndpoint(ownNotes, "The caller's notes, read as themselves.", outputRef = "Note") { c, _ -> notesOf(c) }
            },
        )
    }

    private fun notesOf(cxt: KdrCxt): List<Map<String, Any?>> =
        GedraDataService.get(cxt).liveGedraIdsInScope(cxt, GedraDataType.formDoc, ReadScopeRules.forCaller(cxt)).map {
            buildMap {
                put("id", it)
                put("actingUser", cxt.userProfile.userId)
                cxt.actsAsCall?.let { call -> put("caller", call.logText()) }
            }
        }

    @Suppress("ConstPropertyName")
    companion object {
        const val namespace = "svcpfixture"
        const val client = "svcp2033"
        const val trait = "${client}Note"
        const val principal = "svc-notes"
        const val notes = "/fixture/svcp/notes"
        const val tryWrite = "/fixture/svcp/tryWrite"
        const val ownNotes = "/fixture/svcp/own"
    }
}
