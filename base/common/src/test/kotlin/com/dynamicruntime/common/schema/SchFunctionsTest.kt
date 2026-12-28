package com.dynamicruntime.common.schema

import com.dynamicruntime.common.context.KdrCxt
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A type's `g-onWrite` functions (issue #1501), resolved against the registered kinds and run: `computeValue` storing a
 * script's value in a derived property, every way a usage is refused for the type it is on, and the faults that clear
 * the property rather than fail the write. Pure: parsed types and a plain context, no node.
 */
class SchFunctionsTest : StringSpec({
    val cxt = KdrCxt.mkSimpleCxt("schFunctionsTest")
    val creations = mapOf(CVF.fn to ComputeValueCreation)

    /** A data type with two inputs, derived targets of several kinds (one its key), and [usages] as its `g-onWrite`. */
    fun dataType(vararg usages: Map<String, Any?>): SchType = parseSchemaTypes(
        schemaDefs(cxt, "t") {
            type("Data") {
                type = SCT.kObject
                property("a", "An input.") { type = SCT.number }
                property("b", "An input.") { type = SCT.number }
                property("nested", "An object input.") {
                    type = SCT.kObject
                    property("x", "A nested input.") { type = SCT.number }
                }
                property("total", "Computed.") {
                    type = SCT.number
                    derived = true
                }
                property("count", "Computed, a whole number.") {
                    type = SCT.integer
                    derived = true
                }
                property("label", "Computed text.") { derived = true }
                property("shareTotal", "Computed, with a limit and messages of its own.") {
                    type = SCT.number
                    derived = true
                    maximum = 0.3
                    errors {
                        aboveMaximum($$"${label} (${field}) comes to ${value}, over ${max}.")
                    }
                }
                property("gated", "Computed, but gated.") {
                    type = SCT.number
                    derived = true
                    visibleWhen = "kdr:hasAdminLevel"
                }
                onWrite(*usages)
            }
        },
    ).getValue("t.Data")

    fun functions(type: SchType) = resolveWriteFunctions(cxt, creations, type).mapNotNull { it.function }
    fun problems(type: SchType) = resolveWriteFunctions(cxt, creations, type).mapNotNull { it.problem }

    "computeValue stores the script's value, coerced to the target's type" {
        val type = dataType(computeValue("total", "a * b"), computeValue("count", "b + 1"))
        val out = runWriteFunctions(cxt, functions(type), mapOf("a" to 12.5, "b" to 4.0), null)
        out["total"] shouldBe 50.0
        // A whole number computed from decimals is stored as one; a fraction is not a whole number, and is not stored.
        out["count"] shouldBe 5L
        runWriteFunctions(cxt, functions(type), mapOf("b" to 4.5), null).containsKey("count") shouldBe false
        // Unless the script rounds it, as it says.
        runWriteFunctions(cxt, functions(dataType(computeValue("count", "round(b * 1.5)"))), mapOf("b" to 4.5), null)["count"] shouldBe 7L
    }

    "functions run in priority order, each seeing what the ones before it wrote" {
        val type = dataType(computeValue("count", "total + 1", priority = 2), computeValue("total", "a * b", priority = 1))
        runWriteFunctions(cxt, functions(type), mapOf("a" to 2.0, "b" to 3.0), null)["count"] shouldBe 7L
    }

    "a value that cannot be computed clears the target rather than failing the write" {
        val type = dataType(computeValue("total", "a * b"), computeValue("count", "a / b"))
        // An input not filled in yet: the total is cleared, whatever was stored.
        runWriteFunctions(cxt, functions(type), mapOf("a" to 2.0, "total" to 99.0), null)["total"].shouldBeNull()
        // A division by zero clears too.
        runWriteFunctions(cxt, functions(type), mapOf("a" to 2.0, "b" to 0.0, "count" to 3L), null).containsKey("count") shouldBe false
        // A null result clears.
        val nullable = dataType(computeValue("total", "a ?: null"))
        runWriteFunctions(cxt, functions(nullable), mapOf("total" to 1.0), null).containsKey("total") shouldBe false
    }

    // A formula gives a number, and the field it fills takes text. The number is not stored, and neither is the label that was there
    // before, which belonged to other answers. The save is told what the formula came to, and refuses.
    "a value the target's type does not take is cleared, and is a fault saying what it came to" {
        // Text does not coerce by default, so a number computed into it is refused and the target left empty.
        val type = dataType(computeValue("label", "a * 2"))
        val faults = mutableListOf<SchWriteFault>()
        val out = runWriteFunctions(cxt, functions(type), mapOf("a" to 2.0, "label" to "old"), null, faults)
        out.containsKey("label") shouldBe false
        val fault = faults.single()
        (fault.failure.path to fault.failure.code) shouldBe ("label" to SchFailCode.wrongType)
        fault.failure.message shouldContain "Works out to 4. Value must be"
        fault.value shouldBe 4L
    }

    "a value that cannot be worked out is a fault, and one waiting on an answer is not" {
        val type = dataType(computeValue("total", "a / b"))
        fun faultsOf(data: Map<String, Any?>) =
            mutableListOf<SchWriteFault>().also { runWriteFunctions(cxt, functions(type), data, null, it) }.map { it.failure }
        faultsOf(mapOf("a" to 2.0)).shouldBeEmpty()
        faultsOf(mapOf("a" to 2.0, "b" to null)).shouldBeEmpty()
        val failure = faultsOf(mapOf("a" to 2.0, "b" to 0.0)).single()
        (failure.path to failure.code) shouldBe ("total" to SchFailCode.notComputed)
        failure.message shouldBe "Cannot be worked out from these answers. It would be a division by zero."
        // A formula that allows for the zero has no value there, and no fault.
        val allowing = dataType(computeValue("total", "b > 0 ? a / b : null"))
        val faults = mutableListOf<SchWriteFault>()
        runWriteFunctions(cxt, functions(allowing), mapOf("a" to 2.0, "b" to 0.0), null, faults) shouldBe mapOf("a" to 2.0, "b" to 0.0)
        faults.shouldBeEmpty()
    }

    // The price for each item is worked out only for a count above 0, and the count is not filled in yet. The price waits for it, as it
    // does in a formula that reads the count bare. A count of 0 that somebody gave is another matter.
    "a formula that asks about an answer not given yet waits for it" {
        fun faultsOf(script: String, vararg data: Pair<String, Any?>): List<SchFailCode> {
            val faults = mutableListOf<SchWriteFault>()
            runWriteFunctions(cxt, functions(dataType(computeValue("total", script))), mapOf(*data), null, faults) shouldBe mapOf(*data)
            return faults.map { it.failure.code }
        }
        val recommended = "b > 0 ? a / b : null"
        faultsOf(recommended, "a" to 2.0).shouldBeEmpty()
        faultsOf(recommended, "a" to 2.0, "b" to null).shouldBeEmpty()
        faultsOf(recommended, "b" to 4.0).shouldBeEmpty()
        faultsOf("round(b > 0 ? a / b : null, 2) * 2", "a" to 2.0).shouldBeEmpty()
        // Another choice than null is not taken for an answer nobody has given.
        faultsOf("b > 0 ? a : 0 - a", "a" to 2.0).shouldBeEmpty()
        // The missing answer is not what keeps this one from being worked out.
        faultsOf("(a / (a - a)) + (b > 0 ? 1 : 2)", "a" to 2.0) shouldBe listOf(SchFailCode.notComputed)
    }

    // Two shares of 0.1 and 0.2 add up to 0.30000000000000004 in binary, and the limit is 0.3. The person sees 0.3, and it is within
    // the limit.
    "a result is checked and stored without the noise of floating point" {
        val type = dataType(computeValue("shareTotal", "a + b"), computeValue("count", "(a + b) * 10"))
        val faults = mutableListOf<SchWriteFault>()
        val out = runWriteFunctions(cxt, functions(type), mapOf("a" to 0.1, "b" to 0.2), null, faults)
        faults.shouldBeEmpty()
        (out["shareTotal"] to out["count"]) shouldBe (0.3 to 3L)
    }

    "an author's message for a computed field names the field and the value" {
        val faults = mutableListOf<SchWriteFault>()
        runWriteFunctions(cxt, functions(dataType(computeValue("shareTotal", "a + b"))), mapOf("a" to 0.1, "b" to 0.5), null, faults)
        val failure = faults.single().failure
        (failure.path to failure.userMessage) shouldBe ("shareTotal" to "Share total (shareTotal) comes to 0.6, over 0.3.")
        failure.message shouldBe "Works out to 0.6. Value must be at most 0.3."
    }

    "a write that changes nothing a function reads leaves a value it cannot store as it was" {
        val type = dataType(computeValue("total", "a / b"), computeValue("label", "total * 2"))
        val stored = mapOf("a" to 2.0, "b" to 0.0, "total" to 7.0, "label" to "old")
        fun written(data: Map<String, Any?>): Pair<Map<String, Any?>, List<String>> {
            val faults = mutableListOf<SchWriteFault>()
            return runWriteFunctions(cxt, functions(type), data, stored, faults) to faults.map { it.failure.path }
        }
        // As a recompute passes it, and as an edit of something else, which leaves the computed values out.
        written(stored) shouldBe (stored to emptyList())
        written(mapOf("a" to 2.0, "b" to 0.0, "count" to 3L)) shouldBe (stored + ("count" to 3L) to emptyList())
        // A value it does read: the fault is this write's, and only the first function's, the other now waiting on it.
        written(mapOf("a" to 3.0, "b" to 0.0)) shouldBe (mapOf("a" to 3.0, "b" to 0.0) to listOf("total"))
    }

    "a usage that cannot run on its type is refused, and the type's others still resolve" {
        fun refusal(usage: Map<String, Any?>): String {
            val type = dataType(usage, computeValue("total", "a * b"))
            functions(type) shouldHaveSize 1
            return problems(type).single()
        }
        refusal(mapOf(SFU.fn to "noSuchKind")) shouldContain "no component registered"
        refusal(mapOf(CVF.target to "count")) shouldContain "names no kind"
        refusal(computeValue("missing", "a")) shouldContain "declares no property 'missing'"
        refusal(computeValue("a", "b")) shouldContain "is not 'g-derived'"
        refusal(computeValue("gated", "a")) shouldContain "gated by 'g-visibleWhen'"
        refusal(computeValue("count", "a *")) shouldContain "does not parse"
        refusal(computeValue("count", """@t("x.y")""")) shouldContain "pulls copy"
        refusal(computeValue("count", "c * 2")) shouldContain "reads 'c', which the type does not declare"
        refusal(computeValue("count", "nested.y")) shouldContain "reads 'nested.y'"
        refusal(computeValue("count", "count + 1")) shouldContain "the value it computes"
        refusal(mapOf(SFU.fn to CVF.fn, CVF.target to "count")) shouldContain "settings are invalid"
    }

    "a nested property the type declares may be read" {
        functions(dataType(computeValue("count", "nested.x * 2"))).single().shouldNotBeNull()
    }

    "a script may read what an earlier function computed, but not what a later one does" {
        // Listed first, the count would read a total not yet computed: refused, and the total still runs.
        val early = dataType(computeValue("count", "total + 1"), computeValue("total", "a * b"))
        functions(early).map { it.writes } shouldBe listOf(setOf("total"))
        problems(early).single() shouldContain "which a function after it computes"
        // Two reading each other would change the data on every write; whichever runs first is refused.
        val cycle = dataType(computeValue("total", "count + 1"), computeValue("count", "total + 1"))
        functions(cycle).map { it.writes } shouldBe listOf(setOf("count"))
        problems(cycle).single() shouldContain "reads 'count', which a function after it computes"
    }

    "two functions writing one property: the later is refused" {
        val type = dataType(computeValue("total", "a"), computeValue("total", "b"))
        functions(type) shouldHaveSize 1
        problems(type).single() shouldContain "already writes"
    }
})
