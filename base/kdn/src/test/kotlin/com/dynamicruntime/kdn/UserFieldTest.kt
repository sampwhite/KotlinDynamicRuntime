package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.simulation.Simulations
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A field naming a user of the client (issue #1937): who may set one, who it may name, the names a reader is shown, and
 * the candidates a picker lists. Over two clients of its own on the shared instance -- one hiding addresses from its
 * members, the default, and one showing them.
 */
class UserFieldTest : StringSpec({
    val cxt = TestInstances.default("userField1937")
    val hiding = "ufield1937"
    val showing = "ufieldopen1937"

    fun writeClient(client: String, membersSeeEmails: Boolean) {
        val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("adjuster"),
                    membersSeeEmails = membersSeeEmails,
                ),
            )
            trait("HandlingEntry", "handling", setOf(GedraDataType.formDoc), "Who handles a matter.") {
                property("summary", "What it is about.")
                property("handler", "Who handles it: an adjuster.") { user("adjuster") }
                property("watchers", "Who keeps an eye on it.") {
                    type = SCT.array
                    items { user() }
                }
            }
        }
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 9000L }, config)
        GedraConfigReload.reloadClient(cxt, client)
    }
    writeClient(hiding, membersSeeEmails = false)
    writeClient(showing, membersSeeEmails = true)

    fun labeled(user: TestUser, vararg labels: String): TestUser = user.also {
        Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, it.userId)!!, labels.toList())
    }

    fun editorOf(client: String) =
        TestUser.create(cxt, "editor@$client.test", capabilities = listOf(ROLE.editor), userClient = client, name = "Eddie Editor")
    val editor = editorOf(hiding)
    val member = TestUser.create(cxt, "member@$hiding.test", userClient = hiding, name = "Mo Member")
    val ada = labeled(TestUser.create(cxt, "ada@$hiding.test", userClient = hiding, name = "Ada Adjuster"), "adjuster")
    // An adjuster with no name: all there is to show of them is their address.
    val bare = labeled(TestUser.create(cxt, "bare@$hiding.test", userClient = hiding), "adjuster")
    val plain = TestUser.create(cxt, "plain@$hiding.test", userClient = hiding, name = "Pat Plain")
    val outsider = labeled(TestUser.create(cxt, "out@$showing.test", userClient = showing, name = "Olu Outsider"), "adjuster")

    fun handling(summary: String, handler: TestUser? = null, watchers: List<TestUser> = emptyList()): Map<String, Any?> = buildMap {
        put("summary", summary)
        handler?.let { put("handler", it.userId.toString()) }
        if (watchers.isNotEmpty()) put("watchers", watchers.map { it.userId.toString() })
    }

    fun createBody(data: Map<String, Any?>) = mapOf(GDF.entries to listOf(mapOf(GE.traitId to "handling", GE.data to data)))

    fun create(by: TestUser, data: Map<String, Any?>): String = by.postItem(GEP.formDocCreate, createBody(data))[GDF.gedraId].toOptStr()!!

    fun edit(gedraId: String, data: Map<String, Any?>): Map<String, Any?> = mapOf(
        GPF.targets to mapOf(
            GedraDataType.formDoc.name to listOf(
                mapOf(
                    GDF.gedraId to gedraId,
                    GPF.edits to listOf(mapOf(GED.action to GedraEditAction.addOrReplace.name, GE.traitId to "handling", GE.data to data)),
                ),
            ),
        ),
    )

    "an editor names a user holding the field's labels, and is refused anyone else" {
        create(editor, handling("A claim", handler = ada, watchers = listOf(plain)))
        editor.expectError(EXC.badInput, GEP.formDocCreate, createBody(handling("B", handler = plain)))[EP.errorMessage]
            .toOptStr()!! shouldContain "does not hold 'adjuster'"
        // Not a user of this client, though an adjuster where they are.
        editor.expectError(EXC.badInput, GEP.formDocCreate, createBody(handling("C", handler = outsider)))
        // Not a user's id at all.
        editor.expectError(
            EXC.badInput, GEP.formDocCreate,
            createBody(mapOf("summary" to "D", "handler" to "ada")),
        )
    }

    "a member may not set or clear a user field, but edits the rest of a form naming one" {
        member.expectError(EXC.notAuthorized, GEP.formDocCreate, createBody(handling("E", handler = ada)))
        val form = create(member, handling("F"))
        editor.postData(GEP.patch, edit(form, handling("F", handler = ada)))
        // The rest of the form is the member's to edit, carrying the handler as it is.
        member.postData(GEP.patch, edit(form, handling("F, reworded", handler = ada)))
        member.expectError(EXC.notAuthorized, GEP.patch, edit(form, handling("F, unassigned")))
        member.expectError(EXC.notAuthorized, GEP.patch, edit(form, handling("F", handler = bare)))
    }

    "a user since disabled is forgiven where a form only carries them, and refused where newly named" {
        val gone = labeled(TestUser.create(cxt, "gone@$hiding.test", userClient = hiding, name = "Gil Gone"), "adjuster")
        val form = create(editor, handling("G", handler = gone))
        val row = UserService.get(cxt).queryByUserId(cxt, gone.userId)!!.also { it.enabled = false }
        UserService.get(cxt).updateUser(cxt, row)
        editor.postData(GEP.patch, edit(form, handling("G, still theirs", handler = gone)))
        editor.expectError(EXC.badInput, GEP.formDocCreate, createBody(handling("H", handler = gone)))[EP.errorMessage]
            .toOptStr()!! shouldContain "not an active user of this client"
        // Read back, they are named still, and marked as no longer active.
        val users = editor.getItem(GEP.formDoc, mapOf(GDF.gedraId to form))[GDF.users].toJsonMapOrEmpty()
        users[gone.userId.toString()].toJsonMapOrEmpty()[GDF.active] shouldBe false
    }

    "a user carried in a list is forgiven wherever an edit moves them" {
        val left = labeled(TestUser.create(cxt, "left@$hiding.test", userClient = hiding, name = "Lee Left"), "adjuster")
        val form = create(editor, handling("K", watchers = listOf(left, plain)))
        val row = UserService.get(cxt).queryByUserId(cxt, left.userId)!!.also { it.enabled = false }
        UserService.get(cxt).updateUser(cxt, row)
        // One named ahead of them moves them along the list: carried still, not named anew.
        editor.postData(GEP.patch, edit(form, handling("K", watchers = listOf(ada, left, plain))))
        editor.postData(GEP.patch, edit(form, handling("K", watchers = listOf(plain, ada, left))))
    }

    "the candidates are the client's active users holding the labels, by id and name, for an editor alone" {
        val adjusters = editor.getItems(GEP.formDocUserCandidates, mapOf(GDF.labels to "adjuster"))
        val names = adjusters.map { it[GDF.shownName] }
        names shouldContain "Ada Adjuster"
        names shouldNotContain "Pat Plain"
        names shouldNotContain "Olu Outsider"
        adjusters.flatMap { it.keys }.toSet() shouldBe setOf(GDF.userId, GDF.shownName)
        editor.getItems(GEP.formDocUserCandidates, mapOf(GDF.labels to "adjuster", EI.q to "ada"))
            .map { it[GDF.shownName] } shouldBe listOf("Ada Adjuster")
        // Without labels, anyone active in the client.
        editor.getItems(GEP.formDocUserCandidates).map { it[GDF.shownName] } shouldContain "Pat Plain"
        member.expectError(EXC.notAuthorized, GEP.formDocUserCandidates, args = mapOf(GDF.labels to "adjuster"))
    }

    "an administrator of every client is offered the users of the form's client, and an editor only their own" {
        val deploymentAdmin = TestUser.create(cxt, "deploy@$hiding.test", level = ROLE.admin, capabilities = listOf(ROLE.allClients))
        deploymentAdmin.getItems(GEP.formDocUserCandidates, mapOf(GDF.labels to "adjuster", EI.client to hiding))
            .map { it[GDF.shownName] } shouldContain "Ada Adjuster"
        editor.getItems(GEP.formDocUserCandidates, mapOf(EI.client to hiding)).map { it[GDF.shownName] } shouldContain "Pat Plain"
        editor.expectError(EXC.notAuthorized, GEP.formDocUserCandidates, args = mapOf(EI.client to showing))
    }

    "a form being read names its users as the reader may see them" {
        val form = create(member, handling("I"))
        editor.postData(GEP.patch, edit(form, handling("I", handler = bare, watchers = listOf(ada))))
        fun shownNames(users: Any?) = users.toJsonMapOrEmpty().mapValues { it.value.toJsonMapOrEmpty()[GDF.shownName] }
        fun usersAs(reader: TestUser, gedraId: String) = shownNames(reader.getItem(GEP.formDoc, mapOf(GDF.gedraId to gedraId))[GDF.users])
        // A member of a client hiding addresses sees a name, and nothing for an adjuster who has only an address.
        usersAs(member, form) shouldBe mapOf(bare.userId.toString() to null, ada.userId.toString() to "Ada Adjuster")
        // An editor, who manages the client's users, sees the address.
        usersAs(editor, form)[bare.userId.toString()] shouldBe "bare@$hiding.test"
        // A listing's row is told them too: the forms page shows a form from its row when the row is on the page.
        shownNames(member.getItems(GEP.formDocs).single { it[GDF.gedraId] == form }[GDF.users]) shouldBe
            mapOf(bare.userId.toString() to null, ada.userId.toString() to "Ada Adjuster")

        // Where the client shows its members addresses, its member sees it.
        val openEditor = editorOf(showing)
        val openMember = TestUser.create(cxt, "member@$showing.test", userClient = showing)
        val openBare = labeled(TestUser.create(cxt, "bare@$showing.test", userClient = showing), "adjuster")
        val openForm = create(openMember, handling("J"))
        openEditor.postData(GEP.patch, edit(openForm, handling("J", handler = openBare)))
        usersAs(openMember, openForm)[openBare.userId.toString()] shouldBe "bare@$showing.test"
    }
})
