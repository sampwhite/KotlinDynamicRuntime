package com.dynamicruntime.common.logging

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrCxtBase
import com.dynamicruntime.common.startup.NodeShutdown
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.core.config.Configurator
import org.apache.logging.log4j.core.config.builder.api.ConfigurationBuilderFactory

/**
 * Wires up the backend logging (issue #79): our own topics go through the two-way [KdrLogger] to a
 * [StdoutLogSink] (optionally async), and third-party libraries (Jetty, etc.) keep logging through log4j2 --
 * so the two paths only need their *formats* to agree, which they do by design ([LogFormat] mirrors the log4j
 * pattern below). Everything is configured in Kotlin, no config resource files; env vars are the tuning
 * channel. An application calls [initFromEnv] once at startup.
 *
 * There is deliberately no rolling-file appender: the app writes to stdout, and a deployment tool captures and
 * rolls it, while durable/queryable storage will arrive as a separate (OpenSearch) sink.
 */
@Suppress("ConstPropertyName")
object LogSetup {
    val appLogLevelEnvVar = EnvVarDef(
        "KDR_LOG_LEVEL", group = ENVGRP.logging, defaultDoc = "`debug`",
        description = "The log level for our application topics (`trace`/`debug`/`info`/`warn`/`error`).",
        bootstrap = true,
    )

    val rootLogLevelEnvVar = EnvVarDef(
        "KDR_ROOT_LOG_LEVEL", group = ENVGRP.logging, defaultDoc = "`info`",
        description = "The root log level for everything else (third-party log4j2 loggers).",
        bootstrap = true,
    )

    val asyncEnvVar = EnvVarDef(
        "KDR_LOG_ASYNC", group = ENVGRP.logging, defaultDoc = "false (sync)",
        description = "Toggles async delivery of our logs; default sync, for immediate, ordered output.",
        bootstrap = true,
    )

    /** The log4j2 console pattern for third-party loggers -- shaped to match [LogFormat]'s line. */
    const val thirdPartyPattern =
        "[%highlight{%-5level}{FATAL=bright red, ERROR=red, WARN=yellow, INFO=green, DEBUG=cyan, TRACE=white}] " +
            "%style{%d{yyyy-MM-dd HH:mm:ss.SSS}}{dim} [%t] %style{%c{3}}{cyan} - %msg %throwable%n"

    /** The async sink currently installed (kept so a re-init or shutdown can flush it). */
    private var asyncSink: AsyncLogSink? = null

    /** Whether [ensureInit] has already run in this process; see it for why the first caller wins. */
    private var initialized = false

    /**
     * The do-once, per-process logging init every boot sequence calls (issue #524). The **first** caller in a
     * JVM wins and sets the level for the whole run -- deliberately, because [LogConfig.appLevel] is a single
     * VM-wide value that cannot vary per instance. Later calls (a second test instance, a boot after a pre-boot
     * init) are no-ops.
     *
     * The default level is chosen by [env]: [LogLevel.info] for a [unit][ENV.unit] test -- so a test run is not
     * buried in debug, but backend logging is on (it is off entirely today, because a unit test installs no
     * sink) -- and [LogLevel.debug] otherwise. `KDR_LOG_LEVEL` overrides it as always, read through [getEnv] so
     * a deployment's defaults file is still honored when the booter passes `cxt::getEnvVar`.
     *
     * `@Synchronized` because the check-and-set is otherwise a race: nothing runs boots concurrently in one JVM
     * today (Gradle forks one test JVM per module, kotest runs specs sequentially), but the day a test config
     * turns on concurrency, an unguarded version would let two threads both enter [init] -- reconfiguring log4j
     * at the same time and briefly clearing `LogSinks` mid-`init`, a window `StartupTest` asserts against. The
     * lock is uncontended after the first boot, so it costs nothing on the ~one-per-boot path.
     */
    @Synchronized
    fun ensureInit(env: String, getEnv: (EnvVarDef) -> String? = { System.getenv(it.name) }) {
        if (initialized) return
        initialized = true
        initFromEnv(defaultAppLevel = defaultAppLevel(env), getEnv = getEnv)
    }

    /**
     * The default app log level for [env] absent a `KDR_LOG_LEVEL`: [LogLevel.info] for a [unit][ENV.unit] test,
     * [LogLevel.debug] otherwise. Split out from [ensureInit] so the policy is testable without the do-once
     * guard (which the first boot in the JVM has already tripped by the time any test runs).
     */
    fun defaultAppLevel(env: String): LogLevel = if (env == ENV.unit) LogLevel.info else LogLevel.debug

