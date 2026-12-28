package com.dynamicruntime.common.operator

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EVSRC
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.context.EnvVarResolution
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.user.GuestAccounts
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

// At file scope, so each is declared once whatever the spec's isolation mode (see `EnvVarDefTest`).
private val plain = EnvVarDef("KDR_IN_EFFECT_PLAIN", ENVGRP.application, defaultDoc = "unset", description = "A test variable.")
private val secret = EnvVarDef(
    "KDR_IN_EFFECT_SECRET", ENVGRP.application, defaultDoc = "unset", description = "A test variable.", sensitive = true,
)

/**
 * The startup log's report of the environment variables that are set (issue #2188). Pure functions over a config and
 * resolutions; that the launcher logs it is seen by starting a server.
 */
class EnvVarsInEffectTest : StringSpec({

    fun config(bootRole: String? = null, vararg values: Pair<String, String>) =
        KdrInstanceConfig("inEffectTest", ENV.local, ENV.liveSource, bootRole).apply { putAll(values.toMap()) }

    val known = mapOf(plain.name to false, secret.name to true)

    "a variable that is set is listed with its value, and one that is not is left out" {
        val text = envVarsInEffectText(envVarsInEffect(config(null, plain.name to "yes"), known))
        text shouldBe "Environment variables in effect, from the instance config: KDR_IN_EFFECT_PLAIN=yes."
        envVarsInEffectText(envVarsInEffect(config(), known)) shouldBe "Environment variables in effect: none."
    }

    "each is under where it came from, the environment first" {
        fun setting(name: String, value: String, source: String) = EnvVarInEffect(EnvVarResolution(value, name, source), sensitive = false)
        envVarsInEffectText(
            listOf(
                setting("KDR_A", "1", EVSRC.config), setting("KDR_B", "off", EVSRC.processEnv),
                setting("KDR_C", "", EVSRC.processEnv), setting("KDR_D", "x\ny", EVSRC.flavor),
            ),
        ) shouldBe "Environment variables in effect, from the environment: KDR_B=off, KDR_C=(empty); " +
            "from the instance config: KDR_A=1; from a deployment flavor: KDR_D=x y."
    }

    "a sensitive variable is said to be set, and its value is not shown" {
        val text = envVarsInEffectText(envVarsInEffect(config(null, secret.name to "hunter2"), known))
        text shouldContain "KDR_IN_EFFECT_SECRET=$hiddenEnvValue"
        text shouldNotContain "hunter2"
    }

    "under a boot role, the name that supplied the value is the one shown" {
        val config = config("edge", plain.name to "plain", "KDR_EDGE_IN_EFFECT_PLAIN" to "role")
        envVarsInEffectText(envVarsInEffect(config, known)) shouldContain "KDR_EDGE_IN_EFFECT_PLAIN=role."
    }

    "a KDR_ name that is no variable is unknown, and a role's name for one is not" {
        val names = setOf("KDR_IN_EFECT_PLAIN", "KDR_EDGE_IN_EFFECT_PLAIN", "KDR_EDGE_IN_EFECT", plain.name, "PATH", "env")
        unknownEnvVars(names, known.keys) shouldContainExactly listOf("KDR_EDGE_IN_EFECT", "KDR_IN_EFECT_PLAIN")
    }

    "the reference says which variables there are and which values are not shown, as it is read back" {
        envVarsInCatalog(envVarCatalogMarkdown(listOf(plain, secret))) shouldBe known
    }

    "a node knows a variable from the embedded reference, whether or not its declaration has been loaded" {
        val embedded = envVarsInCatalog(embeddedEnvVarsMarkdown().orEmpty())
        // Declared by code that only a guest's first sign-in reaches, so a node that has just started has not declared it.
        embedded shouldContain (GuestAccounts.signInEnvVar.name to false)
        embedded.size shouldBe embedded.keys.filter { it.startsWith(KdrInstanceConfig.envVarPrefix) }.size
        // And one only declared, as a private component's would be.
        knownEnvVars() shouldContain (secret.name to true)
    }
})
