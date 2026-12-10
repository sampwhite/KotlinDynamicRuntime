package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.FTypeService
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.CDF
import com.dynamicruntime.common.gedra.workflow.CoreDetailsStateDeriver
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.WfTaskBuilder
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.gedra.workflow.prefillFromOwner
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A trait core details shows only once the form has a value for it (issue #2071), as another workflow collects it: left out
 * until then, read-only after, and never this task's to save or judge -- while an ordinary optional trait beside it is drawn,
 * edited, and sent whether or not another workflow collects it too. Over the shared instance, a client per scenario.
 */
class OnlyWithValueTest : StringSpec({
    val cxt = TestInstances.default("onlyWithValue2071")
    fun asClient(client: String): KdrCxt = cxt.mkSubContext("onlyWithValue", client).also { it.userId = 20710L }

    /**
     * A client whose forms have a title, a budget its core details and its own workflow both collect, and a score only the
     * review does, which requires its decision. [scoreAt] is the most a score may be.
     */
    fun write(
        client: String,
        scoreAt: Int = 5,
        trial: Boolean = false,
        details: WfTaskBuilder.() -> Unit = {
            trait("title")
            trait("budget", required = false)
            trait("score", onlyWithValue = true)
            layout(listOf("score", "title"))
        },
        more: GedraConfigBuilder.() -> Unit = {},
    ) = gedraConfig(cxt, "main", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local),
            ),
        )
        trait("TitleEntry", "title", setOf(GedraDataType.formDoc), "The title.") { property("text", "The title.") }
        trait("BudgetEntry", "budget", setOf(GedraDataType.formDoc), "The budget.") { property("text", "The budget.") }
        trait("ScoreEntry", "score", setOf(GedraDataType.formDoc), "The score.") {
            property("decision", "The decision.", required = true)
            property("points", "The points.") { type = SCT.integer; maximum = scoreAt }
        }
        workflow("details", WfEntry.coreDetails) { task("all", "All") { details(); save("save", "Save", WfSaveKind.edit) } }
        workflow("money", WfEntry.normal) { task("list", "List") { trait("budget"); save("save", "Save", WfSaveKind.edit) } }
        workflow("review", WfEntry.normal) { task("score", "Score") { trait("score"); save("save", "Save", WfSaveKind.edit) } }
        more()
    }.let {
        GedraConfigService.get(cxt).writeConfig(asClient(client), it, trial = trial)
        GedraConfigReload.reloadClient(cxt, client).issues
    }

    fun entry(traitId: String, vararg data: Pair<String, Any?>) = mapOf(GE.traitId to traitId, GE.data to mapOf(*data))
    val title = entry("title", "text" to "One")
    val scored = entry("score", "decision" to "yes", "points" to 4)

    fun TestUser.make(vararg entries: Map<String, Any?>): String =
        postItem(GEP.formDocCreate, mapOf(GDF.entries to entries.toList()))[GDF.gedraId].toOptStr()!!

    fun save(gid: String, vararg entries: Map<String, Any?>, workflow: String = "details", task: String = "all") = mapOf(
        WFD.workflowId to workflow, GDF.taskId to task, GDF.saveId to "save", GDF.gedraId to gid, GDF.entries to entries.toList(),
    )

    fun patch(gid: String, entry: Map<String, Any?>) = mapOf(
        GPF.targets to mapOf(
            GedraDataType.formDoc.name to listOf(
                mapOf(GDF.gedraId to gid, GPF.edits to listOf(entry + (GED.action to GedraEditAction.addOrReplace.name))),
            ),
        ),
    )

    /** What [gid] stores, by trait. */
    fun TestUser.held(gid: String): Map<String, Map<String, Any?>> =
        getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps()
            .associate { it[GE.traitId].toOptStr()!! to it[GE.data].toJsonMapOrEmpty() }

    /** The one core details task, as its page gets it for [gid]. */
    fun TestUser.task(gid: String): Map<String, Any?> =
        getData(GEP.workflowView, mapOf(GDF.gedraId to gid))[WFD.tasks].toJsonListOfMaps().single()

    fun Map<String, Any?>.drawn() = this[WFD.traits].toJsonListOfMaps().map { it[WFD.traitId] }
    fun Map<String, Any?>.sent() = this[WVF.entries].toJsonListOfMaps().map { it[GE.traitId] }

    "the trait is left out until the form has a value for it, and is then shown, not saved" {
        val client = "onlyval1"
        // Its data requires a field, which core details could not list as an ordinary optional trait without a warning.
        write(client, trial = true).shouldBeEmpty()
        val user = TestUser.create(cxt, "user@$client.test", userClient = client)
        val gid = user.make(title)
        user.task(gid).let {
            it.drawn() shouldContainExactly listOf("title", "budget")
            it.sent() shouldContainExactly listOf("title")
        }
        // What its page then sends is a save that goes through, and stores nothing of the score. The budget, an ordinary
        // optional trait that another workflow collects too, is sent untouched and stored, as ever.
        user.postData(GEP.workflowSave, save(gid, title, entry("budget")))
        user.held(gid) shouldBe mapOf("title" to mapOf("text" to "One"), "budget" to emptyMap())
        user.postData(GEP.workflowSave, save(gid, title, entry("budget", "text" to "Paint")))
        user.held(gid)["budget"] shouldBe mapOf("text" to "Paint")
        // Naming the score is refused, here before it has a value, and below once it does.
        fun refused() = user.expectError(EXC.badInput, GEP.workflowSave, save(gid, title, scored))[EP.errorMessage]
            .toString() shouldContain "shows the trait 'score' read-only"
        refused()

        // The workflow that collects it writes it, and core details then shows it, where its layout puts it.
        user.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "review", WFS.engaged to true))
        user.postData(GEP.workflowSave, save(gid, scored, workflow = "review", task = "score"))
        user.task(gid).let {
            it.drawn() shouldContainExactly listOf("score", "title", "budget")
            it[WFD.traits].toJsonListOfMaps().map { t -> t[WFD.onlyWithValue] } shouldContainExactly listOf(true, null, null)
            it.sent().toSet() shouldBe setOf("title", "budget", "score")
        }
        refused()
        user.postData(GEP.workflowSave, save(gid, entry("title", "text" to "Two")))
        // So does a patch: the key is about this task's form only.
        user.postData(GEP.patch, patch(gid, entry("score", "decision" to "no")))
        user.held(gid).let {
            it["score"] shouldBe mapOf("decision" to "no")
            it["title"] shouldBe mapOf("text" to "Two")
        }
    }

    "an empty stored entry is no value" {
        val client = "onlyval2"
        write(client, details = { trait("title"); trait("budget", onlyWithValue = true) })
        val user = TestUser.create(cxt, "user@$client.test", userClient = client)
        val gid = user.make(title, entry("budget"))
        user.task(gid).let {
            it.drawn() shouldContainExactly listOf("title")
            it.sent() shouldContainExactly listOf("title")
        }
    }

    "nor is a field the server fills in itself" {
        val client = "onlyval7"
        write(client, details = { trait("title"); trait("tally", onlyWithValue = true) }) {
            trait("TallyEntry", "tally", setOf(GedraDataType.formDoc), "A tally.") {
                property("note", "A note.")
                property("count", "Always one; computed, not supplied.") { type = SCT.integer; derived = true }
                onWrite(computeValue("count", "1"))
            }
        }
        val user = TestUser.create(cxt, "user@$client.test", userClient = client)
        // Stored untouched, the entry still holds the count its write function gave it.
        val gid = user.make(title, entry("tally"))
        user.held(gid)["tally"]?.get("count").toString() shouldBe "1"
        user.task(gid).drawn() shouldContainExactly listOf("title")
        user.postData(GEP.patch, patch(gid, entry("tally", "note" to "Seen")))
        user.task(gid).drawn() shouldContainExactly listOf("title", "tally")
    }

    "a default for it is reported, since it could never be seen" {
        val client = "onlyval3"
        shouldThrow<KdrException> {
            write(
                client,
                trial = true,
                details = {
                    trait("title")
                    trait("budget", onlyWithValue = true)
                    function(prefillFromOwner { userAttribute = "publicName"; targetTrait = "budget"; targetValuePath = "text" })
                },
            )
        }.message.orEmpty() shouldContain "gives defaults for trait(s) [budget] the task only shows once they have a value"
    }

    "the status of the task and of core details leaves the trait out" {
        val client = "onlyval4"
        write(client)
        val user = TestUser.create(cxt, "user@$client.test", userClient = client)
        val gid = user.make(title, scored)
        // Narrowed after capture: the score is now a problem, and one for the review to show.
        write(client, scoreAt = 3)
        fun status(task: Map<String, Any?>) = task[WVF.status].toJsonMapOrEmpty().let { it[CDF.complete] to it[CDF.valid] }
        status(user.task(gid)) shouldBe (true to true)
        // As the state a write stores would have it, worked out here since a write would refuse the narrowed score.
        fun coreDetails(): Map<String, Any?> {
            val scoped = asClient(client)
            val row = GedraDataService.get(scoped).queryGedra(scoped, gid, GedraDataType.formDoc, ReadScope.unrestricted)!!
            return CoreDetailsStateDeriver.evaluate(scoped, row, WorkflowService.get(cxt).forClient(client).coreDetails!!)
                .single { it[GE.traitId] == CDF.coreDetailsCompletion }[GE.data].toJsonMapOrEmpty()
        }
        coreDetails()[CDF.valid] shouldBe true
        // An ordinary optional trait there is judged, as ever.
        write(client, scoreAt = 3, details = { trait("title"); trait("score", required = false) })
        status(user.task(gid)) shouldBe (true to false)
        coreDetails()[CDF.valid] shouldBe false
    }

    "a form type lists it: shown for a type chosen on the page, and not at creation" {
        val client = "onlyval5"
        val typed: WfTaskBuilder.() -> Unit = { trait(GT.ftype, required = false); ftypeTraits = true }
        write(client, details = typed) {
            ftype("plain", "Plain", mayLeave = true) { trait("title") }
            ftype("grant", "Grant", mayLeave = true) { trait("budget", required = false); trait("score", onlyWithValue = true) }
            workflow("make", WfEntry.creation) { task("start", "Start") { typed(); save("save", "Create", WfSaveKind.create) } }
        }
        val user = TestUser.create(cxt, "user@$client.test", userClient = client)
        fun type(id: String) = entry(GT.ftype, GT.ftypeField to id)
        fun Map<String, Any?>.grant() = this[WVF.byFtype].toJsonListOfMaps().single { it[FTYPE.ftypeId] == "grant" }.drawn()

        val creation = user.getData(GEP.workflowView)[WFD.tasks].toJsonListOfMaps().single()
        creation.grant() shouldContainExactly listOf(GT.ftype, "budget")
        val create = mapOf(WFD.workflowId to "make", GDF.taskId to "start", GDF.saveId to "save")
        user.expectError(EXC.badInput, GEP.workflowSave, create + (GDF.entries to listOf(type("grant"), scored)))
            .toString() shouldContain "does not collect the trait 'score'"

        // Of another type now: choosing the grant draws the score only when the form has one, and with what it holds.
        val without = user.make(type("plain"), title)
        user.task(without).grant() shouldContainExactly listOf(GT.ftype, "budget")
        val gid = user.make(type("plain"), title, entry("budget", "text" to "Paint"), scored)
        user.task(gid).let { task ->
            task.drawn() shouldContainExactly listOf(GT.ftype, "title")
            task.grant() shouldContainExactly listOf(GT.ftype, "budget", "score")
            // The budget too: switching to a type must not blank what the form already holds for it.
            task[WVF.entries].toJsonListOfMaps().associate { it[GE.traitId] to it[GE.data] }.let {
                it["score"] shouldBe mapOf("decision" to "yes", "points" to 4)
                it["budget"] shouldBe mapOf("text" to "Paint")
            }
        }
        // The save that changes the type is held to the type it changes to.
        user.expectError(EXC.badInput, GEP.workflowSave, save(gid, type("grant"), scored)).toString() shouldContain
            "shows the trait 'score' read-only, once it has a value, and does not save it for a form of this type"
        user.postData(GEP.workflowSave, save(gid, type("grant"), entry("budget", "text" to "Paint")))
        user.task(gid).drawn() shouldContainExactly listOf(GT.ftype, "budget", "score")
    }

    "what no configuration could mean is reported, and an ordinary optional trait's warning offers the key" {
        val client = "onlyval6"
        // A definition that does not read: refused as it is written.
        shouldThrow<KdrException> {
            write(client, trial = true, details = { trait("title"); trait("score", required = true, onlyWithValue = true) })
        }.message.orEmpty() shouldContain "requires the trait 'score' and shows it only once it has a value"

        // A form type's list: the trait is left out of it, and the rest of it kept.
        shouldThrow<KdrException> {
            write(client, trial = true) {
                ftype("grant", "Grant") { trait("title"); trait("score", required = true, onlyWithValue = true) }
            }
        }.message.orEmpty() shouldContain "so the type can't require it"

        // Listed as ordinary optional ones, the task's and the type's are each warned about, with the key as a way out.
        val issues = write(client, trial = true, details = { trait("title"); trait("score", required = false) }) {
            ftype("grant", "Grant") { trait("score", required = false) }
            ftype("award", "Award") { trait("score", onlyWithValue = true) }
        }
        issues.map { it.elementId to it.warning } shouldContainExactlyInAnyOrder listOf("details" to true, "grant" to true)
        issues.forEach { it.message shouldContain "or show the trait only once it has a value ('onlyWithValue': true)" }
        // Stored and loaded as written.
        FTypeService.get(cxt).forClient(client)["award"]?.traits?.map { it.onlyWithValue } shouldBe listOf(true)
        write(client)
        WorkflowService.get(cxt).forClient(client).workflow("details")?.def?.tasks?.single()?.savedTraitIds shouldBe
            listOf("title", "budget")
    }
})
