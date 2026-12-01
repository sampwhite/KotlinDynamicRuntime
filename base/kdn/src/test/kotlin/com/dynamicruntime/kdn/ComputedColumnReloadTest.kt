package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.startup.SchemaService
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A reload judges `g-computed` over the reloaded client's own store (issue #1983): a computed column in a table it
 * declares loads, a `g-computed` on a trait's own field, which no table reads, refuses the reload, and that refusal
 * leaves the first client as it was.
 */
class ComputedColumnReloadTest : StringSpec({
    val cxt = TestInstances.default("cmpr1983")

    fun define(client: String, misplaced: Boolean) {
        val setup = cxt.mkSubContext("setup", client).also { it.userId = 19830L }
        GedraConfigService.get(cxt).writeConfig(
            setup,
            gedraConfig(cxt, "main", clientNamespace(client), client) {
                defineClient(
                    ClientDef(
                        clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                        enabledEnvironments = setOf(ENV.unit, ENV.local),
                    ),
                )
                type("OrderLine") {
                    type = SCT.kObject
                    property("quantity", "How many.") { type = SCT.integer }
                    property("unitPrice", "The price of one.") { type = SCT.number }
                    property("amount", "The line's amount.") {
                        type = SCT.number
                        computed = "quantity * unitPrice"
                    }
                }
                trait("OrderEntry", "order", setOf(GedraDataType.formDoc), "An order.") {
                    property("lines", "What was ordered.") { dataTable("OrderLine") }
                    property("discount", "Taken off the total.") {
                        type = SCT.number
                        if (misplaced) computed = "5"
                    }
                }
            },
        )
    }

    "a computed column in a client's table loads, and one on a trait's own field refuses only that client's reload" {
        val good = "cmprgood1983"
        define(good, misplaced = false)
        GedraConfigReload.reloadClient(cxt, good)
        val lines = SchemaService.get(cxt).clientStores[good]?.types?.get("${clientNamespace(good)}.OrderLine")
        lines?.properties?.get("amount")?.valueType?.computed.shouldNotBeNull()

        val bad = "cmprbad1983"
        define(bad, misplaced = true)
        val refusal = shouldThrowAny { GedraConfigReload.reloadClient(cxt, bad) }
        refusal.message.orEmpty() shouldContain SCH.computed
        refusal.message.orEmpty() shouldContain "discount"

        // The refusal named only the client reloaded, and the first is reloaded again as before.
        (good in refusal.message.orEmpty()) shouldBe false
        GedraConfigReload.reloadClient(cxt, good)
    }
})
