package com.dynamicruntime.common.schema

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrCxtBase
import com.dynamicruntime.common.context.KdrSchemaStore
import com.dynamicruntime.common.datafile.STF
import com.dynamicruntime.common.datafile.summarizeTable
import com.dynamicruntime.common.gedra.report.ReportCombine
import com.dynamicruntime.common.user.AUSR
import com.dynamicruntime.common.user.assignUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

/**
 * Which values a page may work out before the save (issue #2126): the function's kind says it may run there, its script reads no
 * zone or clock, and what it reads is entered, or is such a value itself. Pure: parsed types and a plain context, no node.
 */
class PageFunctionsTest : StringSpec({
    val cxt = KdrCxt.mkSimpleCxt("pageFunctionsTest")

    /** A kind a component registers without a word on where it may run: it copies `a`. */
    val unmarked = object : SchFunctionCreation {
        override val fn = "copyAmount"
        override val event = SchEventType.write
        override val initDataTypeName = "t.CopyAmount"
        override fun initDataDefs(cxt: KdrCxtBase): Map<String, Any?> = mapOf(initDataTypeName to mapOf(SCH.type to SCT.kObject))
        override fun create(cxt: KdrCxt, usage: SchFunctionUsage, dataType: SchType): SchWriteFunction = object : SchWriteFunction {
            override val fn = "copyAmount"
            override val priority = usage.priority
            override val writes = setOf("copied")
            override val reads = setOf("a")
            override fun onWrite(
                cxt: KdrCxt, data: Map<String, Any?>, stored: SchStoredData?, faults: MutableList<SchWriteFault>,
            ): Map<String, Any?> = data + ("copied" to data["a"])
        }
    }
    val creations = (coreWriteFunctionKinds + unmarked).associateBy { it.fn }

    fun defs(vararg usages: Map<String, Any?>): Map<String, Any?> =
        schemaDefs(cxt, "t") {
            type("Data") {
                type = SCT.kObject
                property("a", "An amount.") { type = SCT.number }
                property("day", "A day.") { dayOnlyDate() }
                property("released", "Whether it is released.") { type = SCT.boolean }
                property("lines", "The lines.") {
                    type = SCT.array
                    items {
                        type = SCT.kObject
                        property("amount", "How much.") { type = SCT.number }
                        property("on", "The day.") { dayOnlyDate() }
                    }
                }
                property("number", "Its number.") { counter = "receipt" }
                property("savedBy", "Who saved it.") { derived = true }
                property("copied", "A copy.") { type = SCT.number; derived = true }
                property("total", "Computed.") { type = SCT.number; derived = true }
                property("large", "Computed.") { type = SCT.boolean; derived = true }
                property("label", "Computed.") { derived = true }
                property("releasedAt", "When it was released.") { dateTime(); derived = true }
                property("reviewer", "Who reviews it.") { user("reviewer") }
                onWrite(*usages)
            }
        }

    fun dataType(vararg usages: Map<String, Any?>): SchType = parseSchemaTypes(defs(*usages)).getValue("t.Data")

    /** The properties whose functions a page may run, of those [usages] list. */
    fun inPage(vararg usages: Map<String, Any?>): List<Any?> {
        val type = dataType(*usages)
        withClue(resolveWriteFunctions(cxt, creations, type).mapNotNull { it.problem }) {
            resolveWriteFunctions(cxt, creations, type).mapNotNull { it.problem }.shouldBeEmpty()
        }
        return pageFunctionUsages(cxt, creations, type).map { it.initData[CVF.target] ?: it.fn }
    }

    // A new kind has to be placed here, by whoever writes it: it runs on the server alone until it says otherwise.
    "each kind of function we ship says whether a page may run it" {
        coreWriteFunctionKinds.associate { it.fn to it.runsInPage } shouldBe
            mapOf(CVF.fn to true, STF.fn to true, SWHEN.fn to false, AUSR.fn to false)
        unmarked.runsInPage shouldBe false
    }

    "a value worked out from what is entered is a page's too" {
        inPage(computeValue("total", "a * 2")) shouldBe listOf("total")
        inPage(summarizeTable("total", "lines", ReportCombine.sum, "amount")) shouldBe listOf("total")
        inPage(stampWhen("releasedAt", "released")).shouldBeEmpty()
        inPage(assignUser("reviewer")).shouldBeEmpty()
        inPage(mapOf(SFU.fn to "copyAmount")).shouldBeEmpty()
    }

    "one that reads the zone or the clock is not" {
        inPage(computeValue("label", "formatDay(day)")).shouldBeEmpty()
        inPage(computeValue("label", "a > 1 ? upper(formatDay(day)) : null")).shouldBeEmpty()
        // A day read as it is, is.
        inPage(computeValue("label", "'Due ' ~ day")) shouldBe listOf("label")
        inPage(summarizeTable("total", "lines", ReportCombine.sum, "amount", where = "formatDay(on) == 'Oct 1, 2026'")).shouldBeEmpty()
        inPage(summarizeTable("total", "lines", ReportCombine.sum, "amount", where = "amount > 5")) shouldBe listOf("total")
    }

    "one that reads another such value is, and one that reads the server's is not" {
        inPage(computeValue("large", "total > 100"), computeValue("total", "a * 2", priority = -1)) shouldBe listOf("total", "large")
        inPage(mapOf(SFU.fn to "copyAmount"), computeValue("large", "copied > 100"), computeValue("total", "a")) shouldBe listOf("total")
        // Nor one two steps from it.
        inPage(
            mapOf(SFU.fn to "copyAmount"), computeValue("total", "copied * 2"), computeValue("large", "total > 100"),
        ).shouldBeEmpty()
        inPage(computeValue("label", "savedBy")).shouldBeEmpty()
        inPage(computeValue("label", "number")).shouldBeEmpty()
        inPage(stampWhen("releasedAt", "released"), computeValue("large", "releasedAt != null")).shouldBeEmpty()
    }

    "the served schema marks those a page may run, and the definition is left as it was" {
        val usages = listOf(computeValue("total", "a * 2"), computeValue("label", "formatDay(day)"))
        val defs = defs(*usages.toTypedArray()) + ("t.Other" to mapOf(SCH.type to SCT.kObject))
        val types = parseSchemaTypes(defs)
        val store = KdrSchemaStore(types, defs = defs, inPage = pageFunctionsByType(cxt, creations, types))
        val served = store.servedDefs["t.Data"].toJsonMapOrEmpty()
        served[SCH.onWrite].toJsonListOfMaps() shouldBe listOf(usages[0] + (SFU.inPage to true), usages[1])
        store.servedDefs["t.Other"] shouldBe defs["t.Other"]
        store.defs["t.Data"].toJsonMapOrEmpty()[SCH.onWrite].toJsonListOfMaps() shouldBe usages
        // What a page reads back from it.
        parseSchemaTypes(mapOf("t.Data" to served)).getValue("t.Data").pageFunctions.map { it.target } shouldBe listOf("total")
        types.getValue("t.Data").pageFunctions.shouldBeEmpty()
    }
})
