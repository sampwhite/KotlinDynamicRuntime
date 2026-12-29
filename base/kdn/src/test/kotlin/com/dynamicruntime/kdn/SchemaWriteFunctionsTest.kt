package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.ConfigImpact
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraConfigType
import com.dynamicruntime.common.gedra.GedraDataRow
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEdit
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.GedraId
import com.dynamicruntime.common.gedra.GedraImport
import com.dynamicruntime.common.gedra.GedraImportOptions
import com.dynamicruntime.common.gedra.GedraPatchTarget
import com.dynamicruntime.common.gedra.GedraRecompute
import com.dynamicruntime.common.gedra.ImpactKind
import com.dynamicruntime.common.gedra.UNQ
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A type's `g-onWrite` functions on a running node (issue #1501): a client's own trait computing a stored, derived
 * total on every write path, a changed script reaching stored forms through the recompute, the publish impact report
 * counting the forms it would change, a value that cannot be stored refusing the save (issue #2176), and a usage that
 * cannot run refused when the configuration loads. Each scenario
 * in a client of its own on the shared instance.
 */
class SchemaWriteFunctionsTest : StringSpec({
    val cxt = TestInstances.default("schemaWriteFunctions")
    val trait = "expense"

    fun asClient(client: String): KdrCxt = cxt.mkSubContext("onWrite", client).also { it.userId = 9150L }

    /** Writes [client]'s configuration: a trait with two amounts and a total its [script] computes, then reloads it. */
    fun writeClient(
        client: String,
        script: String = "a * b",
        target: String = "total",
        reload: Boolean = true,
        kinds: List<String> = listOf("travel", "meals"),
        /** The most the total may be. */
        most: Number? = null,
        /** Whether there has to be a total, as there does wherever it has a most unless said otherwise. */
        required: Boolean = most != null,
    ) {
        val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            trait("ExpenseEntry", trait, setOf(GedraDataType.formDoc), "An expense.") {
                property("a", "Amount per item.") { type = SCT.number }
                property("b", "How many items.") { type = SCT.number }
                property("kind", "What the expense is for.") { for (k in kinds) option(k) }
                property("total", "The total; computed, not supplied.", required = required) {
                    type = SCT.number
                    derived = true
                    if (most != null) maximum = most
                }
                onWrite(computeValue(target, script))
            }
        }
        GedraConfigService.get(cxt).writeConfig(asClient(client), config)
        if (reload) GedraConfigReload.reloadClient(cxt, client)
    }

    fun service() = GedraDataService.get(cxt)
    fun entry(data: Map<String, Any?>) = mapOf(GE.traitId to trait, GE.data to data)
    fun create(client: String, data: Map<String, Any?>): GedraDataRow =
        service().createGedra(asClient(client), GedraDataType.formDoc, listOf(entry(data)))
    fun read(client: String, gid: GedraId): GedraDataRow =
        service().queryGedra(asClient(client), gid.fullId, GedraDataType.formDoc, ReadScope.ofClient(client))!!
    fun stored(row: GedraDataRow): Map<String, Any?> =
        row.entries.first { it[GE.traitId].toOptStr() == trait }[GE.data].toJsonMapOrEmpty()
    fun merge(client: String, gid: GedraId, data: Map<String, Any?>) {
        val target = GedraPatchTarget(gid, listOf(GedraEdit(GedraEditAction.addOrMerge, trait, data = data)))
        service().patchGedras(asClient(client), mapOf(GedraDataType.formDoc to listOf(target)), ReadScope.ofClient(client))
    }

    "the total is stored on create and follows every merge" {
        val client = "onwrite1501a"
        writeClient(client)
        val gid = create(client, mapOf("a" to 12.5, "b" to 4.0)).gedraId
        stored(read(client, gid))["total"] shouldBe 50.0

        // A merge carries only what it changes; the total is computed from the merged result.
        merge(client, gid, mapOf("b" to 6.0))
        stored(read(client, gid))["total"] shouldBe 75.0

        // An input cleared clears the total, rather than leaving the old one standing.
        merge(client, gid, mapOf("b" to null))
        stored(read(client, gid))["total"].shouldBeNull()
    }

    // A total is worked out wrongly, and an administrator has written the corrected formula but not yet made it live. The publish
    // report, which says what a change would do to the forms a client holds, says that stored values would be recomputed.
    "the impact report says that a changed script would recompute stored values" {
        val client = "onwrite1501e"
        writeClient(client)
        create(client, mapOf("a" to 2.0, "b" to 3.0))

        // Written, not yet reloaded: the report judges the candidate against what the client runs.
        writeClient(client, script = "a * b * 10", reload = false)
        val configId = GedraId.of(GedraConfigType.configDoc, client, "${client}cfg")
        val latest = GedraConfigService.get(cxt).readLatest(asClient(client), configId)!!
        val report = ConfigImpact.reportFor(cxt, client, listOf(latest), anyTier = true)
        report.findings.map { it.kind } shouldContain ImpactKind.valuesRecomputed
    }

    // The corrected formula goes live. A form saved before it still has the total the old one gave, and counts as out of date, until
    // somebody saves that entry or the recompute reaches the form. Then it has the new total, with nobody's answers changed.
    "a changed script reaches stored forms through the recompute" {
        val client = "onwrite1501b"
        writeClient(client)
        val gid = create(client, mapOf("a" to 2.0, "b" to 3.0)).gedraId
        stored(read(client, gid))["total"] shouldBe 6.0

        writeClient(client, script = "a * b * 10")
        val row = read(client, gid)
        GedraRecompute.computedDataCurrent(cxt, row) shouldBe false
        GedraRecompute.recomputeDerivedState(cxt, row)
        val after = read(client, gid)
        stored(after)["total"] shouldBe 60.0
        GedraRecompute.computedDataCurrent(cxt, after) shouldBe true
    }

    "an old problem elsewhere on the form keeps no computed value from being refreshed (#2139)" {
        val client = "onwrite2139"
        writeClient(client)
        val gid = create(client, mapOf("a" to 2.0, "b" to 3.0, "kind" to "meals")).gedraId
        // The script changes and, in the same revision, 'meals' stops being a choice: the entry no longer validates, and
        // that is not the new total's doing.
        writeClient(client, script = "a * b * 10", kinds = listOf("travel"))
        val row = read(client, gid)
        GedraRecompute.computedDataCurrent(cxt, row) shouldBe false
        GedraRecompute.recomputeDerivedState(cxt, row)
        val after = read(client, gid)
        stored(after).let { it["total"] to it["kind"] } shouldBe (60.0 to "meals")
        GedraRecompute.computedDataCurrent(cxt, after) shouldBe true
    }

    // A revision both corrects the formula and says that every expense has a total of at most 50. One stored expense would now come
    // to 60. That total would be cleared as more than its field takes, and a total is required, so the recompute would break
    // a form that was sound. It leaves the old total of 6, and the form counts as up to date, so the nightly run does not try
    // again every night.
    "a recompute that would itself leave a problem is left out, the values staying as stored" {
        val client = "onwrite1501d"
        writeClient(client)
        val gid = create(client, mapOf("a" to 2.0, "b" to 3.0)).gedraId
        // The new total is over the most, so the function clears it, and the trait requires one; the stored total was fine.
        writeClient(client, script = "a * b * 10", most = 50)
        val row = read(client, gid)
        GedraRecompute.computedDataCurrent(cxt, row) shouldBe true
        GedraRecompute.recomputeDerivedState(cxt, row)
        stored(read(client, gid))["total"] shouldBe 6.0
    }

    // A total may be at most 50, and the items somebody enters come to 60. The save is refused, on a new form and on one there is, and
    // the message is at the total: what it came to, and that it may be at most 50. With an item count not given yet there is
    // no total, and the save goes through.
    "a computed total over its limit refuses the save, saying what it came to" {
        val client = "onwrite2176a"
        writeClient(client, most = 50, required = false)
        fun refusal(block: () -> Unit): Map<String, Any?> =
            shouldThrow<KdrException> { block() }.extraData[EP.failures].toJsonListOfMaps().single()
        val gid = create(client, mapOf("a" to 2.0, "b" to 3.0)).gedraId
        val refusals = listOf(
            refusal { create(client, mapOf("a" to 2.0, "b" to 30.0)) }, refusal { merge(client, gid, mapOf("b" to 30.0)) },
        )
        for (f in refusals) {
            (f[EP.failurePath] to f[EP.failureCode]) shouldBe ("data.total" to SchFailCode.aboveMaximum.name)
            f[EP.failureMessage] shouldBe "Works out to 60. Value must be at most 50."
            f[UNQ.value] shouldBe "60"
        }
        stored(read(client, gid)) shouldBe mapOf("a" to 2.0, "b" to 3.0, "total" to 6.0)
        merge(client, gid, mapOf("b" to null))
        stored(read(client, gid)) shouldBe mapOf("a" to 2.0)

        // Where a total is required, the message is still what it came to, and not that it is missing.
        val strict = "onwrite2176b"
        writeClient(strict, most = 50)
        refusal { create(strict, mapOf("a" to 2.0, "b" to 30.0)) }[EP.failureCode] shouldBe SchFailCode.aboveMaximum.name

        val imported = shouldThrow<KdrException> {
            val doc = mapOf(GDF.entries to listOf(entry(mapOf("a" to 2.0, "b" to 30.0))))
            GedraImport.importGedras(asClient(client), GedraDataType.formDoc, listOf(doc), GedraImportOptions())
        }
        imported.message.orEmpty() shouldContain "data.total: Works out to 60. Value must be at most 50."
    }

    // The price for each is the amount divided by the count, and somebody enters a count of 0. The save is refused, saying that the
    // price cannot be worked out.
    "a computed value that cannot be worked out refuses the save" {
        val client = "onwrite2176c"
        writeClient(client, script = "a / b", required = false)
        val e = shouldThrow<KdrException> { create(client, mapOf("a" to 2.0, "b" to 0.0)) }
        e.message.orEmpty() shouldContain "data.total: Cannot be worked out from these answers. It would be a division by zero."
        // Another answer that is wrong is reported with it. One the price is worked out from is what there is to correct,
        // so the price is then not mentioned.
        fun paths(data: Map<String, Any?>) = shouldThrow<KdrException> { create(client, data) }
            .extraData[EP.failures].toJsonListOfMaps().map { it[EP.failurePath] }
        paths(mapOf("a" to 2.0, "b" to 0.0, "kind" to "other")) shouldBe listOf("data.kind", "data.total")
        paths(mapOf("a" to "abc", "b" to 0.0)) shouldBe listOf("data.a")

        // A formula that allows for the zero saves without a price, and so does a form whose count is not filled in yet.
        val allowing = "onwrite2176e"
        writeClient(allowing, script = "b > 0 ? a / b : null", required = false)
        for (data in listOf(mapOf("a" to 2.0, "b" to 0.0), mapOf("a" to 2.0))) {
            stored(read(allowing, create(allowing, data).gedraId)) shouldBe data
        }
    }

    // A total of 60 was stored, and then the client says that a total may be at most 50. Nobody has done anything wrong, so the
    // recompute leaves the total as it is, and so does a person who changes only what the expense is for. A person who changes the
    // amount is asked for one that keeps to the limit.
    "a total a new limit no longer takes is left as stored until somebody changes what it is worked out from" {
        val client = "onwrite2176d"
        writeClient(client, required = false)
        val gid = create(client, mapOf("a" to 2.0, "b" to 30.0)).gedraId
        writeClient(client, most = 50, required = false)
        val row = read(client, gid)
        GedraRecompute.computedDataCurrent(cxt, row) shouldBe true
        GedraRecompute.recomputeDerivedState(cxt, row)
        stored(read(client, gid)) shouldBe mapOf("a" to 2.0, "b" to 30.0, "total" to 60.0)
        merge(client, gid, mapOf("kind" to "travel"))
        stored(read(client, gid)) shouldBe mapOf("a" to 2.0, "b" to 30.0, "total" to 60.0, "kind" to "travel")
        shouldThrow<KdrException> { merge(client, gid, mapOf("a" to 3.0)) }.message.orEmpty() shouldContain "Works out to 90."
        merge(client, gid, mapOf("a" to 1.0))
        stored(read(client, gid))["total"] shouldBe 30.0
    }

    "a usage that cannot run on its type is refused when the configuration loads" {
        val client = "onwrite1501c"
        // 'a' is an input, not derived: a caller supplies it, and the function would overwrite what they sent.
        val e = shouldThrow<KdrException> { writeClient(client, target = "a") }
        e.message.orEmpty() shouldContain "is not 'g-derived'"
    }
})
