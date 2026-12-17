package com.dynamicruntime.common.schema

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Choice lists that read the form being edited (issue #2169): registered beside the lists that read none, under one id
 * space; handed the form by a page that draws one, and none by every other reader; and their choices' sibling values
 * served with them.
 */
class SchFormOptionsTest : StringSpec({
    val cxt = KdrCxt.mkSimpleCxt("test")

    /** Offers each trait id of the form's entries, saying which it belongs to; "no form" without one. */
    val byForm: SchFormOptionsProvider = { _, _, form ->
        form?.entries?.map { SchOption(it[GE.traitId].toOptStr()!!, "From ${form.client}", of = "1") }
            ?: listOf(SchOption("none", "no form"))
    }

    val type = linkedMapOf<String, Any?>(
        SCH.type to SCT.kObject,
        SCH.properties to linkedMapOf<String, Any?>("pick" to linkedMapOf<String, Any?>(SCH.optionsSource to "byForm")),
    )

    fun offered(providers: Map<String, SchOptionsProvider>) =
        resolveOptionsSources(cxt, type, providers)[SCH.properties].toJsonMapOrEmpty()["pick"].toJsonMapOrEmpty()[SCH.options]
            .toJsonListOfMaps()

    "a list that reads the form is registered once, and asked with no form by a reader that knows none" {
        val collector = SchemaCollector()
        collector.addFormOptionsProvider("byForm", byForm, storedConfigMayName = true)
        collector.formOptionsProviders.keys shouldBe setOf("byForm")
        collector.storedConfigMayName shouldBe setOf("byForm")
        // A catalog, a listing column, a report: the plain map, which asks it with no form.
        offered(collector.optionsProviders).map { it[SCH.value] } shouldBe listOf("none")
        // One id space: a second provider of either kind is refused.
        shouldThrow<KdrException> { collector.addOptionsProvider("byForm", { _, _ -> emptyList() }) }.message shouldContain "byForm"
        shouldThrow<KdrException> { collector.addFormOptionsProvider("byForm", byForm) }.message shouldContain "byForm"
    }

    "a page drawing a form hands it to the lists that read one, with their choices' sibling values" {
        val collector = SchemaCollector()
        collector.addFormOptionsProvider("byForm", byForm)
        val form = SchOptionsForm("acme", listOf(mapOf(GE.traitId to "alpha"), mapOf(GE.traitId to "beta")))
        val choices = offered(providersForForm(collector.optionsProviders, collector.formOptionsProviders, form))
        choices.map { it[SCH.value] } shouldBe listOf("alpha", "beta")
        choices.map { it[SCH.label] } shouldBe listOf("From acme", "From acme")
        choices.map { it[SCH.optionOf] } shouldBe listOf("1", "1")
        // A creation page has a form with nothing stored yet.
        offered(providersForForm(collector.optionsProviders, collector.formOptionsProviders, SchOptionsForm("acme", emptyList()))) shouldBe
            emptyList()
    }

    "a number field's list leaves out what is no number of its kind, so the page can still read it" {
        val mixed: SchOptionsProvider = { _, _ -> listOf(SchOption("3", "Three"), SchOption("special", "Special"), SchOption("2.5", "Half")) }
        fun served(type: String) = resolveOptionsSources(
            cxt,
            linkedMapOf(SCH.type to SCT.kObject, SCH.properties to linkedMapOf("n" to linkedMapOf(SCH.type to type, SCH.optionsSource to "mixed"))),
            mapOf("mixed" to mixed),
        )[SCH.properties].toJsonMapOrEmpty()["n"].toJsonMapOrEmpty()[SCH.options].toJsonListOfMaps().map { it[SCH.value] }
        served(SCT.integer) shouldBe listOf("3")
        served(SCT.number) shouldBe listOf("3", "2.5")
        served(SCT.string) shouldBe listOf("3", "special", "2.5")
    }

    "a module declares one beside the lists that read no form" {
        val module = schemaModule(cxt, "test.mod") {
            formOptionsProvider("byForm", provider = byForm)
            optionsProvider("plain") { _, _ -> listOf(SchOption("p", "P")) }
        }
        val collector = SchemaCollector()
        collector.addModule(module)
        collector.formOptionsProviders.keys shouldBe setOf("byForm")
        collector.optionsProviders.keys shouldBe setOf("plain", "byForm")
    }
})
