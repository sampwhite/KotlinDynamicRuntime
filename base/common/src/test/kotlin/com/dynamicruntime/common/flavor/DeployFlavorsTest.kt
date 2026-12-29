package com.dynamicruntime.common.flavor

import com.dynamicruntime.common.content.FragmentSource
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EVSRC
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.operator.hiddenEnvValue
import com.dynamicruntime.common.startup.ComponentDefinition
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** A variable no process environment sets, for a flavor to default. */
private val flavorTestVar = EnvVarDef(
    "KDR_FLAVOR_TEST_1218", group = ENVGRP.application, defaultDoc = "unset",
    description = "A variable DeployFlavorsTest defaults through a flavor (issue #1218).",
)

/** As [flavorTestVar], whose value must not be shown. */
private val sensitiveTestVar = EnvVarDef(
    "KDR_FLAVOR_TEST_2188", group = ENVGRP.application, defaultDoc = "unset",
    description = "A variable DeployFlavorsTest defaults through a flavor, its value hidden (issue #2188).", sensitive = true,
)

/** A component declaring [defs] and contributing [contributions], under [providerName]. */
private class FlavorComponent(
    override val providerName: String,
    private val defs: List<FlavorDef> = emptyList(),
    private val contributions: List<FlavorContribution> = emptyList(),
) : ComponentDefinition {
    override fun flavorDefs(cxt: KdrCxt) = defs
    override fun flavors(cxt: KdrCxt) = contributions
}

/**
 * Resolving deployment flavors (issue #1218): which are active, the refusals, and what each value does against the
 * deployment's own settings. Resolution is called directly on a hand-built config -- it runs before any service, so
 * nothing else is needed to exercise it; `DeployFlavorsBootTest` covers a flavor's value deciding what loads.
 */
