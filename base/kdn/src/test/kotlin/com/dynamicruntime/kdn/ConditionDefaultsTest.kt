package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GIF
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.GedraPrepForSaveFn
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A field with a `default` means the same thing on every write (issue #2087): a condition that reads it counts the default
 * when it is left out, and the default is what is stored, whether the shared endpoint takes the write or the client's own,
 * which a form uses. And an edit, which sends only what it changes, never puts a default over a stored answer. Over the
 * shared instance.
 */
class ConditionDefaultsTest : StringSpec({
    val cxt = TestInstances.default("conditionDefaults2087")
    val client = "conddefault2087"
    val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local),
            ),
        )
        trait("RefundEntry", "refund", setOf(GedraDataType.formDoc), "A refund.") {
            property("flag", "Whether it was declined.", required = true) {
                type = SCT.boolean
                default = false
            }
            property("amount", "How much, unless declined.") { type = SCT.integer }
            property("note", "A note.") { trimmed() }
            presentWhen("amount", on = "flag", value = false)
        }
        trait("PetEntry", "pet", setOf(GedraDataType.formDoc), "A pet.") {
            property("has", "Whether there is one.", required = true) { type = SCT.boolean }
            property("tame", "Whether it is tame.") {
                type = SCT.boolean
                default = true
            }
            presentWhen("tame", on = "has", value = true)
        }
        // Keyed by a field with a default.
        trait("SlotEntry", "slot2087", setOf(GedraDataType.formDoc), "A slot.") {
            primaryKey("place")
            property("place", "Which slot.", required = true) { default = "main" }
            property("note", "A note.")
        }
        // Its number is a counter's, given exactly to a refund, which is what it is unless said otherwise.
        counter("receipt", "RC-", digits = 2)
        trait("ReceiptEntry", "receipt", setOf(GedraDataType.formDoc), "A receipt.") {
            property("kind", "Sale or refund.", required = true) { default = "refund" }
            property("number", "The refund's number.") { counter = "receipt" }
            property("label", "Computed.") { derived = true }
            presentWhen("number", on = "kind", value = "refund")
            onWrite(computeValue("label", "kind ~ ' ' ~ (number ?: 'unnumbered')"))
        }
        workflow("details", WfEntry.coreDetails) {
            task("edit", "Edit") {
                trait("slot2087", required = false)
                save("save", "Save", WfSaveKind.edit)
            }
        }
        workflow("make", WfEntry.creation) {
            task("start", "Start") {
                trait("refund", required = false)
                trait("pet", required = false)
                trait("slot2087", required = false)
                trait("receipt", required = false)
                save("create", "Create", WfSaveKind.create)
            }
        }
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 20870L }, config, trial = true)
    GedraConfigReload.reloadClient(cxt, client)
    val user = TestUser.create(cxt, "pat@conddefault2087.test", userClient = client)

    val savePaths = listOf(GEP.workflowSave, clientPath(GEP.workflowSave, client))
    val patchPaths = listOf(GEP.patch, clientPath(GEP.patch, client))

    fun saveBody(trait: String, data: Map<String, Any?>): Map<String, Any?> = mapOf(
        GDF.workflowId to "make", GDF.taskId to "start", GDF.saveId to "create",
        GDF.entries to listOf(mapOf(GE.traitId to trait, GE.data to data)),
    )

    fun stored(gedraId: String): Map<String, Any?> =
        user.getItem(GEP.formDoc, mapOf(GDF.gedraId to gedraId))[GDF.entries].toJsonListOfMaps().single()[GE.data].toJsonMapOrEmpty()

    /** The id of the form a save of [data] for [trait] makes through [path]. */
    fun save(path: String, trait: String, data: Map<String, Any?>): String =
        user.postData(path, saveBody(trait, data))[WSF.item].toJsonMapOrEmpty()[GDF.gedraId].toString()

    /** Edits the [trait] entry of the form [gedraId] with [data] through [path], by [action]. */
    fun edit(path: String, gedraId: String, trait: String, data: Map<String, Any?>, action: GedraEditAction = GedraEditAction.addOrMerge) {
        val edit = mapOf(GED.action to action.name, GE.traitId to trait, GE.data to data)
        val target = mapOf(GDF.gedraId to gedraId, GPF.edits to listOf(edit))
        user.postData(path, mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(target))))
    }

    "both save paths count the default, and store it" {
        for (path in savePaths) withClue(path) {
            // No amount, and the default asks for one.
            user.expectError(EXC.badInput, path, saveBody("refund", emptyMap())).toString() shouldContain "data.amount"
            user.expectError(EXC.badInput, path, saveBody("refund", mapOf("flag" to false))).toString() shouldContain "data.amount"
            // Sent or not, the same data is stored.
            val whole = mapOf("flag" to false, "amount" to 5L)
            stored(save(path, "refund", mapOf("amount" to 5))) shouldBe whole
            stored(save(path, "refund", mapOf("flag" to null, "amount" to 5))) shouldBe whole
            stored(save(path, "refund", whole)) shouldBe whole
            // The other answer is unaffected.
            stored(save(path, "refund", mapOf("flag" to true))) shouldBe mapOf("flag" to true)
            user.expectError(EXC.badInput, path, saveBody("refund", mapOf("flag" to true, "amount" to 5))).toString() shouldContain "data.amount"
        }
    }

    "a default of a field the condition requires is stored by both" {
        for (path in savePaths) withClue(path) {
            stored(save(path, "pet", mapOf("has" to true))) shouldBe mapOf("has" to true, "tame" to true)
            stored(save(path, "pet", mapOf("has" to false))) shouldBe mapOf("has" to false)
        }
    }

    // A refund was declined (`flag` is yes, where the default is no). Somebody adds a note, sending the note alone as a merge.
    // A merge says nothing about the fields it leaves out, so the answer stays yes and no default is filled in.
    "a merge leaves a stored answer alone, whatever its default" {
        for (path in patchPaths) withClue(path) {
            val declined = save(GEP.workflowSave, "refund", mapOf("flag" to true))
            edit(path, declined, "refund", mapOf("note" to "Not covered."))
            stored(declined) shouldBe mapOf("flag" to true, "note" to "Not covered.")
        }
    }

    // The same declined refund, but a program sends the whole entry as a replacement, and leaves out `flag`. A replacement says
    // "this is all of it", so the stored yes is gone, and since the field must have an answer, its default, no, takes
    // its place. The program is told nothing. One that means to keep the answer sends it, or sends a merge.
    "a replacement that leaves an answer out stores its default over it" {
        for (path in patchPaths) withClue(path) {
            val declined = save(GEP.workflowSave, "refund", mapOf("flag" to true, "note" to "Not covered."))
            stored(declined) shouldBe mapOf("flag" to true, "note" to "Not covered.")
            edit(path, declined, "refund", mapOf("amount" to 7), GedraEditAction.addOrReplace)
            stored(declined) shouldBe mapOf("amount" to 7L, "flag" to false)
        }
    }

    "a key left out is its default, on a create and on a save of the form" {
        for (path in savePaths) withClue(path) {
            val form = save(path, "slot2087", mapOf("note" to "First."))
            stored(form) shouldBe mapOf("place" to "main", "note" to "First.")
            user.postData(
                path,
                mapOf(
                    GDF.workflowId to "details", GDF.taskId to "edit", GDF.saveId to "save", GDF.gedraId to form,
                    GDF.entries to listOf(mapOf(GE.traitId to "slot2087", GE.data to mapOf("note" to "Second."))),
                ),
            )
            stored(form) shouldBe mapOf("place" to "main", "note" to "Second.")
        }
    }

    "a save-time function sees the default" {
        val seen = mutableListOf<Map<String, Any?>>()
        // Bound to this client's trait alone, so no other test on the shared instance meets it.
        SchemaService.get(cxt).collector!!.addPrepForSaveFn(
            object : GedraPrepForSaveFn {
                override val appliesTo = setOf(GedraDataType.formDoc)
                override val traitId = "slot2087"

                override fun prepForSave(cxt: KdrCxt, data: Map<String, Any?>): Map<String, Any?> = data.also { seen.add(it) }
            },
        )
        for (path in savePaths) save(path, "slot2087", emptyMap())
        seen shouldBe listOf(mapOf("place" to "main"), mapOf("place" to "main"))
    }

    "a counter numbers what a default asks it to, and no default is given to its field" {
        val numbers = savePaths.map { path ->
            val receipt = stored(save(path, "receipt", emptyMap()))
            receipt["label"] shouldBe "refund ${receipt["number"]}"
            receipt["number"]
        }
        // A sale has none, and uses none up.
        for (path in savePaths) {
            stored(save(path, "receipt", mapOf("kind" to "sale"))) shouldBe mapOf("kind" to "sale", "label" to "sale unnumbered")
        }
        (numbers + stored(save(GEP.workflowSave, "receipt", emptyMap()))["number"]) shouldBe listOf("RC-01", "RC-02", "RC-03")
    }

    // An administrator imports a document whose refund says nothing about `flag`. The field must have an answer, so the form is
    // stored with the default, no. Nothing stored says that the document was silent, and not that someone answered no.
    "an import stores the default too" {
        val admin = TestUser.createFullAdmin(cxt, "chief@conddefault2087.test")
        val document = mapOf(GDF.entries to listOf(mapOf(GE.traitId to "refund", GE.data to mapOf("amount" to 5))))
        val result = admin.postData(GEP.formDocImport, mapOf(EI.user to user.userId.toString(), GIF.data to document))
        val id = result[GIF.imported].toJsonListOfMaps().single()[GDF.gedraId].toString()
        admin.getItem(GEP.formDoc, mapOf(GDF.gedraId to id))[GDF.entries].toJsonListOfMaps().single()[GE.data] shouldBe
            mapOf("amount" to 5L, "flag" to false)
    }
})
