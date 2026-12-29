package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.endpoint.clientPath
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
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.GedraRecompute
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.traitDataTypeName
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SL
import com.dynamicruntime.common.schema.SchTypeBuilder
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.schema.stampWhen
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A field asked for under the answer to a **computed** one (issue #2111): a request cannot be judged by a value the write
 * has not worked out, so it is judged by what will be stored, the same way through the shared endpoints and the client's
 * own. Over the shared instance.
 */
class ComputedConditionTest : StringSpec({
    val cxt = TestInstances.default("computedCondition2111")
    val client = "computedcond2111"

    /** `large`, worked out as the amount being over 100. */
    fun SchTypeBuilder.largeByAmount() {
        property("amount", "How much.", required = true) { type = SCT.integer }
        property("large", "Whether it is over 100.") { type = SCT.boolean; derived = true }
        onWrite(computeValue("large", "amount > 100"))
    }
    val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local),
            ),
        )
        trait("SpendEntry", "spend", setOf(GedraDataType.formDoc), "A purchase, explained when it is large.") {
            largeByAmount()
            property("why", "Why so much.")
            presentWhen("why", on = "large", value = true)
        }
        trait("TripEntry", "trip", setOf(GedraDataType.formDoc), "A trip, reviewed when it is large.") {
            largeByAmount()
            property("review", "Who looks at it.") { default = "manager" }
            presentWhen("review", on = "large", value = true)
        }
        // A trip whose default is read in turn, by a time stamp and by another computed value.
        trait("TourEntry", "tour", setOf(GedraDataType.formDoc), "A tour, dated when it goes to review.") {
            property("amount", "How much.", required = true) { type = SCT.integer }
            property("title", "What it is called.")
            property("large", "Whether it is over 100.") { type = SCT.boolean; derived = true }
            property("review", "Who looks at it.") { default = "manager" }
            property("heading", "Who looks at it, in words.") { derived = true }
            property("reviewAt", "When it went to review.") { dateTime(); derived = true }
            presentWhen("review", on = "large", value = true)
            onWrite(
                computeValue("large", "amount > 100"),
                computeValue("heading", "review == 'manager' ? 'For the manager' : 'For somebody else'"),
                stampWhen("reviewAt", "review == 'manager'"),
            )
        }
        // Reviewed unless it is large, so the default must wait for the answer rather than take its absence for one.
        trait("GiftEntry", "gift", setOf(GedraDataType.formDoc), "A gift, large unless it is not.") {
            largeByAmount()
            property("review", "Who looks at it.") { default = "manager" }
            presentWhen("review", on = "large", value = false)
        }
        counter("permit", "PM-", digits = 2)
        trait("WorkEntry", "work", setOf(GedraDataType.formDoc), "A job, with a permit when it is large.") {
            largeByAmount()
            property("permitNo", "The permit's number.") { counter = "permit" }
            presentWhen("permitNo", on = "large", value = true)
        }
        // The same, decided by what the person says rather than by a computed value.
        trait("SaleEntry", "sale", setOf(GedraDataType.formDoc), "A sale, with a permit when it is a big one.") {
            property("size", "Its size.", required = true)
            property("permitNo", "The permit's number.") { counter = "permit" }
            presentWhen("permitNo", on = "size", value = "big")
        }
        // The schema only allows a note on a large loan; the workflows' form asks for one wherever it is allowed.
        trait("LoanEntry", "loan", setOf(GedraDataType.formDoc), "A loan, which may have a note when it is large.") {
            largeByAmount()
            property("note", "More about it.")
            data[SCH.kIf] = mapOf(SCH.required to listOf("large"), SCH.properties to mapOf("large" to mapOf(SCH.const to true)))
            data[SCH.kElse] = mapOf(SCH.not to mapOf(SCH.required to listOf("note")))
        }
        // A condition on a derived field of an object inside the data, whose review has a default.
        trait("ParcelEntry", "parcel", setOf(GedraDataType.formDoc), "A parcel, with its box.") {
            property("label", "What is on it.", required = true)
            property("box", "The box.") {
                type = SCT.kObject
                property("width", "How wide.") { type = SCT.integer }
                property("large", "Whether it is over 100.") { type = SCT.boolean; derived = true }
                property("review", "Who looks at it.") { default = "manager" }
                presentWhen("review", on = "large", value = false)
                data[SCH.kElse] = mapOf(SCH.required to listOf("review"))
            }
        }
        val asksForNote = mapOf(SCH.layout to mapOf(SL.schemaFields to listOf(mapOf(SL.field to "note", SL.required to true))))
        val loanData = "${clientNamespace(client)}.${traitDataTypeName("LoanEntry")}"
        workflow("apply", WfEntry.creation) {
            alterType(loanData, asksForNote)
            task("apply", "Apply") {
                trait("loan")
                save("create", "Create")
            }
        }
        workflow("details", WfEntry.coreDetails) {
            alterType(loanData, asksForNote)
            task("edit", "Edit") {
                trait("spend", required = false)
                trait("trip", required = false)
                trait("tour", required = false)
                trait("gift", required = false)
                trait("work", required = false)
                trait("sale", required = false)
                trait("loan", required = false)
                save("save", "Save", WfSaveKind.edit)
            }
        }
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 21110L }, config, trial = true)
    GedraConfigReload.reloadClient(cxt, client)
    val user = TestUser.create(cxt, "pat@$client.test", userClient = client)

    /** The shared endpoint at [path], and the client's own. */
    fun both(path: String) = listOf(path, clientPath(path, client))

    fun entries(trait: String, data: Map<String, Any?>) = GDF.entries to listOf(mapOf(GE.traitId to trait, GE.data to data))

    fun stored(gedraId: String): Map<String, Any?> =
        user.getItem(GEP.formDoc, mapOf(GDF.gedraId to gedraId))[GDF.entries].toJsonListOfMaps().single()[GE.data].toJsonMapOrEmpty()

    fun create(path: String, trait: String, data: Map<String, Any?>): String =
        user.postItem(path, mapOf(entries(trait, data)))[GDF.gedraId].toString()

    fun editBody(gedraId: String, trait: String, data: Map<String, Any?>): Map<String, Any?> = mapOf(
        GDF.workflowId to "details", GDF.taskId to "edit", GDF.saveId to "save", GDF.gedraId to gedraId, entries(trait, data),
    )

    "a create is judged by the value as computed" {
        for (path in both(GEP.formDocCreate)) withClue(path) {
            stored(create(path, "spend", mapOf("amount" to 5))) shouldBe mapOf("amount" to 5L, "large" to false)
            stored(create(path, "spend", mapOf("amount" to 500, "why" to "y"))) shouldBe
                mapOf("amount" to 500L, "why" to "y", "large" to true)
            user.expectError(EXC.badInput, path, mapOf(entries("spend", mapOf("amount" to 500)))).toString() shouldContain "data.why"
            user.expectError(EXC.badInput, path, mapOf(entries("spend", mapOf("amount" to 5, "why" to "y")))).toString() shouldContain
                "data.why"
            // What the caller says of the computed field is not heard.
            val claimed = mapOf("amount" to 500, "why" to "y", "large" to false)
            stored(create(path, "spend", claimed)) shouldBe mapOf("amount" to 500L, "why" to "y", "large" to true)
        }
    }

    // A purchase over 100 has to say why. Somebody raises a stored purchase from 5 to 500. The page sends back what it read, which
    // says that the purchase is not large. The server works that out again first, so it asks for the reason, and takes it.
    "an edit that makes a purchase large is asked for the reason, whatever was stored" {
        for (path in both(GEP.workflowSave)) withClue(path) {
            val id = create(GEP.formDocCreate, "spend", mapOf("amount" to 5))
            user.expectError(EXC.badInput, path, editBody(id, "spend", mapOf("amount" to 500))).toString() shouldContain "data.why"
            // A page sends the whole entry back, the stored answer included.
            user.postData(path, editBody(id, "spend", mapOf("amount" to 500, "why" to "y", "large" to false)))
            stored(id) shouldBe mapOf("amount" to 500L, "why" to "y", "large" to true)
        }
    }

    // The large purchase is corrected to 5, with its reason still filled in. A small purchase has no reason, so the save is refused,
    // naming the reason, until the person clears it. Dropping it for them would lose what they wrote without a word.
    "an edit that makes a purchase small again is refused until its reason is cleared" {
        for (path in both(GEP.workflowSave)) withClue(path) {
            val id = create(GEP.formDocCreate, "spend", mapOf("amount" to 500, "why" to "y"))
            user.expectError(EXC.badInput, path, editBody(id, "spend", mapOf("amount" to 5, "why" to "y"))).toString() shouldContain
                "data.why"
            // The page sends a box that was cleared as blank.
            user.postData(path, editBody(id, "spend", mapOf("amount" to 5, "why" to "")))
            stored(id) shouldBe mapOf("amount" to 5L, "large" to false)
        }
    }

    "a patch is judged by the value as computed" {
        for (path in both(GEP.patch)) withClue(path) {
            val id = create(GEP.formDocCreate, "spend", mapOf("amount" to 5))
            val edit = mapOf(
                GED.action to GedraEditAction.addOrMerge.name, GE.traitId to "spend",
                GE.data to mapOf("amount" to 500, "why" to "y"),
            )
            val target = mapOf(GDF.gedraId to id, GPF.edits to listOf(edit))
            user.postData(path, mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(target))))
            stored(id) shouldBe mapOf("amount" to 500L, "why" to "y", "large" to true)
        }
    }

    "a default the computed value asks for is stored, and one it rules out is not" {
        for (path in both(GEP.formDocCreate)) withClue(path) {
            stored(create(path, "trip", mapOf("amount" to 5))) shouldBe mapOf("amount" to 5L, "large" to false)
            stored(create(path, "trip", mapOf("amount" to 500))) shouldBe mapOf("amount" to 500L, "large" to true, "review" to "manager")
            stored(create(path, "gift", mapOf("amount" to 5))) shouldBe mapOf("amount" to 5L, "large" to false, "review" to "manager")
            stored(create(path, "gift", mapOf("amount" to 500))) shouldBe mapOf("amount" to 500L, "large" to true)
        }
        for (path in both(GEP.workflowSave)) withClue(path) {
            val id = create(GEP.formDocCreate, "trip", mapOf("amount" to 5))
            user.postData(path, editBody(id, "trip", mapOf("amount" to 500)))
            stored(id) shouldBe mapOf("amount" to 500L, "large" to true, "review" to "manager")
        }
    }

    // A tour over 100 goes to its manager for review: the amount makes it large, and that gives the review its default. The date it
    // went to review is the date of the save that did all this, on a create and on an edit alike, and nothing is left for
    // the nightly recompute. A later edit of the title keeps the date.
    "what is worked out from a default that a computed value asks for is stored by the same save" {
        fun checkReviewed(id: String) {
            val data = stored(id)
            (data["review"] to data["heading"]) shouldBe ("manager" to "For the manager")
            data["reviewAt"].shouldNotBeNull()
            val row = GedraDataService.get(cxt).queryGedra(cxt, id, GedraDataType.formDoc, ReadScope.unrestricted)!!
            GedraRecompute.computedDataCurrent(cxt, row) shouldBe true
        }
        for (path in both(GEP.formDocCreate)) withClue(path) { checkReviewed(create(path, "tour", mapOf("amount" to 500))) }
        for (path in both(GEP.workflowSave)) withClue(path) {
            val id = create(GEP.formDocCreate, "tour", mapOf("amount" to 5))
            stored(id) shouldBe mapOf("amount" to 5L, "large" to false, "heading" to "For somebody else")
            user.postData(path, editBody(id, "tour", mapOf("amount" to 500)))
            checkReviewed(id)
            val at = stored(id)["reviewAt"]
            user.postData(path, editBody(id, "tour", mapOf("amount" to 500, "review" to "manager", "title" to "Coast")))
            stored(id)["reviewAt"] shouldBe at
        }
    }

    "a create is given a counter's number only where the computed value asks for one" {
        for (path in both(GEP.formDocCreate)) withClue(path) {
            stored(create(path, "work", mapOf("amount" to 5))) shouldBe mapOf("amount" to 5L, "large" to false)
            stored(create(path, "work", mapOf("amount" to 500)))["permitNo"].toString() shouldContain "PM-"
        }
    }

    // Somebody typed 500 where they meant 5, and a job over 100 is given a permit number. They correct it, and are refused. An issued
    // number never goes away, and a small job may not have one, so there is nothing they can send that is accepted. It is the
    // same where a person's own answer asks for the number. The number is protected, not the answer behind it, so a number that
    // others act on belongs in a trait of its own, issued once someone has stood by the data.
    "a stored counter's number holds its form to the answer that asked for it, computed or not" {
        for (path in both(GEP.workflowSave)) withClue(path) {
            val work = create(GEP.formDocCreate, "work", mapOf("amount" to 500))
            val workNo = stored(work)["permitNo"]
            val sale = create(GEP.formDocCreate, "sale", mapOf("size" to "big"))
            val saleNo = stored(sale)["permitNo"]
            // What the form was given stays, so an answer that rules it out is refused whether the page sends it or not.
            for (sent in listOf(mapOf("amount" to 5, "permitNo" to workNo), mapOf("amount" to 5))) {
                user.expectError(EXC.badInput, path, editBody(work, "work", sent)).toString() shouldContain "permitNo"
            }
            for (sent in listOf(mapOf("size" to "small", "permitNo" to saleNo), mapOf("size" to "small"))) {
                user.expectError(EXC.badInput, path, editBody(sale, "sale", sent)).toString() shouldContain "permitNo"
            }
        }
    }

    // The job's 500 becomes 600, which still needs a permit. That is saved, and the number stays as it is, although it was issued for
    // another amount.
    "the answer behind a stored number may change while it still asks for one" {
        for (path in both(GEP.workflowSave)) withClue(path) {
            val work = create(GEP.formDocCreate, "work", mapOf("amount" to 500))
            val workNo = stored(work)["permitNo"]
            user.postData(path, editBody(work, "work", mapOf("amount" to 600, "permitNo" to workNo)))
            stored(work) shouldBe mapOf("amount" to 600L, "large" to true, "permitNo" to workNo)
        }
    }

    "a field the form asks for is asked for once the computed value says it belongs" {
        fun applyBody(data: Map<String, Any?>): Map<String, Any?> =
            mapOf(GDF.workflowId to "apply", GDF.taskId to "apply", GDF.saveId to "create", entries("loan", data))
        for (path in both(GEP.workflowSave)) withClue(path) {
            user.expectError(EXC.badInput, path, applyBody(mapOf("amount" to 500))).toString() shouldContain "data.note"
            val small = user.postData(path, applyBody(mapOf("amount" to 5)))[WSF.item].toJsonMapOrEmpty()[GDF.gedraId].toString()
            stored(small) shouldBe mapOf("amount" to 5L, "large" to false)
            user.postData(path, applyBody(mapOf("amount" to 500, "note" to "n")))[WSF.saved] shouldBe true

            user.expectError(EXC.badInput, path, editBody(small, "loan", mapOf("amount" to 500))).toString() shouldContain "data.note"
            stored(small) shouldBe mapOf("amount" to 5L, "large" to false)
            user.postData(path, editBody(small, "loan", mapOf("amount" to 500, "note" to "n")))
            stored(small) shouldBe mapOf("amount" to 500L, "large" to true, "note" to "n")
            user.postData(path, editBody(small, "loan", mapOf("amount" to 6)))
            stored(small) shouldBe mapOf("amount" to 6L, "large" to false)
        }
        // A general data edit is not this form's, so it is not asked.
        stored(create(GEP.formDocCreate, "loan", mapOf("amount" to 500))) shouldBe mapOf("amount" to 500L, "large" to true)
    }

    "a default asked for by a condition inside an object is stored" {
        for (path in both(GEP.formDocCreate)) withClue(path) {
            stored(create(path, "parcel", mapOf("label" to "a", "box" to mapOf("width" to 5)))) shouldBe
                mapOf("label" to "a", "box" to mapOf("width" to 5L, "review" to "manager"))
        }
    }
})