class DeployFlavorsTest : StringSpec({

    val owner = FlavorComponent(
        "owner",
        defs = listOf(FlavorDef("alpha", "The first test flavor."), FlavorDef("beta", "The second test flavor.")),
        contributions = listOf(
            flavor("alpha") {
                set("shade", "alphaShade")
                set("alphaOnly", true)
                default(flavorTestVar, "fromAlpha")
            },
            flavor("beta") { set("shade", "betaShade") },
        ),
    )

    /** Resolves [components] on a fresh config carrying [settings], returning the config and what was decided. */
    fun resolve(
        settings: Map<String, Any?>,
        components: List<ComponentDefinition> = listOf(owner),
    ): Pair<KdrInstanceConfig, DeployFlavors> {
        val config = KdrInstanceConfig("flavors1218", ENV.unit, ENV.liveSource)
        config.putAll(settings)
        return config to DeployFlavors.resolve(KdrCxt.mkSimpleCxt("flavors", config), components)
    }

    fun refusal(settings: Map<String, Any?>, components: List<ComponentDefinition> = listOf(owner)): String =
        shouldThrow<KdrException> { resolve(settings, components) }.message.orEmpty()

    val flavors = FLV.deployFlavorsEnvVar.name

    "with no flavors named, nothing is active and nothing is set" {
        val (config, result) = resolve(emptyMap())
        result.active.shouldBeEmpty()
        result.declared.map { it.name } shouldContainExactly listOf("alpha", "beta")
        config.get("shade") shouldBe null
        config.resolveEnvVar(flavorTestVar).source shouldBe EVSRC.unset
        resolve(mapOf(flavors to FLV.none)).second.active.shouldBeEmpty()
    }

    "an active flavor sets its config keys and defaults its variables" {
        val (config, result) = resolve(mapOf(flavors to " alpha "))
        result.active shouldContainExactly listOf("alpha")
        config.get("shade") shouldBe "alphaShade"
        config.get("alphaOnly") shouldBe true
        val resolution = config.resolveEnvVar(flavorTestVar)
        resolution.value shouldBe "fromAlpha"
        resolution.source shouldBe EVSRC.flavor
        result.values.all { it.applied && it.component == "owner" } shouldBe true
    }

    "an explicit setting beats the flavor, and the report says what did" {
        val (config, result) = resolve(mapOf(flavors to "alpha", "shade" to "mine", flavorTestVar.name to "explicit"))
        config.get("shade") shouldBe "mine"
        config.resolveEnvVar(flavorTestVar).let { it.value to it.source } shouldBe ("explicit" to EVSRC.config)
        val byName = result.values.associateBy { it.name }
        byName.getValue("shade").overriddenBy shouldBe "instance config"
        byName.getValue(flavorTestVar.name).applied shouldBe false
        byName.getValue("alphaOnly").applied shouldBe true
    }

    "the later flavor in the variable wins where two set one key" {
        resolve(mapOf(flavors to "alpha,beta")).let { (config, result) ->
            config.get("shade") shouldBe "betaShade"
            result.values.single { it.flavor == "alpha" && it.name == "shade" }.overriddenBy shouldBe "flavor 'beta'"
            // What only the earlier flavor sets still applies.
            config.get("alphaOnly") shouldBe true
        }
        resolve(mapOf(flavors to "beta,alpha")).first.get("shade") shouldBe "alphaShade"
    }

    "the variable must name declared flavors, each once, and 'none' alone" {
        refusal(mapOf(flavors to "alpha,gamma")) shouldContain "[gamma] that no component declares"
        refusal(mapOf(flavors to "alpha,alpha")) shouldContain "more than once"
        refusal(mapOf(flavors to "none,alpha")) shouldContain "beside other flavors"
    }

    "a flavor is declared once, and contributed to only once declared" {
        refusal(emptyMap(), listOf(owner, FlavorComponent("again", defs = listOf(FlavorDef("alpha", "Again.")))))
            .shouldContain("declared twice")
        refusal(emptyMap(), listOf(owner, FlavorComponent("stray", contributions = listOf(flavor("gamma") { set("k", 1) }))))
            .shouldContain("'stray' contributes to the deployment flavor 'gamma'")
    }

    "two contributions to one flavor may not set the same value, active or not" {
        // Checked with no flavor active: a mistake in a flavor this node is not running still fails.
        val clash = FlavorComponent("clash", contributions = listOf(flavor("beta") { set("shade", "other") }))
        refusal(emptyMap(), listOf(owner, clash)) shouldContain "sets 'shade' twice: from 'owner' and from 'clash'"
        val envClash = FlavorComponent("envClash", contributions = listOf(flavor("alpha") { default(flavorTestVar, "x") }))
        refusal(emptyMap(), listOf(owner, envClash)) shouldContain "sets '${flavorTestVar.name}' twice"
    }

    // --- add: list-valued keys several components contribute to (issue #1866) ---

    val listOwner = FlavorComponent(
        "listOwner",
        defs = listOf(FlavorDef("listA", "A flavor adding to a list."), FlavorDef("listB", "Another.")),
        contributions = listOf(flavor("listA") { add("paths", "one", "two") }, flavor("listB") { add("paths", "four") }),
    )
    val listOther = FlavorComponent("listOther", contributions = listOf(flavor("listA") { add("paths", "two", "three") }))

    "components add to one list-valued key, in flavor and component order, each entry once" {
        val (config, result) = resolve(mapOf(flavors to "listA,listB"), listOf(listOwner, listOther))
        config.get("paths") shouldBe listOf("one", "two", "three", "four")
        val added = result.values.filter { it.name == "paths" }
        added.all { it.added && it.applied } shouldBe true
        added.map { it.component to it.value } shouldContainExactly listOf(
            "listOwner" to "one", "listOwner" to "two", "listOther" to "two", "listOther" to "three", "listOwner" to "four",
        )
        // Only the active flavors' entries.
        resolve(mapOf(flavors to "listB"), listOf(listOwner, listOther)).first.get("paths") shouldBe listOf("four")
    }

    "an explicit setting replaces the added list outright, and the report says what did" {
        val (config, result) = resolve(mapOf(flavors to "listA", "paths" to listOf("mine")), listOf(listOwner, listOther))
        config.get("paths") shouldBe listOf("mine")
        result.values.filter { it.name == "paths" }.all { !it.applied && it.overriddenBy == "instance config" } shouldBe true
    }

    "a key is either set or added to, never both" {
        val setter = FlavorComponent("setter", contributions = listOf(flavor("listB") { set("paths", listOf("x")) }))
        refusal(emptyMap(), listOf(listOwner, setter)) shouldContain "'paths' is set by setter (listB) and added to by listOwner"
        // In one contribution too, refused at boot as the other is, naming who did it.
        val both = FlavorComponent("both", contributions = listOf(flavor("listA") { add("k", 1); set("k", 2) }))
        refusal(emptyMap(), listOf(listOwner, both)) shouldContain "'k' is set by both (listA) and added to by both (listA)"
    }

    "the report keeps flavor and then component order, a contribution's set values before its added entries" {
        val mixed = FlavorComponent(
            "mixed",
            defs = listOf(FlavorDef("orderA", "First."), FlavorDef("orderB", "Second.")),
            contributions = listOf(
                flavor("orderA") { add("list", "a1"); set("scalarA", 1) },
                flavor("orderB") { set("scalarB", 2); add("list", "b1") },
            ),
        )
        val rows = resolve(mapOf(flavors to "orderA,orderB"), listOf(mixed)).second.values
        rows.map { it.flavor to it.name } shouldContainExactly listOf(
            "orderA" to "scalarA", "orderA" to "list", "orderB" to "scalarB", "orderB" to "list",
        )
    }

    "a flavor may not default a variable read before flavors resolve" {
        val early = FlavorComponent("early", contributions = listOf(flavor("alpha") { default(FLV.deployFlavorsEnvVar, "beta") }))
        refusal(emptyMap(), listOf(owner, early)) shouldContain "read before flavors are resolved"
    }

    "the operator report lists what was declared, what is active, and every value" {
        val report = resolve(mapOf(flavors to "alpha,beta")).second.toReport()
        report[FLV.active] shouldBe listOf("alpha", "beta")
        (report[FLV.values] as List<*>).size shouldBe 4
    }

    "the operator report does not show the value of a variable that must not be shown (issue #2188)" {
        val hiding = FlavorComponent("hiding", contributions = listOf(flavor("alpha") { default(sensitiveTestVar, "hunter2") }))
        val report = resolve(mapOf(flavors to "alpha"), listOf(owner, hiding)).second.toReport()
        val shown = (report[FLV.values] as List<*>).associate { row -> (row as Map<*, *>).let { it[FLV.name] to it[FLV.value] } }
        shown[sensitiveTestVar.name] shouldBe hiddenEnvValue
        shown[flavorTestVar.name] shouldBe "fromAlpha"
    }

    // --- fragment layers (issue #1219) ---------------------------------------------------------------------

    @Suppress("CanBeVal") var gammaReads = 0
    fun overlay(fileId: String, title: String) =
        FragmentSource(fileId, isOverlay = true, client = null, origin = "test") { mapOf("w" to mapOf("t" to title)) }
    val layered = FlavorComponent(
        "layered",
        defs = listOf(FlavorDef("gamma", "Layers only."), FlavorDef("delta", "Layers only.")),
        contributions = listOf(
            flavor("gamma") { fragments { gammaReads++; listOf(overlay("home", "gamma")) } },
            flavor("delta") { fragments { listOf(overlay("home", "delta")) } },
        ),
    )

    "an active flavor's layers carry its rank, and an inactive one's are never made" {
        gammaReads = 0
        val (_, result) = resolve(mapOf(flavors to "delta"), listOf(owner, layered))
        result.fragmentLayers(setOf("layered")).map { it.origin to it.flavorRank } shouldBe listOf("test" to 0)
        gammaReads shouldBe 0
        val (_, both) = resolve(mapOf(flavors to "delta,gamma"), listOf(owner, layered))
        both.fragmentLayers(setOf("layered")).map { it.flavorRank } shouldBe listOf(0, 2)
    }

    "a component that did not load contributes no layers" {
        val (_, result) = resolve(mapOf(flavors to "delta"), listOf(owner, layered))
        result.fragmentLayers(setOf("owner")).shouldBeEmpty()
    }

    "a flavor's layer must be an overlay for every client" {
        val base = FlavorComponent(
            "base", contributions = listOf(flavor("alpha") {
                fragments { listOf(FragmentSource("home", isOverlay = false, client = null, origin = "aBase") { emptyMap() }) }
            }),
        )
        val (_, result) = resolve(mapOf(flavors to "alpha"), listOf(owner, base))
        shouldThrow<KdrException> { result.fragmentLayers(setOf("base")) }.message shouldContain "not an overlay for every client"
    }
})
