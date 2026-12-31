package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.datafile.summarizeTable
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.gedra.traitDataTypeName
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchOpts
import com.dynamicruntime.common.schema.SchPageValues
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.coerceAndValidate
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.schema.pageValues
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.jsonEquals
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The values a page works out from what is typed, and those a save stores (issue #2126): the same ones, over one set of cases
 * run through both. The page half reads the schema as it is served, so what the server marks is under test too. Over the
 * shared instance.
 */
class PageValuesParityTest : StringSpec({
    val cxt = TestInstances.default("pageValuesParity2126")
    val client = "pageparity2126"

    val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local),
            ),
        )
        trait("BuyEntry", "buy", setOf(GedraDataType.formDoc), "A purchase, explained and reviewed when it is large.") {
            property("amount", "How much.", required = true) { type = SCT.integer }
            property("large", "Whether it is over 100.") { type = SCT.boolean; derived = true }
            property("why", "Why so much.")
            property("review", "Who looks at it.") { default = "Finance" }
            property("heading", "Who looks at it, in words.") { derived = true }
            presentWhen("why", on = "large", value = true)
            data[SCH.kThen] = mapOf(SCH.required to listOf("why", "review"))
            data[SCH.kElse] = mapOf(SCH.not to mapOf(SCH.required to listOf("why", "review")))
            onWrite(computeValue("large", "amount > 100"), computeValue("heading", "review == 'Finance' ? 'For Finance' : 'For another'"))
        }
        trait("OrderEntry", "order", setOf(GedraDataType.formDoc), "An order, with its lines.") {
            property("rate", "The tax rate.", required = true) { type = SCT.number; default = 0.1 }
            property("due", "When it is due.") { dayOnlyDate() }
            property("lines", "The lines.") {
                type = SCT.array
                items {
                    type = SCT.kObject
                    property("cost", "How much.") { type = SCT.number }
                    property("kind", "What it is.")
                }
            }
            property("net", "The lines' cost.") { type = SCT.number; derived = true }
            property("byKind", "The lines' cost, by kind.") {
                derived = true
                mapOfValues { type = SCT.number }
            }
            property("whole", "With tax, to the nearest whole.") { type = SCT.integer; derived = true; maximum = 1000 }
            property("note", "In words.") { derived = true }
            onWrite(
                summarizeTable("net", "lines", ReportCombine.sum, "cost"),
                summarizeTable("byKind", "lines", ReportCombine.sum, "cost", groupBy = "kind"),
                computeValue("whole", "round(net * (1 + rate))"),
                computeValue("note", "'Due ' ~ due ~ ', ' ~ whole"),
            )
        }
        trait("SplitEntry", "split", setOf(GedraDataType.formDoc), "A bill, split.") {
            property("bill", "How much.") { type = SCT.number }
            property("ways", "Between how many.") { type = SCT.number }
            property("share", "What each pays.") { type = SCT.number; derived = true }
            property("large", "Whether a share is over 2.") { type = SCT.boolean; derived = true }
            property("why", "Why so much.")
            presentWhen("why", on = "large", value = true)
            onWrite(computeValue("share", "bill / ways"), computeValue("large", "share > 2"))
        }
        counter("permit", "PM-", digits = 2)
        trait("JobEntry", "job", setOf(GedraDataType.formDoc), "A job, with a permit when it is large.") {
            property("amount", "How much.", required = true) { type = SCT.integer }
            property("large", "Whether it is over 100.") { type = SCT.boolean; derived = true }
            property("permitNo", "The permit's number.") { counter = "permit" }
            presentWhen("permitNo", on = "large", value = true)
            onWrite(computeValue("large", "amount > 100"))
        }
        workflow("details", WfEntry.coreDetails) {
            task("edit", "Edit") {
                trait("job", required = false)
                save("save", "Save", WfSaveKind.edit)
            }
        }
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 21260L }, config, trial = true)
    GedraConfigReload.reloadClient(cxt, client)
    val user = TestUser.create(cxt, "pat@$client.test", userClient = client)
    val served = parseSchemaTypes(SchemaService.get(cxt).storeFor(client).servedDefs)
    fun typeOf(entry: String): SchType = served.getValue("${clientNamespace(client)}.${traitDataTypeName(entry)}")
    val types = mapOf(
        "buy" to typeOf("BuyEntry"), "order" to typeOf("OrderEntry"), "split" to typeOf("SplitEntry"), "job" to typeOf("JobEntry"),
    )

    /** What a page sends for [typed]: converted, without what the values it worked out rule out. */
    fun sent(type: SchType, typed: Map<String, Any?>, page: SchPageValues): Map<String, Any?> {
        val kept = typed - page.holds?.let { type.condition?.forbiddenWhen(it) }.orEmpty()
        val verdict = listOfNotNull(page.holds?.let { "" to it }).toMap()
        return coerceAndValidate(type, kept, SchOpts(forInput = true, workedOut = verdict)).value.toJsonMapOrEmpty()
    }

    fun entries(trait: String, data: Map<String, Any?>) = GDF.entries to listOf(mapOf(GE.traitId to trait, GE.data to data))
    fun stored(gedraId: Any?): Map<String, Any?> =
        user.getItem(GEP.formDoc, mapOf(GDF.gedraId to gedraId))[GDF.entries].toJsonListOfMaps().single()[GE.data].toJsonMapOrEmpty()

    val lines = listOf(mapOf("cost" to "0.1", "kind" to "a"), mapOf("cost" to "0.2", "kind" to "b"), mapOf("cost" to 200, "kind" to "a"))
    val cases = listOf(
        "buy" to mapOf("amount" to "50"),
        "buy" to mapOf("amount" to "500", "why" to "A press."),
        "buy" to mapOf("amount" to "500", "why" to "A press.", "review" to "Dana"),
        "buy" to mapOf("amount" to 100, "why" to "typed for 500", "review" to "Dana"),
        "buy" to mapOf("amount" to "101", "why" to "One over.", "large" to false),
        "order" to emptyMap(),
        "order" to mapOf("rate" to "0.25", "due" to "2026-12-31", "lines" to lines),
        "order" to mapOf("lines" to lines),
        "order" to mapOf("rate" to "0", "due" to "2026-12-31", "lines" to emptyList<Any?>()),
        "order" to mapOf("due" to "2026-12-31", "lines" to listOf(mapOf("kind" to "a"), mapOf("cost" to "", "kind" to "a"))),
        // Two whole numbers divide as whole numbers, however they are typed: 5 between 2 is 2, which is not over 2.
        "split" to mapOf("bill" to "5", "ways" to "2", "why" to "typed for 50"),
        "split" to mapOf("bill" to "5.0", "ways" to "2.0", "why" to "typed for 50"),
        "split" to mapOf("bill" to "5.5", "ways" to "2", "why" to "A long lunch."),
        "split" to mapOf("bill" to "20.00000004", "ways" to "10"),
    )

    // Somebody types 100 where they had typed 500, and the reason they gave for the 500 is still in the form. The page works out that
    // the purchase is not large and leaves the reason out, and the server, given the rest, works out the same. So for each case here.
    "a page and a save give the same values for the same answers" {
        for ((trait, typed) in cases) withClue("$trait $typed") {
            val type = types.getValue(trait)
            val page = pageValues(type, typed)
            page.faulted.keys shouldBe emptySet()
            // Every value the save works out, the page has.
            page.values.keys shouldBe type.properties.filterValues { it.valueType.derived }.keys
            val made = user.postItem(GEP.formDocCreate, mapOf(entries(trait, sent(type, typed, page))))[GDF.gedraId]
            val data = stored(made)
            for ((name, value) in page.values) withClue("$name: page $value, save ${data[name]}") {
                jsonEquals(value, data[name]) shouldBe true
            }
        }
    }

    "a value the save refuses, the page shows and does not take for an answer" {
        val type = types.getValue("order")
        val typed = mapOf("lines" to listOf(mapOf("cost" to 5000)))
        val page = pageValues(type, typed)
        page.shown("whole") shouldBe 5500L
        page.faulted.keys shouldBe setOf("whole", "note")
        user.expectError(EXC.badInput, GEP.formDocCreate, mapOf(entries("order", sent(type, typed, page)))).toString() shouldContain
            "Works out to 5500"
    }

    // A job of 5 becomes one of 500, which has a permit. The form asks the counter for a number once the amount says so, and
    // the save takes it with its token. Without one the save still refuses, since an edit is given no number.
    "an edit that brings a counter's field about takes the id the page asked for" {
        val id = user.postItem(GEP.formDocCreate, mapOf(entries("job", mapOf("amount" to 5))))[GDF.gedraId]
        fun save(data: Map<String, Any?>, tokens: List<String>) = mapOf(
            GDF.workflowId to "details", GDF.taskId to "edit", GDF.saveId to "save", GDF.gedraId to id, entries("job", data),
            CTR.counterTokens to tokens,
        )
        user.expectError(EXC.badInput, GEP.workflowSave, save(mapOf("amount" to 500), emptyList())).toString() shouldContain "permitNo"
        val issued = user.postData(GEP.counterIssue, mapOf(CTR.counter to "permit"))
        val number = issued[CTR.value].toOptStr()!!
        val token = listOf(issued[CTR.token].toOptStr()!!)
        // Lowered again before the save, the number stays behind, and its token goes unused.
        user.postData(GEP.workflowSave, save(mapOf("amount" to 6), token))
        stored(id) shouldBe mapOf("amount" to 6L, "large" to false)
        user.postData(GEP.workflowSave, save(mapOf("amount" to 500, "permitNo" to number), token))
        stored(id) shouldBe mapOf("amount" to 500L, "large" to true, "permitNo" to number)
    }
})
