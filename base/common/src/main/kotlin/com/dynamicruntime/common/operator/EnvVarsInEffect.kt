package com.dynamicruntime.common.operator

import com.dynamicruntime.common.content.ContentResources
import com.dynamicruntime.common.context.BOOT
import com.dynamicruntime.common.context.EVSRC
import com.dynamicruntime.common.context.EnvVarRegistry
import com.dynamicruntime.common.context.EnvVarResolution
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.logging.LogStartup

/** What is shown in place of a value that must not be ([com.dynamicruntime.common.context.EnvVarDef.sensitive]). */
const val hiddenEnvValue = "(not shown)"

/** Where the build embeds the committed reference of every variable (`embedEnvVars` in this module's build file). */
private const val envVarsResourceDir = "env-vars"
private const val envVarsFileId = "environment-variables"

/** One environment variable that is set on a node: how it [resolution] came out, and whether its value is [sensitive]. */
class EnvVarInEffect(val resolution: EnvVarResolution, val sensitive: Boolean)

/**
 * Logs the environment variables a node starts with (issue #2188): each one that is set, with its value and where it came
 * from, and then a warning naming any `KDR_` name that is no variable this node knows, which a misspelling is.
 *
 * Beside the operator's reference ([renderEnvVarReference]), which describes the variables the node has **declared so
 * far**. That would leave out here what a reader most wants: a variable is declared when the code that reads it is loaded,
 * and much of that waits for the first request that needs it. So this goes by [knownEnvVars].
 */
fun logEnvVarsInEffect(cxt: KdrCxt) {
    val config = cxt.instanceConfig
    val known = knownEnvVars()
    LogStartup.info(cxt, envVarsInEffectText(envVarsInEffect(config, known)))
    // The environment's names, and the instance config's, which the workspace's defaults file supplies.
    val unknown = unknownEnvVars(System.getenv().keys + config.entries().keys, known.keys)
    if (unknown.isNotEmpty()) {
        LogStartup.warn(
            cxt,
            "Set, but not an environment variable this node knows: ${unknown.joinToString(", ")}. Check the spelling. " +
                "Nothing has read it, unless it belongs to a component of this deployment's own.",
        )
    }
}

/**
 * Every variable this node knows by name, each with whether its value must not be shown: those the embedded reference
 * lists, which are all the repository declares, and those declared so far, which adds a private component's.
 */
fun knownEnvVars(): Map<String, Boolean> =
    envVarsInCatalog(embeddedEnvVarsMarkdown().orEmpty()) + EnvVarRegistry.all().associate { it.name to it.sensitive }

/** The committed reference of every variable, as the build embeds it; null when this build does not. */
fun embeddedEnvVarsMarkdown(): String? = ContentResources.readText(envVarsResourceDir, envVarsFileId)

/** Those of [known] that are set on the node [config] is of, by name. */
fun envVarsInEffect(config: KdrInstanceConfig, known: Map<String, Boolean>): List<EnvVarInEffect> =
    known.entries.sortedBy { it.key }.mapNotNull { (name, sensitive) ->
        config.resolveByName(name).takeIf { it.value != null }?.let { EnvVarInEffect(it, sensitive) }
    }

/**
 * [vars] as the startup log's line, grouped by where they came from. Each is given by the name that supplied it, so a
 * role's own (`KDR_EDGE_PORT`) shows as itself.
 */
fun envVarsInEffectText(vars: List<EnvVarInEffect>): String {
    val bySource = vars.groupBy { it.resolution.source }
    val parts = listOf(
        EVSRC.processEnv to "from the environment", EVSRC.config to "from the instance config",
        EVSRC.flavor to "from a deployment flavor",
    ).mapNotNull { (source, words) ->
        bySource[source]?.let { from -> "$words: " + from.joinToString(", ") { "${it.resolution.matchedName}=${shownValue(it)}" } }
    }
    if (parts.isEmpty()) return "Environment variables in effect: none."
    return "Environment variables in effect, ${parts.joinToString("; ")}."
}

/** A variable's value on one line of the log; an empty one, which most reads take as unset, is said to be empty. */
private fun shownValue(setting: EnvVarInEffect): String {
    val value = setting.resolution.value.orEmpty()
    return when {
        setting.sensitive -> hiddenEnvValue
        value.isEmpty() -> "(empty)"
        else -> value.replace('\n', ' ').replace('\r', ' ')
    }
}

/**
 * Those of [names] that look like one of the runtime's variables and are none of [known], sorted. A boot role's name for
 * a known variable is known whatever this node's role is, since an edge and an application may share an environment.
 */
fun unknownEnvVars(names: Set<String>, known: Set<String>): List<String> {
    val prefix = KdrInstanceConfig.envVarPrefix
    val rolePrefix = prefix + BOOT.edge.uppercase() + "_"
    return names.filter { it.startsWith(prefix) && it !in known }
        .filterNot { it.startsWith(rolePrefix) && prefix + it.removePrefix(rolePrefix) in known }
        .sorted()
}
