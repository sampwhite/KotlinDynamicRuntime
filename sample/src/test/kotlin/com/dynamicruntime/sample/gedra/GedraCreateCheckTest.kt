package com.dynamicruntime.sample.gedra

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GIF
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.serverTimeZone
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.sample.SampleTestInstances
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.datetime.toLocalDateTime

/**
 * A component's create check (issue #2114), through the sample's [OneExpenseReportPerYear]: a second expense report for a
 * reporting year an owner already has is refused on every path that makes a form -- a create, a workflow's creation save,
 * a create on another's behalf, and an import -- with its message, and nothing is written. A client that does not opt in
 * is untouched.
 */
class GedraCreateCheckTest : StringSpec({
    val cxt = SampleTestInstances.default("gedraCreateCheck")
    val year = cxt.instanceNow().toLocalDateTime(serverTimeZone).year
    val client = "createcheck2114"

    fun expense(y: Int) = mapOf(
        GE.traitId to ST.expenseReport,
        GE.data to mapOf(ST.hasExpenses to true, ST.year to y, ST.perItemAmount to 10.0, ST.itemCount to 2),
    )

    val setup = cxt.mkSubContext("createCheck", client).also { it.userId = 21140L }
    val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local), includedTraits = listOf(ST.expenseReport),
                testFeatures = setOf(ST.oneExpenseReportPerYear),
            ),
        )
        ftype("expense", "Expense report", "An expense report.") { trait(ST.expenseReport) }
        workflow("create", WfEntry.creation) {
            label = "New form"
            task("start", "Start") {
                trait(GT.ftype)
                ftypeTraits = true
                save("create", "Create", WfSaveKind.create)
            }
        }
    }
    GedraConfigService.get(cxt).writeConfig(setup, config)
    GedraConfigReload.reloadClient(cxt, client)

    val create = clientPath(GEP.formDocCreate, client)

    fun formsOf(user: TestUser): Int = GedraDataService.get(cxt).listGedras(
        cxt, GedraDataType.formDoc, ReadScope.ofClient(client), Int.MAX_VALUE, rowFilter = { it.userId == user.userId },
    ).rows.size

    "a second expense report for a year is refused at a create, and one for another year is not" {
        val user = TestUser.create(cxt, "create@$client.test", userClient = client)
        user.postItem(create, mapOf(GDF.entries to listOf(expense(year))))
        user.expectError(EXC.badInput, create, data = mapOf(GDF.entries to listOf(expense(year))))[EP.errorMessage]
            .toString() shouldContain "already have an expense report for $year"
        formsOf(user) shouldBe 1
        user.postItem(create, mapOf(GDF.entries to listOf(expense(year - 1))))
        formsOf(user) shouldBe 2
        // Another owner's report for the same year is theirs to have.
        val other = TestUser.create(cxt, "other@$client.test", userClient = client)
        other.postItem(create, mapOf(GDF.entries to listOf(expense(year))))
        formsOf(other) shouldBe 1
    }

    "a workflow's creation save is refused the same way" {
        val user = TestUser.create(cxt, "workflow@$client.test", userClient = client)
        val save = clientPath(GEP.workflowSave, client)
        fun body() = mapOf(
            GDF.workflowId to "create", GDF.taskId to "start", GDF.saveId to "create",
            GDF.entries to listOf(mapOf(GE.traitId to GT.ftype, GE.data to mapOf(GT.ftypeField to "expense")), expense(year)),
        )
        user.postData(save, body())[WSF.saved] shouldBe true
        user.expectError(EXC.badInput, save, data = body())[EP.errorMessage].toString() shouldContain "already have an expense report"
        formsOf(user) shouldBe 1
    }

    "a create on another user's behalf is refused the same way" {
        val user = TestUser.create(cxt, "behalf@$client.test", userClient = client)
        user.postItem(create, mapOf(GDF.entries to listOf(expense(year))))
        val admin = TestUser.createFullAdmin(cxt, "admin2114@full.test")
        admin.expectError(
            EXC.badInput, GEP.adminFormDocForUser, data = mapOf(EI.user to user.userId.toString(), GDF.entries to listOf(expense(year))),
        )[EP.errorMessage].toString() shouldContain "already have an expense report"
        formsOf(user) shouldBe 1
    }

    "an import with a refused document stores none of its documents" {
        val user = TestUser.create(cxt, "import@$client.test", userClient = client)
        user.postItem(create, mapOf(GDF.entries to listOf(expense(year))))
        val import = clientPath(GEP.formDocImport, client)
        val docs = listOf(mapOf(GDF.entries to listOf(expense(year - 2))), mapOf(GDF.entries to listOf(expense(year))))
        // Refused even when invalid entries are forgiven: the form is not invalid but not allowed.
        user.expectError(EXC.badInput, import, data = mapOf(GIF.data to mapOf(EP.items to docs), GIF.forgiveInvalidEntries to true))[EP.errorMessage]
            .toString() shouldContain "already have an expense report"
        formsOf(user) shouldBe 1
        user.postData(import, mapOf(GIF.data to docs.first()))[GIF.imported].toJsonListOfMaps().size shouldBe 1
        formsOf(user) shouldBe 2
    }

    "an import whose own documents clash stores none of them" {
        val user = TestUser.create(cxt, "importclash@$client.test", userClient = client)
        val import = clientPath(GEP.formDocImport, client)
        val docs = listOf(mapOf(GDF.entries to listOf(expense(year))), mapOf(GDF.entries to listOf(expense(year))))
        user.expectError(EXC.badInput, import, data = mapOf(GIF.data to mapOf(EP.items to docs)))[EP.errorMessage]
            .toString() shouldContain "already have an expense report"
        formsOf(user) shouldBe 0
    }

    "a refused create uses up no counter's id" {
        val counted = "createcount2114"
        val countSetup = cxt.mkSubContext("createCheck", counted).also { it.userId = 21141L }
        val countConfig = gedraConfig(cxt, "main", clientNamespace(counted), counted) {
            defineClient(
                ClientDef(
                    clientId = counted, name = counted, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), includedTraits = listOf(ST.expenseReport),
                    testFeatures = setOf(ST.oneExpenseReportPerYear),
                ),
            )
            counter("order", "ORD-", digits = 2)
            trait("OrderEntry", "order", setOf(GedraDataType.formDoc), "An order.") {
                property("orderNo", "The order's id.") { counter = "order" }
            }
        }
        GedraConfigService.get(cxt).writeConfig(countSetup, countConfig)
        GedraConfigReload.reloadClient(cxt, counted)
        val user = TestUser.create(cxt, "count@$counted.test", userClient = counted)
        val path = clientPath(GEP.formDocCreate, counted)
        val order = mapOf(GE.traitId to "order", GE.data to emptyMap<String, Any?>())
        fun orderNo(item: Map<String, Any?>) =
            item[GDF.entries].toJsonListOfMaps().first { it[GE.traitId] == "order" }[GE.data].toJsonMapOrEmpty()["orderNo"]
        orderNo(user.postItem(path, mapOf(GDF.entries to listOf(order, expense(year))))) shouldBe "ORD-01"
        user.expectError(EXC.badInput, path, data = mapOf(GDF.entries to listOf(order, expense(year))))
        orderNo(user.postItem(path, mapOf(GDF.entries to listOf(order, expense(year - 1))))) shouldBe "ORD-02"
    }

    "a client that does not opt in is untouched" {
        val user = TestUser.create(cxt, "acme2114@acme.test", userClient = SC.acme)
        val acmeCreate = clientPath(GEP.formDocCreate, SC.acme)
        user.postItem(acmeCreate, mapOf(GDF.entries to listOf(expense(year))))
        user.postItem(acmeCreate, mapOf(GDF.entries to listOf(expense(year))))
    }
})
