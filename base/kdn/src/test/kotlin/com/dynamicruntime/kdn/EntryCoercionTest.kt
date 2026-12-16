package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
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
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The same data sent is the same data stored (issue #2113), whichever write takes it: the shared endpoints, which know a
 * client's trait only as plain JSON, the client's own, which coerce it as they take the request, and an import. Over the
 * shared instance.
 */
class EntryCoercionTest : StringSpec({
    val cxt = TestInstances.default("entryCoercion2113")
    val client = "entrycoerce2113"
    val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local),
            ),
        )
        trait("JobEntry", "job", setOf(GedraDataType.formDoc), "A job.") {
            property("note", "Free text.")
            property("exact", "Text kept as it is typed.") { preserveWhitespace() }
            property("code", "Three letters or more.") { minLength = 3 }
            property("color", "One of a list.") { option("red"); option("blue") }
            property("amount", "How much.") { type = SCT.integer }
            property("done", "Whether it is done.") { type = SCT.boolean }
            property("day", "Which day.") { format = SFMT.date }
            property("at", "Which moment.") { format = SFMT.dateTime }
            property("tags", "Labels.") { type = SCT.array; items { type = SCT.string } }
            property("box", "Its box.") {
                type = SCT.kObject
                property("label", "What is on it.")
            }
            property("stage", "The server's, worked out by no function.") { derived = true }
            property("large", "Whether it is over 100.") { type = SCT.boolean; derived = true }
            onWrite(computeValue("large", "amount > 100"))
        }
        trait("RoomEntry", "room", setOf(GedraDataType.formDoc), "A room, by its name.") {
            primaryKey("name")
            property("name", "Its name.", required = true)
            property("note", "A note.")
            property("authors", "Who wrote it.") { writers() }
        }
        workflow("make", WfEntry.creation) {
            task("start", "Start") {
                trait("job", required = false)
                save("create", "Create", WfSaveKind.create)
            }
        }
        workflow("details", WfEntry.coreDetails) {
            task("edit", "Edit") {
                trait("job", required = false)
                save("save", "Save", WfSaveKind.edit)
            }
        }
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 21130L }, config, trial = true)
    GedraConfigReload.reloadClient(cxt, client)
    val user = TestUser.create(cxt, "pat@$client.test", userClient = client)

    /** The shared endpoint at [path], and the client's own. */
    fun both(path: String) = listOf(path, clientPath(path, client))

    fun entry(trait: String, data: Map<String, Any?>) = mapOf(GE.traitId to trait, GE.data to data)

    fun storedAll(gedraId: String): List<Map<String, Any?>> =
        user.getItem(GEP.formDoc, mapOf(GDF.gedraId to gedraId))[GDF.entries].toJsonListOfMaps().map { it[GE.data].toJsonMapOrEmpty() }

    fun stored(gedraId: String): Map<String, Any?> = storedAll(gedraId).single()

    fun createBody(vararg entries: Map<String, Any?>): Map<String, Any?> = mapOf(GDF.entries to entries.toList())

    fun create(path: String, vararg entries: Map<String, Any?>): String =
        user.postItem(path, createBody(*entries))[GDF.gedraId].toString()

    fun patchBody(gedraId: String, trait: String, data: Map<String, Any?>, action: GedraEditAction): Map<String, Any?> {
        val edit = mapOf(GED.action to action.name, GE.traitId to trait, GE.data to data)
        val target = mapOf(GDF.gedraId to gedraId, GPF.edits to listOf(edit))
        return mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(target)))
    }

    fun saveBody(workflow: String, task: String, save: String, data: Map<String, Any?>, gedraId: String? = null): Map<String, Any?> =
        mapOf(
            GDF.workflowId to workflow, GDF.taskId to task, GDF.saveId to save, GDF.gedraId to gedraId,
            GDF.entries to listOf(entry("job", data)),
        )

    fun importBody(vararg entries: Map<String, Any?>) = mapOf(GIF.data to createBody(*entries))

    fun importOf(vararg entries: Map<String, Any?>): String =
        user.postData(GEP.formDocImport, importBody(*entries))[GIF.imported].toJsonListOfMaps().single()[GDF.gedraId].toString()

    /** What each way of writing [data] as a form's `job` entry stores, by a name for the way. */
    fun storedByEach(data: Map<String, Any?>): Map<String, Map<String, Any?>> = buildMap {
        for (path in both(GEP.formDocCreate)) put("create $path", stored(create(path, entry("job", data))))
        for (path in both(GEP.workflowSave)) {
            val made = user.postData(path, saveBody("make", "start", "create", data))[WSF.item].toJsonMapOrEmpty()[GDF.gedraId].toString()
            put("create save $path", stored(made))
            val form = create(GEP.formDocCreate, entry("job", mapOf("note" to "Old.", "amount" to 500)))
            user.postData(path, saveBody("details", "edit", "save", data, form))
            put("edit save $path", stored(form))
        }
        for (path in both(GEP.patch)) {
            val form = create(GEP.formDocCreate, entry("job", mapOf("note" to "Old.", "amount" to 500)))
            user.postData(path, patchBody(form, "job", data, GedraEditAction.addOrReplace))
            put("replace $path", stored(form))
        }
        put("import", stored(importOf(entry("job", data))))
    }

    "every write stores the same data" {
        val cases = listOf(
            // Text: trimmed unless the field keeps it as typed, at any depth, and left out when blank.
            mapOf("note" to "  x ") to mapOf("note" to "x"),
            mapOf("exact" to "  x ") to mapOf("exact" to "  x "),
            mapOf("tags" to listOf(" a ", "b")) to mapOf("tags" to listOf("a", "b")),
            mapOf("box" to mapOf("label" to " x ")) to mapOf("box" to mapOf("label" to "x")),
            mapOf("note" to "   ") to emptyMap(),
            mapOf("note" to "") to emptyMap(),
            // Judged as it is trimmed.
            mapOf("color" to " red ") to mapOf("color" to "red"),
            // A value its type reads from text, which what is worked out from it then sees.
            mapOf("amount" to " 500 ") to mapOf("amount" to 500L, "large" to true),
            mapOf("done" to "yes") to mapOf("done" to true),
            mapOf("done" to "") to emptyMap(),
            // A day and a moment have one form each.
            mapOf("day" to "2021-06-01T10:00:00Z") to mapOf("day" to "2021-06-01"),
            mapOf("at" to "2021-06-01") to mapOf("at" to "2021-06-01T08:00:00.000Z"),
            // What only the server sets, and a note in the JSON, are dropped.
            mapOf("note" to "x", "stage" to "final", "large" to true, $$"$note" to "Mine.") to mapOf("note" to "x"),
        )
        for ((sent, expected) in cases) withClue(sent) {
            val byEach = storedByEach(sent)
            byEach shouldBe byEach.mapValues { expected }
        }
    }

    "every write refuses the same data, naming the field" {
        val cases = listOf(
            mapOf("code" to " a ") to "data.code",
            mapOf("note" to 5) to "data.note",
            mapOf("amount" to "abc") to "data.amount",
            mapOf("other" to 1) to "data.other",
        )
        for ((sent, field) in cases) withClue(sent) {
            for (path in both(GEP.formDocCreate)) withClue(path) {
                user.expectError(EXC.badInput, path, createBody(entry("job", sent))).toString() shouldContain field
            }
            for (path in both(GEP.patch)) withClue(path) {
                val form = create(GEP.formDocCreate, entry("job", mapOf("note" to "Old.")))
                val edit = patchBody(form, "job", sent, GedraEditAction.addOrMerge)
                user.expectError(EXC.badInput, path, edit).toString() shouldContain field
                stored(form) shouldBe mapOf("note" to "Old.")
            }
            user.expectError(EXC.badInput, GEP.formDocImport, importBody(entry("job", sent))).toString() shouldContain field
        }
    }

    "a merge takes what it sends the same way, and a blank in it clears the field" {
        for (path in both(GEP.patch)) withClue(path) {
            val form = create(GEP.formDocCreate, entry("job", mapOf("note" to "Old.", "amount" to 5)))
            user.postData(path, patchBody(form, "job", mapOf("amount" to "500", "stage" to "final"), GedraEditAction.addOrMerge))
            stored(form) shouldBe mapOf("note" to "Old.", "amount" to 500L, "large" to true)
            user.postData(path, patchBody(form, "job", mapOf("note" to " "), GedraEditAction.addOrMerge))
            stored(form) shouldBe mapOf("amount" to 500L, "large" to true)
            // A linked map, whose null is written out as JSON.
            user.postData(path, patchBody(form, "job", linkedMapOf("amount" to null), GedraEditAction.addOrMerge))
            stored(form) shouldBe emptyMap()
        }
    }

    "a key is read as it is stored, so padding names no second entry" {
        for (path in both(GEP.formDocCreate)) withClue(path) {
            user.expectError(EXC.badInput, path, createBody(entry("room", mapOf("name" to "A")), entry("room", mapOf("name" to " A "))))
        }
        for (path in both(GEP.patch)) withClue(path) {
            val form = create(GEP.formDocCreate, entry("room", mapOf("name" to "A", "note" to "First.")))
            user.postData(path, patchBody(form, "room", mapOf("name" to " A ", "note" to "Second."), GedraEditAction.addOrMerge))
            stored(form).filterKeys { it != "authors" } shouldBe mapOf("name" to "A", "note" to "Second.")
            // Nor may one patch ask two things of it, spelled two ways.
            val edits = listOf("A", " A ").map {
                mapOf(GED.action to GedraEditAction.addOrReplace.name, GE.traitId to "room", GE.data to mapOf("name" to it, "note" to it))
            }
            val twice = mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(mapOf(GDF.gedraId to form, GPF.edits to edits))))
            user.expectError(EXC.badInput, path, twice).toString() shouldContain "asks two things of the same 'room' entry"
            user.postData(path, patchBody(form, "room", mapOf("name" to " A "), GedraEditAction.deleteOrNoOp))
            storedAll(form) shouldBe emptyList()
        }
    }

    "an import is written by whoever makes it, as a create is" {
        val admin = TestUser.createFullAdmin(cxt, "chief@$client.test")
        val sent = entry("room", mapOf("name" to "A", "authors" to listOf("1")))
        stored(importOf(sent))["authors"] shouldBe listOf(user.userId.toString())
        val forUser = admin.postData(GEP.formDocImport, importBody(sent) + (EI.user to user.userId.toString()))
        stored(forUser[GIF.imported].toJsonListOfMaps().single()[GDF.gedraId].toString())["authors"] shouldBe
            listOf(admin.userId.toString())
    }
})
