package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.logging.LogSetup
import com.dynamicruntime.common.operator.OENV
import com.dynamicruntime.common.user.ADMR
import com.dynamicruntime.common.user.TestUser
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/** A variable whose value must not be shown (issue #2188). At file scope, so it is declared once. */
private val sensitiveTestVar = EnvVarDef(
    "KDR_ENV_REFERENCE_TEST", group = ENVGRP.application, defaultDoc = "unset", description = "A test variable.", sensitive = true,
)

/**
 * The operator environment-variable reference (issue #371): the genuinely-new half of the change, an
 * `operator`-section endpoint that assembles a Markdown document showing, per variable, the value it resolved
 * to **on this node** -- which no static file could. Rendered by the frontend the way the README is.
 *
 * Theme: #DOCDR.
 */
class EnvVarReferenceTest : StringSpec({

    // Setting KDR_LOG_LEVEL as a config entry does double duty: it gives a variable a known value from a known
    // source (so the resolved half of the report has something concrete to assert), and referencing
    // `LogSetup.appLogLevelEnvVar` loads that declaring object -- so the variable is in the registry when the
    // document renders, independent of what else the suite happened to touch first.
    "an operator gets a Markdown reference showing this node's resolved values" {
        // Its own instance (issue #1075): the report shows this node's resolved values, so it boots with known ones
        // (log level, admin domain).
        val cxt = Startup.mkTestBootCxt(
            "envRef", "envRefTest",
            mapOf(
                LogSetup.appLogLevelEnvVar.name to "warn",
                // Loads ADMR (whose description ends "See [AdminRules].") and gives it a value, so both the
                // resolved-source and the KDoc-link rendering below have something concrete to land on.
                ADMR.adminEmailDomainEnvVar.name to "gyassa.com",
                // An explicit empty value ("unset via blank", a CI idiom): reported as such, not as a set value,
                // because most read sites normalize empty to unset.
                LogSetup.rootLogLevelEnvVar.name to "",
                sensitiveTestVar.name to "hunter2",
            ),
        )
        val operator = TestUser.createOperator(cxt, "env-op@example.com")

        val md = operator.getData(OENV.envReferencePath)[OENV.markdown].toString()
        md shouldContain "# Environment variables"
        md shouldContain "## Logging"
        md shouldContain "KDR_LOG_LEVEL"
        // The resolved fact, not the documented default: the value, and that it came from the instance config.
        md shouldContain "`warn`"
        md shouldContain "instance config"
        // A KDoc `[Symbol]` reference in a description renders as inline code, not a dangling bracket link.
        md shouldContain "`AdminRules`"
        md shouldNotContain "[AdminRules]"
        // An empty value is called out as such -- not rendered as a set value, which would read as configured
        // when most read sites treat empty as unset.
        md shouldContain "empty string"
        md shouldContain "treat an empty value as unset"
        // A sensitive one is said to be set, and not to what (issue #2188).
        md.substringAfter(sensitiveTestVar.name) shouldContain "set, and its value is not shown"
        md shouldNotContain "hunter2"
    }

    /** It names infrastructure detail (`KDR_DB_HOST`, `KDR_DB_USER`), so it sits behind the operator gate. */
    "an ordinary user cannot reach the environment-variable reference" {
        val cxt = TestInstances.default("envRefGate")
        val plain = TestUser.create(cxt, "env-plain@example.com")
        plain.expectError(EXC.notAuthorized, OENV.envReferencePath)
    }
})