    /**
     * Reads [appLogLevelEnvVar] / [rootLogLevelEnvVar] / [asyncEnvVar] via [getEnv] and applies [init], using
     * the supplied defaults where a variable is absent. [getEnv] defaults to the process environment; the
     * booting application passes `cxt::getEnvVar` so instance-config defaults are honored too.
     */
    fun initFromEnv(
        defaultAppLevel: LogLevel = LogLevel.debug,
        defaultRootLevel: LogLevel = LogLevel.info,
        defaultAsync: Boolean = false,
        getEnv: (EnvVarDef) -> String? = { System.getenv(it.name) },
    ) {
        val appLevel = getEnv(appLogLevelEnvVar)?.let { logLevelOf(it) } ?: defaultAppLevel
        val rootLevel = getEnv(rootLogLevelEnvVar)?.let { logLevelOf(it) } ?: defaultRootLevel
        val async = getEnv(asyncEnvVar)?.trim()?.equals("true", ignoreCase = true) ?: defaultAsync
        init(appLevel, rootLevel, async)
    }

    /** Writes out what an asynchronous log still holds: the shutdown's last step (issue #1921). */
    fun flush() {
        asyncSink?.flush()
    }

    /**
     * Installs the logging configuration: our topics at [appLevel] through a [StdoutLogSink] (wrapped in an
     * [AsyncLogSink] when [async]), and a log4j2 console at [rootLevel] for third-party loggers. Color is on in
     * sync mode (interactive dev) and off in async mode (captured production output). Replaces any prior setup.
     */
    fun init(appLevel: LogLevel = LogLevel.debug, rootLevel: LogLevel = LogLevel.info, async: Boolean = false) {
        // --- our own topics: kernel logger -> stdout sink ---
        asyncSink?.flush()
        asyncSink = null
        LogSinks.clear()
        LogConfig.appLevel = appLevel
        LogConfig.contextSnapshot = ::snapshotContext

        val stdout = StdoutLogSink(color = !async)
        if (async) {
            val wrapped = AsyncLogSink(stdout)
            asyncSink = wrapped
            // Flushed as the shutdown's last step (issue #1921), after every line it writes, not by a hook of its own,
            // which would run beside the shutdown and lose what it logs.
            NodeShutdown.install()
            LogSinks.add(wrapped)
        } else {
            LogSinks.add(stdout)
        }

        // --- third-party (Jetty, etc.): a minimal log4j2 console at the root level, colored to match ours ---
        configureThirdPartyLog4j(rootLevel, color = !async)
    }

    /** Snapshots a [KdrCxt] into the label/thread a record carries; a non-KdrCxt context yields just the thread. */
    private fun snapshotContext(cxt: KdrCxtBase?): LogContext {
        val label = (cxt as? KdrCxt)?.let { c ->
            val debug = c.debug?.let { " $it" } ?: ""
            "[${c.instanceConfig.instanceName}:${c.logInfo()}]$debug"
        }
        return LogContext(label = label, thread = Thread.currentThread().name)
    }

    private fun configureThirdPartyLog4j(rootLevel: LogLevel, color: Boolean) {
        val builder = ConfigurationBuilderFactory.newConfigurationBuilder()
        builder.setConfigurationName("KdrThirdPartyLogging")
        builder.setStatusLevel(Level.WARN)
        val console = builder.newAppender("console", "Console")
            .addAttribute("target", "SYSTEM_OUT")
            .add(
                builder.newLayout("PatternLayout")
                    .addAttribute("pattern", thirdPartyPattern)
                    .addAttribute("disableAnsi", !color),
            )
        builder.add(console)
        builder.add(
            builder.newRootLogger(rootLevel.toLog4jLevel()).add(builder.newAppenderRef("console")),
        )
        Configurator.initialize(builder.build())
    }

    /** Parses a [LogLevel] from its (case-insensitive) name, or null if unrecognized. */
    fun logLevelOf(name: String): LogLevel? =
        LogLevel.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    /** Maps our [LogLevel] to a log4j2 [Level] -- used only to set the third-party root logger. */
    private fun LogLevel.toLog4jLevel(): Level = when (this) {
        LogLevel.trace -> Level.TRACE
        LogLevel.debug -> Level.DEBUG
        LogLevel.info -> Level.INFO
        LogLevel.warn -> Level.WARN
        LogLevel.error -> Level.ERROR
        LogLevel.off -> Level.OFF
    }
}
