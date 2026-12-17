package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.filekind.FKIND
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
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Defaults a write must not lose or mistake for the caller's (issue #2122). The default of a field a person is not offered
 * is stored where nothing is, never refused as something they sent, and never put over a stored answer -- through the
 * shared endpoints and the client's own, which fills it in as it reads the request. And an import that leaves an entry's
 * file behind still stores its defaults. Over the shared instance.
 */
class HiddenDefaultsTest : StringSpec({
    val cxt = TestInstances.default("hiddenDefaults2122")
    val client = "hiddendefault2122"
    val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local),
            ),
        )
        // An incident says whether it is flagged, which is the administrators' to see and say.
        trait("ReportEntry", "report", setOf(GedraDataType.formDoc), "A report.") {
            property("kind", "Incident or other.", required = true)
            property("text", "What it says.")
            property("flagged", "Whether it needs a look.") {
                type = SCT.boolean
                default = false
                visibleWhen = CFACTS.hasAdminLevel
            }
            presentWhen("flagged", on = "kind", value = "incident")
        }
        trait("VisitEntry", "visit", setOf(GedraDataType.formDoc), "A visit.") {
            property("photo", "A photograph.") { dataFile(FKIND.png) }
            property("done", "Whether it is over.", required = true) {
                type = SCT.boolean
                default = false
            }
            property("due", "When it is to be, if it is not over.")
            presentWhen("due", on = "done", value = false)
        }
        workflow("details", WfEntry.coreDetails) {
            task("edit", "Edit") {
                trait("report", required = false)
                save("save", "Save", WfSaveKind.edit)
            }
        }
        workflow("make", WfEntry.creation) {
            task("start", "Start") {
                trait("report", required = false)
                save("create", "Create", WfSaveKind.create)
            }
        }
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 21220L }, config, trial = true)
    GedraConfigReload.reloadClient(cxt, client)
    val user = TestUser.create(cxt, "pat@hiddendefault2122.test", userClient = client)
    val admin = TestUser.create(cxt, "ann@hiddendefault2122.test", level = ROLE.admin, userClient = client)

    val incident = mapOf("kind" to "incident", "text" to "T")
    val other = mapOf("kind" to "other", "text" to "T")

    /** The shared endpoint at [path], and the client's own. */
    fun both(path: String) = listOf(path, clientPath(path, client))

    fun entry(trait: String, data: Map<String, Any?>) = mapOf(GE.traitId to trait, GE.data to data)

    fun entriesOf(gedraId: String): List<Map<String, Any?>> =
        admin.getItem(GEP.formDoc, mapOf(GDF.gedraId to gedraId))[GDF.entries].toJsonListOfMaps()

    fun stored(gedraId: String): Map<String, Any?> = entriesOf(gedraId).single()[GE.data].toJsonMapOrEmpty()

    fun createBody(trait: String, data: Map<String, Any?>): Map<String, Any?> = mapOf(
        GDF.workflowId to "make", GDF.taskId to "start", GDF.saveId to "create", GDF.entries to listOf(entry(trait, data)),
    )

    fun create(path: String, trait: String, data: Map<String, Any?>, by: TestUser = user): String =
        by.postData(path, createBody(trait, data))[WSF.item].toJsonMapOrEmpty()[GDF.gedraId].toString()

    fun saveEdit(path: String, gedraId: String, trait: String, data: Map<String, Any?>, by: TestUser = user) {
        by.postData(
            path,
            mapOf(
                GDF.workflowId to "details", GDF.taskId to "edit", GDF.saveId to "save", GDF.gedraId to gedraId,
                GDF.entries to listOf(entry(trait, data)),
            ),
        )
    }

    fun patchBody(gedraId: String, action: GedraEditAction, trait: String, data: Map<String, Any?>?): Map<String, Any?> {
        val edit = mapOf(GED.action to action.name, GE.traitId to trait) + listOfNotNull(data?.let { GE.data to it })
        val target = mapOf(GDF.gedraId to gedraId, GPF.edits to listOf(edit))
        return mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(target)))
    }

    fun patch(by: TestUser, path: String, gedraId: String, action: GedraEditAction, trait: String, data: Map<String, Any?>?) {
        by.postData(path, patchBody(gedraId, action, trait, data))
    }

    "a new form stores the default of a field its maker is not offered" {
        for (path in both(GEP.workflowSave)) withClue(path) {
            stored(create(path, "report", incident)) shouldBe incident + ("flagged" to false)
        }
        for (path in both(GEP.formDocCreate)) withClue(path) {
            val id = user.postItem(path, mapOf(GDF.entries to listOf(entry("report", incident))))[GDF.gedraId].toString()
            stored(id) shouldBe incident + ("flagged" to false)
        }
    }

    // Only administrators see whether a report is flagged, and one has flagged this one. Its author, who cannot see that, rewords the
    // report and saves, sending no `flagged`. The flag stays. The author could not have known to send it.
    "a save by someone not offered the field keeps its stored value" {
        for (path in both(GEP.workflowSave)) withClue(path) {
            val id = create(GEP.workflowSave, "report", other)
            patch(admin, GEP.patch, id, GedraEditAction.addOrMerge, "report", mapOf("kind" to "incident", "flagged" to true))
            stored(id) shouldBe mapOf("kind" to "incident", "text" to "T", "flagged" to true)
            saveEdit(path, id, "report", mapOf("kind" to "incident", "text" to "U"))
            stored(id) shouldBe mapOf("kind" to "incident", "text" to "U", "flagged" to true)
        }
    }

    // A report that is not an incident has no flag. Its author changes it to an incident, which has to have one. They cannot see the
    // field, so they are not asked for it: the default, not flagged, is stored for them.
    "a change of answer by someone not offered the field stores its default" {
        for (path in both(GEP.workflowSave)) withClue(path) {
            val id = create(GEP.workflowSave, "report", other)
            saveEdit(path, id, "report", incident)
            stored(id) shouldBe incident + ("flagged" to false)
        }
    }

    "a patch by someone not offered the field stores its default" {
        for (path in both(GEP.patch)) withClue(path) {
            val id = create(GEP.workflowSave, "report", other)
            patch(user, path, id, GedraEditAction.addOrMerge, "report", mapOf("kind" to "incident"))
            stored(id) shouldBe incident + ("flagged" to false)
        }
    }

    // A report's author deletes it. It holds a flag they cannot see, but only its default, which nobody chose, so nothing anyone said
    // is lost with it.
    "the maker of an entry may delete it with its hidden default" {
        for (path in both(GEP.patch)) withClue(path) {
            val id = create(GEP.workflowSave, "report", incident)
            patch(user, path, id, GedraEditAction.deleteOrNoOp, "report", null)
            entriesOf(id) shouldBe emptyList()
        }
    }

    // An administrator has looked at the report, and decided that it needs no flag. That answer is the default, and once stored the
    // two are the same, so the author may delete the report as if nobody had looked. A client to whom the difference matters
    // gives the field no default, and asks for an answer.
    "an answer that happens to be the default does not keep the entry from being deleted" {
        for (path in both(GEP.patch)) withClue(path) {
            val id = create(GEP.workflowSave, "report", mapOf("kind" to "incident"))
            for (answer in listOf(true, false)) {
                patch(admin, GEP.patch, id, GedraEditAction.addOrMerge, "report", mapOf("flagged" to answer))
            }
            patch(user, path, id, GedraEditAction.deleteOrNoOp, "report", null)
            entriesOf(id) shouldBe emptyList()
        }
    }

    // An administrator has flagged the report. Its author may not delete it, since that would take away an answer they cannot see.
    // They are told so, though not what the answer is.
    "the maker of an entry may not delete it once someone has given a hidden answer" {
        for (path in both(GEP.patch)) withClue(path) {
            val answered = create(GEP.workflowSave, "report", mapOf("kind" to "incident"))
            patch(admin, GEP.patch, answered, GedraEditAction.addOrMerge, "report", mapOf("flagged" to true))
            val delete = patchBody(answered, GedraEditAction.deleteOrNoOp, "report", null)
            user.expectError(EXC.notAuthorized, path, delete).toString() shouldContain "You may not delete this 'report' entry"
        }
    }

    "a value that is not the default is still refused, and one offered the field sets it" {
        for (path in both(GEP.workflowSave)) withClue(path) {
            val flagged = mapOf("kind" to "incident", "flagged" to true)
            user.expectError(EXC.notAuthorized, path, createBody("report", flagged)).toString() shouldContain "'flagged' of 'report'"
            stored(create(path, "report", flagged, by = admin)) shouldBe flagged
        }
    }

    "someone offered the field sets it back to its default" {
        for (path in both(GEP.workflowSave)) withClue(path) {
            val id = create(GEP.workflowSave, "report", mapOf("kind" to "incident", "flagged" to true), by = admin)
            saveEdit(path, id, "report", mapOf("kind" to "incident", "flagged" to false), by = admin)
            stored(id) shouldBe mapOf("kind" to "incident", "flagged" to false)
        }
    }

    "an import by someone not offered the field stores its default" {
        // The client's own, which a user may call for themselves.
        val document = mapOf(GDF.entries to listOf(entry("report", incident)))
        val answer = user.postData(clientPath(GEP.formDocImport, client), mapOf(GIF.data to document))
        val id = answer[GIF.imported].toJsonListOfMaps().single()[GDF.gedraId].toString()
        stored(id) shouldBe incident + ("flagged" to false)
    }

    "an import that leaves a file behind stores the default" {
        for (path in both(GEP.formDocImport)) withClue(path) {
            val visit = entry("visit", mapOf("photo" to "gd.df.other.u1", "due" to "Friday"))
            val answer = admin.postData(path, mapOf(EI.user to user.userId.toString(), GIF.data to mapOf(GDF.entries to listOf(visit))))
            val id = answer[GIF.imported].toJsonListOfMaps().single()[GDF.gedraId].toString()
            stored(id) shouldBe mapOf("done" to false, "due" to "Friday")
        }
    }
})
